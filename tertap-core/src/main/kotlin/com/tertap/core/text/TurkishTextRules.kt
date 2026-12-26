package com.tertap.core.text

import java.text.Normalizer
import java.util.Locale

/**
 * Single source of truth for Turkish text handling in Tertap.
 *
 * Every linguistic case conversion must go through this object instead of
 * `Locale.getDefault()` or the locale-less `String.lowercase()/uppercase()`,
 * so that `i ↔ İ` and `ı ↔ I` are always correct regardless of the device locale.
 *
 * Every piece of text that enters a document must pass through [normalize]
 * (Unicode NFC + paragraph-safe line endings).
 */
object TurkishTextRules {
    /** The one and only Turkish locale instance used across Tertap. */
    @JvmField
    val TR_LOCALE: Locale = Locale.forLanguageTag("tr-TR")

    /** Line terminators that are folded into the document's single paragraph separator. */
    private const val PARAGRAPH_SEPARATOR = '\n'

    /** Turkish-aware upper case: `istanbul` → `İSTANBUL`. */
    @JvmStatic
    fun upper(text: String): String = text.uppercase(TR_LOCALE)

    /** Turkish-aware lower case: `IĞDIR` → `ığdır`. */
    @JvmStatic
    fun lower(text: String): String = text.lowercase(TR_LOCALE)

    /** Upper-cases only the first grapheme: `ılık su` → `Ilık su`, `istanbul` → `İstanbul`. */
    @JvmStatic
    fun capitalize(text: String): String {
        if (text.isEmpty()) return text
        val end = Graphemes.next(text, 0)
        return upper(text.substring(0, end)) + text.substring(end)
    }

    /** Case-insensitive comparison under Turkish rules (`IŞIK` == `ışık`, `İzmir` == `izmir`). */
    @JvmStatic
    fun equalsIgnoreCase(a: String, b: String): Boolean = lower(nfc(a)) == lower(nfc(b))

    /** Unicode NFC normalization; returns the same instance when already normalized. */
    @JvmStatic
    fun nfc(text: String): String =
        if (Normalizer.isNormalized(text, Normalizer.Form.NFC)) text
        else Normalizer.normalize(text, Normalizer.Form.NFC)

    @JvmStatic
    fun isNfc(text: CharSequence): Boolean = Normalizer.isNormalized(text, Normalizer.Form.NFC)

    /**
     * Folds `\r\n`, `\r`, U+2028 and U+2029 into `\n` so a paragraph never
     * contains a foreign line terminator.
     */
    @JvmStatic
    fun normalizeLineBreaks(text: String): String {
        if (text.none { it == '\r' || it == '\u2028' || it == '\u2029' }) return text
        return text.replace("\r\n", "\n")
            .replace('\r', PARAGRAPH_SEPARATOR)
            .replace('\u2028', PARAGRAPH_SEPARATOR)
            .replace('\u2029', PARAGRAPH_SEPARATOR)
    }

    /** The document entry gate: line endings folded, then NFC. */
    @JvmStatic
    fun normalize(text: String): String = nfc(normalizeLineBreaks(text))
}
