package com.tertap.core.editor

import com.tertap.core.document.RunStyle
import com.tertap.core.document.StyledParagraph
import com.tertap.core.document.TertapDocument
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertTrue
import org.junit.Test

class IncrementalParagraphLayoutCacheTest {

    private class SimpleMeasurer : TextMeasurer {
        override fun measureText(
            text: CharSequence,
            start: Int,
            end: Int,
            style: RunStyle,
            fontSizePt: Float,
            wdth: Float,
            letterSpacingEm: Float,
        ): Float = (end - start).coerceAtLeast(0) * (fontSizePt * 0.45f)

        override fun lineMetrics(style: RunStyle, fontSizePt: Float): FontLineMetrics =
            FontLineMetrics(ascentPt = fontSizePt * 0.8f, descentPt = fontSizePt * 0.2f)
    }

    private class CountingLayoutProvider(
        private val delegate: TertapLayoutProvider = KnuthPlassLayoutProvider(),
    ) : TertapLayoutProvider {
        var callCount: Int = 0
            private set

        fun resetCount() {
            callCount = 0
        }

        override fun layoutParagraph(
            paragraph: StyledParagraph,
            paragraphIndex: Int,
            docStart: Int,
            topY: Float,
            config: ViewportLayoutConfig,
            measurer: TextMeasurer,
            format: ParagraphFormat,
            hyphenator: WordHyphenator?,
            hyphenationEnabled: Boolean,
        ): ParagraphLayout {
            callCount++
            return delegate.layoutParagraph(
                paragraph = paragraph,
                paragraphIndex = paragraphIndex,
                docStart = docStart,
                topY = topY,
                config = config,
                measurer = measurer,
                format = format,
                hyphenator = hyphenator,
                hyphenationEnabled = hyphenationEnabled,
            )
        }
    }

    @Test
    fun editingOneParagraphInMultiParagraphDocumentReTypesetsOnlyThatParagraph() {
        val measurer = SimpleMeasurer()
        val countingProvider = CountingLayoutProvider()
        val config = ViewportLayoutConfig.forScreen(viewWidthPx = 900, density = 3f, fontSizePt = 15f)
        val doc = TertapDocument.fromText(
            "Birinci paragraf uzun bir cümledir.\n" +
                "İkinci paragraf değiştirilecek olan satırdır.\n" +
                "Üçüncü paragraf hiç dokunulmadan kalacak.\n" +
                "Dördüncü paragraf da tamamen sabit kalacak.",
        )

        val layout = TertapDocumentLayout(config, countingProvider)
        layout.rebuildAll(doc, measurer)
        assertEquals(4, countingProvider.callCount)
        assertEquals(4, layout.lastMeasuredParagraphCount)

        // Edit ONLY paragraph 1 -> ONLY 1 paragraph is passed to layoutProvider!
        countingProvider.resetCount()
        val p1Start = doc.paragraphStart(1)
        doc.insert(p1Start + 5, " eklenen metin")
        layout.syncWithDocument(doc, measurer)

        assertEquals("Only the edited paragraph must be re-typeset", 1, countingProvider.callCount)
        assertEquals(1, layout.lastMeasuredParagraphCount)

        // Even a full rebuildAll when config didn't change reuses cached unchanged paragraphs (0 misses)!
        countingProvider.resetCount()
        layout.rebuildAll(doc, measurer)
        assertEquals("Full rebuild with unchanged config must hit cache for all 4 paragraphs", 0, countingProvider.callCount)
        assertEquals(0, layout.lastMeasuredParagraphCount)
    }

