package com.tertap.core.document

import com.tertap.core.text.Graphemes
import com.tertap.core.text.TurkishTextRules

/** A maximal piece of paragraph text that shares one [RunStyle]. Never contains a line break. */
data class StyledRun(val text: String, val style: RunStyle = RunStyle.NORMAL) {
    init {
        require(text.none { it == '\n' || it == '\r' || it == '\u2028' || it == '\u2029' }) {
            "A run cannot contain a line break"
        }
    }

    val length: Int get() = text.length
}

/**
 * Immutable paragraph made of [StyledRun]s, so that a single word may mix styles
 * (e.g. *Tertap*'tan: `Tertap` italic, `'tan` normal).
 *
 * Runs are always canonical: no empty runs and no two adjacent runs with the same
 * style. Being immutable, paragraphs can be shared freely between the document
 * and its undo history.
 */
class StyledParagraph private constructor(
    /** Canonical runs; empty for an empty paragraph. */
    val runs: List<StyledRun>,
    /** Plain text of the paragraph. */
    val text: String,
) {
    val length: Int get() = text.length
    val isEmpty: Boolean get() = text.isEmpty()

    /** Heading level for `#`, `##`, `###` followed by a space or tab; `0` otherwise. */
    val headingLevel: Int by lazy(LazyThreadSafetyMode.PUBLICATION) { headingLevelOf(text) }

    /** Style of the character at [offset]; at the paragraph end, the style of the last character. */
    fun styleAt(offset: Int): RunStyle {
        require(offset in 0..length) { "offset $offset outside 0..$length" }
        var pos = 0
        for (run in runs) {
            if (offset < pos + run.length) return run.style
            pos += run.length
        }
        return runs.lastOrNull()?.style ?: RunStyle.NORMAL
    }

    /** Style that typed text inherits at [offset]: the preceding character's, or the following one at the start. */
    fun insertionStyle(offset: Int): RunStyle = styleAt(if (offset > 0) offset - 1 else 0)

    /** The runs covering `[start, end)`, cut at the range borders. */
    fun slice(start: Int, end: Int): List<StyledRun> {
        require(start in 0..end && end <= length) { "range $start..$end outside 0..$length" }
        if (start == end) return emptyList()
        val out = ArrayList<StyledRun>()
        var pos = 0
        for (run in runs) {
            val runEnd = pos + run.length
            val s = maxOf(start, pos)
            val e = minOf(end, runEnd)
            if (s < e) {
                out.add(if (s == pos && e == runEnd) run else StyledRun(run.text.substring(s - pos, e - pos), run.style))
            }
            if (runEnd >= end) break
            pos = runEnd
        }
        return out
    }

    /** Returns a copy whose `[start, end)` styles are mapped through [transform]. */
    fun restyle(start: Int, end: Int, transform: (RunStyle) -> RunStyle): StyledParagraph =
        of(slice(0, start) + slice(start, end).map { it.copy(style = transform(it.style)) } + slice(end, length))

    /**
     * NFC-normalized copy (or `this` when already NFC).
     *
     * Normalization is done grapheme cluster by grapheme cluster, and each cluster keeps
     * the style of its first character, so a combining mark always merges into its base
     * letter (`g` + U+0306 → `ğ`) without disturbing the styles of its neighbours.
     */
    fun normalized(): StyledParagraph {
        if (TurkishTextRules.isNfc(text)) return this
        val bounds = Graphemes.boundaries(text)
        val out = ArrayList<StyledRun>(runs.size + 1)
        for (i in 0 until bounds.size - 1) {
            val cluster = text.substring(bounds[i], bounds[i + 1])
            out.add(StyledRun(TurkishTextRules.nfc(cluster), styleAt(bounds[i])))
        }
        val result = of(out)
        if (TurkishTextRules.isNfc(result.text)) return result
        // Pathological input whose composition crosses cluster borders: keep the NFC
        // invariant over styling and fall back to the paragraph's leading style.
        return plain(TurkishTextRules.nfc(text), styleAt(0))
    }

    operator fun plus(other: StyledParagraph): StyledParagraph = of(runs + other.runs)

    override fun equals(other: Any?): Boolean = other is StyledParagraph && other.runs == runs
    override fun hashCode(): Int = runs.hashCode()
    override fun toString(): String = "StyledParagraph($runs)"

    companion object {
        @JvmField
        val EMPTY = StyledParagraph(emptyList(), "")

        /** Builds a canonical paragraph: empty runs dropped, same-style neighbours merged. */
        @JvmStatic
        fun of(runs: List<StyledRun>): StyledParagraph {
            val merged = ArrayList<StyledRun>(runs.size)
            for (run in runs) {
                if (run.text.isEmpty()) continue
                val last = merged.lastOrNull()
                if (last != null && last.style == run.style) merged[merged.size - 1] = StyledRun(last.text + run.text, run.style)
                else merged.add(run)
            }
            if (merged.isEmpty()) return EMPTY
            val text = if (merged.size == 1) merged[0].text else merged.joinToString("") { it.text }
            return StyledParagraph(merged, text)
        }

        @JvmStatic
        @JvmOverloads
        fun plain(text: String, style: RunStyle = RunStyle.NORMAL): StyledParagraph = of(listOf(StyledRun(text, style)))

        internal fun headingLevelOf(text: String): Int {
            var hashes = 0
            while (hashes < text.length && text[hashes] == '#') hashes++
            if (hashes !in 1..3 || hashes == text.length) return 0
            val next = text[hashes]
            return if (next == ' ' || next == '\t') hashes else 0
        }
    }
}
