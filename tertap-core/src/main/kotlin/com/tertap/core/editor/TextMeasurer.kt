package com.tertap.core.editor

import com.tertap.core.document.RunStyle
import com.tertap.core.typography.TertapTypography

/** Font vertical metrics in logical A5 points (`pt`). */
data class FontLineMetrics(
    /** Distance above baseline (positive magnitude, in `pt`). */
    val ascentPt: Float,
    /** Distance below baseline (positive magnitude, in `pt`). */
    val descentPt: Float,
) {
    val heightPt: Float get() = ascentPt + descentPt
}

/**
 * Pure Kotlin text measurement contract consumed by Layer 3 (`SimpleGreedyLayoutProvider`)
 * and prepared directly for Layers 4 & 5 (Knuth–Plass + HZ `wdth` justification).
 *
 * All inputs and outputs are in logical A5 points (`pt`). Android implementations must
 * configure `Paint` identically to drawing (`ANTI_ALIAS_FLAG`, `SUBPIXEL_TEXT_FLAG`,
 * `HINTING_OFF`, exact same `Typeface` and `fontVariationSettings`).
 */
interface TextMeasurer {
    fun measureText(
        text: CharSequence,
        start: Int,
        end: Int,
        style: RunStyle,
        fontSizePt: Float,
        wdth: Float = TertapTypography.DEFAULT_WDTH,
        letterSpacingEm: Float = 0f,
    ): Float

    fun lineMetrics(style: RunStyle, fontSizePt: Float): FontLineMetrics
}
