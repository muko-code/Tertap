package com.tertap.core.editor

import com.tertap.core.document.RunStyle
import com.tertap.core.document.StyledParagraph
import com.tertap.core.document.TertapDocument
import com.tertap.core.text.TurkishTextRules
import java.text.Normalizer

/**
 * Layer 7 print-ready A5 book page specification (72 pt/in PDF coordinates).
 *
 * Geometry:
 * - Page size: `420 × 595 pt` (148 × 210 mm A5)
 * - Vertical margins: Top `51 pt` (~18 mm), Bottom `62 pt` (~22 mm) → text block `482 pt`
 * - Binding (recto/verso) margins: Inner `57 pt` (~20 mm), Outer `45 pt` (~16 mm) → line width `318 pt`
 *   - Odd body pages (recto: 1, 3, 5…): left `57 pt`, right `45 pt`
 *   - Even body pages (verso: 2, 4, 6…): left `45 pt`, right `57 pt`
 * - Body typography: `10.5 pt` Roboto Serif, `14.5 pt` leading → max **33 lines/page** (`478.5 pt <= 482 pt`)
 */
data class A5PrintSpec @JvmOverloads constructor(
    val pageWidthPt: Float = A5_WIDTH_PT,
    val pageHeightPt: Float = A5_HEIGHT_PT,
    val marginTopPt: Float = 51f,
    val marginBottomPt: Float = 62f,
    val marginInnerPt: Float = 57f,
    val marginOuterPt: Float = 45f,
    val bodyFontSizePt: Float = 10.5f,
    val lineHeightPt: Float = 14.5f,
    val maxLinesPerPage: Int = DEFAULT_MAX_LINES_PER_PAGE,
    val chapterDropLines: Int = 5,
    val firstLineIndentPt: Float = 16.5f,
    val h1FontSizePt: Float = 15.0f,
    val h2FontSizePt: Float = 12.2f,
    val h3FontSizePt: Float = 11.2f,
    val footerBaselineYPt: Float = 567f,
    val footerFontSizePt: Float = 9.0f,
) {
    init {
        require(pageWidthPt > 0f && pageHeightPt > 0f) { "A5 page dimensions must be positive" }
        require(contentWidthPt > 0f && contentHeightPt > 0f) { "A5 text block must be positive" }
        require(bodyFontSizePt > 0f && lineHeightPt > 0f) { "Font size and line height must be positive" }
        require(maxLinesPerPage >= 1) { "maxLinesPerPage must be >= 1" }
        require(maxLinesPerPage * lineHeightPt <= contentHeightPt + 0.01f) {
            "maxLinesPerPage ($maxLinesPerPage) * lineHeightPt ($lineHeightPt) exceeds contentHeightPt ($contentHeightPt)"
        }
    }

    /** Printable line width in `pt` (`318 pt` by default). */
    val contentWidthPt: Float get() = pageWidthPt - marginInnerPt - marginOuterPt

    /** Printable text block height in `pt` (`482 pt` by default). */
    val contentHeightPt: Float get() = pageHeightPt - marginTopPt - marginBottomPt

    /** Left margin in `pt` for 1-based [bodyPageNumber] (odd/recto = inner `57 pt`, even/verso = outer `45 pt`). */
    fun leftMarginForPage(bodyPageNumber: Int): Float =
        if (bodyPageNumber % 2 == 1) marginInnerPt else marginOuterPt

    /** Right margin in `pt` for 1-based [bodyPageNumber] (odd/recto = outer `45 pt`, even/verso = inner `57 pt`). */
    fun rightMarginForPage(bodyPageNumber: Int): Float =
        if (bodyPageNumber % 2 == 1) marginOuterPt else marginInnerPt

    /** Converts this print spec into a [ViewportLayoutConfig] in `pt` for [KnuthPlassLayoutProvider]. */
    @JvmOverloads
    fun toLayoutConfig(
        microTypographyEnabled: Boolean = true,
        opticalMarginEnabled: Boolean = true,
    ): ViewportLayoutConfig = ViewportLayoutConfig(
        viewportWidth = pageWidthPt,
        paddingLeft = marginInnerPt,
        paddingRight = marginOuterPt,
        paddingTop = marginTopPt,
        paddingBottom = marginBottomPt,
        firstLineIndent = firstLineIndentPt,
        bodyFontSize = bodyFontSizePt,
        lineHeight = lineHeightPt,
        paragraphSpacing = 0f,
        h1FontSize = h1FontSizePt,
        h1LineHeight = lineHeightPt * 2f,
        h2FontSize = h2FontSizePt,
        h2LineHeight = lineHeightPt,
        h3FontSize = h3FontSizePt,
        h3LineHeight = lineHeightPt,
        cursorWidth = 1.0f,
        composingUnderlineThickness = 0.6f,
        composingUnderlineOffset = 1.8f,
        logicalFontSizePt = bodyFontSizePt,
        monospaceMode = false,
        microTypographyEnabled = microTypographyEnabled,
        opticalMarginEnabled = opticalMarginEnabled,
    )

    companion object {
        const val A5_WIDTH_PT: Float = 420f
        const val A5_HEIGHT_PT: Float = 595f
        const val DEFAULT_MAX_LINES_PER_PAGE: Int = 33
        const val PNG_300DPI_WIDTH_PX: Int = 1748
        const val PNG_300DPI_HEIGHT_PX: Int = 2480

        @JvmField
        val DEFAULT = A5PrintSpec()
    }
}

