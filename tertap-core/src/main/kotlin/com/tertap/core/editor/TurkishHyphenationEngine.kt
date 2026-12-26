package com.tertap.core.editor

import com.tertap.core.text.TurkishTextRules
import java.io.BufferedReader
import java.io.IOException
import java.io.InputStream
import java.io.InputStreamReader
import java.io.Reader
import java.nio.charset.StandardCharsets

/**
 * Rich hyphenation opportunity inside a single logical word token.
 *
 * All offsets are UTF-16 indices relative to the start of the token.
 * Breaking at [offset] places `[0, offset)` on the current line and `[offset, length)`
 * on the next line. If [needsHyphen] is `true`, the renderer draws a **virtual** trailing `-`
 * without ever mutating [com.tertap.core.document.TertapDocument].
 */
data class HyphenBreak(
    val offset: Int,
    val needsHyphen: Boolean,
    val isSoftHyphen: Boolean = false,
)

/**
 * Pure-Kotlin, offline, deterministic Turkish hyphenation engine (`Layer 4`).
 *
 * Implements the standard TeX `hyph-tr` Liang pattern trie (hyph-utf8, LPPL) combined with:
 * - Strict `tr-TR` locale case folding ([TurkishTextRules.TR_LOCALE]: `İ → i`, `I → ı`, `ğüşiöç`)
 * - `leftHyphenMin = 2`, `rightHyphenMin = 2` (never leaves a lone letter at line end/start)
 * - TDK syllable exceptions (`elektrik` → TDK `e-lek-trik`, line break `elek-trik`; `kontrol` → `kon-trol`)
 * - Apostrophe (`'`, `’`, `ʼ`) protection for proper-noun suffixes (`İstanbul'a` → `İs-tan-bul'a`,
 *   never `İstanbul-'a` or `İstanbu-l'a`; multi-char suffixes like `Ankara'dan` / `*Tertap*'tan`
 *   may break cleanly right after the apostrophe with `needsHyphen = false` per TDK)
 * - Typographic character compliance: `\u00A0` (NBSP) and `\u2011` (NBHYPHEN) never break;
 *   `\u00AD` (SHY) acts as a priority break point that draws a virtual `-` only when broken there
 * - Bounded in-memory LRU cache ([DEFAULT_CACHE_CAPACITY] = 2048 entries) for fast live typing & pinch reflow
 */
