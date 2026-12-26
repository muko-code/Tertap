package com.tertap.core.editor

import com.tertap.core.document.RunStyle
import com.tertap.core.document.TertapDocument
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ViewportReflowAndVisibilityTest {

    private class FixedPxMeasurer : TextMeasurer {
        override fun measureText(
            text: CharSequence,
            start: Int,
            end: Int,
            style: RunStyle,
            fontSizePt: Float,
            wdth: Float,
            letterSpacingEm: Float,
        ): Float = (end - start).coerceAtLeast(0) * fontSizePt * 0.55f

        override fun lineMetrics(style: RunStyle, fontSizePt: Float): FontLineMetrics =
            FontLineMetrics(ascentPt = fontSizePt * 0.8f, descentPt = fontSizePt * 0.2f)
    }

    /** Simple Turkish syllable-style hyphenator for pure JVM verification. */
    private val sampleTurkishHyphenator = object : WordHyphenator {
        private val table = mapOf(
            "karşısındaki" to listOf(3, 5, 7, 10), // kar-şı-sın-da-ki
            "kırtasiyenin" to listOf(3, 5, 7, 9),  // kır-ta-si-ye-nin
            "kepenkleri" to listOf(2, 6, 8),       // ke-penk-le-ri
        )

        override fun breaks(word: String): List<Int> {
            val clean = word.trimEnd('.', ',', ';', ':', '!', '?')
            return table[clean] ?: emptyList()
        }

        override fun needsHyphen(text: CharSequence, cutIndex: Int): Boolean =
            cutIndex > 0 && cutIndex < text.length && text[cutIndex - 1] != '-'
    }

    @Test
    fun viewportVisibilityNeverDoubleSubtractsKeyboardUnderAdjustResize() {
        // Real device scenario: 2400px window, 950px IME, root padded by IME so editor height is 900px
        // and editor bottom sits at y=1050 (above IME top at y=1450). Overlap MUST be 0!
        val visible = ViewportVisibilityMath.computeVisibleHeightPx(
            viewHeightPx = 900,
            viewBottomInWindowPx = 1050,
            windowHeightPx = 2400,
            imeBottomInsetPx = 950,
            minFloorPx = 60f,
        )
        assertEquals(900f, visible, 0.001f)

        // Overlay scenario (no adjustResize): editor bottom at y=1800 overlaps IME top at y=1450 by 350px.
        val overlayVisible = ViewportVisibilityMath.computeVisibleHeightPx(
            viewHeightPx = 1700,
            viewBottomInWindowPx = 1800,
            windowHeightPx = 2400,
            imeBottomInsetPx = 950,
            minFloorPx = 60f,
        )
        assertEquals(1350f, overlayVisible, 0.001f)

        // Extreme IME never yields 0 or negative height.
        val extreme = ViewportVisibilityMath.computeVisibleHeightPx(
            viewHeightPx = 500,
            viewBottomInWindowPx = 2400,
            windowHeightPx = 2400,
            imeBottomInsetPx = 2400,
            minFloorPx = 60f,
        )
        assertEquals(60f, extreme, 0.001f)
    }

    @Test
    fun pinchZoomAccumulatorUsesTermuxHysteresisAndClampsTo10To32Pt() {
        val acc = PinchZoomAccumulator()
        // Micro-jitter inside deadband does not change font size.
        assertNull(acc.onScale(1.03f, 15f))
        assertNull(acc.onScale(0.98f, 15f))

        // Crossing up threshold steps +1pt.
        assertEquals(16f, acc.onScale(1.12f, 15f))

        // Crossing down threshold steps -1pt.
        assertEquals(15f, acc.onScale(0.88f, 16f))

        // Clamped at bounds 10pt..32pt.
        assertNull(acc.onScale(0.5f, 10f))
        assertNull(acc.onScale(2.0f, 32f))
    }

    @Test
    fun fontSizeReflowChangesLineCountAndRecalculatesVirtualHyphensWithoutMutatingDocument() {
        val original = "İstasyonun karşısındaki küçük kırtasiyenin kepenkleri henüz açılmamıştı."
        val doc = TertapDocument.fromText(original)
        val measurer = FixedPxMeasurer()

        val smallConfig = ViewportLayoutConfig.forScreen(viewWidthPx = 900, density = 3f, fontSizePt = 11f)
        val layout = TertapDocumentLayout(smallConfig, SimpleGreedyLayoutProvider())
        layout.hyphenator = sampleTurkishHyphenator
        layout.hyphenationEnabled = true
        layout.rebuildAll(doc, measurer)
        val smallLines = layout.paragraphLayout(0).lines.size

        // Enlarge to 24pt -> must reflow into significantly more lines and dynamically hyphenate.
        layout.config = ViewportLayoutConfig.forScreen(viewWidthPx = 900, density = 3f, fontSizePt = 24f)
        layout.rebuildAll(doc, measurer)
        val largePara = layout.paragraphLayout(0)
        assertTrue(
            "Expected more lines at 24pt (${largePara.lines.size}) than at 11pt ($smallLines)",
            largePara.lines.size > smallLines,
        )
        assertTrue(
            "Expected at least one virtual hyphenated line at 24pt",
            largePara.lines.any { it.endsWithHyphen },
        )

        // CRITICAL: raw TertapDocument text must NEVER contain any injected hyphen!
        assertEquals(original, doc.text())
        assertFalse(doc.text().contains("-"))

        // Short document fits in a 1600px viewport -> maxScrollYPt MUST be strictly 0f!
        assertEquals(0f, layout.maxScrollYPt(1600f), 0.001f)
    }

    @Test
    fun alignmentAndFirstLineIndentPositionLinesCorrectly() {
        val doc = TertapDocument.fromText("Kısa satır")
        val measurer = FixedPxMeasurer()
        val cfg = ViewportLayoutConfig.forScreen(viewWidthPx = 900, density = 3f, fontSizePt = 15f)
        val layout = TertapDocumentLayout(cfg, SimpleGreedyLayoutProvider())

        // Indented left line starts at paddingLeft + firstLineIndent.
        layout.setParagraphFormats(listOf(ParagraphFormat(ParagraphAlign.LEFT, firstLineIndent = true)))
        layout.rebuildAll(doc, measurer)
        val indentedLine = layout.paragraphLayout(0).lines[0]
        assertEquals(cfg.paddingLeft + cfg.firstLineIndent, indentedLine.lineLeftX, 0.01f)

        // Centered line shifts rightward from paddingLeft.
        layout.setParagraphFormats(listOf(ParagraphFormat(ParagraphAlign.CENTER, firstLineIndent = false)))
        layout.rebuildAll(doc, measurer)
        val centeredLine = layout.paragraphLayout(0).lines[0]
        assertTrue(centeredLine.lineLeftX > cfg.paddingLeft + 50f)

        // Right-aligned line ends flush at viewportWidth - paddingRight.
        layout.setParagraphFormats(listOf(ParagraphFormat(ParagraphAlign.RIGHT, firstLineIndent = false)))
        layout.rebuildAll(doc, measurer)
        val rightLine = layout.paragraphLayout(0).lines[0]
        assertEquals(cfg.viewportWidth - cfg.paddingRight, rightLine.lineLeftX + rightLine.widthPt, 0.5f)
    }
}