/** One source paragraph entering the A5 paginator, preserving styled runs and paragraph formatting. */
data class A5SourceParagraph @JvmOverloads constructor(
    val paragraph: StyledParagraph,
    val format: ParagraphFormat = ParagraphFormat.DEFAULT,
)

/** One typeset line placed onto a concrete [A5Page] with final recto/verso X and baseline-grid Y. */
data class A5PlacedLine(
    val paragraphIndex: Int,
    val paragraphText: String,
    val headingLevel: Int,
    val visualLine: VisualLine,
    val slotIndex: Int,
    val slotHeight: Int,
    val sourceStartOffset: Int,
    val sourceEndOffset: Int,
)

/** Optional minimalist title/cover page (rendered without a page number). */
data class A5CoverPage(
    val title: String,
    val author: String,
    val widthPt: Float,
    val heightPt: Float,
)

/** One paginated A5 body page (1-based [pageNumber], max 33 baseline-grid slots). */
data class A5Page(
    val pageNumber: Int,
    val widthPt: Float,
    val heightPt: Float,
    val marginLeftPt: Float,
    val marginRightPt: Float,
    val marginTopPt: Float,
    val marginBottomPt: Float,
    val lines: List<A5PlacedLine>,
    val usedSlots: Int,
    val startCharOffset: Int,
    val endCharOffset: Int,
) {
    /** `true` on odd body pages (1, 3, 5… — inner binding margin on left). */
    val isRecto: Boolean get() = pageNumber % 2 == 1

    /** Number of visible lines placed on this page. */
    val lineCount: Int get() = lines.size
}

/** Complete Layer 7 pagination result for a book. */
data class A5PaginationResult(
    val spec: A5PrintSpec,
    val coverPage: A5CoverPage?,
    val pages: List<A5Page>,
    val totalSourceLength: Int,
) {
    val bodyPageCount: Int get() = pages.size

    val totalPdfPageCount: Int get() = pages.size + (if (coverPage != null) 1 else 0)

    /** Returns the 1-based body page, or `null` if [pageNumber] is out of range. */
    fun bodyPage(pageNumber: Int): A5Page? =
        if (pageNumber in 1..pages.size) pages[pageNumber - 1] else null

    /**
     * Resolves the body [A5Page] containing [charOffset] in the flattened book document.
     * Always returns a valid page (falling back cleanly at boundaries or empty books).
     */
    fun findPageForCharOffset(charOffset: Int): A5Page {
        require(pages.isNotEmpty()) { "Pagination result always contains at least one body page" }
        val offset = charOffset.coerceIn(0, totalSourceLength.coerceAtLeast(0))
        for (page in pages) {
            if (offset in page.startCharOffset..page.endCharOffset) {
                return page
            }
        }
        if (offset < pages.first().startCharOffset) return pages.first()
        for (i in 0 until pages.size - 1) {
            if (offset > pages[i].endCharOffset && offset < pages[i + 1].startCharOffset) {
                return pages[i]
            }
        }
        return pages.last()
    }
}

