package com.tertap.core.editor

import com.tertap.core.document.TertapDocument
import com.tertap.core.text.TurkishTextRules
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.text.Normalizer

class TertapImeControllerTest {

    private class RecordingCallbacks : ImeHostCallbacks {
        var docChangeCount = 0
        var committedChangeCount = 0
        var selectionUpdateCount = 0
        var restartInputCount = 0
        var lastSelStart = -1
        var lastSelEnd = -1
        var lastCompStart = -1
        var lastCompEnd = -1

        override fun onDocumentChanged(contentCommitted: Boolean) {
            docChangeCount++
            if (contentCommitted) committedChangeCount++
        }

        override fun onUpdateSelection(selStart: Int, selEnd: Int, composingStart: Int, composingEnd: Int) {
            selectionUpdateCount++
            lastSelStart = selStart
            lastSelEnd = selEnd
            lastCompStart = composingStart
            lastCompEnd = composingEnd
        }

        override fun onRequestRestartInput() {
            restartInputCount++
        }
    }

    @Test
    fun samsungKeyboardComposingDoesNotBloatUndoAndCommitsCleanly() {
        val cb = RecordingCallbacks()
        val doc = TertapDocument()
        val ime = TertapImeController(doc, cb)

        // Intermediate composing steps (like Samsung Keyboard typing "İstanbul").
        ime.setComposingText("I\u0307", 1) // NFD 'İ'
        assertEquals("İ", doc.text())
        assertTrue(TurkishTextRules.isNfc(doc.text()))
        assertEquals(0, doc.undoDepth) // Undo stack MUST NOT grow during composing!

        ime.setComposingText("I\u0307st", 1)
        ime.setComposingText("I\u0307stanbul", 1)
        assertEquals("İstanbul", doc.text())
        assertEquals(0, ime.composingStart)
        assertEquals(8, ime.composingEnd)
        assertEquals(0, doc.undoDepth)

        // Commit word with trailing space -> single clean Undo op!
        ime.commitText("İstanbul ", 1)
        assertEquals("İstanbul ", doc.text())
        assertFalse(ime.hasComposing)
        assertEquals(9, ime.cursorOffset)
        assertEquals(1, doc.undoDepth)

        // Single undo removes the entire committed word cleanly.
        assertTrue(ime.performUndo())
        assertEquals("", doc.text())
        assertEquals(0, ime.cursorOffset)
        assertTrue(cb.restartInputCount >= 1)
    }

    @Test
    fun batchEditDefersSelectionAndRedrawNotificationsUntilOutermostEndBatchEdit() {
        val cb = RecordingCallbacks()
        val doc = TertapDocument.fromText("merhaba")
        val ime = TertapImeController(doc, cb)
        ime.setSelection(7, 7)
        val beforeDocChanges = cb.docChangeCount
        val beforeSelUpdates = cb.selectionUpdateCount

        // Nested Samsung batch edit (e.g. composing + space + selection).
        ime.beginBatchEdit()
        ime.beginBatchEdit()
        ime.setComposingText(" dünya", 1)
        ime.finishComposingText()
        // Nothing emitted while inside batch!
        assertEquals(beforeDocChanges, cb.docChangeCount)
        assertEquals(beforeSelUpdates, cb.selectionUpdateCount)

        assertTrue(ime.endBatchEdit()) // still depth 1 -> still deferred
        assertEquals(beforeDocChanges, cb.docChangeCount)
        assertEquals(beforeSelUpdates, cb.selectionUpdateCount)

        assertFalse(ime.endBatchEdit()) // depth 0 -> flushed ONCE!
        assertEquals(beforeDocChanges + 1, cb.docChangeCount)
        assertEquals(beforeSelUpdates + 1, cb.selectionUpdateCount)
        assertEquals("merhaba dünya", doc.text())
        assertEquals(13, cb.lastSelEnd)
    }

    @Test
    fun externalCursorMoveAndFocusLossClearComposingAndTriggerRestartInput() {
        val cb = RecordingCallbacks()
        val doc = TertapDocument.fromText("Sabah güneşi")
        val ime = TertapImeController(doc, cb)
        ime.setSelection(12, 12)
        ime.setComposingText(" doğdu", 1)
        assertTrue(ime.hasComposing)

        val restartsBefore = cb.restartInputCount
        ime.moveCursorExternally(0)
        assertFalse("Composing must clear on external tap/cursor jump", ime.hasComposing)
        assertEquals(0, ime.cursorOffset)
        assertEquals(restartsBefore + 1, cb.restartInputCount)
        assertEquals("Sabah güneşi doğdu", doc.text())

        // Focus loss while composing also commits, clears composing, and requests restartInput.
        ime.setComposingText("İlk ", 1)
        assertTrue(ime.hasComposing)
        val restartsBeforeBlur = cb.restartInputCount
        ime.onFocusLost()
        assertFalse(ime.hasComposing)
        assertEquals(restartsBeforeBlur + 1, cb.restartInputCount)
        assertEquals("İlk Sabah güneşi doğdu", doc.text())
    }

