package com.tertap.core.text

import com.tertap.core.document.StyledParagraph

/**
 * Result of a live single-character smart punctuation rule.
 *
 * @property deleteBefore Number of characters immediately preceding the caret to replace.
 * @property replacement Replacement typographic string (e.g. `“`, `”`, `’`, `—`, `…`, or `---`).
 * @property rawAsciiForUndo Raw ASCII text restored if the user presses Backspace immediately
 *   after this transformation (empty when no smart-undo should be armed, e.g. `—-` → `---`).
 */
data class SmartPunctuationEdit(
    val deleteBefore: Int,
    val replacement: String,
    val rawAsciiForUndo: String,
)

/**
 * Armed single-step Backspace revert state recorded right after a smart punctuation edit.
 * Cleared automatically on any cursor jump, selection change, or subsequent edit.
 */
data class PendingSmartUndo(
    val startOffset: Int,
    val endOffset: Int,
    val transformedText: String,
    val rawAscii: String,
)

/**
 * Pure-JVM Layer 8 Turkish typographic punctuation converter (`:tertap-core`).
 *
 * Rules (active ONLY on live single-character typing in body paragraphs):
 * - `"` → `“` (`U+201C`) at line start or after space, tab, `(`, `[`, `—`, NBSP; otherwise `”` (`U+201D`).
 * - `'` → `’` (`U+2019`, Turkish apostrophe priority: `Tertap’a`, `İstanbul’un`, `1989’da`).
 * - `--` → `—` (`U+2014`).
 * - `—` + `-` at line start → restores exact `---` scene divider (`---` is never corrupted).
 * - `...` → `…` (`U+2026`).
 * - Exempts Markdown heading lines (`# `, `## `, `### `).
 */
object TurkishSmartPunctuation {

    const val OPEN_DOUBLE_QUOTE: String = "\u201C"   // “
    const val CLOSE_DOUBLE_QUOTE: String = "\u201D"  // ”
    const val APOSTROPHE: String = "\u2019"          // ’
    const val EM_DASH: String = "\u2014"             // —
    const val ELLIPSIS: String = "\u2026"            // …

    /**
     * Evaluates whether typing single character [typedChar] at [localOffset] inside [paragraphText]
     * should produce a typographic replacement.
     *
     * @param hasSelection `true` when [typedChar] is replacing a non-empty text selection
     *   (disables multi-char lookbacks like `--` / `...`, while still allowing smart quotes).
     */
    @JvmStatic
    @JvmOverloads
    fun evaluate(
        paragraphText: String,
        localOffset: Int,
        typedChar: Char,
        hasSelection: Boolean = false,
    ): SmartPunctuationEdit? {
        // Never transform inside `# `, `## `, `### ` heading lines.
        if (StyledParagraph.headingLevelOf(paragraphText) > 0) return null
        val pos = localOffset.coerceIn(0, paragraphText.length)

        return when (typedChar) {
            '"' -> {
                val open = pos == 0 || isOpeningContext(paragraphText[pos - 1])
                SmartPunctuationEdit(
                    deleteBefore = 0,
                    replacement = if (open) OPEN_DOUBLE_QUOTE else CLOSE_DOUBLE_QUOTE,
                    rawAsciiForUndo = "\"",
                )
            }

            '\'' -> SmartPunctuationEdit(
                deleteBefore = 0,
                replacement = APOSTROPHE,
                rawAsciiForUndo = "'",
            )

            '-' -> {
                if (hasSelection) return null
                // Scene divider restoration: user typed `-`, then 2nd `-` became `—`, now types 3rd `-` at line start.
                if (pos == 1 && paragraphText[0] == '\u2014') {
                    return SmartPunctuationEdit(
                        deleteBefore = 1,
                        replacement = "---",
                        rawAsciiForUndo = "",
                    )
                }
                // Never corrupt an existing `---` scene divider or turn reverted `--` + `-` into `-—`.
                if (paragraphText.startsWith("---")) return null
                if (pos >= 2 && paragraphText[pos - 1] == '-' && paragraphText[pos - 2] == '-') {
                    return null
                }
                if (pos >= 1 && paragraphText[pos - 1] == '-') {
                    SmartPunctuationEdit(
                        deleteBefore = 1,
                        replacement = EM_DASH,
                        rawAsciiForUndo = "--",
                    )
                } else {
                    null
                }
            }

            '.' -> {
                if (hasSelection) return null
                if (pos >= 2 && paragraphText[pos - 1] == '.' && paragraphText[pos - 2] == '.') {
                    SmartPunctuationEdit(
                        deleteBefore = 2,
                        replacement = ELLIPSIS,
                        rawAsciiForUndo = "...",
                    )
                } else {
                    null
                }
            }

            else -> null
        }
    }

    /** Returns `true` for Turkish letters, accented vowels, and digits used in long-press word selection. */
    @JvmStatic
    fun isTurkishWordChar(ch: Char): Boolean =
        Character.isLetterOrDigit(ch) ||
            ch == 'ç' || ch == 'ğ' || ch == 'ı' || ch == 'ö' || ch == 'ş' || ch == 'ü' ||
            ch == 'Ç' || ch == 'Ğ' || ch == 'İ' || ch == 'Ö' || ch == 'Ş' || ch == 'Ü' ||
            ch == 'â' || ch == 'î' || ch == 'û' || ch == 'Â' || ch == 'Î' || ch == 'Û'

    /**
     * Computes the `[start, end)` word range around [localOffset] inside [text] for Turkish long-press
     * word selection. Returns `null` safely on empty text or non-word whitespace regions.
     */
    @JvmStatic
    fun wordBoundsAt(text: String, localOffset: Int): IntRange? {
        if (text.isEmpty()) return null
        val clamped = localOffset.coerceIn(0, text.length)
        val anchor = when {
            clamped < text.length && isTurkishWordChar(text[clamped]) -> clamped
            clamped > 0 && isTurkishWordChar(text[clamped - 1]) -> clamped - 1
            else -> return null
        }
        var start = anchor
        while (start > 0 && isTurkishWordChar(text[start - 1])) start--
        var end = anchor + 1
        while (end < text.length && isTurkishWordChar(text[end])) end++
        return start until end
    }

    private fun isOpeningContext(prev: Char): Boolean =
        prev == ' ' || prev == '\t' || prev == '(' || prev == '[' || prev == '\u2014' || prev == '\u00A0'
}