/**
 * Pure-Kotlin Layer 7 smart A5 book paginator (`:tertap-core`, zero Android dependencies).
 *
 * Directly reuses Layers 1–6 ([KnuthPlassLayoutProvider], [TurkishHyphenationEngine],
 * Layer 5 `wdth` micro-typography, Layer 6 optical margins) at the exact `318 pt` A5 text width
 * and enforces classic book typography pagination rules:
 * - Hard **33-line/page** grid ceiling (`33 × 14.5 pt = 478.5 pt <= 482 pt`).
 * - **Orphan protection:** never leaves only line 1 of a `>= 2`-line paragraph at page bottom.
 * - **Widow protection:** pulls 1 line down when only the last line would sit alone at the top
 *   of the next page (without creating a new orphan on the previous page; otherwise pushes or
 *   tries `looseness = -1`).
 * - **Short-paragraph & `—` dialogue safety:** strictly monotonic, guaranteed zero infinite loops.
 * - **Chapter headings (`# BLM`):** start on a fresh page when current page has content (no empty
 *   page after cover or blank start), dropped ~5 lines from top, kept with first 2 body lines.
 * - **Scene dividers (`---`):** centered `* * *` with 1 line above/below; never stranded at page
 *   bottom and never adds redundant top blank space at page start.
 * - **Page-end hyphen avoidance:** pulls 1 hyphenated bottom line onto the next page when safe.
 */
object A5Paginator {

    private val INVALID_FILENAME_CHARS = Regex("[^a-z0-9]+")
    private const val MAX_STEM_LENGTH = 60

    /** Produces a safe ASCII PDF filename from a Turkish book title (fallback: `tertap.pdf`). */
    @JvmStatic
    fun safePdfFileName(title: String?): String {
        val stem = safeFileStem(title)
        return if (stem.isEmpty()) "tertap.pdf" else "$stem.pdf"
    }

    /** Produces a safe ASCII 300 DPI PNG filename for a body page (fallback: `tertap-s<no>.png`). */
    @JvmStatic
    fun safePngFileName(title: String?, pageNumber: Int): String {
        val safePage = pageNumber.coerceAtLeast(1)
        val stem = safeFileStem(title)
        return if (stem.isEmpty()) "tertap-s$safePage.png" else "$stem-s$safePage.png"
    }

    /** Normalizes a Turkish book title into a filesystem-safe ASCII stem. */
    @JvmStatic
    fun safeFileStem(title: String?): String {
        val raw = title?.trim().orEmpty()
        if (raw.isEmpty()) return ""
        val nfc = TurkishTextRules.nfc(raw)
        val mapped = StringBuilder(nfc.length)
        for (ch in nfc) {
            when (ch) {
                'ç', 'Ç' -> mapped.append('c')
                'ğ', 'Ğ' -> mapped.append('g')
                'ı', 'I', 'İ', 'i' -> mapped.append('i')
                'ö', 'Ö' -> mapped.append('o')
                'ş', 'Ş' -> mapped.append('s')
                'ü', 'Ü' -> mapped.append('u')
                '\'', '’', '‘', '"', '“', '”' -> { /* drop apostrophes/quotes cleanly */ }
                else -> mapped.append(ch.lowercaseChar())
            }
        }
        val ascii = Normalizer.normalize(mapped.toString(), Normalizer.Form.NFD)
            .replace(Regex("\\p{InCombiningDiacriticalMarks}+"), "")
        val slug = INVALID_FILENAME_CHARS.replace(ascii, "-").trim('-')
        return if (slug.length > MAX_STEM_LENGTH) slug.substring(0, MAX_STEM_LENGTH).trim('-') else slug
    }

    private enum class BlockKind {
        EMPTY,
        H1_CHAPTER,
        SUBHEADING,
        DIVIDER,
        BODY,
    }

    private data class LaidOutBlock(
        val paragraphIndex: Int,
        val kind: BlockKind,
        val headingLevel: Int,
        val displayText: String,
        val sourceParagraph: StyledParagraph,
        val format: ParagraphFormat,
        val lines: List<VisualLine>,
        val slotsPerLine: Int,
        val sourceStart: Int,
        val sourceEnd: Int,
    ) {
        val lineCount: Int get() = lines.size
        val totalSlots: Int get() = lineCount * slotsPerLine
    }

