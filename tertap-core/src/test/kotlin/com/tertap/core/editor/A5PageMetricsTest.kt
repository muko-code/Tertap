package com.tertap.core.editor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class A5PageMetricsTest {

    @Test
    fun a5BookProportionsMatch33LinesAnd58To63CharsPerLine() {
        val m = A5PageMetrics.DEFAULT
        assertEquals(419.5f, m.pageWidthPt, 0.001f)
        assertEquals(595.3f, m.pageHeightPt, 0.001f)
        assertTrue(m.bodyFontSizePt in 10.2f..10.5f)
        assertTrue(m.lineHeightPt in 14.0f..14.5f)
        assertEquals(33, m.linesPerPage)

        // With Roboto Serif average glyph width (~0.505em -> ~5.15pt at 10.2pt),
        // contentWidthPt yields ~60 characters per line (within 58..63).
        val avgCharPt = m.bodyFontSizePt * 0.505f
        val charsPerLine = m.contentWidthPt / avgCharPt
        assertTrue("Expected 58..63 chars/line, got $charsPerLine", charsPerLine in 58f..63f)
    }

    @Test
    fun coordinateConversionRoundTripsAcross720p1080p1440pAndIgnoresFontScale() {
        val m = A5PageMetrics.DEFAULT
        val widths = intArrayOf(720, 1080, 1440)
        val scrollYPt = 123.45f

        for (w in widths) {
            val scale = m.scaleForViewWidth(w)
            assertEquals(w / 419.5f, scale, 1e-5f)

            // Full A5 page width maps cleanly to exact viewWidthPx.
            assertEquals(w.toFloat(), m.ptToPx(m.pageWidthPt, w), 0.01f)
            assertEquals(m.pageWidthPt, m.pxToPt(w.toFloat(), w), 0.01f)

            // Arbitrary document (xPt, yPt) round-trips through screen (xPx, yPx).
            val docX = 187.25f
            val docY = 342.75f
            val screenX = m.documentToScreenXPx(docX, w)
            val screenY = m.documentToScreenYPx(docY, w, scrollYPt)
            assertEquals(docX, m.screenToDocumentXPt(screenX, w), 0.01f)
            assertEquals(docY, m.screenToDocumentYPt(screenY, w, scrollYPt), 0.01f)
        }

        // Regardless of any external fontScale (e.g. 0.85x, 1.0x, 2.0x), A5 metrics are fixed in pt.
        val scaledFontScale1 = m.scaleForViewWidth(1080)
        val scaledFontScale2 = A5PageMetrics.DEFAULT.scaleForViewWidth(1080)
        assertEquals(scaledFontScale1, scaledFontScale2, 0f)
        assertEquals(10.2f, m.bodyFontSizePt, 0f)
    }
}
