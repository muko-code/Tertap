package com.tertap.core.typography

import com.tertap.core.document.RunStyle

/**
 * Pure Kotlin typography configuration and state for Layer 1.
 *
 * Holds AMOLED contrast protection defaults (off-white `#E8E8E8` on pure black
 * `#000000` with negative `GRAD -50` to prevent halation, `opsz` coupled to point
 * size, and `wdth` exposed for the Layer 5 justification engine), plus the
 * `font kitap` / `font terminal` state transitions.
 */
object TertapTypography {
    /** Pure black AMOLED canvas background (`#000000`). */
    const val AMOLED_BACKGROUND_ARGB: Int = 0xFF000000.toInt()

    /** Off-white body text color (`#E8E8E8`) in book mode to prevent halation on `#000000`. */
    const val BOOK_TEXT_COLOR_ARGB: Int = 0xFFE8E8E8.toInt()

    /** Heading text color in book mode (slightly brighter off-white `#F2F2F2`). */
    const val BOOK_HEADING_COLOR_ARGB: Int = 0xFFF2F2F2.toInt()

    /** Body text color in terminal mode (matches existing Tertap `#E0E0E0`). */
    const val TERMINAL_TEXT_COLOR_ARGB: Int = 0xFFE0E0E0.toInt()

    /** Heading text color in terminal mode (`#FFFFFF`). */
    const val TERMINAL_HEADING_COLOR_ARGB: Int = 0xFFFFFFFF.toInt()

    /** Negative grade default for dark AMOLED theme to thin strokes without reflow. */
    const val AMOLED_DARK_GRAD: Float = -50f

    /** Neutral grade for light backgrounds. */
    const val LIGHT_GRAD: Float = 0f

    /** Default width axis (100%); Layer 5 HZ engine adjusts this slightly around 100%. */
    const val DEFAULT_WDTH: Float = 100f

    /** Regular weight (`wght`). */
    const val WEIGHT_REGULAR: Float = 400f

    /** Bold / heading weight (`wght`). */
    const val WEIGHT_BOLD: Float = 700f

    /** Asset paths under `app/src/main/assets/`. */
    const val ASSET_ROMAN: String = "fonts/RobotoSerif[GRAD,opsz,wdth,wght].ttf"
    const val ASSET_ITALIC: String = "fonts/RobotoSerif-Italic[GRAD,opsz,wdth,wght].ttf"
    const val ASSET_LICENSE: String = "fonts/OFL.txt"

    /**
     * Computes the [FontAxes] for Roboto Serif given point size and styling.
     *
     * - `opsz` is matched directly to [sizeSp] (clamped to `[8, 144]`).
     * - `GRAD` defaults to [AMOLED_DARK_GRAD] (`-50`) when [darkTheme] is true.
     * - `wght` is `700` for bold, `400` otherwise.
     * - `wdth` defaults to `100` and can be varied by Layer 5.
     */
    @JvmStatic
    @JvmOverloads
    fun axesFor(
        sizeSp: Float,
        style: RunStyle = RunStyle.NORMAL,
        darkTheme: Boolean = true,
        wdth: Float = DEFAULT_WDTH,
        gradOverride: Float? = null,
    ): FontAxes {
        val grad = gradOverride ?: if (darkTheme) AMOLED_DARK_GRAD else LIGHT_GRAD
        val wght = if (style.bold) WEIGHT_BOLD else WEIGHT_REGULAR
        return FontAxes(grad = grad, opsz = sizeSp, wdth = wdth, wght = wght).clamped()
    }

    /** Convenience overload for Java callers using a boolean [bold] flag. */
    @JvmStatic
    @JvmOverloads
    fun axesFor(
        sizeSp: Float,
        bold: Boolean,
        darkTheme: Boolean = true,
        wdth: Float = DEFAULT_WDTH,
        gradOverride: Float? = null,
    ): FontAxes = axesFor(
        sizeSp = sizeSp,
        style = if (bold) RunStyle.BOLD else RunStyle.NORMAL,
        darkTheme = darkTheme,
        wdth = wdth,
        gradOverride = gradOverride,
    )

    /** Text color (ARGB) for the given [mode] and whether the paragraph is a heading. */
    @JvmStatic
    fun textColor(mode: FontMode, heading: Boolean): Int = when (mode) {
        FontMode.BOOK -> if (heading) BOOK_HEADING_COLOR_ARGB else BOOK_TEXT_COLOR_ARGB
        FontMode.TERMINAL -> if (heading) TERMINAL_HEADING_COLOR_ARGB else TERMINAL_TEXT_COLOR_ARGB
    }

    /** Returns the Roboto Serif asset path for [style] (true italic uses the italic variable TTF). */
    @JvmStatic
    fun assetPath(style: RunStyle): String = if (style.italic) ASSET_ITALIC else ASSET_ROMAN
}

/**
 * Immutable typography state for the active editor session (`font kitap` / `font terminal`).
 *
 * Pure JVM model so state transitions and variation settings can be tested without Android.
 */
data class FontState(
    val mode: FontMode = FontMode.DEFAULT,
    val sizeSp: Float = 15f,
    val darkTheme: Boolean = true,
    val wdth: Float = TertapTypography.DEFAULT_WDTH,
) {
    /** Switches to [next] mode. */
    fun withMode(next: FontMode): FontState = copy(mode = next)

    /**
     * Parses a `font <arg>` command argument (`kitap` / `terminal`).
     * Returns `null` when [arg] is not a recognized mode.
     */
    fun applyCommand(arg: String?): FontState? {
        val target = FontMode.fromId(arg) ?: return null
        return copy(mode = target)
    }

    /** Returns the [FontAxes] for [style] (meaningful in [FontMode.BOOK]). */
    @JvmOverloads
    fun axes(style: RunStyle = RunStyle.NORMAL, sizeOverride: Float = sizeSp): FontAxes =
        TertapTypography.axesFor(sizeSp = sizeOverride, style = style, darkTheme = darkTheme, wdth = wdth)

    /**
     * Variation settings string for Android's `Typeface.Builder` / `Paint`,
     * or `null` in [FontMode.TERMINAL] (system monospace is not a variable font).
     */
    @JvmOverloads
    fun variationSettings(style: RunStyle = RunStyle.NORMAL, sizeOverride: Float = sizeSp): String? =
        if (mode == FontMode.BOOK) axes(style, sizeOverride).toVariationSettings() else null

    /** Body or heading text color (ARGB) for the active mode. */
    fun textColor(heading: Boolean = false): Int = TertapTypography.textColor(mode, heading)
}