    private class PageBuilder(
        val pageNumber: Int,
        val spec: A5PrintSpec,
        val baseLeftMargin: Float,
    ) {
        val marginLeft: Float = spec.leftMarginForPage(pageNumber)
        val marginRight: Float = spec.rightMarginForPage(pageNumber)
        val deltaX: Float = marginLeft - baseLeftMargin
        val lines: MutableList<A5PlacedLine> = ArrayList(spec.maxLinesPerPage)
        var usedSlots: Int = 0
        var minOffset: Int = Int.MAX_VALUE
        var maxOffset: Int = -1

        val remainingSlots: Int get() = (spec.maxLinesPerPage - usedSlots).coerceAtLeast(0)
        val isEmpty: Boolean get() = usedSlots == 0 && lines.isEmpty()

        fun advanceBlankSlots(count: Int) {
            if (count <= 0) return
            usedSlots = (usedSlots + count).coerceAtMost(spec.maxLinesPerPage)
        }

        fun recordEmptyOffset(offset: Int) {
            if (offset < minOffset) minOffset = offset
            if (offset > maxOffset) maxOffset = offset
        }

        fun addLine(
            block: LaidOutBlock,
            lineIdx: Int,
            sourceStartOffset: Int,
            sourceEndOffset: Int,
        ) {
            val rawLine = block.lines[lineIdx]
            val slot = usedSlots
            val slotSpan = block.slotsPerLine
            val targetTopY = spec.marginTopPt + slot * spec.lineHeightPt
            val deltaY = targetTopY - rawLine.topYPt
            val shifted = shiftVisualLine(rawLine, deltaX, deltaY)
            lines.add(
                A5PlacedLine(
                    paragraphIndex = block.paragraphIndex,
                    paragraphText = block.displayText,
                    headingLevel = block.headingLevel,
                    visualLine = shifted,
                    slotIndex = slot,
                    slotHeight = slotSpan,
                    sourceStartOffset = sourceStartOffset,
                    sourceEndOffset = sourceEndOffset,
                ),
            )
            usedSlots += slotSpan
            if (sourceStartOffset < minOffset) minOffset = sourceStartOffset
            if (sourceEndOffset > maxOffset) maxOffset = sourceEndOffset
        }

        fun build(fallbackOffset: Int): A5Page {
            val start = if (minOffset == Int.MAX_VALUE) fallbackOffset else minOffset
            val end = if (maxOffset < start) start else maxOffset
            return A5Page(
                pageNumber = pageNumber,
                widthPt = spec.pageWidthPt,
                heightPt = spec.pageHeightPt,
                marginLeftPt = marginLeft,
                marginRightPt = marginRight,
                marginTopPt = spec.marginTopPt,
                marginBottomPt = spec.marginBottomPt,
                lines = lines.toList(),
                usedSlots = usedSlots,
                startCharOffset = start,
                endCharOffset = end,
            )
        }
    }

    /** Convenience overload accepting a [TertapDocument] and optional per-paragraph [formats]. */
    @JvmStatic
    @JvmOverloads
    fun paginate(
        document: TertapDocument,
        measurer: TextMeasurer,
        title: String = "",
        author: String = "",
        formats: List<ParagraphFormat> = emptyList(),
        spec: A5PrintSpec = A5PrintSpec.DEFAULT,
        hyphenator: WordHyphenator? = TurkishHyphenationEngine.defaultEngine(),
        hyphenationEnabled: Boolean = true,
        microTypographyEnabled: Boolean = true,
        opticalMarginEnabled: Boolean = true,
    ): A5PaginationResult {
        val sources = ArrayList<A5SourceParagraph>(document.paragraphCount)
        for (i in 0 until document.paragraphCount) {
            val fmt = if (i < formats.size) formats[i] else ParagraphFormat.DEFAULT
            sources.add(A5SourceParagraph(document.paragraph(i), fmt))
        }
        return paginate(
            paragraphs = sources,
            measurer = measurer,
            title = title,
            author = author,
            spec = spec,
            hyphenator = hyphenator,
            hyphenationEnabled = hyphenationEnabled,
            microTypographyEnabled = microTypographyEnabled,
            opticalMarginEnabled = opticalMarginEnabled,
        )
    }

