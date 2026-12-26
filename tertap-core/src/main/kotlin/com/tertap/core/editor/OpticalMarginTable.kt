package com.tertap.core.editor

import com.tertap.core.document.RunStyle

/**
 * Layer 6 Optical Margin Alignment (Asılı Noktalama) protrusion table.
 *
 * Pure Kotlin (zero `android.*` dependencies). Computes calibrated left and right
 * optical hang amounts (as fractions of each boundary glyph's measured advance) so
 * punctuation and hyphens hang slightly into the margin while adjacent letter stems
 * align razor-straight along the text column edge.
 *
 * Protrusions are strictly clamped to at most [MAX_PADDING_FRACTION] (`70%`) of the
 * active horizontal padding so overhanging glyphs are never clipped by screen bounds.
 */
object OpticalMarginTable {

    /** Maximum fraction of the active horizontal padding that optical protrusion may occupy (`70%`). */
    const val MAX_PADDING_FRACTION: Float = 0.70f

    /**
     * Right-edge optical hang factor for a trailing visible character (or virtual `-`),
     * expressed as a fraction of that glyph's advance width (`0f` for non-hanging glyphs).
     */
    @JvmStatic
    fun rightFactor(c: Char): Float = when (c) {
        '-' -> 0.65f
        '.', ',' -> 0.60f
        '”', '’', '»', '"', '\'' -> 0.45f
        ':', ';' -> 0.30f
        '—', '–', '…' -> 0.25f
        else -> 0f
    }

    /**
     * Left-edge optical hang factor for a leading visible character,
     * expressed as a fraction of that glyph's advance width (`0f` for non-hanging glyphs).
     */
    @JvmStatic
    fun leftFactor(c: Char): Float = when (c) {
        '“', '‘', '«', '"', '\'' -> 0.45f
        '—', '–', '-' -> 0.25f
        else -> 0f
    }

    /** Finds the index of the first visible character in `text[start..end)` (skipping `' '`, `'\t'`, `'\u00AD'`). */
    @JvmStatic
    fun firstVisibleIndex(text: CharSequence, start: Int, end: Int): Int {
        val safeStart = start.coerceAtLeast(0)
        val safeEnd = end.coerceAtMost(text.length)
        var i = safeStart
        while (i < safeEnd) {
            val c = text[i]
            if (c != ' ' && c != '\t' && c != TurkishHyphenationEngine.SOFT_HYPHEN) return i
            i++
        }
        return -1
    }

    /** Finds the index of the last visible character in `text[start..end)` (skipping `' '`, `'\t'`, `'\u00AD'`). */
    @JvmStatic
    fun lastVisibleIndex(text: CharSequence, start: Int, end: Int): Int {
        val safeStart = start.coerceAtLeast(0)
        val safeEnd = end.coerceAtMost(text.length)
        var i = safeEnd - 1
        while (i >= safeStart) {
            val c = text[i]
            if (c != ' ' && c != '\t' && c != TurkishHyphenationEngine.SOFT_HYPHEN) return i
            i--
        }
        return -1
    }

    /**
     * Computes clamped left-edge optical protrusion for a line slicing `text[lineStart..lineEnd)`.
     *
     * Active ONLY when [opticalMarginEnabled] is `true`, [monospaceMode] is `false`,
     * [headingLevel] == 0, and [align] is [ParagraphAlign.JUSTIFY] or [ParagraphAlign.LEFT].
     */
    fun computeLeftProtrusion(
        text: CharSequence,
        lineStart: Int,
        lineEnd: Int,
        align: ParagraphAlign,
        headingLevel: Int,
        opticalMarginEnabled: Boolean,
        monospaceMode: Boolean,
        paddingLeft: Float,
        fontSize: Float,
        measurer: TextMeasurer,
        styleAt: (Int) -> RunStyle,
    ): Float {
        if (!opticalMarginEnabled || monospaceMode || headingLevel > 0) return 0f
        if (align != ParagraphAlign.JUSTIFY && align != ParagraphAlign.LEFT) return 0f
        val maxAllowed = (paddingLeft * MAX_PADDING_FRACTION).coerceAtLeast(0f)
        if (maxAllowed <= 0f) return 0f

        val idx = firstVisibleIndex(text, lineStart, lineEnd)
        if (idx < 0) return 0f
        val factor = leftFactor(text[idx])
        if (factor <= 0f) return 0f

        val glyphWidth = measurer.measureText(text, idx, idx + 1, styleAt(idx), fontSize)
        return (glyphWidth * factor).coerceIn(0f, maxAllowed)
    }

    /**
     * Computes clamped right-edge optical protrusion for a line slicing `text[lineStart..lineEnd)`.
     *
     * - Active ONLY when [opticalMarginEnabled] is `true`, [monospaceMode] is `false`,
     *   [headingLevel] == 0, and either:
     *   - [align] == [ParagraphAlign.RIGHT], OR
     *   - [align] == [ParagraphAlign.JUSTIFY] AND [isJustifiedLine] is `true` (excludes
     *     paragraph last lines and single-word lines).
     * - When [endsWithVirtualHyphen] is `true`, protrusion is based strictly on the virtual
     *   hyphen `'-'` (never double-counted with any preceding character in `text`).
     */
    fun computeRightProtrusion(
        text: CharSequence,
        lineStart: Int,
        lineEnd: Int,
        align: ParagraphAlign,
        isJustifiedLine: Boolean,
        endsWithVirtualHyphen: Boolean,
        hyphenStyle: RunStyle,
        headingLevel: Int,
        opticalMarginEnabled: Boolean,
        monospaceMode: Boolean,
        paddingRight: Float,
        fontSize: Float,
        measurer: TextMeasurer,
        styleAt: (Int) -> RunStyle,
    ): Float {
        if (!opticalMarginEnabled || monospaceMode || headingLevel > 0) return 0f
        val rightEdgeActive = when (align) {
            ParagraphAlign.RIGHT -> true
            ParagraphAlign.JUSTIFY -> isJustifiedLine
            ParagraphAlign.LEFT, ParagraphAlign.CENTER -> false
        }
        if (!rightEdgeActive) return 0f
        val maxAllowed = (paddingRight * MAX_PADDING_FRACTION).coerceAtLeast(0f)
        if (maxAllowed <= 0f) return 0f

        if (endsWithVirtualHyphen) {
            val dashWidth = measurer.measureText("-", 0, 1, hyphenStyle, fontSize)
            return (dashWidth * rightFactor('-')).coerceIn(0f, maxAllowed)
        }

        val idx = lastVisibleIndex(text, lineStart, lineEnd)
        if (idx < 0) return 0f
        val factor = rightFactor(text[idx])
        if (factor <= 0f) return 0f

        val glyphWidth = measurer.measureText(text, idx, idx + 1, styleAt(idx), fontSize)
        return (glyphWidth * factor).coerceIn(0f, maxAllowed)
    }
}
