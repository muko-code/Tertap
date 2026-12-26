package com.tertap.core.editor

/** Horizontal alignment of a paragraph on the live writing canvas. */
enum class ParagraphAlign {
    JUSTIFY,
    LEFT,
    CENTER,
    RIGHT,
}

/** Per-paragraph visual formatting (kept separate from raw text). */
data class ParagraphFormat @JvmOverloads constructor(
    val align: ParagraphAlign = ParagraphAlign.JUSTIFY,
    val firstLineIndent: Boolean = false,
) {
    companion object {
        @JvmField
        val DEFAULT = ParagraphFormat()
    }
}

/**
 * Pure-Kotlin hyphenation contract consumed by [TertapLayoutProvider].
 *
 * Implementations provide candidate break indices inside a word; broken lines
 * render a **virtual** trailing hyphen only in the visual layout and NEVER mutate
 * [com.tertap.core.document.TertapDocument].
 */
interface WordHyphenator {
    /** Valid break indices inside [word] (UTF-16 offsets relative to word start, ascending). */
    fun breaks(word: String): List<Int>

    /** Whether breaking [text] at [cutIndex] should display a trailing virtual `-`. */
    fun needsHyphen(text: CharSequence, cutIndex: Int): Boolean
}

/**
 * Unified single-unit layout metrics for [TertapDocumentLayout].
 *
 * - For live screen writing ([forScreen]), every value is in **pixels (`px`)**, derived
 *   from `density` (dp) and the user's chosen `fontSizePt` (`10pt..32pt`), completely
 *   independent of Android's system `fontScale` / `sp` setting.
 * - For print / A5 export ([A5PageMetrics.toLayoutConfig]), every value is in logical `pt`.
 */
data class ViewportLayoutConfig(
    val viewportWidth: Float,
    val paddingLeft: Float,
    val paddingRight: Float,
    val paddingTop: Float,
    val paddingBottom: Float,
    val firstLineIndent: Float,
    val bodyFontSize: Float,
    val lineHeight: Float,
    val paragraphSpacing: Float,
    val h1FontSize: Float,
    val h1LineHeight: Float,
    val h2FontSize: Float,
    val h2LineHeight: Float,
    val h3FontSize: Float,
    val h3LineHeight: Float,
    val cursorWidth: Float,
    val composingUnderlineThickness: Float,
    val composingUnderlineOffset: Float,
    /** Logical point size shown in the status bar (`10pt..32pt`) and used for variable-font `opsz`. */
    val logicalFontSizePt: Float,
    /** When `true` (`font terminal` monospace mode), inter-word spacing stays fixed at `1.0x`. */
    val monospaceMode: Boolean = false,
    /**
     * Layer 5 co-balanced `wdth` micro-typography flag.
     * Active ONLY when user setting is ON, book font (Roboto Serif) is active, and API >= 26.
     */
    val microTypographyEnabled: Boolean = false,
    /**
     * Layer 6 optical margin alignment (asılı noktalama) flag.
     * Defaults to `true` in book mode (`Roboto Serif`) and strictly `false` in monospace mode.
     */
    val opticalMarginEnabled: Boolean = !monospaceMode,
) {
    val contentWidth: Float get() = (viewportWidth - paddingLeft - paddingRight).coerceAtLeast(1f)

    fun fontSizeForHeading(level: Int): Float = when (level) {
        1 -> h1FontSize
        2 -> h2FontSize
        3 -> h3FontSize
        else -> bodyFontSize
    }

    fun lineHeightForHeading(level: Int): Float = when (level) {
        1 -> h1LineHeight
        2 -> h2LineHeight
        3 -> h3LineHeight
        else -> lineHeight
    }

    fun logicalPtForHeading(level: Int): Float = when (level) {
        1 -> logicalFontSizePt * H1_SCALE
        2 -> logicalFontSizePt * H2_SCALE
        3 -> logicalFontSizePt * H3_SCALE
        else -> logicalFontSizePt
    }

    companion object {
        const val MIN_FONT_SIZE_PT: Float = 10f
        const val MAX_FONT_SIZE_PT: Float = 32f
        const val DEFAULT_FONT_SIZE_PT: Float = 15f

        const val H1_SCALE: Float = 1.6f
        const val H2_SCALE: Float = 1.25f
        const val H3_SCALE: Float = 1.12f
        const val LINE_HEIGHT_MULTIPLIER: Float = 1.38f

        /**
         * Builds a single-unit (`px`) Termux-style spacious writing layout for the real
         * viewport width. Matches pre-Layer-3 Tertap proportions (`12dp` outer padding,
         * `24dp` first-line indent, `15pt` default size, `H1 = 1.6x`, `H2 = 1.25x`) while
         * remaining 100% independent of Android's system `fontScale` / `sp`.
         */
        @JvmStatic
        @JvmOverloads
        fun forScreen(
            viewWidthPx: Int,
            density: Float,
            fontSizePt: Float = DEFAULT_FONT_SIZE_PT,
            monospaceMode: Boolean = false,
            microTypographyEnabled: Boolean = false,
            opticalMarginEnabled: Boolean = !monospaceMode,
        ): ViewportLayoutConfig {
            val d = density.coerceAtLeast(0.5f)
            val pt = fontSizePt.coerceIn(MIN_FONT_SIZE_PT, MAX_FONT_SIZE_PT)
            val widthPx = if (viewWidthPx > 0) viewWidthPx.toFloat() else 360f * d
            val padPx = 12f * d
            val indentPx = 24f * d
            val bodyPx = pt * d
            val h1Px = bodyPx * H1_SCALE
            val h2Px = bodyPx * H2_SCALE
            val h3Px = bodyPx * H3_SCALE
            return ViewportLayoutConfig(
                viewportWidth = widthPx,
                paddingLeft = padPx,
                paddingRight = padPx,
                paddingTop = padPx,
                paddingBottom = padPx * 2f,
                firstLineIndent = indentPx,
                bodyFontSize = bodyPx,
                lineHeight = bodyPx * LINE_HEIGHT_MULTIPLIER,
                paragraphSpacing = 6f * d,
                h1FontSize = h1Px,
                h1LineHeight = h1Px * 1.32f,
                h2FontSize = h2Px,
                h2LineHeight = h2Px * 1.34f,
                h3FontSize = h3Px,
                h3LineHeight = h3Px * 1.36f,
                cursorWidth = 1.8f * d,
                composingUnderlineThickness = 1.0f * d,
                composingUnderlineOffset = 2.5f * d,
                logicalFontSizePt = pt,
                monospaceMode = monospaceMode,
                microTypographyEnabled = microTypographyEnabled && !monospaceMode,
                opticalMarginEnabled = opticalMarginEnabled && !monospaceMode,
            )
        }
    }
}