    /**
     * Paginates the complete book ([paragraphs]) onto print-ready A5 pages using [measurer] and
     * Layers 1–6 ([KnuthPlassLayoutProvider]).
     */
    @JvmStatic
    @JvmOverloads
    fun paginate(
        paragraphs: List<A5SourceParagraph>,
        measurer: TextMeasurer,
        title: String = "",
        author: String = "",
        spec: A5PrintSpec = A5PrintSpec.DEFAULT,
        hyphenator: WordHyphenator? = TurkishHyphenationEngine.defaultEngine(),
        hyphenationEnabled: Boolean = true,
        microTypographyEnabled: Boolean = true,
        opticalMarginEnabled: Boolean = true,
    ): A5PaginationResult {
        val cleanTitle = TurkishTextRules.nfc(title).trim()
        val cleanAuthor = TurkishTextRules.nfc(author).trim()
        val coverPage = if (cleanTitle.isNotEmpty()) {
            A5CoverPage(
                title = cleanTitle,
                author = cleanAuthor,
                widthPt = spec.pageWidthPt,
                heightPt = spec.pageHeightPt,
            )
        } else {
            null
        }

        val layoutConfig = spec.toLayoutConfig(
            microTypographyEnabled = microTypographyEnabled,
            opticalMarginEnabled = opticalMarginEnabled,
        )
        val provider = KnuthPlassLayoutProvider()

        // 1) Flatten & lay out every paragraph via Layer 4–6 Knuth–Plass at exact 318 pt A5 width.
        val blocks = ArrayList<LaidOutBlock>(paragraphs.size)
        var docOffset = 0
        for (i in paragraphs.indices) {
            val src = paragraphs[i]
            val sp = src.paragraph
            val rawText = sp.text
            val start = docOffset
            val end = docOffset + rawText.length
            docOffset = end + 1 // matches TertapDocument '\n' separator

            blocks.add(
                layoutBlock(
                    paragraphIndex = i,
                    source = sp,
                    format = src.format,
                    docStart = start,
                    docEnd = end,
                    spec = spec,
                    config = layoutConfig,
                    measurer = measurer,
                    provider = provider,
                    hyphenator = hyphenator,
                    hyphenationEnabled = hyphenationEnabled,
                    looseness = 0,
                ),
            )
        }
        val totalSourceLength = if (paragraphs.isEmpty()) 0 else (docOffset - 1).coerceAtLeast(0)

        // 2) Paginate blocks onto 33-slot A5 body pages with widow/orphan/heading/divider/hyphen rules.
        val completedPages = ArrayList<A5Page>()
        var pageNum = 1
        var current = PageBuilder(pageNum, spec, layoutConfig.paddingLeft)

        fun flushPage(fallbackOffset: Int) {
            if (!current.isEmpty) {
                completedPages.add(current.build(fallbackOffset))
                pageNum++
                current = PageBuilder(pageNum, spec, layoutConfig.paddingLeft)
            }
        }

        for (bIdx in blocks.indices) {
            var block = blocks[bIdx]

            when (block.kind) {
                BlockKind.EMPTY -> {
                    if (current.isEmpty) {
                        // Suppress leading blank lines at top of page, but track offset if whole book is empty.
                        current.recordEmptyOffset(block.sourceStart)
                    } else if (current.remainingSlots >= 1) {
                        current.recordEmptyOffset(block.sourceStart)
                        current.advanceBlankSlots(1)
                    } else {
                        flushPage(block.sourceStart)
                    }
                }

                BlockKind.H1_CHAPTER -> {
                    // Start a fresh page only if current page already has content (never emit blank page).
                    if (!current.isEmpty) {
                        flushPage(block.sourceStart)
                    }
                    val headingSlots = block.totalSlots
                    val nextMin = nextFollowerMinSlots(blocks, bIdx)
                    // Drop ~5 lines from top when heading + 1 blank line + opening lines fit on page.
                    val maxDrop = (spec.maxLinesPerPage - headingSlots - 1 - nextMin).coerceAtLeast(0)
                    val drop = spec.chapterDropLines.coerceAtMost(maxDrop)
                    current.advanceBlankSlots(drop)

                    placeBlockLinesAcrossPages(
                        block = block,
                        currentRef = { current },
                        flush = { off -> flushPage(off) },
                    )
                    val nextIsBlank = bIdx + 1 < blocks.size && blocks[bIdx + 1].kind == BlockKind.EMPTY
                    if (!nextIsBlank && current.remainingSlots >= 1 && hasFollowingNonEmpty(blocks, bIdx)) {
                        current.advanceBlankSlots(1)
                    }
                }

                BlockKind.SUBHEADING -> {
                    val prevIsBlank = bIdx > 0 && blocks[bIdx - 1].kind == BlockKind.EMPTY
                    val spaceAbove = if (current.isEmpty || prevIsBlank) 0 else 1
                    val nextMin = nextFollowerMinSlots(blocks, bIdx)
                    val needed = spaceAbove + block.totalSlots + nextMin
                    if (needed > current.remainingSlots && !current.isEmpty) {
                        flushPage(block.sourceStart)
                    } else if (spaceAbove > 0 && current.remainingSlots >= spaceAbove) {
                        current.advanceBlankSlots(spaceAbove)
                    }
                    placeBlockLinesAcrossPages(
                        block = block,
                        currentRef = { current },
                        flush = { off -> flushPage(off) },
                    )
                }

                BlockKind.DIVIDER -> {
                    val hasFollower = hasFollowingNonEmpty(blocks, bIdx)
                    val nextMin = if (hasFollower) nextFollowerMinSlots(blocks, bIdx).coerceAtLeast(1) else 0
                    val prevIsBlank = bIdx > 0 && blocks[bIdx - 1].kind == BlockKind.EMPTY
                    val nextIsBlank = bIdx + 1 < blocks.size && blocks[bIdx + 1].kind == BlockKind.EMPTY
                    val spaceAbove = if (current.isEmpty || prevIsBlank) 0 else 1
                    val spaceBelow = if (hasFollower && !nextIsBlank) 1 else 0
                    val needed = spaceAbove + block.totalSlots + spaceBelow + nextMin

                    if (needed > current.remainingSlots && !current.isEmpty) {
                        // Never strand divider at the bottom; move to next page with NO top blank space.
                        flushPage(block.sourceStart)
                    } else if (spaceAbove > 0 && current.remainingSlots >= spaceAbove) {
                        current.advanceBlankSlots(spaceAbove)
                    }
                    if (current.remainingSlots < block.totalSlots && !current.isEmpty) {
                        flushPage(block.sourceStart)
                    }
                    current.addLine(block, 0, block.sourceStart, block.sourceEnd)
                    if (spaceBelow > 0 && current.remainingSlots >= spaceBelow) {
                        current.advanceBlankSlots(spaceBelow)
                    }
                }

                BlockKind.BODY -> {
                    // Try Layer 4/7 looseness = -1 when a 3-line paragraph is just 1 line shy of fitting
                    // on a 2-slot remainder (would otherwise force pushing the whole paragraph).
                    if (block.lineCount == 3 && current.remainingSlots == 2 && !current.isEmpty) {
                        val tightened = layoutBlock(
                            paragraphIndex = block.paragraphIndex,
                            source = block.sourceParagraph,
                            format = block.format,
                            docStart = block.sourceStart,
                            docEnd = block.sourceEnd,
                            spec = spec,
                            config = layoutConfig,
                            measurer = measurer,
                            provider = provider,
                            hyphenator = hyphenator,
                            hyphenationEnabled = hyphenationEnabled,
                            looseness = -1,
                        )
                        if (tightened.lineCount <= 2) {
                            block = tightened
                        }
                    }

                    placeBodyParagraph(
                        block = block,
                        maxLinesPerPage = spec.maxLinesPerPage,
                        currentRef = { current },
                        flush = { off -> flushPage(off) },
                    )
                }
            }
        }

        // Flush final page (or produce 1 clean empty body page if the entire book is empty).
        if (!current.isEmpty || completedPages.isEmpty()) {
            completedPages.add(current.build(fallbackOffset = totalSourceLength))
        }

        return A5PaginationResult(
            spec = spec,
            coverPage = coverPage,
            pages = completedPages,
            totalSourceLength = totalSourceLength,
        )
    }

