package com.tertap.core.typography

import java.math.BigDecimal
import java.math.RoundingMode

/**
 * Coordinates on the four variation axes of Roboto Serif.
 *
 * [toVariationSettings] produces the CSS-like string expected by Android's
 * `Typeface.Builder.setFontVariationSettings` / `Paint.setFontVariationSettings`,
 * e.g. `'GRAD' -50, 'opsz' 15, 'wdth' 100, 'wght' 400`. Numbers are formatted
 * without any locale, so a Turkish device never produces `15,5`.
 */
data class FontAxes(
    /** Grade: stroke weight change without reflow. Negative values thin glyphs on dark backgrounds. */
    val grad: Float,
    /** Optical size, in typographic points. */
    val opsz: Float,
    /** Width percentage (reserved for the justification engine). */
    val wdth: Float,
    /** Weight (400 regular, 700 bold). */
    val wght: Float,
) {
    /** Copy with every axis clamped into the range supported by the font file. */
    fun clamped(): FontAxes = FontAxes(
        grad.coerceIn(GRAD_MIN, GRAD_MAX),
        opsz.coerceIn(OPSZ_MIN, OPSZ_MAX),
        wdth.coerceIn(WDTH_MIN, WDTH_MAX),
        wght.coerceIn(WGHT_MIN, WGHT_MAX),
    )

    /** `'GRAD' g, 'opsz' o, 'wdth' w, 'wght' w` with clamped, locale-independent numbers. */
    fun toVariationSettings(): String {
        val c = clamped()
        return "'$TAG_GRAD' ${format(c.grad)}, '$TAG_OPSZ' ${format(c.opsz)}, " +
            "'$TAG_WDTH' ${format(c.wdth)}, '$TAG_WGHT' ${format(c.wght)}"
    }

    companion object {
        const val TAG_GRAD = "GRAD"
        const val TAG_OPSZ = "opsz"
        const val TAG_WDTH = "wdth"
        const val TAG_WGHT = "wght"

        // Ranges declared in the fvar table of RobotoSerif[GRAD,opsz,wdth,wght].ttf v1.008.
        const val GRAD_MIN = -50f
        const val GRAD_MAX = 100f
        const val OPSZ_MIN = 8f
        const val OPSZ_MAX = 144f
        const val WDTH_MIN = 50f
        const val WDTH_MAX = 150f
        const val WGHT_MIN = 100f
        const val WGHT_MAX = 900f

        /** `400` for whole numbers, otherwise at most two decimals with a dot (`15.5`). */
        @JvmStatic
        fun format(value: Float): String {
            require(!value.isNaN() && !value.isInfinite()) { "Axis value must be finite" }
            val rounded = BigDecimal(value.toDouble()).setScale(2, RoundingMode.HALF_UP).stripTrailingZeros()
            return if (rounded.signum() == 0) "0" else rounded.toPlainString()
        }
    }
}