/**
 * Termux-style pinch-to-zoom hysteresis accumulator (mirrors `TermuxTerminalViewClient.onScale`):
 * ignores micro-jitter inside `[STEP_DOWN_THRESHOLD, STEP_UP_THRESHOLD]` and steps the font size
 * cleanly by ±1pt inside `[MIN_FONT_SIZE_PT, MAX_FONT_SIZE_PT]` for live text reflow.
 */
class PinchZoomAccumulator(
    private val minPt: Float = ViewportLayoutConfig.MIN_FONT_SIZE_PT,
    private val maxPt: Float = ViewportLayoutConfig.MAX_FONT_SIZE_PT,
    private val stepUpThreshold: Float = 1.09f,
    private val stepDownThreshold: Float = 0.91f,
) {
    private var factor: Float = 1.0f

    fun reset() {
        factor = 1.0f
    }

    /**
     * Feeds a [ScaleGestureDetector] incremental [scaleFactor] and current [currentSizePt].
     * Returns the new integer-stepped `pt` size if a threshold was crossed, or `null` otherwise.
     */
    fun onScale(scaleFactor: Float, currentSizePt: Float): Float? {
        if (!scaleFactor.isFinite() || scaleFactor <= 0f) return null
        factor *= scaleFactor
        var size = currentSizePt
        var changed = false
        while (factor >= stepUpThreshold) {
            val next = (size + 1f).coerceAtMost(maxPt)
            factor /= stepUpThreshold
            if (next != size) {
                size = next
                changed = true
            } else {
                factor = 1.0f
                break
            }
        }
        while (factor <= stepDownThreshold) {
            val next = (size - 1f).coerceAtLeast(minPt)
            factor /= stepDownThreshold
            if (next != size) {
                size = next
                changed = true
            } else {
                factor = 1.0f
                break
            }
        }
        if (changed) factor = 1.0f
        return if (changed) size else null
    }
}

/**
 * Prevents the double-IME-subtraction bug (`adjustResize` + `WindowInsets.Type.ime()`).
 *
 * Subtracts ONLY the pixels by which the IME actually overlaps the editor view's bottom edge
 * in window coordinates, and guarantees the visible viewport height is always strictly positive.
 */
object ViewportVisibilityMath {
    @JvmStatic
    fun computeVisibleHeightPx(
        viewHeightPx: Int,
        viewBottomInWindowPx: Int,
        windowHeightPx: Int,
        imeBottomInsetPx: Int,
        minFloorPx: Float = 1f,
    ): Float {
        if (viewHeightPx <= 0) return minFloorPx.coerceAtLeast(1f)
        val safeIme = imeBottomInsetPx.coerceAtLeast(0)
        val overlap = if (safeIme > 0 && windowHeightPx > 0 && viewBottomInWindowPx > 0) {
            val imeTopInWindow = (windowHeightPx - safeIme).coerceAtLeast(0)
            (viewBottomInWindowPx - imeTopInWindow).coerceAtLeast(0)
        } else {
            0
        }
        val floor = minOf(viewHeightPx.toFloat(), minFloorPx.coerceAtLeast(1f))
        return (viewHeightPx - overlap).toFloat().coerceAtLeast(floor)
    }
}
