package com.tertap.core.document

import com.tertap.core.text.TurkishTextRules
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.text.Normalizer

class TertapDocumentTest {

    @Test
    fun nfdInsertIsStoredAsNfcAndCombiningMarkMergesIntoBaseLetter() {
        val doc = TertapDocument()
        val nfd = Normalizer.normalize("İstanbul'da yağmur çiseliyor", Normalizer.Form.NFD)
        assertFalse(Normalizer.isNormalized(nfd, Normalizer.Form.NFC))

        doc.insert(0, nfd)
        assertEquals("İstanbul'da yağmur çiseliyor", doc.text())
        assertTrue(TurkishTextRules.isNfc(doc.text()))

        // Typing a bare combining breve after 'g' merges into 'ğ' inside the paragraph.
        val doc2 = TertapDocument.fromText("dag")
        doc2.insert(3, "\u0306")
        assertEquals("dağ", doc2.text())
        assertTrue(TurkishTextRules.isNfc(doc2.text()))
    }

    @Test
    fun intraWordMixedStyleShiftsAndSplitsCorrectlyOnEdit() {
        // Model "*Tertap*'tan" as a single word with mixed runs: ITALIC("Tertap") + NORMAL("'tan")
        val doc = TertapDocument.fromText("Tertap'tan")
        doc.applyStyle(0, 6, RunStyle.ITALIC, true)

        assertEquals(
            listOf(StyledRun("Tertap", RunStyle.ITALIC), StyledRun("'tan", RunStyle.NORMAL)),
            doc.paragraph(0).runs,
        )

        // Insert inside the italic portion -> inherits ITALIC, suffix stays NORMAL.
        doc.insert(3, "X")
        assertEquals(
            listOf(StyledRun("TerXtap", RunStyle.ITALIC), StyledRun("'tan", RunStyle.NORMAL)),
            doc.paragraph(0).runs,
        )

        // Delete across the style boundary ("ap't") -> remaining parts preserve their styles.
        doc.delete(5, 9)
        assertEquals("TerXtan", doc.text())
        assertEquals(
            listOf(StyledRun("TerXt", RunStyle.ITALIC), StyledRun("an", RunStyle.NORMAL)),
            doc.paragraph(0).runs,
        )

        // Add BOLD over a range spanning italic and normal -> BOLD_ITALIC + BOLD.
        doc.applyStyle(3, 6, RunStyle.BOLD, true)
        assertEquals(
            listOf(
                StyledRun("Ter", RunStyle.ITALIC),
                StyledRun("Xt", RunStyle.BOLD_ITALIC),
                StyledRun("a", RunStyle.BOLD),
                StyledRun("n", RunStyle.NORMAL),
            ),
            doc.paragraph(0).runs,
        )

        // Turn off ITALIC on the whole word -> NORMAL, BOLD, NORMAL.
        doc.applyStyle(0, doc.length, RunStyle.ITALIC, false)
        assertEquals(
            listOf(
                StyledRun("Ter", RunStyle.NORMAL),
                StyledRun("Xta", RunStyle.BOLD),
                StyledRun("n", RunStyle.NORMAL),
            ),
            doc.paragraph(0).runs,
        )
    }

