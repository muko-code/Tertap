package com.tertap.core.document

/**
 * Inline character style of a [StyledRun].
 *
 * Italic and bold are independent flags; the four values are their combinations.
 */
enum class RunStyle(val italic: Boolean, val bold: Boolean) {
    NORMAL(false, false),
    ITALIC(true, false),
    BOLD(false, true),
    BOLD_ITALIC(true, true);

    /**
     * Returns this style with the flags of [style] switched on ([enabled] = true)
     * or off ([enabled] = false).
     *
     * `NORMAL` is special: enabling it clears every flag, disabling it is a no-op.
     *
     * Examples: `ITALIC.with(BOLD, true) == BOLD_ITALIC`,
     * `BOLD_ITALIC.with(ITALIC, false) == BOLD`, `BOLD_ITALIC.with(NORMAL, true) == NORMAL`.
     */
    fun with(style: RunStyle, enabled: Boolean): RunStyle = when {
        style == NORMAL -> if (enabled) NORMAL else this
        enabled -> of(italic || style.italic, bold || style.bold)
        else -> of(italic && !style.italic, bold && !style.bold)
    }

    companion object {
        @JvmStatic
        fun of(italic: Boolean, bold: Boolean): RunStyle = when {
            italic && bold -> BOLD_ITALIC
            italic -> ITALIC
            bold -> BOLD
            else -> NORMAL
        }
    }
}
