package com.tertap.core.editor

import com.tertap.core.document.RunStyle
import com.tertap.core.document.StyledParagraph
import com.tertap.core.document.StyledRun
import com.tertap.core.document.TertapDocument
import com.tertap.core.typography.TertapTypography
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class KnuthPlassLayoutTest {

    private class ProportionalMeasurer(
        private val charFactor: Float = 0.44f,
        private val spaceFactor: Float = 0.34f,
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
            val styleMult = if (style.bold) 1.08f else 1.0f
            var total = 0f
            for (i in start until end) {
                val c = text[i]
                total += when {
                    c == '\u00AD' -> 0f
                    c == ' ' || c == '\t' || c == '\u00A0' -> fontSizePt * spaceFactor
                    c == '.' || c == ',' || c == ';' || c == ':' || c == '\'' || c == '’' || c == 'i' || c == 'ı' || c == 'l' ->
                        fontSizePt * charFactor * 0.65f * styleMult
                    c == '-' -> fontSizePt * charFactor * 0.60f * styleMult
                    else -> fontSizePt * charFactor * styleMult
                }
            }
            return total
        }

        override fun lineMetrics(style: RunStyle, fontSizePt: Float): FontLineMetrics =
            FontLineMetrics(ascentPt = fontSizePt * 0.8f, descentPt = fontSizePt * 0.2f)
    }

    private val trHyphen = TurkishHyphenationEngine.defaultEngine()
    private val measurer = ProportionalMeasurer()

    private val longTurkishParagraph =
        "Bir kış sabahı erken saatte yola çıkıp eski taş sokaklarda uzun bir yürüyüş yaptım. " +
            "Hava serin ama gökyüzü tertemizdi; fırından yükselen sıcak ekmek kokusu her yana yayılıyordu. " +
            "Çantamdan defterimi çıkarıp küçük kahvenin cam kenarına oturdum ve yeni satırları yazmaya başladım. " +
            "Uzakta vapurun sesi duyulurken İstanbul'a yaptığımız o güzel sonbahar yolculuğunu ve " +
            "elektrik direklerinin altından geçip bileti kontrol ettiğimiz o sakin günü hatırladım."

    @Test
    fun justifiedTurkishParagraphStaysInside078To120BandWithLeftAlignedLastLineAndLayer5Hooks() {
        val config = ViewportLayoutConfig.forScreen(viewWidthPx = 1080, density = 3f, fontSizePt = 12f)
        val provider = KnuthPlassLayoutProvider()
        val doc = TertapDocument.fromText(longTurkishParagraph)
        val layout = TertapDocumentLayout(config, provider)
        layout.hyphenator = trHyphen
        layout.hyphenationEnabled = true
        layout.setParagraphFormats(listOf(ParagraphFormat(ParagraphAlign.JUSTIFY, firstLineIndent = false)))
        layout.rebuildAll(doc, measurer)

        val pl = layout.paragraphLayout(0)
        assertTrue("Expected multi-line justified paragraph, got ${pl.lines.size}", pl.lines.size >= 5)
        assertTrue(
            "Expected Pass 1 or Pass 2 convergence, got ${provider.lastPassUsed}",
            provider.lastPassUsed == KnuthPlassBreaker.PassUsed.PASS_1_TIGHT ||
                provider.lastPassUsed == KnuthPlassBreaker.PassUsed.PASS_2_HYPHENATED,
        )

        for (i in pl.lines.indices) {
            val line = pl.lines[i]
            val isLast = i == pl.lines.lastIndex
            assertEquals(config.contentWidth, line.targetWidth, 0.01f)
            assertTrue("naturalWidth must be positive", line.naturalWidth > 0f)
            if (isLast) {
                assertEquals("Last line must stay at natural 1.0x", 1.0f, line.actualSpaceScale, 0.001f)
                assertEquals(0f, line.adjustmentRatio, 0.001f)
                assertEquals(config.paddingLeft, line.lineLeftX, 0.01f)
            } else {
                assertTrue(
                    "Line $i space scale ${line.actualSpaceScale} must be in [0.78, 1.20]",
                    line.actualSpaceScale in 0.779f..1.201f,
                )
                assertTrue(line.spaceCount > 0)
            }
            // Layer 4 scope lock: NEVER touch wdth or letterSpacingEm!
            for (run in line.runs) {
                assertEquals(TertapTypography.DEFAULT_WDTH, run.wdth, 0.001f)
                assertEquals(0f, run.letterSpacingEm, 0.001f)
            }
        }
        // Raw document text must NEVER have '-' injected!
        assertEquals(longTurkishParagraph, doc.text())
        assertFalse(doc.text().contains("-"))
    }

    @Test
    fun tabFirstLineIndentShrinksOnlyLineZeroAndLoosenessAdjustsLineCount() {
        val config = A5PageMetrics.DEFAULT.toLayoutConfig()
        val provider = KnuthPlassLayoutProvider()
        val para = StyledParagraph.plain(longTurkishParagraph)

        // TAB first-line indent reduces ONLY line 0's targetWidth.
        val indented = provider.layoutParagraph(
            paragraph = para,
            paragraphIndex = 0,
            docStart = 0,
            topY = config.paddingTop,
            config = config,
            measurer = measurer,
            format = ParagraphFormat(ParagraphAlign.JUSTIFY, firstLineIndent = true),
            hyphenator = trHyphen,
            hyphenationEnabled = true,
            looseness = 0,
        )
        assertTrue(indented.lines.size >= 4)
        assertEquals(config.paddingLeft + config.firstLineIndent, indented.lines[0].lineLeftX, 0.01f)
        assertEquals(config.contentWidth - config.firstLineIndent, indented.lines[0].targetWidth, 0.01f)
        assertEquals(config.paddingLeft, indented.lines[1].lineLeftX, 0.01f)
        assertEquals(config.contentWidth, indented.lines[1].targetWidth, 0.01f)

        // Layer 7 hook: looseness = -1 and +1 on a longer novel paragraph adjust line count cleanly within [0.78, 1.20].
        val richNovelText = (
            "O gün biz bu dar yol ile eve gel, bir çay iç, az dur, son söz için not al; " +
                "her an bir iz kal, yaz gün, kış gün, hep yol al, az gül, çok sor, bir kez daha bak. "
            ).repeat(6) + "Son söz."
        val richPara = StyledParagraph.plain(richNovelText)
        val base = provider.layoutParagraph(
            paragraph = richPara,
            paragraphIndex = 0,
            docStart = 0,
            topY = 0f,
            config = config,
            measurer = measurer,
            format = ParagraphFormat(ParagraphAlign.JUSTIFY, firstLineIndent = false),
            hyphenator = trHyphen,
            hyphenationEnabled = true,
            looseness = 0,
        )
        val tighter = provider.layoutParagraph(
            paragraph = richPara,
            paragraphIndex = 0,
            docStart = 0,
            topY = 0f,
            config = config,
            measurer = measurer,
            format = ParagraphFormat(ParagraphAlign.JUSTIFY, firstLineIndent = false),
            hyphenator = trHyphen,
            hyphenationEnabled = true,
            looseness = -1,
        )
        val looser = provider.layoutParagraph(
            paragraph = richPara,
            paragraphIndex = 0,
            docStart = 0,
            topY = 0f,
            config = config,
            measurer = measurer,
            format = ParagraphFormat(ParagraphAlign.JUSTIFY, firstLineIndent = false),
            hyphenator = trHyphen,
            hyphenationEnabled = true,
            looseness = +1,
        )
        assertTrue(
            "looseness = -1 (${tighter.lines.size}) should be <= base (${base.lines.size})",
            tighter.lines.size <= base.lines.size,
        )
        assertTrue(
            "looseness = +1 (${looser.lines.size}) should be >= base (${base.lines.size})",
            looser.lines.size >= base.lines.size,
        )
        assertTrue(
            "looseness -1 and +1 must produce distinct line counts (${tighter.lines.size} vs ${looser.lines.size})",
            looser.lines.size > tighter.lines.size,
        )
    }

    @Test
    fun headingsNonJustifyAlignmentsAndTerminalMonospaceKeepNatural10xSpacing() {
        val provider = KnuthPlassLayoutProvider()
        val bodyPara = StyledParagraph.plain(longTurkishParagraph)
        val headingPara = StyledParagraph.plain("# Birinci Bölüm Uzun Başlık Metni Burada Devam Ediyor")

        // 1) Heading (# BLM) always keeps 1.0x spacing even if format is JUSTIFY.
        val bookCfg = ViewportLayoutConfig.forScreen(viewWidthPx = 900, density = 3f, fontSizePt = 15f, monospaceMode = false)
        val hLayout = provider.layoutParagraph(
            headingPara, 0, 0, 0f, bookCfg, measurer,
            ParagraphFormat(ParagraphAlign.JUSTIFY), trHyphen, true,
        )
        for (line in hLayout.lines) {
            assertEquals(1.0f, line.actualSpaceScale, 0.001f)
            assertEquals(0f, line.adjustmentRatio, 0.001f)
        }

        // 2) LEFT, CENTER, RIGHT always keep 1.0x spacing.
        for (align in listOf(ParagraphAlign.LEFT, ParagraphAlign.CENTER, ParagraphAlign.RIGHT)) {
            val pl = provider.layoutParagraph(
                bodyPara, 0, 0, 0f, bookCfg, measurer,
                ParagraphFormat(align), trHyphen, true,
            )
            for (line in pl.lines) {
                assertEquals("Align $align must keep 1.0x", 1.0f, line.actualSpaceScale, 0.001f)
            }
        }

        // 3) font terminal (monospaceMode = true) ALWAYS keeps 1.0x spacing even under JUSTIFY.
        val termCfg = ViewportLayoutConfig.forScreen(viewWidthPx = 900, density = 3f, fontSizePt = 15f, monospaceMode = true)
        val tLayout = provider.layoutParagraph(
            bodyPara, 0, 0, 0f, termCfg, measurer,
            ParagraphFormat(ParagraphAlign.JUSTIFY), trHyphen, true,
        )
        for (line in tLayout.lines) {
            assertEquals(1.0f, line.actualSpaceScale, 0.001f)
            assertEquals(0f, line.adjustmentRatio, 0.001f)
        }
    }

    @Test
    fun emergencyFallbackNeverCrashesOrOverflowsAndProtectsUax14PunctuationAndSpecialChars() {
        val provider = KnuthPlassLayoutProvider()

        // 1) Very narrow column at 32pt + unbreakable long URL -> zero crash, zero overflow, needsMicroTypography = true!
        val tinyCfg = ViewportLayoutConfig.forScreen(viewWidthPx = 420, density = 2f, fontSizePt = 32f)
        val urlText = "Bağlantı: https://tertap.example.com/cokuzunbolunemezbaglantiyolu1234567890 bitti."
        val urlPara = StyledParagraph.plain(urlText)
        val urlLayout = provider.layoutParagraph(
            urlPara, 0, 0, 0f, tinyCfg, measurer,
            ParagraphFormat(ParagraphAlign.JUSTIFY), trHyphen, true,
        )
        assertTrue(urlLayout.lines.size >= 3)
        assertEquals(KnuthPlassBreaker.PassUsed.PASS_3_EMERGENCY, provider.lastPassUsed)
        assertTrue(urlLayout.lines.any { it.needsMicroTypography })
        for (line in urlLayout.lines) {
            assertTrue(
                "Line width (${line.widthPt}) must not overflow contentWidth (${tinyCfg.contentWidth})",
                line.widthPt <= tinyCfg.contentWidth + tinyCfg.bodyFontSize,
            )
        }

        // 2) UAX #14 punctuation & Turkish dialogue dash protection.
        val punctText = "— Merhaba, dedi. « Gerçekten mi ? » (Evet !) “Güzel…”"
        val narrowCfg = ViewportLayoutConfig.forScreen(viewWidthPx = 420, density = 3f, fontSizePt = 14f)
        val punctLayout = provider.layoutParagraph(
            StyledParagraph.plain(punctText), 0, 0, 0f, narrowCfg, measurer,
            ParagraphFormat(ParagraphAlign.JUSTIFY), trHyphen, true,
        )
        for (line in punctLayout.lines) {
            val slice = punctText.substring(line.startInParagraph, line.endInParagraph).trim()
            if (slice.isEmpty()) continue
            val first = slice.first()
            val last = slice.last()
            assertFalse("Closing punct '$first' dropped to start of line: '$slice'", first in ".,;:!?…”)]»")
            assertFalse("Opening punct '$last' stranded at end of line: '$slice'", last in "“\"([«")
            assertFalse("Dialogue dash stranded alone at end of line: '$slice'", slice.endsWith("—") || slice == "—")
        }

        // 3) NBSP (\u00A0) & NBHYPHEN (\u2011) never split; SHY (\u00AD) breaks with virtual hyphen only when chosen.
        val specialText = "Büyük bir adım 10\u00A0kg siyah\u2011beyaz ve otomo\u00ADbil yolda ilerliyordu."
        val spDoc = TertapDocument.fromText(specialText)
        val spCfg = ViewportLayoutConfig.forScreen(viewWidthPx = 500, density = 3f, fontSizePt = 16f)
        val spLayout = TertapDocumentLayout(spCfg, provider)
        spLayout.hyphenator = trHyphen
        spLayout.hyphenationEnabled = true
        spLayout.rebuildAll(spDoc, measurer)
        val spLines = spLayout.paragraphLayout(0).lines
        for (line in spLines) {
            val s = specialText.substring(line.startInParagraph, line.endInParagraph)
            assertFalse("NBSP split across lines: '$s'", s.endsWith("10") || s.startsWith("\u00A0kg"))
            assertFalse("NBHYPHEN split across lines: '$s'", s.endsWith("siyah\u2011") || s.startsWith("beyaz"))
        }
        assertEquals(specialText, spDoc.text())
    }

    @Test
    fun variableSpacingHitTestTrailingSpaceCaretAndMixedStyleIntraWordHyphenation() {
        val provider = KnuthPlassLayoutProvider()
        val cfg = ViewportLayoutConfig.forScreen(viewWidthPx = 760, density = 3f, fontSizePt = 15f)

        // Justified paragraph where non-final lines have variable actualSpaceScale != 1.0f.
        val doc = TertapDocument.fromText(longTurkishParagraph)
        val layout = TertapDocumentLayout(cfg, provider)
        layout.hyphenator = trHyphen
        layout.hyphenationEnabled = true
        layout.setParagraphFormats(listOf(ParagraphFormat(ParagraphAlign.JUSTIFY)))
        layout.rebuildAll(doc, measurer)

        val pl = layout.paragraphLayout(0)
        val rightEdge = cfg.paddingLeft + cfg.contentWidth
        val geom = CursorGeometry()

        // Verify EVERY character offset on justified lines stays within [paddingLeft, rightEdge]
        // (including trailing break space!) and round-trips through hitTest accurately.
        val testedLine = pl.lines.first { !it.endsWithHyphen && it.spaceCount > 0 && it.lineIndexInParagraph < pl.lines.lastIndex }
        val midY = (testedLine.topYPt + testedLine.bottomYPt) * 0.5f

        for (offset in testedLine.docStart until testedLine.docEnd) {
            layout.computeCursorGeometry(doc, offset, measurer, geom)
            assertTrue(
                "Caret at offset $offset (${geom.xPt}) must not overflow rightEdge ($rightEdge)",
                geom.xPt <= rightEdge + 0.5f,
            )
            // Only test interior character positions (not the collapsed 0-width trailing break space).
            val local = offset - pl.docStart
            if (local < testedLine.endInParagraph - 1) {
                val hit = layout.hitTest(doc, geom.xPt + 0.5f, midY, measurer)
                assertEquals("Hit-test mismatch at offset $offset on scaled-space line", offset, hit)
            }
        }

        // Intra-word mixed style (*Tertap*'tan): treated as ONE logical word and hyphenated cleanly!
        val mixedPara = StyledParagraph.of(
            listOf(
                StyledRun("Çok uzun bir cümle ile birlikte ", RunStyle.NORMAL),
                StyledRun("Tertap", RunStyle.ITALIC),
                StyledRun("'tan", RunStyle.NORMAL),
                StyledRun(" gelen güzel haberler devam ediyordu.", RunStyle.NORMAL),
            ),
        )
        val mixedDoc = TertapDocument(listOf(mixedPara))
        val mixedCfg = ViewportLayoutConfig.forScreen(viewWidthPx = 640, density = 3f, fontSizePt = 16f)
        val mixedLayout = TertapDocumentLayout(mixedCfg, provider)
        mixedLayout.hyphenator = trHyphen
        mixedLayout.hyphenationEnabled = true
        mixedLayout.rebuildAll(mixedDoc, measurer)

        val allRuns = mixedLayout.paragraphLayout(0).lines.flatMap { it.runs }
        val italicText = allRuns.filter { it.style == RunStyle.ITALIC }
            .joinToString("") { mixedPara.text.substring(it.startInParagraph, it.endInParagraph) }
        assertEquals("Tertap", italicText)
        assertFalse("Virtual hyphens must never mutate document text", mixedDoc.text().contains("-"))
    }

    @Test
    fun multiWidthLiveReflowAndA5CompatibilityAreConsistent() {
        val provider = KnuthPlassLayoutProvider()
        val doc = TertapDocument.fromText(longTurkishParagraph)

        // Live Termux widths at 12pt, 15pt, 24pt.
        val counts = listOf(12f, 15f, 24f).map { pt ->
            val cfg = ViewportLayoutConfig.forScreen(viewWidthPx = 960, density = 3f, fontSizePt = pt)
            val layout = TertapDocumentLayout(cfg, provider)
            layout.hyphenator = trHyphen
            layout.hyphenationEnabled = true
            layout.rebuildAll(doc, measurer)
            layout.paragraphLayout(0).lines.size
        }
        assertTrue("Lines must grow with font size (12pt=${counts[0]}, 15pt=${counts[1]}, 24pt=${counts[2]})",
            counts[0] < counts[1] && counts[1] < counts[2])

        // Fixed A5 print width (311.5pt) using the EXACT same KnuthPlassLayoutProvider!
        val a5BookPara = TertapDocument.fromText(
            "Bir kış sabahı erken saatte yola çıkıp eski taş sokaklarda uzun bir yürüyüş yaptım. " +
                "Hava serin ama gökyüzü tertemizdi; fırından yükselen sıcak ekmek kokusu her yana yayılıyordu. " +
                "Çantamdan defterimi çıkarıp küçük kahvenin cam kenarına oturdum ve yeni satırları yazmaya başladım. " +
                "Deniz kenarında esen rüzgâr eski defterin sayfalarını usulca çeviriyor, martı sesleri şehrin " +
                "gürültüsüne karışıyordu. O gün masada bıraktığımız notlar hâlâ aklımda duruyor ve her satır " +
                "bana yeni bir öykünün kapısını aralıyor.",
        )
        val a5Cfg = A5PageMetrics.DEFAULT.toLayoutConfig()
        val a5Layout = TertapDocumentLayout(a5Cfg, provider)
        a5Layout.hyphenator = trHyphen
        a5Layout.hyphenationEnabled = true
        a5Layout.setParagraphFormats(listOf(ParagraphFormat(ParagraphAlign.JUSTIFY)))
        a5Layout.rebuildAll(a5BookPara, measurer)
        val a5Para = a5Layout.paragraphLayout(0)
        assertTrue(a5Para.lines.size >= 5)
        for (i in 0 until a5Para.lines.lastIndex) {
            val line = a5Para.lines[i]
            assertTrue(
                "A5 justified line $i scale ${line.actualSpaceScale} must be in [0.78, 1.20] or flagged for Layer 5",
                line.actualSpaceScale in 0.779f..1.201f || line.needsMicroTypography,
            )
            assertEquals(a5Cfg.contentWidth, line.targetWidth, 0.01f)
        }
        val scalesStr = a5Para.lines.joinToString(", ") {
            "L${it.lineIndexInParagraph}=${"%.3f".format(it.actualSpaceScale)}(micro=${it.needsMicroTypography})"
        }
        assertTrue(
            "Expected A5 lines in [0.78, 1.20] (pass=${provider.lastPassUsed}): $scalesStr",
            a5Para.lines.dropLast(1).all { it.actualSpaceScale in 0.779f..1.201f || it.needsMicroTypography } &&
                a5Para.lines.dropLast(1).count { it.actualSpaceScale in 0.779f..1.201f } >= (a5Para.lines.size - 1) / 2,
        )
        assertEquals(1.0f, a5Para.lines.last().actualSpaceScale, 0.001f)
    }
}
