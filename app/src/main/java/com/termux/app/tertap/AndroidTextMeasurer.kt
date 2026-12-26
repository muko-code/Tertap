package com.termux.app.tertap

import android.graphics.Paint
import android.os.Build
import android.text.TextPaint
import com.tertap.core.document.RunStyle
import com.tertap.core.editor.FontLineMetrics
import com.tertap.core.editor.TextMeasurer
import com.tertap.core.editor.ViewportLayoutConfig
import com.tertap.core.text.TurkishTextRules
import com.tertap.core.typography.FontState
import com.tertap.core.typography.TertapTypography

/**
 * Android `Paint`-backed [TextMeasurer] operating in the single unit of [ViewportLayoutConfig]
 * (`px` on the live screen — completely independent of system `fontScale`/`sp`).
 *
 * Uses identical print-quality flags for both layout measurement and `TertapEditorView.onDraw`:
 * - [Paint.ANTI_ALIAS_FLAG]
 * - [Paint.SUBPIXEL_TEXT_FLAG]
 * - [Paint.HINTING_OFF]
 * - `tr-TR` locale
 *
 * Pre-allocates one [TextPaint] per [RunStyle] for body text plus one scratch [TextPaint]
 * so `onDraw` allocates ZERO objects on the hot path.
 */
class AndroidTextMeasurer(
    private val fontManager: TertapFontManager,
    initialFontState: FontState = FontState(),
    initialConfig: ViewportLayoutConfig = ViewportLayoutConfig.forScreen(1080, 3f),
) : TextMeasurer {

    var fontState: FontState = initialFontState
        private set

    var layoutConfig: ViewportLayoutConfig = initialConfig
        private set

    // Pre-allocated paints indexed by RunStyle.ordinal (0..3) for zero-allocation body drawing.
    private val bodyPaints: Array<TextPaint> = Array(RunStyle.values().size) { createPrintPaint() }
    private val scratchPaint: TextPaint = createPrintPaint()
    private val reusableFontMetrics = Paint.FontMetrics()

    private var scratchStyle: RunStyle? = null
    private var scratchSizePx: Float = -1f
    private var scratchWdth: Float = -1f
    private var scratchLetterSpacing: Float = Float.NaN
    private var scratchHeading: Boolean = false
    private var scratchMutedPrefix: Boolean = false
    private var scratchFontState: FontState? = null

    init {
        refreshBodyPaints()
    }

    /** Rebuilds cached body paints when `font kitap`/`font terminal`, font size, or width changes. */
    fun updateConfiguration(newFontState: FontState, newConfig: ViewportLayoutConfig = layoutConfig) {
        fontState = newFontState
        layoutConfig = newConfig
        scratchFontState = null
        refreshBodyPaints()
    }

    /** Clears pooled `Typeface` and scratch paint state (e.g. when micro-flexibility toggles). */
    fun clearCaches() {
        fontManager.clearPool()
        scratchFontState = null
        refreshBodyPaints()
    }

    /**
     * Returns a pre-configured, pre-allocated [TextPaint] for `onDraw` or measurement.
     * Allocates ZERO objects on the hot path.
     */
    @JvmOverloads
    fun paintFor(
        style: RunStyle,
        fontSizePx: Float,
        wdth: Float = TertapTypography.DEFAULT_WDTH,
        letterSpacingEm: Float = 0f,
        heading: Boolean = false,
        mutedPrefix: Boolean = false,
    ): TextPaint {
        if (!heading &&
            !mutedPrefix &&
            fontSizePx == layoutConfig.bodyFontSize &&
            wdth == TertapTypography.DEFAULT_WDTH &&
            letterSpacingEm == 0f
        ) {
            return bodyPaints[style.ordinal]
        }
        if (scratchFontState != fontState ||
            scratchStyle != style ||
            scratchSizePx != fontSizePx ||
            scratchWdth != wdth ||
            scratchLetterSpacing != letterSpacingEm ||
            scratchHeading != heading ||
            scratchMutedPrefix != mutedPrefix
        ) {
            configurePaint(scratchPaint, style, fontSizePx, wdth, letterSpacingEm, heading, mutedPrefix)
            scratchFontState = fontState
            scratchStyle = style
            scratchSizePx = fontSizePx
            scratchWdth = wdth
            scratchLetterSpacing = letterSpacingEm
            scratchHeading = heading
            scratchMutedPrefix = mutedPrefix
        }
        return scratchPaint
    }

    override fun measureText(
        text: CharSequence,
        start: Int,
        end: Int,
        style: RunStyle,
        fontSizePt: Float,
        wdth: Float,
        letterSpacingEm: Float,
    ): Float {
        if (start >= end) return 0f
        val paint = paintFor(style, fontSizePt, wdth, letterSpacingEm, heading = false)
        return paint.measureText(text, start, end)
    }

    override fun lineMetrics(style: RunStyle, fontSizePt: Float): FontLineMetrics {
        val paint = paintFor(style, fontSizePt, heading = false)
        paint.getFontMetrics(reusableFontMetrics)
        val ascent = (-reusableFontMetrics.ascent).coerceAtLeast(fontSizePt * 0.7f)
        val descent = reusableFontMetrics.descent.coerceAtLeast(fontSizePt * 0.15f)
        return FontLineMetrics(ascentPt = ascent, descentPt = descent)
    }

    private fun refreshBodyPaints() {
        for (style in RunStyle.values()) {
            configurePaint(
                paint = bodyPaints[style.ordinal],
                style = style,
                fontSizePx = layoutConfig.bodyFontSize,
                wdth = TertapTypography.DEFAULT_WDTH,
                letterSpacingEm = 0f,
                heading = false,
                mutedPrefix = false,
            )
        }
    }

    private fun configurePaint(
        paint: TextPaint,
        style: RunStyle,
        fontSizePx: Float,
        wdth: Float,
        letterSpacingEm: Float,
        heading: Boolean,
        mutedPrefix: Boolean,
    ) {
        val effectiveState = if (wdth == fontState.wdth) fontState else fontState.copy(wdth = wdth)
        // Compute logical pt for variable font opsz axis (independent of pixel density).
        val ratio = if (layoutConfig.bodyFontSize > 0f) fontSizePx / layoutConfig.bodyFontSize else 1f
        val logicalOpszPt = (layoutConfig.logicalFontSizePt * ratio).coerceIn(8f, 144f)
        paint.textSize = fontSizePx
        paint.letterSpacing = letterSpacingEm
        paint.color = if (mutedPrefix) HEADING_PREFIX_COLOR else TertapTypography.textColor(effectiveState.mode, heading)
        fontManager.applyToPaint(paint, effectiveState, style, logicalOpszPt)
    }

    companion object {
        private const val HEADING_PREFIX_COLOR: Int = 0xFF777777.toInt()

        internal fun createPrintPaint(): TextPaint =
            TextPaint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
                hinting = Paint.HINTING_OFF
                textLocale = TurkishTextRules.TR_LOCALE
                if (Build.VERSION.SDK_INT >= 21) {
                    isElegantTextHeight = false
                }
            }
    }
}
