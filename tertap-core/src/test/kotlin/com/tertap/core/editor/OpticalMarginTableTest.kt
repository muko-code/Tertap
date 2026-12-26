package com.tertap.core.editor

import com.tertap.core.document.RunStyle
import com.tertap.core.document.StyledParagraph
import com.tertap.core.document.TertapDocument
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class OpticalMarginTableTest {

    private class FixedGlyphMeasurer(
        private val glyphW: Float = 10f,
        private val spaceW: Float = 6f,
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
            val wdthScale = wdth / 100f
            var sum = 0f
            for (i in start until end) {
                val c = text[i]
                sum += when {
                    c == '\u00AD' -> 0f
                    c == ' ' || c == '\t' || c == '\u00A0' -> spaceW
                    else -> glyphW * wdthScale
                }
            }
            return sum
        }

        override fun lineMetrics(style: RunStyle, fontSizePt: Float): FontLineMetrics =
            FontLineMetrics(ascentPt = fontSizePt * 0.8f, descentPt = fontSizePt * 0.2f)
    }

    private val measurer = FixedGlyphMeasurer(glyphW = 10f, spaceW = 6f)

    @Test
    fun calibratedRightAndLeftFactorsMatchSpec() {
        // Right factors
        assertEquals(0.65f, OpticalMarginTable.rightFactor('-'), 0.0001f)
        assertEquals(0.60f, OpticalMarginTable.rightFactor('.'), 0.0001f)
        assertEquals(0.60f, OpticalMarginTable.rightFactor(','), 0.0001f)
        for (c in charArrayOf('”', '’', '»', '"', '\'')) {
            assertEquals(0.45f, OpticalMarginTable.rightFactor(c), 0.0001f)
        }
        assertEquals(0.30f, OpticalMarginTable.rightFactor(':'), 0.0001f)
        assertEquals(0.30f, OpticalMarginTable.rightFactor(';'), 0.0001f)
        for (c in charArrayOf('—', '–', '…')) {
            assertEquals(0.25f, OpticalMarginTable.rightFactor(c), 0.0001f)
        }
        assertEquals(0f, OpticalMarginTable.rightFactor('a'), 0.0001f)

        // Left factors
        for (c in charArrayOf('“', '‘', '«', '"', '\'')) {
            assertEquals(0.45f, OpticalMarginTable.leftFactor(c), 0.0001f)
        }
        for (c in charArrayOf('—', '–', '-')) {
            assertEquals(0.25f, OpticalMarginTable.leftFactor(c), 0.0001f)
        }
        assertEquals(0f, OpticalMarginTable.leftFactor('A'), 0.0001f)
    }

    @Test
    fun skipsLeadingTrailingSpacesAndNeverDoubleCountsVirtualHyphen() {
        // Leading spaces/tabs skipped -> detects opening quote '“' (10 * 0.45 = 4.5).
        val left = OpticalMarginTable.computeLeftProtrusion(
            text = " \t “Merhaba dünya.”  \t",
            lineStart = 0,
            lineEnd = 21,
            align = ParagraphAlign.JUSTIFY,
            headingLevel = 0,
            opticalMarginEnabled = true,
            monospaceMode = false,
            paddingLeft = 36f,
            fontSize = 15f,
            measurer = measurer,
            styleAt = { RunStyle.NORMAL },
        )
        assertEquals(4.5f, left, 0.001f)

        // Trailing spaces/tabs skipped -> detects closing quote '”' (10 * 0.45 = 4.5).
        val right = OpticalMarginTable.computeRightProtrusion(
            text = "Merhaba dünya.”  \t",
            lineStart = 0,
            lineEnd = 18,
            align = ParagraphAlign.JUSTIFY,
            isJustifiedLine = true,
            endsWithVirtualHyphen = false,
            hyphenStyle = RunStyle.NORMAL,
            headingLevel = 0,
            opticalMarginEnabled = true,
            monospaceMode = false,
            paddingRight = 36f,
            fontSize = 15f,
            measurer = measurer,
            styleAt = { RunStyle.NORMAL },
        )
        assertEquals(4.5f, right, 0.001f)

        // Virtual hyphen '-' takes precedence and is NOT double-counted even if text ends with '.' or '-'.
        val virtualDashOnly = OpticalMarginTable.computeRightProtrusion(
            text = "kelime.",
            lineStart = 0,
            lineEnd = 7,
            align = ParagraphAlign.JUSTIFY,
            isJustifiedLine = true,
            endsWithVirtualHyphen = true,
            hyphenStyle = RunStyle.NORMAL,
            headingLevel = 0,
            opticalMarginEnabled = true,
            monospaceMode = false,
            paddingRight = 36f,
            fontSize = 15f,
            measurer = measurer,
            styleAt = { RunStyle.NORMAL },
        )
        assertEquals(6.5f, virtualDashOnly, 0.001f)
    }

    @Test
    fun enforces70PercentPaddingClamp() {
        val hugeMeasurer = FixedGlyphMeasurer(glyphW = 40f, spaceW = 12f)
        // 40 * 0.65 = 26f, but paddingRight = 10f -> clamped to 70% = 7.0f!
        val clampedRight = OpticalMarginTable.computeRightProtrusion(
            text = "son-",
            lineStart = 0,
            lineEnd = 4,
            align = ParagraphAlign.RIGHT,
            isJustifiedLine = false,
            endsWithVirtualHyphen = false,
            hyphenStyle = RunStyle.NORMAL,
            headingLevel = 0,
            opticalMarginEnabled = true,
            monospaceMode = false,
            paddingRight = 10f,
            fontSize = 32f,
            measurer = hugeMeasurer,
            styleAt = { RunStyle.NORMAL },
        )
        assertEquals(7.0f, clampedRight, 0.001f)

        // 40 * 0.45 = 18f, but paddingLeft = 10f -> clamped to 70% = 7.0f!
        val clampedLeft = OpticalMarginTable.computeLeftProtrusion(
            text = "“Başlangıç",
            lineStart = 0,
            lineEnd = 10,
            align = ParagraphAlign.LEFT,
            headingLevel = 0,
            opticalMarginEnabled = true,
            monospaceMode = false,
            paddingLeft = 10f,
            fontSize = 32f,
            measurer = hugeMeasurer,
            styleAt = { RunStyle.NORMAL },
        )
        assertEquals(7.0f, clampedLeft, 0.001f)
    }

    @Test
    fun exclusionsApplyForJustifyLastLineSingleWordHeadingsCenterAndMonospace() {
        val trHyphen = TurkishHyphenationEngine.defaultEngine()
        val bookConfig = ViewportLayoutConfig.forScreen(
            viewWidthPx = 420,
            density = 2f,
            fontSizePt = 15f,
            monospaceMode = false,
            microTypographyEnabled = true,
            opticalMarginEnabled = true,
        )
        assertTrue(bookConfig.opticalMarginEnabled)

        // 1) Multi-line JUSTIFY paragraph starting with '“' and ending with '.':
        //    Line 0 starts with '“' -> leftProtrusionPx > 0 and lineLeftX < paddingLeft.
        //    Last line ends with '.' -> rightProtrusionPx == 0f!
        val bodyDoc = TertapDocument.fromText(
            "“Sabahın erken saatinde eski taş sokaklarda yürüyüşe çıktık, rüzgâr serindi, " +
                "uzakta vapurun sesi duyuluyordu ve nihayet kahveye ulaştık.",
        )
        val justifyLayout = TertapDocumentLayout(bookConfig, KnuthPlassLayoutProvider())
        justifyLayout.hyphenator = trHyphen
        justifyLayout.hyphenationEnabled = true
        justifyLayout.setParagraphFormats(listOf(ParagraphFormat(ParagraphAlign.JUSTIFY, false)))
        justifyLayout.rebuildAll(bodyDoc, measurer)

        val lines = justifyLayout.paragraphLayout(0).lines
        assertTrue("Expected multi-line paragraph", lines.size >= 3)
        assertEquals(4.5f, lines[0].leftProtrusionPx, 0.01f)
        assertEquals(bookConfig.paddingLeft - 4.5f, lines[0].lineLeftX, 0.01f)
        // Last line MUST have rightProtrusionPx == 0f despite ending with '.'!
        assertEquals(0f, lines.last().rightProtrusionPx, 0.0001f)
        // Layer 5 wdth stays strictly within 97.0..103.0 across all lines!
        for (line in lines) {
            assertTrue(line.lineWdth in 97.0f..103.0f)
            assertTrue(line.leftProtrusionPx <= bookConfig.paddingLeft * 0.70f + 0.001f)
            assertTrue(line.rightProtrusionPx <= bookConfig.paddingRight * 0.70f + 0.001f)
        }

        // 2) Single-word JUSTIFY line ending with '.' -> rightProtrusionPx == 0f, leftProtrusionPx > 0 for '“'
        val singleWordDoc = TertapDocument.fromText("“Merhaba.")
        val singleLayout = TertapDocumentLayout(bookConfig, KnuthPlassLayoutProvider())
        singleLayout.setParagraphFormats(listOf(ParagraphFormat(ParagraphAlign.JUSTIFY, false)))
        singleLayout.rebuildAll(singleWordDoc, measurer)
        val singleLine = singleLayout.paragraphLayout(0).lines[0]
        assertEquals(4.5f, singleLine.leftProtrusionPx, 0.01f)
        assertEquals(0f, singleLine.rightProtrusionPx, 0.0001f)

        // 3) RIGHT alignment: rightProtrusionPx > 0 (hangs '.' past right margin), leftProtrusionPx == 0f
        val rightLayout = TertapDocumentLayout(bookConfig, KnuthPlassLayoutProvider())
        rightLayout.setParagraphFormats(listOf(ParagraphFormat(ParagraphAlign.RIGHT, false)))
        rightLayout.rebuildAll(singleWordDoc, measurer)
        val rightLine = rightLayout.paragraphLayout(0).lines[0]
        assertEquals(0f, rightLine.leftProtrusionPx, 0.0001f)
        assertEquals(6.0f, rightLine.rightProtrusionPx, 0.01f)
        assertEquals(
            bookConfig.paddingLeft + bookConfig.contentWidth + 6.0f,
            rightLine.lineLeftX + rightLine.widthPt,
            0.1f,
        )

        // 4) CENTER alignment: both protrusions strictly 0f
        val centerLayout = TertapDocumentLayout(bookConfig, KnuthPlassLayoutProvider())
        centerLayout.setParagraphFormats(listOf(ParagraphFormat(ParagraphAlign.CENTER, false)))
        centerLayout.rebuildAll(singleWordDoc, measurer)
        val centerLine = centerLayout.paragraphLayout(0).lines[0]
        assertEquals(0f, centerLine.leftProtrusionPx, 0.0001f)
        assertEquals(0f, centerLine.rightProtrusionPx, 0.0001f)

        // 5) Headings (# and ##): both protrusions strictly 0f
        val headingDoc = TertapDocument.fromText("# “Birinci Bölüm.\n## — İkinci Alt Başlık.")
        val headingLayout = TertapDocumentLayout(bookConfig, KnuthPlassLayoutProvider())
        headingLayout.setParagraphFormats(
            listOf(
                ParagraphFormat(ParagraphAlign.JUSTIFY, false),
                ParagraphFormat(ParagraphAlign.JUSTIFY, false),
            ),
        )
        headingLayout.rebuildAll(headingDoc, measurer)
        for (pIdx in 0..1) {
            for (line in headingLayout.paragraphLayout(pIdx).lines) {
                assertEquals(0f, line.leftProtrusionPx, 0.0001f)
                assertEquals(0f, line.rightProtrusionPx, 0.0001f)
            }
        }

        // 6) Monospace mode (`yazı sade`): opticalMarginEnabled defaults false and forces 0f/0f
        val monoConfig = ViewportLayoutConfig.forScreen(
            viewWidthPx = 420,
            density = 2f,
            fontSizePt = 15f,
            monospaceMode = true,
        )
        assertEquals(false, monoConfig.opticalMarginEnabled)
        val monoLayout = TertapDocumentLayout(monoConfig, KnuthPlassLayoutProvider())
        monoLayout.setParagraphFormats(listOf(ParagraphFormat(ParagraphAlign.JUSTIFY, false)))
        monoLayout.rebuildAll(bodyDoc, measurer)
        for (line in monoLayout.paragraphLayout(0).lines) {
            assertEquals(0f, line.leftProtrusionPx, 0.0001f)
            assertEquals(0f, line.rightProtrusionPx, 0.0001f)
        }
    }
}