    @Test
    fun duplicateAndEmptyParagraphsReceiveIsolatedDocStartAndTopYCoordinates() {
        val measurer = SimpleMeasurer()
        val countingProvider = CountingLayoutProvider()
        val config = ViewportLayoutConfig.forScreen(viewWidthPx = 720, density = 3f, fontSizePt = 15f)
        val repeated = "Aynı cümle tekrarlandığında ofsetler asla karışmamalıdır."
        val doc = TertapDocument.fromText("$repeated\n\n$repeated\n\n$repeated")

        val layout = TertapDocumentLayout(config, countingProvider)
        layout.rebuildAll(doc, measurer)

        // Only 2 unique paragraph keys (repeated sentence + empty paragraph ""), so only 2 provider calls!
        assertEquals(2, countingProvider.callCount)
        assertEquals(5, layout.paragraphCount)

        var expectedDocPos = 0
        var expectedTopY = config.paddingTop
        for (i in 0 until doc.paragraphCount) {
            val pl = layout.paragraphLayout(i)
            val para = doc.paragraph(i)
            assertEquals("Paragraph $i index mismatch", i, pl.paragraphIndex)
            assertEquals("Paragraph $i docStart mismatch", expectedDocPos, pl.docStart)
            assertEquals("Paragraph $i docEnd mismatch", expectedDocPos + para.length, pl.docEnd)
            assertEquals("Paragraph $i topYPt mismatch", expectedTopY, pl.topYPt, 0.01f)
            assertTrue(pl.lines.isNotEmpty())
            assertEquals(expectedDocPos, pl.lines.first().docStart)
            assertEquals(expectedTopY, pl.lines.first().topYPt, 0.01f)
            for (run in pl.lines.first().runs) {
                assertTrue(run.docStart >= expectedDocPos)
                assertTrue(run.docEnd <= expectedDocPos + para.length)
                assertTrue(run.baselineYPt > expectedTopY)
            }
            expectedDocPos += para.length + 1
            expectedTopY += pl.totalHeightWithSpacingPt
        }

        // Duplicate paragraph layouts and their VisualLine lists must be distinct instances (offset isolation).
        assertNotSame(layout.paragraphLayout(0), layout.paragraphLayout(2))
        assertNotSame(layout.paragraphLayout(0).lines, layout.paragraphLayout(2).lines)
        assertNotSame(layout.paragraphLayout(1), layout.paragraphLayout(3))
        assertNotSame(layout.paragraphLayout(1).lines, layout.paragraphLayout(3).lines)
    }

    @Test
    fun configChangeInvalidatesCacheAndLruUpperBoundIsStrictlyEnforced() {
        val measurer = SimpleMeasurer()
        val countingProvider = CountingLayoutProvider()
        val cache = IncrementalParagraphLayoutCache(maxEntries = 10)
        val config15 = ViewportLayoutConfig.forScreen(viewWidthPx = 900, density = 3f, fontSizePt = 15f)
        val layout = TertapDocumentLayout(config15, countingProvider, cache)

        // Insert 25 distinct paragraphs -> cache size must NEVER exceed maxEntries = 10!
        val sb = StringBuilder()
        for (i in 0 until 25) {
            if (i > 0) sb.append('\n')
            sb.append("Paragraf numarası ").append(i).append(" benzersiz içerik.")
        }
        val doc = TertapDocument.fromText(sb.toString())
        layout.rebuildAll(doc, measurer)

        assertEquals(25, countingProvider.callCount)
        assertEquals("LRU cache must respect maxEntries upper bound", 10, cache.size)

        // Changing font size (config signature change) clears old entries and re-typesets fresh.
        countingProvider.resetCount()
        layout.config = ViewportLayoutConfig.forScreen(viewWidthPx = 900, density = 3f, fontSizePt = 18f)
        layout.rebuildAll(doc, measurer)
        assertEquals(25, countingProvider.callCount)
        assertEquals(10, cache.size)

        // Changing opticalMarginEnabled or microTypographyEnabled or fontSignature also invalidates cache.
        countingProvider.resetCount()
        layout.config = layout.config.copy(opticalMarginEnabled = false)
        layout.rebuildAll(doc, measurer)
        assertEquals(25, countingProvider.callCount)

        countingProvider.resetCount()
        layout.fontSignature = "kitap:false"
        layout.rebuildAll(doc, measurer)
        assertEquals(25, countingProvider.callCount)
    }
}