    private fun placeBlockLinesAcrossPages(
        block: LaidOutBlock,
        currentRef: () -> PageBuilder,
        flush: (Int) -> Unit,
    ) {
        for (lIdx in 0 until block.lineCount) {
            var page = currentRef()
            if (page.remainingSlots < block.slotsPerLine && !page.isEmpty) {
                flush(sourceStartOfLine(block, lIdx))
                page = currentRef()
            }
            page.addLine(
                block = block,
                lineIdx = lIdx,
                sourceStartOffset = sourceStartOfLine(block, lIdx),
                sourceEndOffset = sourceEndOfLine(block, lIdx),
            )
        }
    }

    private fun placeBodyParagraph(
        block: LaidOutBlock,
        maxLinesPerPage: Int,
        currentRef: () -> PageBuilder,
        flush: (Int) -> Unit,
    ) {
        val total = block.lineCount
        if (total == 0) return

        var startIdx = 0
        while (startIdx < total) {
            val page = currentRef()
            val remSlots = page.remainingSlots
            val remLines = total - startIdx

            // Fits completely on current page.
            if (remLines <= remSlots) {
                for (i in startIdx until total) {
                    page.addLine(block, i, sourceStartOfLine(block, i), sourceEndOfLine(block, i))
                }
                return
            }

            // No space left on current page -> flush and continue on fresh page.
            if (remSlots <= 0) {
                flush(sourceStartOfLine(block, startIdx))
                continue
            }

            var take = remSlots.coerceAtMost(remLines)

            // 1) Orphan protection: never leave only line 1 of a >= 2-line paragraph at page bottom.
            if (startIdx == 0 && total >= 2 && take < 2) {
                if (!page.isEmpty) {
                    flush(block.sourceStart)
                    continue
                }
            }

            // 2) Widow protection: if only the very last line of a >= 2-line paragraph would be left
            //    alone at the top of the next page, pull 1 line down onto the next page — ONLY if
            //    doing so does NOT create a new orphan on the current page.
            val leaveAfterTake = remLines - take
            if (total >= 2 && leaveAfterTake == 1) {
                val minLinesToKeepOnPage = if (startIdx == 0) 2 else 1
                if (take - 1 >= minLinesToKeepOnPage) {
                    take -= 1
                } else if (startIdx == 0 && !page.isEmpty && total <= maxLinesPerPage) {
                    // Pulling 1 line down would leave an orphan on this page; push entire paragraph
                    // cleanly to next page so neither orphan nor widow occurs.
                    flush(block.sourceStart)
                    continue
                }
                // Otherwise (e.g. empty page with maxLinesPerPage == 2): refuse to pull down to 1
                // so we never create a new orphan on the previous page.
            }

            // 3) Page-end hyphen avoidance: avoid ending a page on a hyphenated line when we can
            //    safely pull 1 line to the next page without creating an orphan.
            if (take in 1 until remLines) {
                val lastLine = block.lines[startIdx + take - 1]
                val minSafeKeep = if (startIdx == 0) 2 else 1
                if (lastLine.endsWithHyphen && take - 1 >= minSafeKeep) {
                    val prevLine = block.lines[startIdx + take - 2]
                    if (!prevLine.endsWithHyphen) {
                        take -= 1
                    }
                }
            }

            // Monotonicity guard: always advance at least 1 line once committed to this page.
            if (take <= 0) {
                if (!page.isEmpty) {
                    flush(sourceStartOfLine(block, startIdx))
                    continue
                }
                take = 1
            }

            for (i in startIdx until (startIdx + take)) {
                page.addLine(block, i, sourceStartOfLine(block, i), sourceEndOfLine(block, i))
            }
            startIdx += take
            if (startIdx < total) {
                flush(sourceStartOfLine(block, startIdx))
            }
        }
    }

