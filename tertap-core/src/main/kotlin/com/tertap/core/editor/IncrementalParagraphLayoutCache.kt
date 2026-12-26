package com.tertap.core.editor

import com.tertap.core.document.StyledParagraph

/**
 * Complete layout configuration signature that invalidates [IncrementalParagraphLayoutCache]
 * whenever any layout-affecting setting changes (width, font size, alignment/font mode,
 * hyphenation, Layer 5 `microTypographyEnabled`, Layer 6 `opticalMarginEnabled`, padding, etc.).
 */
data class LayoutConfigSignature(
    val config: ViewportLayoutConfig,
    val hyphenationEnabled: Boolean,
    val hasHyphenator: Boolean,
    val fontSignature: String = "",
    val providerKey: String = "",
)

/**
 * Layer 6 bounded, thread-safe, paragraph-relative LRU layout cache (`:tertap-core`).
 *
 * ### Offset Isolation Guarantee
 * Cached [ParagraphLayout] entries are ALWAYS stored in paragraph-relative coordinates
 * (`paragraphIndex = 0`, `docStart = 0`, `topYPt = 0f`). On every lookup, the returned
 * [ParagraphLayout] is freshly rebased to the caller's `(paragraphIndex, docStart, topY)`
 * so duplicate paragraphs (e.g. blank lines or repeated sentences) never share absolute
 * document offsets or vertical coordinates.
 *
 * ### Memory & Invalidation
 * - Enforces a strict LRU upper bound ([maxEntries], default `768`).
 * - Automatically clears all entries whenever [LayoutConfigSignature] changes.
 */
