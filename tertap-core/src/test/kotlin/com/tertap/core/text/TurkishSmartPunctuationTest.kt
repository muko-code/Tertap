package com.tertap.core.text

import com.tertap.core.document.StyledParagraph
import com.tertap.core.document.TertapDocument
import com.tertap.core.editor.TertapImeController
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TurkishSmartPunctuationTest {

    private fun typeChars(ime: TertapImeController, raw: String) {
        for (ch in raw) {
            ime.commitText(ch.toString(), 1)
        }
    }

    @Test
    fun convertsDoubleQuotesToOpeningAndClosingBasedOnContext() {
        val ime = TertapImeController(TertapDocument())
        // Line start -> opening quote, after letter -> closing quote.
        typeChars(ime, "\"Merhaba\"")
        assertEquals("“Merhaba”", ime.document.text())

        // After space, (, [, tab, and em-dash -> opening quote.
        val ime2 = TertapImeController(TertapDocument())
        typeChars(ime2, "Dedi (\"evet\") ve [\"tamam\"] --\"gel\"")
        assertEquals("Dedi (“evet”) ve [“tamam”] —“gel”", ime2.document.text())
    }

    @Test
    fun convertsAsciiApostropheToTurkishTypographicApostrophe() {
        val ime = TertapImeController(TertapDocument())
        typeChars(ime, "Tertap'a, İstanbul'un 1989'da")
        assertEquals("Tertap’a, İstanbul’un 1989’da", ime.document.text())
    }

    @Test
    fun convertsDoubleHyphenToEmDashAndTripleDotToEllipsis() {
        val ime = TertapImeController(TertapDocument())
        typeChars(ime, "-- Bekle... dedi.")
        assertEquals("— Bekle… dedi.", ime.document.text())
    }

    @Test
    fun liveTypingThreeHyphensAtLineStartRestoresExactSceneDivider() {
        val ime = TertapImeController(TertapDocument())
        ime.commitText("-", 1)
        assertEquals("-", ime.document.text())
        ime.commitText("-", 1)
        assertEquals("—", ime.document.text())
        // 3rd '-' immediately restores exact "---" scene divider!
        ime.commitText("-", 1)
        assertEquals("---", ime.document.text())
        // Subsequent edits on a "---" line never corrupt it back to em-dash.
        assertNull(TurkishSmartPunctuation.evaluate("---", 3, '-'))
    }

    @Test
    fun exemptsMarkdownHeadingLinesFromSmartPunctuation() {
        val ime = TertapImeController(TertapDocument())
        typeChars(ime, "# \"Bölüm\" -- 1989'da...")
        assertEquals("# \"Bölüm\" -- 1989'da...", ime.document.text())

        val ime2 = TertapImeController(TertapDocument())
        typeChars(ime2, "## 'Alt' -- başlık...")
        assertEquals("## 'Alt' -- başlık...", ime2.document.text())
    }

    @Test
    fun immediateBackspaceRevertsSmartTransformToRawAsciiAndDisarmsAfterOtherActions() {
        // 1) Hardware Backspace reverts `“` -> `"`, `’` -> `'`, `—` -> `--`, `…` -> `...`.
        val ime = TertapImeController(TertapDocument())
        ime.commitText("\"", 1)
        assertEquals("“", ime.document.text())
        ime.handleBackspaceKey()
        assertEquals("\"", ime.document.text())

        ime.commitText(" ", 1)
        typeChars(ime, "Tertap'")
        assertEquals("\" Tertap’", ime.document.text())
        ime.deleteSurroundingText(1, 0) // soft-keyboard Backspace path
        assertEquals("\" Tertap'", ime.document.text())

        ime.commitText("a", 1)
        typeChars(ime, "--")
        assertEquals("\" Tertap'a—", ime.document.text())
        ime.handleBackspaceKey()
        assertEquals("\" Tertap'a--", ime.document.text())

        typeChars(ime, "...")
        assertEquals("\" Tertap'a--…", ime.document.text())
        ime.deleteSurroundingText(1, 0)
        assertEquals("\" Tertap'a--...", ime.document.text())

        // 2) Moving cursor or typing another character clears the armed smart-undo.
        val ime2 = TertapImeController(TertapDocument())
        typeChars(ime2, "--a")
        assertEquals("—a", ime2.document.text())
        ime2.handleBackspaceKey() // deletes 'a'
        assertEquals("—", ime2.document.text())
        ime2.handleBackspaceKey() // smart undo was disarmed -> deletes '—' completely instead of reverting to '--'
        assertEquals("", ime2.document.text())

        val ime3 = TertapImeController(TertapDocument())
        typeChars(ime3, "\"")
        assertEquals("“", ime3.document.text())
        ime3.moveCursorExternally(0)
        ime3.moveCursorExternally(1)
        ime3.handleBackspaceKey() // disarmed by cursor jump -> deletes '“' completely
        assertEquals("", ime3.document.text())
    }

    @Test
    fun pasteBindDocumentAndDisabledModeNeverTransformExistingOrPastedText() {
        // Loading an existing document with raw ASCII quotes/hyphens preserves them verbatim.
        val doc = TertapDocument(listOf(StyledParagraph.plain("\"Ham\" -- 'metin'...")))
        val ime = TertapImeController(doc)
        assertEquals("\"Ham\" -- 'metin'...", ime.document.text())

        // Paste bypasses smart punctuation completely (including single-char paste).
        ime.moveCursorExternally(ime.document.length)
        ime.pasteText(" \"yapıştır\" -- ...")
        assertEquals("\"Ham\" -- 'metin'... \"yapıştır\" -- ...", ime.document.text())

        // Disabling smartPunctuation leaves live typing raw ASCII.
        val imeOff = TertapImeController(TertapDocument())
        imeOff.smartPunctuationEnabled = false
        typeChars(imeOff, "\"Merhaba\" Tertap'a -- ...")
        assertEquals("\"Merhaba\" Tertap'a -- ...", imeOff.document.text())
    }

    @Test
    fun turkishWordBoundsRecognizeTurkishLettersAndHandleEmptyOrWhitespaceSafely() {
        val text = "Çağdaş öğretmen İstanbul şöleninde âşık."
        val r1 = TurkishSmartPunctuation.wordBoundsAt(text, 2)!!
        assertEquals("Çağdaş", text.substring(r1))

        val r2 = TurkishSmartPunctuation.wordBoundsAt(text, 9)!!
        assertEquals("öğretmen", text.substring(r2))

        val r3 = TurkishSmartPunctuation.wordBoundsAt(text, 17)!!
        assertEquals("İstanbul", text.substring(r3))

        val r4 = TurkishSmartPunctuation.wordBoundsAt(text, 36)!!
        assertEquals("âşık", text.substring(r4))

        assertNull(TurkishSmartPunctuation.wordBoundsAt("", 0))
        assertNull(TurkishSmartPunctuation.wordBoundsAt("   ", 1))
    }
}