    private fun layoutBlock(
        paragraphIndex: Int,
        source: StyledParagraph,
        format: ParagraphFormat,
        docStart: Int,
        docEnd: Int,
        spec: A5PrintSpec,
        config: ViewportLayoutConfig,
        measurer: TextMeasurer,
        provider: KnuthPlassLayoutProvider,
        hyphenator: WordHyphenator?,
        hyphenationEnabled: Boolean,
        looseness: Int,
    ): LaidOutBlock {
        val rawText = source.text
        if (rawText.isEmpty()) {
            return LaidOutBlock(
                paragraphIndex = paragraphIndex,
                kind = BlockKind.EMPTY,
                headingLevel = 0,
                displayText = "",
                sourceParagraph = source,
                format = format,
                lines = emptyList(),
                slotsPerLine = 1,
                sourceStart = docStart,
                sourceEnd = docEnd,
            )
        }

        if (rawText == "---") {
            val pl = provider.layoutParagraph(
                paragraph = source,
                paragraphIndex = paragraphIndex,
                docStart = docStart,
                topY = 0f,
                config = config,
                measurer = measurer,
                format = ParagraphFormat(ParagraphAlign.CENTER, firstLineIndent = false),
                hyphenator = null,
                hyphenationEnabled = false,
                looseness = 0,
            )
            return LaidOutBlock(
                paragraphIndex = paragraphIndex,
                kind = BlockKind.DIVIDER,
                headingLevel = 0,
                displayText = rawText,
                sourceParagraph = source,
                format = format,
                lines = pl.lines,
                slotsPerLine = 1,
                sourceStart = docStart,
                sourceEnd = docEnd,
            )
        }

        val headingLevel = source.headingLevel
        if (headingLevel > 0) {
            val prefixLen = (headingLevel + 1).coerceAtMost(rawText.length)
            val cleanTitle = rawText.substring(prefixLen).trim()
            if (cleanTitle.isEmpty()) {
                return LaidOutBlock(
                    paragraphIndex = paragraphIndex,
                    kind = BlockKind.EMPTY,
                    headingLevel = headingLevel,
                    displayText = "",
                    sourceParagraph = source,
                    format = format,
                    lines = emptyList(),
                    slotsPerLine = 1,
                    sourceStart = docStart,
                    sourceEnd = docEnd,
                )
            }

            val isH1 = headingLevel == 1
            val fontSize = config.fontSizeForHeading(headingLevel)
            val lineHeight = config.lineHeightForHeading(headingLevel)
            val slotsPerLine = if (isH1) 2 else 1
            val fm = measurer.lineMetrics(RunStyle.BOLD, fontSize)
            val leading = (lineHeight - fm.heightPt).coerceAtLeast(0f)
            val baselineOffset = (leading * 0.5f) + fm.ascentPt
            val headingPara = StyledParagraph.plain(cleanTitle, RunStyle.BOLD)
            val headingAlign = if (isH1) ParagraphAlign.CENTER else {
                if (format.align == ParagraphAlign.JUSTIFY) ParagraphAlign.LEFT else format.align
            }
            val result = KnuthPlassBreaker.breakParagraph(
                paragraph = headingPara,
                docStart = docStart,
                topY = 0f,
                fontSize = fontSize,
                lineHeight = lineHeight,
                baselineOffset = baselineOffset,
                leftMargin = config.paddingLeft,
                contentWidth = config.contentWidth,
                firstLineIndent = 0f,
                align = headingAlign,
                monospaceMode = false,
                measurer = measurer,
                hyphenator = null,
                hyphenationEnabled = false,
                looseness = 0,
                microTypographyEnabled = false,
                opticalMarginEnabled = false,
                paddingRight = config.paddingRight,
            )
            return LaidOutBlock(
                paragraphIndex = paragraphIndex,
                kind = if (isH1) BlockKind.H1_CHAPTER else BlockKind.SUBHEADING,
                headingLevel = headingLevel,
                displayText = cleanTitle,
                sourceParagraph = source,
                format = format,
                lines = result.lines,
                slotsPerLine = slotsPerLine,
                sourceStart = docStart,
                sourceEnd = docEnd,
            )
        }

        val pl = provider.layoutParagraph(
            paragraph = source,
            paragraphIndex = paragraphIndex,
            docStart = docStart,
            topY = 0f,
            config = config,
            measurer = measurer,
            format = format,
            hyphenator = hyphenator,
            hyphenationEnabled = hyphenationEnabled,
            looseness = looseness,
        )
        return LaidOutBlock(
            paragraphIndex = paragraphIndex,
            kind = BlockKind.BODY,
            headingLevel = 0,
            displayText = rawText,
            sourceParagraph = source,
            format = format,
            lines = pl.lines,
            slotsPerLine = 1,
            sourceStart = docStart,
            sourceEnd = docEnd,
        )
    }