    @Test
    fun headingIndexUpdatesOffsetsAndLevelsAfterInsertAndDelete() {
        val doc = TertapDocument.fromText(
            "# Birinci Bölüm\nGiriş paragrafı.\n## Sahne Bir\n### Not\n#etiket değil"
        )

        val initial = doc.headings()
        assertEquals(3, initial.size)
        assertEquals(Heading(1, "Birinci Bölüm", 0, 0, 2), initial[0])
        assertEquals(Heading(2, "Sahne Bir", 2, 33, 36), initial[1])
        assertEquals(Heading(3, "Not", 3, 46, 50), initial[2])

        // Insert 10 characters into paragraph 1 -> headings below shift by +10.
        doc.insert(doc.paragraphStart(1), "Önsöz: ")
        val afterInsert = doc.headings()
        assertEquals(3, afterInsert.size)
        assertEquals(0, afterInsert[0].offset)
        assertEquals(40, afterInsert[1].offset)
        assertEquals(53, afterInsert[2].offset)

        // Delete the "## " prefix of paragraph 2 -> no longer a heading.
        val h2Start = doc.paragraphStart(2)
        doc.delete(h2Start, h2Start + 3)
        val afterDemote = doc.headings()
        assertEquals(2, afterDemote.size)
        assertEquals("Birinci Bölüm", afterDemote[0].title)
        assertEquals("Not", afterDemote[1].title)
        assertEquals(3, afterDemote[1].paragraphIndex)
        assertEquals(50, afterDemote[1].offset)

        // Insert a new paragraph with a heading at the very top -> indices and offsets shift.
        doc.insert(0, "# Giriş\n")
        val afterTopHeading = doc.headings()
        assertEquals(3, afterTopHeading.size)
        assertEquals(Heading(1, "Giriş", 0, 0, 2), afterTopHeading[0])
        assertEquals(Heading(1, "Birinci Bölüm", 1, 8, 10), afterTopHeading[1])
        assertEquals(4, afterTopHeading[2].paragraphIndex)
        assertEquals(58, afterTopHeading[2].offset)
    }

    @Test
    fun undoRedoCoversInsertDeleteStyleTransactionsAndClearsRedoOnNewEdit() {
        val doc = TertapDocument()
        assertFalse(doc.canUndo)
        assertFalse(doc.canRedo)

        val ins = doc.insert(0, "Tertap'tan")
        assertNotNull(ins)
        val sty = doc.applyStyle(0, 6, RunStyle.ITALIC, true)
        assertNotNull(sty)
        val del = doc.delete(6, 10)
        assertNotNull(del)
        assertEquals("Tertap", doc.text())
        assertEquals(3, doc.undoDepth)

        // Undo delete -> restores "'tan" with NORMAL style.
        val u1 = doc.undo()
        assertTrue(u1 is DeleteOp)
        assertEquals("Tertap'tan", doc.text())
        assertEquals(
            listOf(StyledRun("Tertap", RunStyle.ITALIC), StyledRun("'tan", RunStyle.NORMAL)),
            doc.paragraph(0).runs,
        )

        // Undo style -> whole paragraph is NORMAL again.
        val u2 = doc.undo()
        assertTrue(u2 is StyleOp)
        assertEquals(listOf(StyledRun("Tertap'tan", RunStyle.NORMAL)), doc.paragraph(0).runs)

        // Redo style -> italic restored.
        val r1 = doc.redo()
        assertTrue(r1 is StyleOp)
        assertEquals(RunStyle.ITALIC, doc.styleAt(0))
        assertTrue(doc.canRedo)

        // New edit while redo stack is non-empty -> redo stack is cleared.
        doc.insert(doc.length, " merhaba")
        assertFalse(doc.canRedo)
        assertEquals(0, doc.redoDepth)
        assertNull(doc.redo())

        // Grouped transaction (hook for Layer 8 word/pause grouping).
        val beforeTx = doc.text()
        doc.beginTransaction("word")
        doc.insert(doc.length, " ")
        doc.insert(doc.length, "dünya")
        doc.applyStyle(doc.length - 5, doc.length, RunStyle.BOLD, true)
        doc.endTransaction()

        assertEquals("$beforeTx dünya", doc.text())
        assertEquals(RunStyle.BOLD, doc.styleAt(doc.length - 1))

        val undoneGroup = doc.undo()
        assertTrue(undoneGroup is GroupOp)
        assertEquals(beforeTx, doc.text())

        val redoneGroup = doc.redo()
        assertTrue(redoneGroup is GroupOp)
        assertEquals("$beforeTx dünya", doc.text())
        assertEquals(RunStyle.BOLD, doc.styleAt(doc.length - 1))
    }
}