class TurkishHyphenationEngine @JvmOverloads constructor(
    reader: Reader,
    val leftHyphenMin: Int = DEFAULT_LEFT_HYPHEN_MIN,
    val rightHyphenMin: Int = DEFAULT_RIGHT_HYPHEN_MIN,
    private val maxCacheEntries: Int = DEFAULT_CACHE_CAPACITY,
) : WordHyphenator {

    @JvmOverloads
    constructor(
        input: InputStream,
        leftHyphenMin: Int = DEFAULT_LEFT_HYPHEN_MIN,
        rightHyphenMin: Int = DEFAULT_RIGHT_HYPHEN_MIN,
        maxCacheEntries: Int = DEFAULT_CACHE_CAPACITY,
    ) : this(
        InputStreamReader(input, StandardCharsets.UTF_8),
        leftHyphenMin,
        rightHyphenMin,
        maxCacheEntries,
    )

    private class TrieNode {
        val children = HashMap<Char, TrieNode>()
        var weights: ByteArray? = null
    }

    private val root = TrieNode()

    private val cacheLock = Any()
    private val cache = object : LinkedHashMap<String, List<HyphenBreak>>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, List<HyphenBreak>>?): Boolean =
            size > maxCacheEntries
    }

    init {
        require(leftHyphenMin >= 1 && rightHyphenMin >= 1) {
            "leftHyphenMin and rightHyphenMin must be >= 1"
        }
        val buffered = BufferedReader(reader)
        while (true) {
            val rawLine = buffered.readLine() ?: break
            val commentIdx = rawLine.indexOf('%')
            val clean = if (commentIdx >= 0) rawLine.substring(0, commentIdx) else rawLine
            val trimmed = clean.trim()
            if (trimmed.isEmpty()) continue
            var start = 0
            while (start < trimmed.length) {
                while (start < trimmed.length && trimmed[start].isWhitespace()) start++
                if (start >= trimmed.length) break
                var end = start
                while (end < trimmed.length && !trimmed[end].isWhitespace()) end++
                addPattern(trimmed.substring(start, end))
                start = end
            }
        }
        if (root.children.isEmpty()) {
            throw IOException("Empty hyphenation pattern table")
        }
    }

    /** Current number of cached tokens (always `<= maxCacheEntries`). */
    val cacheSize: Int
        get() = synchronized(cacheLock) { cache.size }

    fun clearCache() {
        synchronized(cacheLock) { cache.clear() }
    }

    /**
     * Returns full TDK/Liang syllable slices for a single Turkish letter word (ignoring
     * `leftHyphenMin`/`rightHyphenMin`, e.g. `elektrik` → `["e", "lek", "trik"]`,
     * `kontrol` → `["kon", "trol"]`, `araba` → `["a", "ra", "ba"]`).
     */
    fun syllables(word: String): List<String> {
        if (word.isEmpty()) return emptyList()
        val lower = TurkishTextRules.lower(word)
        val rawCuts = computeLetterRunCuts(word, lMin = 1, rMin = 1)
        val cuts = ArrayList<Int>(rawCuts.size)
        var lastCut = 0
        for (c in rawCuts) {
            if (containsTurkishVowel(lower, lastCut, c) && containsTurkishVowel(lower, c, lower.length)) {
                cuts.add(c)
                lastCut = c
            }
        }
        if (cuts.isEmpty()) return listOf(word)
        val out = ArrayList<String>(cuts.size + 1)
        var prev = 0
        for (c in cuts) {
            out.add(word.substring(prev, c))
            prev = c
        }
        out.add(word.substring(prev))
        return out
    }

    private fun containsTurkishVowel(lower: String, start: Int, end: Int): Boolean {
        for (i in start until end) {
            when (lower[i]) {
                'a', 'â', 'e', 'ı', 'i', 'î', 'o', 'ö', 'u', 'ü', 'û' -> return true
            }
        }
        return false
    }

    /**
     * Returns all valid [HyphenBreak] opportunities inside [token] in ascending offset order.
     * Results are cached in a bounded LRU map.
     */
    fun detailedBreaks(token: String): List<HyphenBreak> {
        if (token.length < 2) return emptyList()
        if (maxCacheEntries > 0) {
            synchronized(cacheLock) {
                cache[token]?.let { return it }
            }
        }
        val computed = computeTokenBreaks(token)
        if (maxCacheEntries > 0) {
            synchronized(cacheLock) {
                cache[token] = computed
            }
        }
        return computed
    }

    override fun breaks(word: String): List<Int> {
        val detailed = detailedBreaks(word)
        if (detailed.isEmpty()) return emptyList()
        val out = ArrayList<Int>(detailed.size)
        for (b in detailed) out.add(b.offset)
        return out
    }

    override fun needsHyphen(text: CharSequence, cutIndex: Int): Boolean =
        needsHyphenAt(text, cutIndex)

    // --------------------------------------------------------- internals

    private fun addPattern(pattern: String) {
        var node = root
        var gap = 0
        val weights = ByteArray(pattern.length + 1)
        for (i in pattern.indices) {
            val c = pattern[i]
            if (c in '0'..'9') {
                weights[gap] = (c - '0').toByte()
            } else {
                var child = node.children[c]
                if (child == null) {
                    child = TrieNode()
                    node.children[c] = child
                }
                node = child
                gap++
            }
        }
        val existing = node.weights
        if (existing == null) {
            val copy = ByteArray(gap + 1)
            for (i in 0..gap) copy[i] = weights[i]
            node.weights = copy
        } else {
            for (i in 0..gap) {
                if (weights[i] > existing[i]) existing[i] = weights[i]
            }
        }
    }

    private fun computeTokenBreaks(token: String): List<HyphenBreak> {
        val len = token.length
        val byOffset = LinkedHashMap<Int, HyphenBreak>()

        var i = 0
        while (i < len) {
            if (!isWordCoreChar(token[i])) {
                i++
                continue
            }
            val segStart = i
            val cleanChars = StringBuilder()
            val cleanToOrig = IntArray(len - segStart)
            var cleanLen = 0
            val softHyphenOffsets = ArrayList<Int>(2)

            while (i < len && isWordCoreChar(token[i])) {
                val c = token[i]
                if (c == SOFT_HYPHEN) {
                    // Explicit soft hyphen: break goes right after '\u00AD' so it stays on the
                    // first line (invisible) and draws a virtual '-' when chosen as a line break.
                    if (cleanLen > 0) {
                        softHyphenOffsets.add(i + 1)
                    }
                } else {
                    cleanToOrig[cleanLen] = i
                    cleanChars.append(c)
                    cleanLen++
                }
                i++
            }
            val segEnd = i

            // Record valid explicit soft-hyphen breaks (must have at least 1 core char after '\u00AD').
            for (shyBreak in softHyphenOffsets) {
                if (shyBreak < segEnd && hasCoreCharFrom(token, shyBreak, segEnd)) {
                    byOffset[shyBreak] = HyphenBreak(
                        offset = shyBreak,
                        needsHyphen = true,
                        isSoftHyphen = true,
                    )
                }
            }

            // Apply Liang + TDK syllable matching on the pure letter/digit sequence.
            val cleanWord = cleanChars.toString()
            if (cleanLen >= leftHyphenMin + rightHyphenMin) {
                val cuts = computeLetterRunCuts(cleanWord, leftHyphenMin, rightHyphenMin)
                for (cut in cuts) {
                    val origOffset = cleanToOrig[cut]
                    // Never emit an automatic cut right after a soft hyphen that's already recorded
                    // (the explicit soft-hyphen entry takes priority).
                    if (!byOffset.containsKey(origOffset) && !(origOffset > 0 && token[origOffset - 1] == SOFT_HYPHEN)) {
                        byOffset[origOffset] = HyphenBreak(
                            offset = origOffset,
                            needsHyphen = true,
                            isSoftHyphen = false,
                        )
                    }
                }
            }

            // Separator immediately following this segment (apostrophe or ASCII hyphen — NEVER '\u2011' or '\u00A0').
            if (segEnd < len) {
                val sep = token[segEnd]
                val afterSep = segEnd + 1
                if (isBreakableSeparator(sep)) {
                    val leftCount = cleanLen
                    val rightCount = countLeadingLetters(token, afterSep)
                    if (leftCount >= leftHyphenMin && rightCount >= rightHyphenMin) {
                        // TDK rule: when breaking right after apostrophe (`Ankara'|dan`, `*Tertap*'|tan`)
                        // or explicit ASCII hyphen (`siyah-|beyaz`), NO extra hyphen is appended.
                        byOffset[afterSep] = HyphenBreak(
                            offset = afterSep,
                            needsHyphen = false,
                            isSoftHyphen = false,
                        )
                    }
                }
            }
        }

        if (byOffset.isEmpty()) return emptyList()
        val sorted = ArrayList(byOffset.values)
        sorted.sortBy { it.offset }
        return sorted
    }

    private fun computeLetterRunCuts(part: String, lMin: Int, rMin: Int): List<Int> {
        val len = part.length
        if (len < lMin + rMin) return emptyList()

        // Strict tr-TR lowercase conversion (`İ → i`, `I → ı`, `ĞÜŞÖÇ → ğüşöç`).
        val lower = TurkishTextRules.lower(part)
        // Guard against any exotic character expanding length under lowercasing.
        if (lower.length != len) return emptyList()

        val padded = ".$lower."
        val scores = ByteArray(padded.length + 1)

        for (i in padded.indices) {
            var node: TrieNode? = root
            var j = i
            while (j < padded.length) {
                node = node!!.children[padded[j]] ?: break
                val weights = node.weights
                if (weights != null) {
                    for (k in weights.indices) {
                        val w = weights[k]
                        if (w > scores[i + k]) scores[i + k] = w
                    }
                }
                j++
            }
        }

        applyTdkOverrides(lower, scores)

        val out = ArrayList<Int>(4)
        val maxCut = len - rMin
        for (cut in lMin..maxCut) {
            if ((scores[cut + 1].toInt() and 1) == 1) {
                out.add(cut)
            }
        }
        return out
    }

    /**
     * Applies TDK syllabification corrections where 1987 upstream `hyph-tr` patterns split
     * Western consonant clusters differently from TDK Güncel Türkçe Sözlük:
     * - `elektrik*` → `e-lek-trik` (cut at 1 & 4; with `leftHyphenMin = 2`, `elek-trik`, never `elekt-rik`)
     * - `kontrol*`  → `kon-trol` (cut at 3, never `kont-rol`)
     */
    private fun applyTdkOverrides(lower: String, scores: ByteArray) {
        if (lower.startsWith("elektr") && lower.length >= 8) {
            // Index in scores is `cut + 1`: allow cut 1 (e-lek) and cut 4 (elek-trik), forbid cut 5 (elekt-rik).
            scores[1 + 1] = 9
            scores[4 + 1] = 9
            scores[5 + 1] = 8
        }
        if (lower.startsWith("kontrol") && lower.length >= 7) {
            // Allow cut 3 (kon-trol), forbid cut 4 (kont-rol).
            scores[3 + 1] = 9
            scores[4 + 1] = 8
        }
    }

    private fun isWordCoreChar(c: Char): Boolean =
        Character.isLetterOrDigit(c) || c == SOFT_HYPHEN

    private fun hasCoreCharFrom(s: String, from: Int, endExclusive: Int): Boolean {
        for (k in from until endExclusive) {
            if (Character.isLetterOrDigit(s[k])) return true
        }
        return false
    }

    private fun countLeadingLetters(s: String, from: Int): Int {
        var count = 0
        var idx = from
        while (idx < s.length) {
            val c = s[idx]
            if (c == SOFT_HYPHEN) {
                idx++
                continue
            }
            if (!Character.isLetter(c)) break
            count++
            idx++
        }
        return count
    }

    companion object {
        const val DEFAULT_LEFT_HYPHEN_MIN: Int = 2
        const val DEFAULT_RIGHT_HYPHEN_MIN: Int = 2
        const val DEFAULT_CACHE_CAPACITY: Int = 2048

        const val NON_BREAKING_SPACE: Char = '\u00A0'
        const val SOFT_HYPHEN: Char = '\u00AD'
        const val NON_BREAKING_HYPHEN: Char = '\u2011'

        private const val RESOURCE_PATH = "/tertap/hyph-tr.pat.txt"

        @Volatile
        private var cachedDefault: TurkishHyphenationEngine? = null

        /** Returns the shared offline `hyph-tr` Turkish hyphenation engine loaded from `:tertap-core` resources. */
        @JvmStatic
        fun defaultEngine(): TurkishHyphenationEngine {
            cachedDefault?.let { return it }
            return synchronized(this) {
                cachedDefault?.let { return@synchronized it }
                val stream = TurkishHyphenationEngine::class.java.getResourceAsStream(RESOURCE_PATH)
                    ?: throw IllegalStateException("Missing bundled Turkish hyphenation table at $RESOURCE_PATH")
                stream.use { TurkishHyphenationEngine(it) }.also { cachedDefault = it }
            }
        }

        /** Whether breaking right after [c] is permitted without inserting an extra hyphen. */
        @JvmStatic
        fun isBreakableSeparator(c: Char): Boolean =
            c == '\'' || c == '’' || c == 'ʼ' || c == '-'

        /**
         * Whether breaking [text] at [cutIndex] should render a trailing virtual `-`.
         * Returns `false` after apostrophes (`'`, `’`, `ʼ`) and explicit ASCII `-`,
         * and `true` for normal syllable breaks and explicit soft hyphens (`\u00AD`).
         */
        @JvmStatic
        fun needsHyphenAt(text: CharSequence, cutIndex: Int): Boolean {
            if (cutIndex <= 0 || cutIndex > text.length) return false
            val prev = text[cutIndex - 1]
            return prev != '\'' && prev != '’' && prev != 'ʼ' && prev != '-'
        }
    }
}
