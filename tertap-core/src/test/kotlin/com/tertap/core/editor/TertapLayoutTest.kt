package com.tertap.core.editor

import com.tertap.core.document.RunStyle
import com.tertap.core.document.StyledParagraph
import com.tertap.core.document.StyledRun
import com.tertap.core.document.TertapDocument
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TertapLayoutTest {

    /** Deterministic JVM TextMeasurer: width proportional to UTF-16 length (or grapheme count). */
    private class DeterministicMeasurer(
        private val charWidthFactor: Float = 0.5f,
    ) : TextMeasurer {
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
            val styleMult = if (style.bold) 1.1f else 1.0f
            val widthMult = wdth / 100f
            val charW = fontSizePt * charWidthFactor * styleMult * widthMult
            val len = end - start
            return len * (charW + letterSpacingEm * fontSizePt)
        }

        override fun lineMetrics(style: RunStyle, fontSizePt: Float): FontLineMetrics =
            FontLineMetrics(ascentPt = fontSizePt * 0.8f, descentPt = fontSizePt * 0.2f)
    }

    @Test
    fun emptyDocumentAndConsecutiveEmptyParagraphsAlwaysProduceValidVisualLines() {
        val measurer = DeterministicMeasurer()
        val layout = TertapDocumentLayout(A5PageMetrics.DEFAULT, SimpleGreedyLayoutProvider())

        // Completely empty document.
        val emptyDoc = TertapDocument()
        layout.rebuildAll(emptyDoc, measurer)
        assertEquals(1, layout.paragraphCount)
        val p0 = layout.paragraphLayout(0)
        assertEquals(1, p0.lines.size)
        assertTrue(p0.lines[0].baselineYPt > p0.lines[0].topYPt)
        assertEquals(A5PageMetrics.DEFAULT.lineHeightPt, p0.lines[0].heightPt, 0.001f)

        val geom = CursorGeometry()
        layout.computeCursorGeometry(emptyDoc, 0, measurer, geom)
        assertEquals(A5PageMetrics.DEFAULT.marginLeftPt, geom.xPt, 0.001f)
        assertEquals(p0.lines[0].topYPt, geom.topYPt, 0.001f)

        // Consecutive \n\n\n creating 4 empty paragraphs.
        val blanks = TertapDocument.fromText("\n\n\n")
        layout.rebuildAll(blanks, measurer)
        assertEquals(4, layout.paragraphCount)
        for (i in 0 until 4) {
            val pl = layout.paragraphLayout(i)
            assertEquals("Paragraph $i must have 1 line", 1, pl.lines.size)
            assertTrue(pl.lines[0].baselineYPt > pl.topYPt)
            if (i > 0) {
                assertTrue(pl.topYPt > layout.paragraphLayout(i - 1).bottomYPt)
            }
        }
    }

    @Test
    fun intraWordMixedStyleWrapsWithoutSplittingWordAndPreservesLayer5Defaults() {
        // Use a narrow content width so the second word ("Tertap'tan") wraps intact onto line 2.
        val metrics = A5PageMetrics(
            pageWidthPt = 200f,
            marginLeftPt = 20f,
            marginRightPt = 20f, // contentWidth = 160pt
            bodyFontSizePt = 10f, // 5pt per char -> 32 chars fit; 26 + 1 + 10 = 37 > 32 -> wraps!
            lineHeightPt = 14f,
        )
        val measurer = DeterministicMeasurer(charWidthFactor = 0.5f)
        val para = StyledParagraph.of(
            listOf(
                StyledRun("aaaaaaaaaaaaaaaaaaaaaaaaaa ", RunStyle.NORMAL), // 27 chars = 135pt
                StyledRun("Tertap", RunStyle.ITALIC), // 6 chars = 30pt
                StyledRun("'tan", RunStyle.NORMAL), // 4 chars = 20pt -> whole word = 50pt > 25pt left
            ),
        )
        val doc = TertapDocument(listOf(para))
        val layout = TertapDocumentLayout(metrics, SimpleGreedyLayoutProvider())
        layout.rebuildAll(doc, measurer)

        val pl = layout.paragraphLayout(0)
        assertEquals("Mixed-style word should wrap whole onto line 2", 2, pl.lines.size)
        val line2 = pl.lines[1]
        assertEquals(2, line2.runs.size)
        assertEquals(RunStyle.ITALIC, line2.runs[0].style)
        assertEquals("Tertap", para.text.substring(line2.runs[0].startInParagraph, line2.runs[0].endInParagraph))
        assertEquals(RunStyle.NORMAL, line2.runs[1].style)
        assertEquals("'tan", para.text.substring(line2.runs[1].startInParagraph, line2.runs[1].endInParagraph))
        assertEquals(100f, line2.runs[0].wdth, 0.001f)
        assertEquals(0f, line2.runs[0].letterSpacingEm, 0.001f)
    }

    @Test
    fun hitTestMapsCoordinatesToNearestGraphemeBoundaryWithoutSplittingEmoji() {
        val metrics = A5PageMetrics.DEFAULT
        val measurer = DeterministicMeasurer(charWidthFactor = 0.5f) // 5.1pt per UTF-16 unit at 10.2pt
        val doc = TertapDocument.fromText("a\uD83D\uDCDAz\nİkinci satır")
        val layout = TertapDocumentLayout(metrics, SimpleGreedyLayoutProvider())
        layout.rebuildAll(doc, measurer)

        val p0 = layout.paragraphLayout(0)
        val y0 = (p0.lines[0].topYPt + p0.lines[0].bottomYPt) * 0.5f

        // Left of margin -> offset 0.
        assertEquals(0, layout.hitTest(doc, 10f, y0, measurer))

        // Inside the middle of the surrogate pair emoji (offset 1..3): MUST snap to 1 or 3, NEVER 2!
        val emojiStart = metrics.marginLeftPt + 5.1f
        val hitLeftHalf = layout.hitTest(doc, emojiStart + 2.0f, y0, measurer)
        val hitRightHalf = layout.hitTest(doc, emojiStart + 8.0f, y0, measurer)
        assertEquals(1, hitLeftHalf)
        assertEquals(3, hitRightHalf)

        // Second paragraph hit-test.
        val p1 = layout.paragraphLayout(1)
        val y1 = (p1.lines[0].topYPt + p1.lines[0].bottomYPt) * 0.5f
        val hitP1Start = layout.hitTest(doc, metrics.marginLeftPt + 1f, y1, measurer)
        assertEquals(p1.docStart, hitP1Start)
    }

    @Test
    fun incrementalUpdateReMeasuresOnlyEditedParagraphAndBinarySearchCullsViewport() {
        val measurer = DeterministicMeasurer()
        val paragraphs = (0 until 1000).map { StyledParagraph.plain("Paragraf numarası $it kısa metin.") }
        val doc = TertapDocument(paragraphs)
        val layout = TertapDocumentLayout(A5PageMetrics.DEFAULT, SimpleGreedyLayoutProvider())
        layout.rebuildAll(doc, measurer)
        assertEquals(1000, layout.lastMeasuredParagraphCount)

        // Edit paragraph 500 -> ONLY 1 paragraph should be re-measured!
        val p500Start = doc.paragraphStart(500)
        val oldP600Top = layout.paragraphLayout(600).topYPt
        doc.insert(p500Start, "Yeni eklenen çok uzun bir cümle ki bu paragraf kesinlikle ikinci satıra taşsın ve alt paragrafları kaydırsın. ")
        layout.syncWithDocument(doc, measurer)
        assertEquals("Incremental sync must only re-measure the single modified paragraph", 1, layout.lastMeasuredParagraphCount)
        assertTrue(
            "Trailing paragraphs must shift down after wrap",
            layout.paragraphLayout(600).topYPt > oldP600Top,
        )
        assertEquals(doc.paragraphStart(600), layout.paragraphLayout(600).docStart)

        // O(log N) viewport culling on 1000-paragraph document.
        val targetTop = layout.paragraphLayout(700).topYPt
        val viewportBottom = targetTop + 200f
        val first = layout.firstVisibleParagraph(targetTop)
        val last = layout.lastVisibleParagraph(viewportBottom)
        assertEquals(700, first)
        assertTrue("Visible slice should be small, got ${last - first + 1}", (last - first) in 5..20)
        assertTrue(layout.paragraphLayout(first).bottomYPt > targetTop)
        assertTrue(layout.paragraphLayout(last).topYPt < viewportBottom)
        assertTrue(layout.paragraphLayout(last + 1).topYPt >= viewportBottom)
    }
}