class IncrementalParagraphLayoutCache(
    val maxEntries: Int = DEFAULT_MAX_ENTRIES,
) {
    init {
        require(maxEntries >= 1) { "maxEntries must be >= 1" }
    }

    private data class CacheKey(
        val paragraph: StyledParagraph,
        val format: ParagraphFormat,
    )

    private val lock = Any()
    private var activeSignature: LayoutConfigSignature? = null
    private val lru = object : LinkedHashMap<CacheKey, ParagraphLayout>(
        minOf(maxEntries, 128),
        0.75f,
        true,
    ) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<CacheKey, ParagraphLayout>?): Boolean =
            size > maxEntries
    }

    @Volatile
    var hitCount: Long = 0L
        private set

    @Volatile
    var missCount: Long = 0L
        private set

    /** Current number of cached paragraph-relative layouts. */
    val size: Int
        get() = synchronized(lock) { lru.size }

    /** Active configuration signature bound to the current cache contents. */
    val currentSignature: LayoutConfigSignature?
        get() = synchronized(lock) { activeSignature }

    /** Clears all cached entries. */
    fun clear() {
        synchronized(lock) {
            lru.clear()
            activeSignature = null
        }
    }

    /** Resets [hitCount] and [missCount] diagnostic counters. */
    fun resetStats() {
        synchronized(lock) {
            hitCount = 0L
            missCount = 0L
        }
    }

    /**
     * Retrieves a cached paragraph-relative layout for `(paragraph, format)` under [signature],
     * or computes it via [computeRelative] (which MUST lay out at `paragraphIndex = 0`,
     * `docStart = 0`, `topY = 0f`), caches it, and returns a freshly rebased [ParagraphLayout]
     * positioned at `(paragraphIndex, docStart, topY)`.
     */
    fun getOrCompute(
        paragraph: StyledParagraph,
        format: ParagraphFormat,
        signature: LayoutConfigSignature,
        paragraphIndex: Int,
        docStart: Int,
        topY: Float,
        computeRelative: () -> ParagraphLayout,
    ): ParagraphLayout {
        val key = CacheKey(paragraph, format)
        val cached: ParagraphLayout? = synchronized(lock) {
            if (activeSignature != signature) {
                lru.clear()
                activeSignature = signature
            }
            val hit = lru[key]
            if (hit != null) {
                hitCount++
            }
            hit
        }
        if (cached != null) {
            return rebaseFromRelative(cached, paragraphIndex, docStart, topY)
        }

        // Compute outside lock so UI fast-path and background worker don't block each other on font calls.
        val computed = normalizeToRelative(computeRelative())
        synchronized(lock) {
            missCount++
            if (activeSignature == signature) {
                lru[key] = computed
            }
        }
        return rebaseFromRelative(computed, paragraphIndex, docStart, topY)
    }

    /**
     * Lays out an entire immutable paragraph snapshot list using this LRU cache,
     * returning freshly rebased [ParagraphLayout]s with exact cumulative `docStart` and `topY`.
     */
    fun layoutAll(
        paragraphs: List<StyledParagraph>,
        formats: List<ParagraphFormat>,
        config: ViewportLayoutConfig,
        layoutProvider: TertapLayoutProvider,
        measurer: TextMeasurer,
        hyphenator: WordHyphenator?,
        hyphenationEnabled: Boolean,
        fontSignature: String = "",
    ): List<ParagraphLayout> {
        val sig = LayoutConfigSignature(
            config = config,
            hyphenationEnabled = hyphenationEnabled,
            hasHyphenator = hyphenator != null,
            fontSignature = fontSignature,
            providerKey = layoutProvider::class.java.name,
        )
        val out = ArrayList<ParagraphLayout>(paragraphs.size)
        var y = config.paddingTop
        var docPos = 0
        for (i in paragraphs.indices) {
            val p = paragraphs[i]
            val fmt = if (i in formats.indices) formats[i] else ParagraphFormat.DEFAULT
            val pl = getOrCompute(
                paragraph = p,
                format = fmt,
                signature = sig,
                paragraphIndex = i,
                docStart = docPos,
                topY = y,
            ) {
                layoutProvider.layoutParagraph(
                    paragraph = p,
                    paragraphIndex = 0,
                    docStart = 0,
                    topY = 0f,
                    config = config,
                    measurer = measurer,
                    format = fmt,
                    hyphenator = hyphenator,
                    hyphenationEnabled = hyphenationEnabled,
                )
            }
            out.add(pl)
            y += pl.totalHeightWithSpacingPt
            docPos += p.length + 1
        }
        return out
    }

    companion object {
        const val DEFAULT_MAX_ENTRIES: Int = 768

        /** Ensures a [ParagraphLayout] is stored strictly at relative `(0, 0, 0f)` coordinates. */
        private fun normalizeToRelative(layout: ParagraphLayout): ParagraphLayout {
            if (layout.paragraphIndex == 0 && layout.docStart == 0 && layout.topYPt == 0f) {
                return layout
            }
            return layout.shifted(-layout.docStart, -layout.topYPt, 0)
        }

        /**
         * Creates an isolated [ParagraphLayout] positioned at `(paragraphIndex, docStart, topY)`
         * from a cached `(0, 0, 0f)` relative layout. Always constructs fresh `VisualLine` and
         * `PositionedRun` lists so duplicate paragraphs never share absolute offset objects.
         */
        private fun rebaseFromRelative(
            relative: ParagraphLayout,
            paragraphIndex: Int,
            docStart: Int,
            topY: Float,
        ): ParagraphLayout {
            val rebasedLines = ArrayList<VisualLine>(relative.lines.size)
            for (line in relative.lines) {
                val rebasedRuns = if (line.runs.isEmpty()) {
                    emptyList()
                } else {
                    ArrayList<PositionedRun>(line.runs.size).also { out ->
                        for (run in line.runs) {
                            out.add(
                                run.copy(
                                    docStart = run.docStart + docStart,
                                    docEnd = run.docEnd + docStart,
                                    baselineYPt = run.baselineYPt + topY,
                                ),
                            )
                        }
                    }
                }
                rebasedLines.add(
                    line.copy(
                        docStart = line.docStart + docStart,
                        docEnd = line.docEnd + docStart,
                        topYPt = line.topYPt + topY,
                        baselineYPt = line.baselineYPt + topY,
                        runs = rebasedRuns,
                    ),
                )
            }
            return relative.copy(
                paragraphIndex = paragraphIndex,
                docStart = docStart,
                docEnd = relative.docEnd + docStart,
                topYPt = topY,
                lines = rebasedLines,
            )
        }
    }
}