    private fun hasFollowingNonEmpty(blocks: List<LaidOutBlock>, index: Int): Boolean {
        for (i in (index + 1) until blocks.size) {
            if (blocks[i].kind != BlockKind.EMPTY) return true
        }
        return false
    }

    private fun nextFollowerMinSlots(blocks: List<LaidOutBlock>, index: Int): Int {
        for (i in (index + 1) until blocks.size) {
            val next = blocks[i]
            if (next.kind == BlockKind.EMPTY) continue
            return when (next.kind) {
                BlockKind.BODY -> next.lineCount.coerceAtMost(2)
                BlockKind.H1_CHAPTER -> 0 // Chapter starts its own page anyway
                BlockKind.SUBHEADING -> next.totalSlots.coerceAtMost(2)
                BlockKind.DIVIDER -> 1
                BlockKind.EMPTY -> 0
            }
        }
        return 0
    }

    private fun sourceStartOfLine(block: LaidOutBlock, lineIdx: Int): Int =
        if (block.headingLevel > 0 || block.kind == BlockKind.DIVIDER) {
            block.sourceStart
        } else {
            block.lines[lineIdx].docStart.coerceIn(block.sourceStart, block.sourceEnd)
        }

    private fun sourceEndOfLine(block: LaidOutBlock, lineIdx: Int): Int =
        if (block.headingLevel > 0 || block.kind == BlockKind.DIVIDER) {
            block.sourceEnd
        } else if (lineIdx == block.lineCount - 1) {
            block.sourceEnd
        } else {
            block.lines[lineIdx].docEnd.coerceIn(block.sourceStart, block.sourceEnd)
        }

    private fun shiftVisualLine(line: VisualLine, deltaX: Float, deltaY: Float): VisualLine {
        val shiftedRuns = if (line.runs.isEmpty()) {
            emptyList()
        } else {
            ArrayList<PositionedRun>(line.runs.size).also { out ->
                for (run in line.runs) {
                    out.add(
                        run.copy(
                            xPt = run.xPt + deltaX,
                            baselineYPt = run.baselineYPt + deltaY,
                        ),
                    )
                }
            }
        }
        return line.copy(
            topYPt = line.topYPt + deltaY,
            baselineYPt = line.baselineYPt + deltaY,
            runs = shiftedRuns,
            lineLeftX = line.lineLeftX + deltaX,
            hyphenX = line.hyphenX + deltaX,
        )
    }
}
