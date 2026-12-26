package com.tertap.core.text

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.text.Normalizer
import java.util.Locale

class TurkishTextRulesTest {

    @Test
    fun turkishCaseConversionsHoldUnderNonTurkishDefaultLocale() {
        val saved = Locale.getDefault()
        try {
            Locale.setDefault(Locale.US)
            assertEquals("İSTANBUL", TurkishTextRules.upper("istanbul"))
            assertEquals("ığdır", TurkishTextRules.lower("IĞDIR"))
            assertEquals("ŞĞÜÖÇİI", TurkishTextRules.upper("şğüöçiı"))
            assertEquals("şğüöçiı", TurkishTextRules.lower("ŞĞÜÖÇİI"))
            assertEquals("İstanbul", TurkishTextRules.capitalize("istanbul"))
            assertEquals("Ilık su", TurkishTextRules.capitalize("ılık su"))
            assertTrue(TurkishTextRules.equalsIgnoreCase("IŞIK", "ışık"))
            assertTrue(TurkishTextRules.equalsIgnoreCase("İzmir", "izmir"))
            assertFalse(TurkishTextRules.equalsIgnoreCase("isik", "ışık"))
        } finally {
            Locale.setDefault(saved)
        }
    }

    @Test
    fun nfcNormalizationComposesDecomposedTurkishCharacters() {
        val nfd = Normalizer.normalize("İstanbul, ığdır, şğüöç, ŞĞÜÖÇ", Normalizer.Form.NFD)
        assertFalse("Input should be NFD", Normalizer.isNormalized(nfd, Normalizer.Form.NFC))

        val result = TurkishTextRules.nfc(nfd)
        assertTrue(TurkishTextRules.isNfc(result))
        assertEquals("İstanbul, ığdır, şğüöç, ŞĞÜÖÇ", result)
    }

    @Test
    fun normalizeFoldsForeignLineBreaksAndComposesNfd() {
        val raw = "g\u0306u\u0308n\r\nI\u0307yi\u2028gece\u2029son\r"
        val clean = TurkishTextRules.normalize(raw)
        assertEquals("ğün\nİyi\ngece\nson\n", clean)
        assertTrue(TurkishTextRules.isNfc(clean))
    }

    @Test
    fun graphemeBoundariesHandleCombiningMarksAndEmoji() {
        // NFD 'g' + combining breve is 2 UTF-16 code units but 1 grapheme cluster.
        val decomposed = "a" + "g\u0306" + "b"
        assertEquals(4, decomposed.length)
        assertEquals(3, Graphemes.count(decomposed))
        assertArrayEquals(intArrayOf(0, 1, 3, 4), Graphemes.boundaries(decomposed))
        assertEquals(listOf("a", "g\u0306", "b"), Graphemes.clusters(decomposed))
        assertTrue(Graphemes.isBoundary(decomposed, 1))
        assertFalse(Graphemes.isBoundary(decomposed, 2))
        assertEquals(1, Graphemes.floor(decomposed, 2))
        assertEquals(3, Graphemes.ceil(decomposed, 2))
        assertEquals(3, Graphemes.next(decomposed, 1))
        assertEquals(1, Graphemes.previous(decomposed, 3))

        // Surrogate pair emoji counts as 1 grapheme.
        val withEmoji = "a\uD83D\uDCDAz"
        assertEquals(4, withEmoji.length)
        assertEquals(3, Graphemes.count(withEmoji))
        assertEquals(3, Graphemes.next(withEmoji, 1))
        assertEquals(1, Graphemes.previous(withEmoji, 3))
    }
}
