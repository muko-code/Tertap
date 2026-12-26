package com.termux.app.tertap

import android.text.InputType
import android.view.KeyEvent
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.ExtractedText
import android.view.inputmethod.ExtractedTextRequest
import androidx.core.view.inputmethod.EditorInfoCompat
import com.tertap.core.editor.TertapImeController

/**
 * Samsung Keyboard (One UI) and Turkish IME compatible `InputConnection` for [TertapEditorView].
 *
 * Delegates all text, composing, batch-edit, grapheme-safe deletion, and windowed read
 * operations to pure-Kotlin [TertapImeController] while never allocating a full-document
 * `Editable` copy.
 */
class TertapInputConnection(
    private val editorView: TertapEditorView,
    private val controller: TertapImeController,
) : BaseInputConnection(editorView, false) {

    override fun beginBatchEdit(): Boolean = controller.beginBatchEdit()

    override fun endBatchEdit(): Boolean = controller.endBatchEdit()

    override fun commitText(text: CharSequence?, newCursorPosition: Int): Boolean =
        controller.commitText(text, newCursorPosition)

    override fun setComposingText(text: CharSequence?, newCursorPosition: Int): Boolean =
        controller.setComposingText(text, newCursorPosition)

    override fun setComposingRegion(start: Int, end: Int): Boolean =
        controller.setComposingRegion(start, end)

    override fun finishComposingText(): Boolean = controller.finishComposingText()

    override fun deleteSurroundingText(beforeLength: Int, afterLength: Int): Boolean =
        controller.deleteSurroundingText(beforeLength, afterLength)

    override fun deleteSurroundingTextInCodePoints(beforeLength: Int, afterLength: Int): Boolean =
        controller.deleteSurroundingTextInCodePoints(beforeLength, afterLength)

    override fun setSelection(start: Int, end: Int): Boolean =
        controller.setSelection(start, end)

    override fun getTextBeforeCursor(n: Int, flags: Int): CharSequence =
        controller.getTextBeforeCursor(n)

    override fun getTextAfterCursor(n: Int, flags: Int): CharSequence =
        controller.getTextAfterCursor(n)

    override fun getSelectedText(flags: Int): CharSequence? =
        controller.getSelectedText()

    override fun getExtractedText(request: ExtractedTextRequest?, flags: Int): ExtractedText {
        val window = controller.surroundingWindow()
        return ExtractedText().apply {
            text = window.text
            startOffset = window.startOffsetInDocument
            selectionStart = window.selectionStartInWindow
            selectionEnd = window.selectionEndInWindow
            partialStartOffset = -1
            partialEndOffset = -1
            this.flags = 0
        }
    }

    override fun sendKeyEvent(event: KeyEvent?): Boolean {
        if (event == null) return false
        if (event.action == KeyEvent.ACTION_DOWN) {
            return editorView.handleEditorKeyDown(event.keyCode, event)
        }
        return true
    }

    override fun performContextMenuAction(id: Int): Boolean = when (id) {
        android.R.id.selectAll -> {
            editorView.performSelectAll()
            true
        }
        android.R.id.copy -> {
            editorView.performSelectionCopy()
            true
        }
        android.R.id.cut -> {
            editorView.performSelectionCut()
            true
        }
        android.R.id.paste -> {
            editorView.performSelectionPaste()
            true
        }
        else -> super.performContextMenuAction(id)
    }

    override fun closeConnection() {
        controller.closeConnection()
        super.closeConnection()
    }

    companion object {
        /** Configures [EditorInfo] with Turkish multi-line flags and windowed surrounding text (API 30+). */
        @JvmStatic
        fun configureEditorInfo(outAttrs: EditorInfo, controller: TertapImeController) {
            outAttrs.inputType = InputType.TYPE_CLASS_TEXT or
                InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            outAttrs.imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI
            outAttrs.initialSelStart = controller.selectionStart
            outAttrs.initialSelEnd = controller.selectionEnd
            val window = controller.surroundingWindow()
            EditorInfoCompat.setInitialSurroundingSubText(outAttrs, window.text, window.startOffsetInDocument)
        }
    }
}
