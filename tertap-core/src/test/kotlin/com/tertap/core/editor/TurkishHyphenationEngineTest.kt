package com.tertap.core.editor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.StringReader
import java.util.Locale

class TurkishHyphenationEngineTest {

    private val engine = TurkishHyphenationEngine.defaultEngine()

    private fun formatBreaks(word: String): String {
        val cuts = engine.breaks(word)
        val sb = StringBuilder(word)
        var shift = 0
        for (cut in cuts) {
            sb.insert(cut + shift, '-')
            shift++
        }
        return sb.toString()
    }

    @Test
    fun tdkAndHyphTrCoreWordsAndMinEdgeRules() {
        // leftHyphenMin = 2, rightHyphenMin = 2: lone leading 'a-' is forbidden!
        assertEquals("ara-ba", formatBreaks("araba"))
        assertFalse(engine.breaks("araba").contains(1))

        assertEquals("ka-lem-lik", formatBreaks("kalemlik"))

        // TDK syllabification of 'elektrik' is 'e-lek-trik'; with leftHyphenMin = 2, line break is 'elek-trik'
        // (never upstream 'elekt-rik' and never single-letter 'e-lektrik').
        assertEquals(listOf("e", "lek", "trik"), engine.syllables("elektrik"))
        assertEquals("elek-trik", formatBreaks("elektrik"))
        assertFalse(engine.breaks("elektrik").contains(1))
        assertFalse(engine.breaks("elektrik").contains(5))

        // TDK syllabification of 'kontrol' and derived forms: 'kon-trol', 'kon-tro-lü', 'kon-trol-lü'.
        assertEquals("kon-trol", formatBreaks("kontrol"))
        assertEquals("kon-tro-lü", formatBreaks("kontrolü"))
        assertEquals("kon-trol-lü", formatBreaks("kontrollü"))

        // Other Turkish syllable clusters.
        assertEquals("kar-şı-sın-da-ki", formatBreaks("karşısındaki"))
        assertEquals("kır-ta-si-ye-nin", formatBreaks("kırtasiyenin"))
        assertEquals("ba-şöğ-ret-men", formatBreaks("başöğretmen"))
        assertEquals("il-ko-kul", formatBreaks("ilkokul"))
        assertEquals("türk-çe", formatBreaks("türkçe"))
        assertEquals("tren", formatBreaks("tren"))
        assertEquals("ağaç", formatBreaks("ağaç"))
    }

    @Test
    fun apostropheProtectionAndTurkishLocaleLock() {
        // 'İstanbul'a': stem breaks as 'İs-tan-bul', NEVER 'İstanbul-'a', NEVER 'İstanbu-l'a', NEVER 'İstanbul'|a!
        assertEquals("İs-tan-bul'a", formatBreaks("İstanbul'a"))
        assertFalse(engine.breaks("İstanbul'a").contains(7))
        assertFalse(engine.breaks("İstanbul'a").contains(8))
        assertFalse(engine.breaks("İstanbul'a").contains(9))

        // Multi-char suffix after apostrophe ('Ankara'dan', 'Tertap'tan'): break after apostrophe with needsHyphen = false.
        val tertapBreaks = engine.detailedBreaks("Tertap'tan")
        assertEquals(listOf(3, 7), tertapBreaks.map { it.offset })
        assertTrue(tertapBreaks[0].needsHyphen)  // Ter-tap
        assertFalse(tertapBreaks[1].needsHyphen) // Tertap' + tan (no extra hyphen per TDK)

        // Strict tr-TR locale lock even when JVM default locale is Locale.US!
        val prevLocale = Locale.getDefault()
        try {
            Locale.setDefault(Locale.US)
            assertEquals("KIR-TA-Sİ-YE-NİN", formatBreaks("KIRTASİYENİN"))
            assertEquals("İS-TAN-BUL'A", formatBreaks("İSTANBUL'A"))
            assertEquals("IĞ-DIR-LI", formatBreaks("IĞDIRLI"))
            assertEquals("ŞA-İR-LİK", formatBreaks("ŞAİRLİK"))
        } finally {
            Locale.setDefault(prevLocale)
        }
    }

    @Test
    fun specialTypographicCharactersAndBoundedLruCache() {
        // '\u00A0' (NBSP) and '\u2011' (non-breaking hyphen) MUST NEVER produce a break!
        assertTrue(engine.breaks("10\u00A0kg").isEmpty())
        assertFalse(engine.breaks("siyah\u2011beyaz").contains(6))
        // Compare with ASCII hyphen '-' which IS breakable without extra dash.
        assertTrue(engine.breaks("siyah-beyaz").contains(6))
        assertFalse(TurkishHyphenationEngine.needsHyphenAt("siyah-beyaz", 6))

        // '\u00AD' (soft hyphen) is marked as a priority explicit break with needsHyphen = true.
        val shyToken = "otomo\u00ADbil"
        val shyBreaks = engine.detailedBreaks(shyToken)
        val explicit = shyBreaks.firstOrNull { it.isSoftHyphen }
        assertTrue("Expected explicit soft hyphen break in '$shyToken'", explicit != null)
        assertEquals(6, explicit!!.offset)
        assertTrue(explicit.needsHyphen)

        // Bounded LRU cache never exceeds maxCacheEntries.
        val smallCacheEngine = TurkishHyphenationEngine(
            reader = StringReader("2a1 1b1 1c1 1d1"),
            maxCacheEntries = 32,
        )
        for (i in 0 until 100) {
            smallCacheEngine.detailedBreaks("abacada$i")
        }
        assertTrue("Cache size (${smallCacheEngine.cacheSize}) must be capped at 32", smallCacheEngine.cacheSize <= 32)
        assertEquals(32, smallCacheEngine.cacheSize)
    }
}