    @Test
    fun windowedGetTextBeforeAndAfterCursorNeverCopiesWholeDocument() {
        val bigText = "a".repeat(6000) + "MERHABA" + "b".repeat(6000)
        val doc = TertapDocument.fromText(bigText)
        val ime = TertapImeController(doc)
        ime.setSelection(6003, 6003) // between "MER" and "HABA"

        assertEquals("MER", ime.getTextBeforeCursor(3))
        assertEquals("HABA", ime.getTextAfterCursor(4))

        // Huge request from buggy IME is capped safely at MAX_IME_WINDOW_CHARS.
        assertEquals(TertapImeController.MAX_IME_WINDOW_CHARS, ime.getTextBeforeCursor(1_000_000).length)
        assertEquals(TertapImeController.MAX_IME_WINDOW_CHARS, ime.getTextAfterCursor(1_000_000).length)
        assertNull(ime.getSelectedText())
    }

    @Test
    fun graphemeSafeDeleteNeverSplitsEmojiCombiningMarkOrTurkishLetters() {
        // 1. Surrogate pair emoji: "a📚" (UTF-16 length 3) -> deleteSurroundingText(1, 0) deletes whole emoji!
        val emojiDoc = TertapDocument.fromText("a\uD83D\uDCDA")
        val ime1 = TertapImeController(emojiDoc)
        ime1.setSelection(3, 3)
        ime1.deleteSurroundingText(1, 0)
        assertEquals("a", emojiDoc.text())
        assertEquals(1, ime1.cursorOffset)

        // 2. Same with raw KEYCODE_DEL (handleBackspaceKey) + start/end boundary safety.
        val emojiDoc2 = TertapDocument.fromText("x\uD83D\uDCDA")
        val ime2 = TertapImeController(emojiDoc2)
        ime2.setSelection(3, 3)
        ime2.handleBackspaceKey()
        assertEquals("x", emojiDoc2.text())
        ime2.handleBackspaceKey()
        assertEquals("", emojiDoc2.text())
        // Deleting at offset 0 must not crash.
        ime2.handleBackspaceKey()
        ime2.deleteSurroundingText(5, 5)
        ime2.deleteSurroundingTextInCodePoints(5, 5)
        assertEquals("", emojiDoc2.text())

        // 3. Combining mark sequence that remains multi-code-unit in NFC (base 'x' + combining acute U+0301).
        val combining = "a" + "x\u0301" + "z"
        assertTrue(Normalizer.isNormalized(combining, Normalizer.Form.NFC))
        assertEquals(4, combining.length)
        val combDoc = TertapDocument.fromText(combining)
        val ime3 = TertapImeController(combDoc)
        ime3.setSelection(3, 3) // right after x\u0301
        ime3.deleteSurroundingText(1, 0)
        assertEquals("az", combDoc.text())

        // 4. Turkish NFC letters deleted cleanly one by one.
        val trDoc = TertapDocument.fromText("dağ")
        val ime4 = TertapImeController(trDoc)
        ime4.setSelection(3, 3)
        ime4.deleteSurroundingText(1, 0)
        assertEquals("da", trDoc.text())
    }

    @Test
    fun stateSnapshotRestorationClampsCursorAndScrollPtSafelyWhenDocumentShrinks() {
        val shortDoc = TertapDocument.fromText("kısa\uD83D\uDCDA") // length 6, emoji at 4..6
        val ime = TertapImeController(shortDoc)

        // Saved state came from a much longer document before process death.
        val restored = ime.restoreState(EditorStateSnapshot(cursorOffset = 9999, scrollYPt = 5000f), maxScrollYPt = 120f)
        assertEquals(6, restored.cursorOffset)
        assertEquals(120f, restored.scrollYPt, 0.001f)
        assertEquals(6, ime.cursorOffset)

        // Saved cursor pointing into the middle of an emoji (offset 5) snaps to grapheme boundary 4.
        val midEmoji = ime.restoreState(EditorStateSnapshot(cursorOffset = 5, scrollYPt = Float.NaN), maxScrollYPt = 100f)
        assertEquals(4, midEmoji.cursorOffset)
        assertEquals(0f, midEmoji.scrollYPt, 0.001f)

        // Negative values clamp cleanly to 0.
        val negative = ime.restoreState(EditorStateSnapshot(cursorOffset = -50, scrollYPt = -100f), maxScrollYPt = 0f)
        assertEquals(0, negative.cursorOffset)
        assertEquals(0f, negative.scrollYPt, 0.001f)
    }
}
