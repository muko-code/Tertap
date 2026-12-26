package com.tertap.core.text

import java.text.BreakIterator

/**
 * User-perceived character (grapheme cluster) boundaries for Turkish text.
 *
 * Pure JVM helper meant to be consumed directly by the input layer (cursor
 * movement, backspace) and the selection layer (handles, word snapping).
 * Offsets are UTF-16 indices, exactly like [String] indices.
 *
 * [BreakIterator] instances are not thread-safe, so each thread gets its own.
 */
object Graphemes {
    private val iterators = object : ThreadLocal<BreakIterator>() {
        override fun initialValue(): BreakIterator =
            BreakIterator.getCharacterInstance(TurkishTextRules.TR_LOCALE)
    }

    private fun iterator(text: String): BreakIterator = iterators.get().also { it.setText(text) }

    private fun checkOffset(text: String, offset: Int) {
        require(offset in 0..text.length) { "offset $offset outside 0..${text.length}" }
    }

    /** All boundaries in ascending order, always including `0` and `text.length`. */
    @JvmStatic
    fun boundaries(text: String): IntArray {
        if (text.isEmpty()) return intArrayOf(0)
        val it = iterator(text)
        val result = ArrayList<Int>(text.length + 1)
        var b = it.first()
        while (b != BreakIterator.DONE) {
            result.add(b)
            b = it.next()
        }
        return result.toIntArray()
    }

    /** Number of user-perceived characters. */
    @JvmStatic
    fun count(text: String): Int = boundaries(text).size - 1

    /** The text split into grapheme clusters. */
    @JvmStatic
    fun clusters(text: String): List<String> {
        val b = boundaries(text)
        return (0 until b.size - 1).map { text.substring(b[it], b[it + 1]) }
    }

    @JvmStatic
    fun isBoundary(text: String, offset: Int): Boolean {
        checkOffset(text, offset)
        if (offset == 0 || offset == text.length) return true
        return iterator(text).isBoundary(offset)
    }

    /** First boundary strictly after [offset] (or `text.length`). */
    @JvmStatic
    fun next(text: String, offset: Int): Int {
        checkOffset(text, offset)
        if (offset == text.length) return offset
        val n = iterator(text).following(offset)
        return if (n == BreakIterator.DONE) text.length else n
    }

    /** Last boundary strictly before [offset] (or `0`). */
    @JvmStatic
    fun previous(text: String, offset: Int): Int {
        checkOffset(text, offset)
        if (offset == 0) return 0
        val p = iterator(text).preceding(offset)
        return if (p == BreakIterator.DONE) 0 else p
    }

    /** Largest boundary `<= offset`. */
    @JvmStatic
    fun floor(text: String, offset: Int): Int =
        if (isBoundary(text, offset)) offset else previous(text, offset)

    /** Smallest boundary `>= offset`. */
    @JvmStatic
    fun ceil(text: String, offset: Int): Int =
        if (isBoundary(text, offset)) offset else next(text, offset)
}
