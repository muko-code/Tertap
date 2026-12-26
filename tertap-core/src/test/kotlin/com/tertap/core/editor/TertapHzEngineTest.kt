package com.tertap.core.editor

import com.tertap.core.document.RunStyle
import com.tertap.core.document.StyledParagraph
import com.tertap.core.document.TertapDocument
import com.tertap.core.typography.TertapTypography
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class TertapHzEngineTest {

    /**
     * Deterministic `wdth`-proportional measurer simulating Roboto Serif's OpenType `wdth` axis:
     * non-space glyphs scale linearly by `wdth / 100f`, while inter-word spaces remain at base width.
     */
    private class WdthProportionalMeasurer(
        private val charFactor: Float = 0.44f,
        private val spaceFactor: Float = 0.34f,
    ) : TextMeasurer {
        var non100MeasureCalls: Int = 0
            private set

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
            if (wdth != TertapTypography.DEFAULT_WDTH) non100MeasureCalls++
            val wdthScale = wdth / 100f
            val styleMult = if (style.bold) 1.08f else 1.0f
            var total = 0f
            for (i in start until end) {
                val c = text[i]
                total += when {
                    c == '\u00AD' -> 0f
                    c == ' ' || c == '\t' || c == '\u00A0' -> fontSizePt * spaceFactor
                    c == '.' || c == ',' || c == ';' || c == ':' || c == '\'' || c == '’' ||
                        c == 'i' || c == 'ı' || c == 'l' ->
                        fontSizePt * charFactor * 0.65f * styleMult * wdthScale
                    c == '-' -> fontSizePt * charFactor * 0.60f * styleMult * wdthScale
                    else -> fontSizePt * charFactor * styleMult * wdthScale
                }
            }
            return total
        }

        override fun lineMetrics(style: RunStyle, fontSizePt: Float): FontLineMetrics =
            FontLineMetrics(ascentPt = fontSizePt * 0.8f, descentPt = fontSizePt * 0.2f)
    }

    private val trHyphen = TurkishHyphenationEngine.defaultEngine()

    private val sampleTurkishParagraph =
        "Bir kış sabahı erken saatte yola çıkıp eski taş sokaklarda uzun bir yürüyüş yaptım. " +
            "Hava serin ama gökyüzü tertemizdi; fırından yükselen sıcak ekmek kokusu her yana yayılıyordu. " +
            "Çantamdan defterimi çıkarıp küçük kahvenin cam kenarına oturdum ve yeni satırları yazmaya başladım. " +
            "Uzakta vapurun sesi duyulurken İstanbul'a yaptığımız o güzel sonbahar yolculuğunu ve " +
            "elektrik direklerinin altından geçip bileti kontrol ettiğimiz o sakin günü hatırladım."

    @Test
    fun poolStepsCover97To103InHalfUnitStepsAndSnapWdthClampsCleanly() {
        assertEquals(13, TertapHzEngine.POOL_STEPS.size)
        assertEquals(97.0f, TertapHzEngine.POOL_STEPS.first(), 0.0001f)
        assertEquals(103.0f, TertapHzEngine.POOL_STEPS.last(), 0.0001f)
        for (i in 1 until TertapHzEngine.POOL_STEPS.size) {
            assertEquals(0.5f, TertapHzEngine.POOL_STEPS[i] - TertapHzEngine.POOL_STEPS[i - 1], 0.0001f)
        }

        assertEquals(97.0f, TertapHzEngine.snapWdth(80.0f), 0.0001f)
        assertEquals(103.0f, TertapHzEngine.snapWdth(125.0f), 0.0001f)
        assertEquals(100.0f, TertapHzEngine.snapWdth(Float.NaN), 0.0001f)
        assertEquals(100.0f, TertapHzEngine.snapWdth(Float.POSITIVE_INFINITY), 0.0001f)
        assertEquals(101.5f, TertapHzEngine.snapWdth(101.3f), 0.0001f)
        assertEquals(98.5f, TertapHzEngine.snapWdth(98.7f), 0.0001f)
    }

    @Test
    fun solveLineCoBalancesWdthAndWordSpacingAndRespectsHardCeilingSafetyValve() {
        // 1) Moderate expansion need: both wdth (>100) and spaceScale (>1.0) share the load!
        val stretch = TertapHzEngine.solveLine(
            targetWidth = 300f,
            naturalTextWidthAt100 = 260f,
            totalGlueWidth = 30f, // total natural = 290, delta = +10px
        ) { w -> 260f * (w / 100f) }

        assertTrue("Expected wdth > 100 on stretched line, got ${stretch.wdth}", stretch.wdth > 100.0f)
        assertTrue("Expected wdth <= 103.0, got ${stretch.wdth}", stretch.wdth <= 103.0f)
        assertEquals(0f, (stretch.wdth * 2f) % 1f, 0.0001f)
        assertTrue(
            "Expected co-balanced spaceScale > 1.0 & <= 1.20, got ${stretch.spaceScale}",
            stretch.spaceScale > 1.0f && stretch.spaceScale <= 1.201f,
        )
        // Pixel-exact right-edge sum: measuredTextWidth + totalGlueWidth * spaceScale == targetWidth.
        assertEquals(300f, stretch.measuredTextWidth + 30f * stretch.spaceScale, 0.05f)

        // 2) Moderate compression need: both wdth (<100) and spaceScale (<1.0) share the load!
        val shrink = TertapHzEngine.solveLine(
            targetWidth = 285f,
            naturalTextWidthAt100 = 262f,
            totalGlueWidth = 30f, // total natural = 292, delta = -7px
        ) { w -> 262f * (w / 100f) }

        assertTrue("Expected wdth < 100 on compressed line, got ${shrink.wdth}", shrink.wdth < 100.0f)
        assertTrue("Expected wdth >= 97.0, got ${shrink.wdth}", shrink.wdth >= 97.0f)
        assertEquals(0f, (shrink.wdth * 2f) % 1f, 0.0001f)
        assertTrue(
            "Expected co-balanced spaceScale in [0.90, 1.0), got ${shrink.spaceScale}",
            shrink.spaceScale in 0.899f..0.999f,
        )
        assertEquals(285f, shrink.measuredTextWidth + 30f * shrink.spaceScale, 0.05f)

        // 3) Safety valve on impossible loose line: wdth caps at 103.0 and spaces absorb remainder!
        val impossible = TertapHzEngine.solveLine(
            targetWidth = 340f,
            naturalTextWidthAt100 = 200f,
            totalGlueWidth = 30f, // delta = +110px (impossible within 103% + 1.20x)
        ) { w -> 200f * (w / 100f) }

        assertEquals(103.0f, impossible.wdth, 0.0001f)
        assertTrue("Space scale must absorb residual slack (>1.20)", impossible.spaceScale > 1.20f)
        assertEquals(340f, impossible.measuredTextWidth + 30f * impossible.spaceScale, 0.05f)
    }

    @Test
    fun justifiedParagraphUsesCoBalancedWdthWithFlushRightEdgeAndSafeNarrowEmergency() {
        val measurer = WdthProportionalMeasurer()
        val config = ViewportLayoutConfig.forScreen(
            viewWidthPx = 900,
            density = 3f,
            fontSizePt = 15f,
            monospaceMode = false,
            microTypographyEnabled = true,
        )
        val doc = TertapDocument.fromText(sampleTurkishParagraph)
        val layout = TertapDocumentLayout(config, KnuthPlassLayoutProvider())
        layout.hyphenator = trHyphen
        layout.hyphenationEnabled = true
        layout.setParagraphFormats(listOf(ParagraphFormat(ParagraphAlign.JUSTIFY, firstLineIndent = false)))
        layout.rebuildAll(doc, measurer)

        val pl = layout.paragraphLayout(0)
        assertTrue("Expected multi-line justified paragraph", pl.lines.size >= 4)

        var flexedLines = 0
        for (i in pl.lines.indices) {
            val line = pl.lines[i]
            val isLast = i == pl.lines.lastIndex
            // Every line's wdth must be a valid 0.5 step within 97.0..103.0.
            assertTrue(
                "Line $i wdth=${line.lineWdth} out of [97.0, 103.0]",
                line.lineWdth in 97.0f..103.0f,
            )
            assertEquals(0f, (line.lineWdth * 2f) % 1f, 0.0001f)
            for (run in line.runs) {
                assertEquals(line.lineWdth, run.wdth, 0.0001f)
                assertEquals(0f, run.letterSpacingEm, 0.0001f)
            }
            if (isLast) {
                assertEquals("Last line must stay at wdth=100.0", 100.0f, line.lineWdth, 0.0001f)
                assertEquals("Last line must keep 1.0x spaces", 1.0f, line.actualSpaceScale, 0.001f)
            } else if (line.spaceCount > 0) {
                if (line.lineWdth != 100.0f) flexedLines++
                // Crisp flush right edge (including Layer 6 optical margin protrusion when active)!
                assertEquals(
                    "Justified line $i width must match effectiveTargetWidth",
                    line.effectiveTargetWidth,
                    line.widthPt,
                    0.75f,
                )
            }
        }
        assertTrue("Expected at least one justified line to flex wdth != 100.0", flexedLines > 0)
        assertTrue("Expected real wdth re-measurements to be invoked", measurer.non100MeasureCalls > 0)

        // Extreme narrow 32pt + unbreakable long word safety check: NEVER exceeds 97..103 and NEVER overflows!
        val narrowConfig = ViewportLayoutConfig.forScreen(
            viewWidthPx = 420,
            density = 3f,
            fontSizePt = 32f,
            monospaceMode = false,
            microTypographyEnabled = true,
        )
        val hardDoc = TertapDocument.fromText(
            "Kısa sözcükler https://ornek.tertap.org/cok-uzun-bolunemez-baglanti-dizisi devam eder.",
        )
        val hardLayout = TertapDocumentLayout(narrowConfig, KnuthPlassLayoutProvider())
        hardLayout.hyphenator = trHyphen
        hardLayout.setParagraphFormats(listOf(ParagraphFormat(ParagraphAlign.JUSTIFY, false)))
        hardLayout.rebuildAll(hardDoc, measurer)

        for (line in hardLayout.paragraphLayout(0).lines) {
            assertTrue("Emergency wdth ${line.lineWdth} must stay in [97.0, 103.0]", line.lineWdth in 97.0f..103.0f)
            assertTrue(
                "Emergency line width ${line.widthPt} must not overflow effectiveTargetWidth ${line.effectiveTargetWidth}",
                line.widthPt <= line.effectiveTargetWidth + 1.0f,
            )
        }
    }

    @Test
    fun exclusionGuardsKeepWdthFixedAt100ForLastLineHeadingsSingleWordTerminalNonJustifyAndDisabled() {
        val measurer = WdthProportionalMeasurer()
        val baseEnabledConfig = ViewportLayoutConfig.forScreen(
            viewWidthPx = 900,
            density = 3f,
            fontSizePt = 15f,
            monospaceMode = false,
            microTypographyEnabled = true,
        )

        // 1) Headings (# and ##), single-word lines, and multi-line paragraph last line.
        val doc = TertapDocument.fromText(
            "# Birinci Bölüm Başlığı Çok Uzun Bir Başlık Satırı\n" +
                "## İkinci Alt Başlık Satırı Da Oldukça Uzun Yazıldı\n" +
                "Tekkelime\n" +
                sampleTurkishParagraph,
        )
        val layout = TertapDocumentLayout(baseEnabledConfig, KnuthPlassLayoutProvider())
        layout.hyphenator = trHyphen
        layout.setParagraphFormats(
            listOf(
                ParagraphFormat(ParagraphAlign.JUSTIFY, false),
                ParagraphFormat(ParagraphAlign.JUSTIFY, false),
                ParagraphFormat(ParagraphAlign.JUSTIFY, false),
                ParagraphFormat(ParagraphAlign.JUSTIFY, false),
            ),
        )
        layout.rebuildAll(doc, measurer)

        // Heading # and ##: EVERY line stays at wdth = 100.0
        for (hIdx in 0..1) {
            for (line in layout.paragraphLayout(hIdx).lines) {
                assertEquals("Heading $hIdx must stay at wdth=100.0", 100.0f, line.lineWdth, 0.0001f)
                line.runs.forEach { assertEquals(100.0f, it.wdth, 0.0001f) }
            }
        }
        // Single-word paragraph: wdth = 100.0
        for (line in layout.paragraphLayout(2).lines) {
            assertEquals(100.0f, line.lineWdth, 0.0001f)
        }
        // Last line of body paragraph: wdth = 100.0
        val bodyLines = layout.paragraphLayout(3).lines
        assertEquals(100.0f, bodyLines.last().lineWdth, 0.0001f)

        // 2) Monospace / terminal mode (`yazı sade`): EVERY line stays at wdth = 100.0
        val terminalConfig = ViewportLayoutConfig.forScreen(
            viewWidthPx = 900,
            density = 3f,
            fontSizePt = 15f,
            monospaceMode = true,
            microTypographyEnabled = true, // even if mistakenly set true, monospace forces 100.0
        )
        val terminalLayout = TertapDocumentLayout(terminalConfig, KnuthPlassLayoutProvider())
        terminalLayout.hyphenator = trHyphen
        terminalLayout.setParagraphFormats(listOf(ParagraphFormat(ParagraphAlign.JUSTIFY, false)))
        terminalLayout.rebuildAll(TertapDocument.fromText(sampleTurkishParagraph), measurer)
        for (line in terminalLayout.paragraphLayout(0).lines) {
            assertEquals("Terminal mode must keep wdth=100.0", 100.0f, line.lineWdth, 0.0001f)
            line.runs.forEach { assertEquals(100.0f, it.wdth, 0.0001f) }
        }

        // 3) Non-JUSTIFY alignments (LEFT, CENTER, RIGHT): EVERY line stays at wdth = 100.0
        for (align in listOf(ParagraphAlign.LEFT, ParagraphAlign.CENTER, ParagraphAlign.RIGHT)) {
            val alignLayout = TertapDocumentLayout(baseEnabledConfig, KnuthPlassLayoutProvider())
            alignLayout.hyphenator = trHyphen
            alignLayout.setParagraphFormats(listOf(ParagraphFormat(align, false)))
            alignLayout.rebuildAll(TertapDocument.fromText(sampleTurkishParagraph), measurer)
            for (line in alignLayout.paragraphLayout(0).lines) {
                assertEquals("Align $align must keep wdth=100.0", 100.0f, line.lineWdth, 0.0001f)
                line.runs.forEach { assertEquals(100.0f, it.wdth, 0.0001f) }
            }
        }

        // 4) microTypographyEnabled = false: matches Layer 4 strictly with wdth = 100.0 and zero non-100 calls.
        val disabledMeasurer = WdthProportionalMeasurer()
        val disabledConfig = ViewportLayoutConfig.forScreen(
            viewWidthPx = 900,
            density = 3f,
            fontSizePt = 15f,
            monospaceMode = false,
            microTypographyEnabled = false,
        )
        val disabledLayout = TertapDocumentLayout(disabledConfig, KnuthPlassLayoutProvider())
        disabledLayout.hyphenator = trHyphen
        disabledLayout.setParagraphFormats(listOf(ParagraphFormat(ParagraphAlign.JUSTIFY, false)))
        disabledLayout.rebuildAll(TertapDocument.fromText(sampleTurkishParagraph), disabledMeasurer)
        assertEquals(0, disabledMeasurer.non100MeasureCalls)
        for (line in disabledLayout.paragraphLayout(0).lines) {
            assertEquals(100.0f, line.lineWdth, 0.0001f)
            line.runs.forEach { assertEquals(100.0f, it.wdth, 0.0001f) }
        }
    }

    @Test
    fun caretAndHitTestMatchExactWdthCoordinatesOnFlexedAndHyphenatedLines() {
        val measurer = WdthProportionalMeasurer()
        val config = ViewportLayoutConfig.forScreen(
            viewWidthPx = 860,
            density = 3f,
            fontSizePt = 15f,
            monospaceMode = false,
            microTypographyEnabled = true,
        )
        val doc = TertapDocument.fromText(sampleTurkishParagraph)
        val layout = TertapDocumentLayout(config, KnuthPlassLayoutProvider())
        layout.hyphenator = trHyphen
        layout.hyphenationEnabled = true
        layout.setParagraphFormats(listOf(ParagraphFormat(ParagraphAlign.JUSTIFY, false)))
        layout.rebuildAll(doc, measurer)

        val pl = layout.paragraphLayout(0)
        val flexedLine = pl.lines.firstOrNull { it.lineWdth != 100.0f }
        assertTrue("Expected a line with lineWdth != 100.0f", flexedLine != null)
        val line = flexedLine!!
        val probeY = line.topYPt + line.heightPt * 0.5f

        val geom = CursorGeometry()
        val paraText = doc.paragraph(0).text
        var prevX = -1f
        // Check every non-trailing-space character offset on this flexed line:
        // caret X must increase monotonically using run.wdth and hitTest(caretX, probeY) must return that exact offset!
        val lastVisibleEnd = line.runs.lastOrNull { it.widthPt > 0f }?.docEnd ?: line.docEnd
        for (off in line.docStart..lastVisibleEnd) {
            layout.computeCursorGeometry(doc, off, measurer, geom)
            assertEquals(line.topYPt, geom.topYPt, 0.01f)
            assertTrue("Caret X must advance monotonically at offset $off", geom.xPt >= prevX - 0.01f)
            val hit = layout.hitTest(doc, geom.xPt, probeY, measurer)
            assertEquals(
                "Hit-test mismatch at offset $off on lineWdth=${line.lineWdth} (x=${geom.xPt})",
                off,
                hit,
            )
            // Also verify direct measurement against run.wdth for interior run positions.
            val owningRun = line.runs.firstOrNull { it.widthPt > 0f && off >= it.docStart && off <= it.docEnd }
            if (owningRun != null && !(owningRun.endInParagraph - owningRun.startInParagraph == 1 && paraText[owningRun.startInParagraph] == ' ')) {
                val expectedX = owningRun.xPt + measurer.measureText(
                    paraText,
                    owningRun.startInParagraph,
                    off - pl.docStart,
                    owningRun.style,
                    owningRun.fontSizePt,
                    wdth = line.lineWdth,
                    letterSpacingEm = 0f,
                )
                assertEquals(expectedX, geom.xPt, 0.05f)
            }
            prevX = geom.xPt
        }

        // If any flexed line ends with a virtual hyphen, its hyphenX + measured hyphen width at lineWdth must sit at right edge.
        val hyphenFlexed = pl.lines.firstOrNull { it.endsWithHyphen && it.lineWdth != 100.0f }
        if (hyphenFlexed != null) {
            val dashW = measurer.measureText(
                "-",
                0,
                1,
                hyphenFlexed.hyphenStyle,
                hyphenFlexed.hyphenFontSize,
                wdth = hyphenFlexed.lineWdth,
                letterSpacingEm = 0f,
            )
            val rightEdge = hyphenFlexed.lineLeftX + hyphenFlexed.effectiveTargetWidth
            assertTrue(
                "Virtual hyphen must align flush to right edge + protrusion (got ${hyphenFlexed.hyphenX + dashW} vs $rightEdge)",
                abs((hyphenFlexed.hyphenX + dashW) - rightEdge) <= 0.75f,
            )
        }
    }
}
