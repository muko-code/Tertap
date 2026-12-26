package com.tertap.core.editor

import com.tertap.core.document.RunStyle
import com.tertap.core.document.StyledParagraph
import com.tertap.core.document.TertapDocument
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class A5PaginatorTest {

    /** Deterministic fixed-width measurer (~5.25 pt/char at 10.5 pt -> ~60 chars per 318 pt line). */
    private val measurer = object : TextMeasurer {
        override fun measureText(
            text: CharSequence,
            start: Int,
            end: Int,
            style: RunStyle,
            fontSizePt: Float,
            wdth: Float,
            letterSpacingEm: Float,
        ): Float {
            if (start >= end) return 0f
            val charW = fontSizePt * 0.5f * (wdth / 100f)
            return (end - start) * charW
        }

        override fun lineMetrics(style: RunStyle, fontSizePt: Float): FontLineMetrics =
            FontLineMetrics(ascentPt = fontSizePt * 0.8f, descentPt = fontSizePt * 0.2f)
    }

    private fun makeMultiLineText(targetLines: Int, prefix: String = "Kelime"): String {
        // At 10.5pt and 0.5em/char -> 5.25pt/char -> ~60 chars per 318pt line.
        // Using 52 chars per intended line guarantees clean wrapping into targetLines.
        val sb = StringBuilder()
        var wordIdx = 1
        while (sb.length < targetLines * 54) {
            if (sb.isNotEmpty()) sb.append(' ')
            sb.append(prefix).append(wordIdx++)
        }
        return sb.toString()
    }

    private fun countLinesOfParagraph(text: String, spec: A5PrintSpec = A5PrintSpec.DEFAULT): Int {
        val res = A5Paginator.paginate(
            paragraphs = listOf(A5SourceParagraph(StyledParagraph.plain(text))),
            measurer = measurer,
            spec = spec,
            hyphenationEnabled = true,
        )
        return res.pages.sumOf { it.lines.size }
    }

    private fun buildExactLineParagraph(exactLines: Int, seed: String = "söz"): String {
        val sb = StringBuilder()
        var i = 1
        while (true) {
            if (sb.isNotEmpty()) sb.append(' ')
            sb.append(seed).append(i++)
            val count = countLinesOfParagraph(sb.toString())
            if (count == exactLines) return sb.toString()
            if (count > exactLines) error("Overshot $exactLines lines with seed=$seed")
        }
    }

    @Test
    fun enforces33LineCeilingAndRectoVersoA5Geometry() {
        val spec = A5PrintSpec.DEFAULT
        assertEquals(420f, spec.pageWidthPt, 0.001f)
        assertEquals(595f, spec.pageHeightPt, 0.001f)
        assertEquals(51f, spec.marginTopPt, 0.001f)
        assertEquals(62f, spec.marginBottomPt, 0.001f)
        assertEquals(482f, spec.contentHeightPt, 0.001f)
        assertEquals(318f, spec.contentWidthPt, 0.001f)
        assertEquals(33, spec.maxLinesPerPage)

        val paragraphs = (1..25).map { idx ->
            A5SourceParagraph(
                StyledParagraph.plain(makeMultiLineText(5, "İstanbul$idx")),
                ParagraphFormat(ParagraphAlign.JUSTIFY, firstLineIndent = true),
            )
        }
        val result = A5Paginator.paginate(
            paragraphs = paragraphs,
            measurer = measurer,
            title = "Gecenin Kıyısı",
            author = "Muko",
            spec = spec,
        )

        assertNotNull(result.coverPage)
        assertTrue("Expected multiple A5 pages, got ${result.bodyPageCount}", result.bodyPageCount >= 3)
        assertEquals(result.bodyPageCount + 1, result.totalPdfPageCount)

        for (page in result.pages) {
            assertTrue("Page ${page.pageNumber} exceeded 33 slots: ${page.usedSlots}", page.usedSlots <= 33)
            assertTrue("Page ${page.pageNumber} exceeded 33 lines: ${page.lineCount}", page.lineCount <= 33)
            if (page.isRecto) {
                assertEquals(57f, page.marginLeftPt, 0.001f)
                assertEquals(45f, page.marginRightPt, 0.001f)
            } else {
                assertEquals(45f, page.marginLeftPt, 0.001f)
                assertEquals(57f, page.marginRightPt, 0.001f)
            }
            for (placed in page.lines) {
                assertTrue(placed.visualLine.topYPt >= spec.marginTopPt - 0.01f)
                assertTrue(placed.visualLine.bottomYPt <= spec.marginTopPt + spec.contentHeightPt + 0.01f)
            }
        }
    }

    @Test
    fun orphanProtectionPushesFirstLineOfMultiLineParagraphToNextPage() {
        val paragraphs = ArrayList<A5SourceParagraph>()
        // Fill exactly 32 slots with 32 one-line paragraphs -> 1 slot left on page 1.
        for (i in 1..32) {
            paragraphs.add(A5SourceParagraph(StyledParagraph.plain("Kısa satır $i.")))
        }
        val threeLineText = buildExactLineParagraph(3, "yetim")
        paragraphs.add(A5SourceParagraph(StyledParagraph.plain(threeLineText)))

        val result = A5Paginator.paginate(paragraphs = paragraphs, measurer = measurer)
        assertEquals(2, result.bodyPageCount)

        val p1 = result.pages[0]
        val p2 = result.pages[1]
        // Page 1 must NOT contain line 0 of paragraph 32 (index 32) -> no orphan!
        assertEquals(32, p1.lineCount)
        assertTrue(p1.lines.none { it.paragraphIndex == 32 })
        // All 3 lines of paragraph 32 start cleanly on page 2.
        assertEquals(3, p2.lines.count { it.paragraphIndex == 32 })
        assertEquals(0, p2.lines.first().slotIndex)
    }

    @Test
    fun widowProtectionPullsOneLineDownWithoutCreatingNewOrphan() {
        // Case A: 30 single-line paragraphs + 4-line paragraph -> 3 slots remain on page 1.
        // Naive split would be 3 + 1 (widow on page 2); smart pagination pulls 1 line down -> 2 + 2.
        val caseA = ArrayList<A5SourceParagraph>()
        for (i in 1..30) {
            caseA.add(A5SourceParagraph(StyledParagraph.plain("Satır $i.")))
        }
        val fourLineText = buildExactLineParagraph(4, "dulyok")
        caseA.add(A5SourceParagraph(StyledParagraph.plain(fourLineText)))

        val resA = A5Paginator.paginate(paragraphs = caseA, measurer = measurer)
        assertEquals(2, resA.bodyPageCount)
        assertEquals(2, resA.pages[0].lines.count { it.paragraphIndex == 30 })
        assertEquals(2, resA.pages[1].lines.count { it.paragraphIndex == 30 })

        // Case B1: 31 single-line paragraphs + 3-line paragraph -> 2 slots remain on page 1.
        // Pulling 1 line down would create a 1-line orphan on page 1; must never leave 1 line on page 1!
        val caseB1 = ArrayList<A5SourceParagraph>()
        for (i in 1..31) {
            caseB1.add(A5SourceParagraph(StyledParagraph.plain("Dolgu $i.")))
        }
        val threeLineText = buildExactLineParagraph(3, "koruma")
        caseB1.add(A5SourceParagraph(StyledParagraph.plain(threeLineText)))

        val resB1 = A5Paginator.paginate(paragraphs = caseB1, measurer = measurer)
        val onPage1 = resB1.pages[0].lines.count { it.paragraphIndex == 31 }
        assertFalse("Must never create a 1-line orphan on page 1", onPage1 == 1)
        if (resB1.bodyPageCount > 1) {
            val onPage2 = resB1.pages[1].lines.count { it.paragraphIndex == 31 }
            assertFalse("Must never leave a 1-line widow on page 2", onPage2 == 1)
        }

        // Case B2: Tight 2-line page spec with a 3-line paragraph on an empty page -> cannot push,
        // and MUST NOT pull down to 1 line (would create an orphan on page 1).
        val tightSpec = A5PrintSpec(maxLinesPerPage = 2, chapterDropLines = 0)
        val resB2 = A5Paginator.paginate(
            paragraphs = listOf(A5SourceParagraph(StyledParagraph.plain(threeLineText))),
            measurer = measurer,
            spec = tightSpec,
        )
        assertEquals(2, resB2.bodyPageCount)
        assertEquals(2, resB2.pages[0].lineCount)
        assertEquals(1, resB2.pages[1].lineCount)
    }

    @Test
    fun singleLineEmDashDialogueStackNeverInfiniteLoopsAndPreservesAllLines() {
        val dialogues = ArrayList<A5SourceParagraph>()
        for (i in 1..100) {
            dialogues.add(A5SourceParagraph(StyledParagraph.plain("— Merhaba, dedi yolcu $i.")))
        }
        // Also append 10 two-line dialogue paragraphs to test mixed short dialogue stacks.
        val twoLineDialogue = "— " + buildExactLineParagraph(2, "diyalog")
        for (i in 1..10) {
            dialogues.add(A5SourceParagraph(StyledParagraph.plain(twoLineDialogue)))
        }

        val result = A5Paginator.paginate(paragraphs = dialogues, measurer = measurer)
        assertTrue(result.bodyPageCount >= 4)
        for (page in result.pages) {
            assertTrue(page.usedSlots <= 33)
        }
        val uniqueIndices = result.pages.flatMap { it.lines }.map { it.paragraphIndex }.toSet()
        assertEquals(110, uniqueIndices.size)
    }

    @Test
    fun chapterHeadingsStartFreshWithoutBlankPagesAndSceneDividersNeverStrandAtBottom() {
        val paragraphs = ArrayList<A5SourceParagraph>()
        // Chapter 1 right at start of book -> MUST NOT create an empty page before it!
        paragraphs.add(A5SourceParagraph(StyledParagraph.plain("# Birinci Bölüm")))
        paragraphs.add(A5SourceParagraph(StyledParagraph.plain(buildExactLineParagraph(4, "acilis"))))

        // Fill near bottom of page 1 so only 3 slots remain, then insert scene divider `---` + 3-line body.
        // Page 1 used so far: 5 (drop) + 2 (H1) + 1 (gap) + 4 (body) = 12 slots -> add 18 single-line paragraphs -> 30 used (3 remaining).
        for (i in 1..18) {
            paragraphs.add(A5SourceParagraph(StyledParagraph.plain("Ara cümle $i.")))
        }
        paragraphs.add(A5SourceParagraph(StyledParagraph.plain("---")))
        paragraphs.add(A5SourceParagraph(StyledParagraph.plain(buildExactLineParagraph(3, "sahne"))))

        // Chapter 2 mid-book -> MUST start on a fresh page (page 3) with ~5-line drop and stay with opening 2+ lines.
        paragraphs.add(A5SourceParagraph(StyledParagraph.plain("# İkinci Bölüm")))
        paragraphs.add(A5SourceParagraph(StyledParagraph.plain(buildExactLineParagraph(3, "ikinci"))))

        val result = A5Paginator.paginate(
            paragraphs = paragraphs,
            measurer = measurer,
            title = "Roman",
        )

        // Page 1 starts with Chapter 1 (no empty page 1 before it), dropped 5 slots, stripped `# ` prefix.
        val p1 = result.pages[0]
        assertTrue(p1.lines.isNotEmpty())
        val ch1 = p1.lines.first()
        assertEquals(1, ch1.headingLevel)
        assertEquals("Birinci Bölüm", ch1.paragraphText)
        assertEquals(5, ch1.slotIndex)
        // Chapter 1's opening body paragraph stays on page 1 with >= 2 lines.
        assertTrue(p1.lines.count { it.paragraphIndex == 1 } >= 2)

        // Divider must NOT be the last line of page 1; it moved cleanly to slot 0 of page 2 (no extra top blank).
        assertFalse("Scene divider must not be stranded at bottom of page 1", p1.lines.last().visualLine.isDivider)
        val p2 = result.pages[1]
        assertTrue("Scene divider should start cleanly at top of page 2", p2.lines.first().visualLine.isDivider)
        assertEquals("Moved divider must have NO redundant blank slot at top", 0, p2.lines.first().slotIndex)

        // Chapter 2 must start on page 3 with 5-slot drop and opening paragraph lines on page 3.
        assertEquals(3, result.bodyPageCount)
        val p3 = result.pages[2]
        assertEquals("İkinci Bölüm", p3.lines.first().paragraphText)
        assertEquals(5, p3.lines.first().slotIndex)
        assertTrue(p3.lines.count { it.paragraphIndex == paragraphs.size - 1 } >= 2)
    }

    @Test
    fun mapsCursorOffsetsToExactA5BodyPages() {
        val doc = TertapDocument(
            (1..90).map { i -> StyledParagraph.plain("Sayfa eşleme cümlesi numara $i burada duruyor.") },
        )
        val result = A5Paginator.paginate(document = doc, measurer = measurer, title = "Eşleme")
        assertEquals(3, result.bodyPageCount)

        // Offset 0 -> Page 1
        assertEquals(1, result.findPageForCharOffset(0).pageNumber)

        // Offset inside paragraph 0 of page 2 -> Page 2
        val p2Mid = (result.pages[1].startCharOffset + result.pages[1].endCharOffset) / 2
        assertEquals(2, result.findPageForCharOffset(p2Mid).pageNumber)

        // Offset near end of book -> Page 3
        val p3End = result.pages[2].endCharOffset
        assertEquals(3, result.findPageForCharOffset(p3End).pageNumber)

        // Out-of-bounds offsets clamp safely without crashing.
        assertEquals(1, result.findPageForCharOffset(-10).pageNumber)
        assertEquals(3, result.findPageForCharOffset(999_999).pageNumber)
    }

    @Test
    fun handlesEmptyAndSingleSentenceBooksAndSanitizesTurkishFilenames() {
        // 1) Completely empty book (no paragraphs, blank title).
        val emptyRes = A5Paginator.paginate(paragraphs = emptyList(), measurer = measurer, title = "   ")
        assertNull(emptyRes.coverPage)
        assertEquals(1, emptyRes.bodyPageCount)
        assertEquals(0, emptyRes.pages[0].lineCount)
        assertEquals(1, emptyRes.findPageForCharOffset(0).pageNumber)

        // 2) Single-sentence book with title and author.
        val singleRes = A5Paginator.paginate(
            paragraphs = listOf(A5SourceParagraph(StyledParagraph.plain("Tek cümlelik kısa bir hikâye."))),
            measurer = measurer,
            title = "Kısa Öykü",
            author = "Yazar",
        )
        assertNotNull(singleRes.coverPage)
        assertEquals("Kısa Öykü", singleRes.coverPage!!.title)
        assertEquals("Yazar", singleRes.coverPage!!.author)
        assertEquals(1, singleRes.bodyPageCount)
        assertEquals(2, singleRes.totalPdfPageCount)
        assertEquals(1, singleRes.pages[0].lineCount)

        // 3) Safe Turkish filename sanitization.
        assertEquals("istanbulda-yagmur.pdf", A5Paginator.safePdfFileName("İstanbul'da Yağmur!"))
        assertEquals("istanbulda-yagmur-s3.png", A5Paginator.safePngFileName("İstanbul'da Yağmur!", 3))
        assertEquals("tertap.pdf", A5Paginator.safePdfFileName("   ///   "))
        assertEquals("tertap-s5.png", A5Paginator.safePngFileName("", 5))
    }

    @Test
    fun avoidsEndingPageWithHyphenatedWordWhenSafeToPullLine() {
        // Use a narrow custom 3-line page with a long Turkish paragraph containing hyphenated lines.
        val spec = A5PrintSpec(maxLinesPerPage = 4, chapterDropLines = 0)
        val longTurkish = (
            "Cumhuriyetimizin demokratikleştirilmesi sürecinde gerçekleştirilebilecek " +
                "değerlendirmelerimizin sorumluluklarını üstlenmekten çekinmeyeceğimizi " +
                "kararlılıkla vurguluyoruz. "
            ).repeat(3).trim()

        // First verify the paragraph actually has at least one hyphenated line under TurkishHyphenationEngine.
        val probe = KnuthPlassLayoutProvider().layoutParagraph(
            paragraph = StyledParagraph.plain(longTurkish),
            paragraphIndex = 0,
            docStart = 0,
            topY = 0f,
            config = spec.toLayoutConfig(),
            measurer = measurer,
            format = ParagraphFormat(ParagraphAlign.JUSTIFY, firstLineIndent = false),
            hyphenator = TurkishHyphenationEngine.defaultEngine(),
            hyphenationEnabled = true,
        )
        val hyphenIdx = probe.lines.indexOfFirst { it.endsWithHyphen }
        if (hyphenIdx >= 2 && !probe.lines[hyphenIdx - 1].endsWithHyphen) {
            // Configure maxLinesPerPage = hyphenIdx + 1 so naive break would end page 1 on that hyphenated line.
            val targetedSpec = A5PrintSpec(maxLinesPerPage = hyphenIdx + 1, chapterDropLines = 0)
            val result = A5Paginator.paginate(
                paragraphs = listOf(
                    A5SourceParagraph(
                        StyledParagraph.plain(longTurkish),
                        ParagraphFormat(ParagraphAlign.JUSTIFY, firstLineIndent = false),
                    ),
                ),
                measurer = measurer,
                spec = targetedSpec,
                hyphenator = TurkishHyphenationEngine.defaultEngine(),
                hyphenationEnabled = true,
            )
            assertFalse(
                "Page 1 should pull the hyphenated bottom line to page 2 when safe",
                result.pages[0].lines.last().visualLine.endsWithHyphen,
            )
        }
    }
}
