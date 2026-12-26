package com.tertap.core.editor

import com.tertap.core.document.TertapDocument
import com.tertap.core.text.Graphemes
import com.tertap.core.text.PendingSmartUndo
import com.tertap.core.text.TurkishSmartPunctuation
import com.tertap.core.text.TurkishTextRules

/**
 * Pure Kotlin snapshot for `Process Death` / `onSaveInstanceState` recovery.
 * Stores logical [scrollYPt] (in A5 points, NEVER pixels) and [cursorOffset].
 */
data class EditorStateSnapshot(
    val cursorOffset: Int,
    val scrollYPt: Float,
) {
    /**
     * Safely clamps [cursorOffset] to a valid grapheme boundary in `0..document.length`
     * and [scrollYPt] to `0f..maxScrollYPt` (rejecting NaN/Infinity/negative values).
     */
    fun clampTo(document: TertapDocument, maxScrollYPt: Float): EditorStateSnapshot {
        val rawCursor = cursorOffset.coerceIn(0, document.length)
        val pIdx = document.paragraphIndexAt(rawCursor)
        val base = document.paragraphStart(pIdx)
        val local = rawCursor - base
        val safeCursor = base + Graphemes.floor(document.paragraph(pIdx).text, local)
        val safeMaxScroll = if (maxScrollYPt.isFinite() && maxScrollYPt > 0f) maxScrollYPt else 0f
        val safeScroll = if (scrollYPt.isFinite()) scrollYPt.coerceIn(0f, safeMaxScroll) else 0f
        return EditorStateSnapshot(cursorOffset = safeCursor, scrollYPt = safeScroll)
    }
}

/** Host callbacks implemented by `TertapEditorView` (Android) or test fakes (JVM). */
interface ImeHostCallbacks {
    /** Called when text/layout changed; deferred until `batchDepth == 0`. */
    fun onDocumentChanged(contentCommitted: Boolean)

    /** Mirrors `InputMethodManager.updateSelection(...)`; deferred until `batchDepth == 0`. */
    fun onUpdateSelection(selStart: Int, selEnd: Int, composingStart: Int, composingEnd: Int)

    /**
     * Mirrors `InputMethodManager.restartInput(view)`.
     * Fired ONLY on external interventions (tap/cursor jump, Undo/Redo, focus loss,
     * document switch, programmatic toolbar edits) so Samsung Keyboard's internal
     * composing buffer never drifts out of sync.
     */
    fun onRequestRestartInput()
}

/** Windowed text around the caret for `EditorInfoCompat.setInitialSurroundingSubText`. */
data class SurroundingWindow(
    val text: String,
    val startOffsetInDocument: Int,
    val selectionStartInWindow: Int,
    val selectionEndInWindow: Int,
)

/**
 * Pure Kotlin IME & cursor state machine (Layer 3) shared by Android's `TertapInputConnection`
 * and JVM unit tests.
 *
 * Designed specifically for Samsung Keyboard (One UI) + Turkish Gboard compatibility:
 * - Batch edit lock defers selection notifications and redraws until `batchDepth == 0`.
 * - Intermediate `setComposingText` updates stage a reversible preview on [TertapDocument]
 *   so Layer 1's Undo stack is never polluted; committing writes one clean Undo step.
 * - Windowed `getTextBeforeCursor` / `getTextAfterCursor` never copies the full document.
 * - Every cursor step and deletion snaps outward to `BreakIterator` grapheme boundaries
 *   (`tr-TR`), so surrogate pairs, emojis, and combining Turkish marks are never split.
 * - Every external intervention clears composing and requests `restartInput`.
 */
class TertapImeController @JvmOverloads constructor(
    initialDocument: TertapDocument = TertapDocument(),
    private val callbacks: ImeHostCallbacks = NO_OP_CALLBACKS,
) {
    var document: TertapDocument = initialDocument
        private set

    var readOnly: Boolean = false

    /** Layer 8 automatic Turkish typographic punctuation (default ON; applies ONLY to live single-char typing). */
    var smartPunctuationEnabled: Boolean = true

    /** Re-entrancy lock guarding smart punctuation replacements from triggering recursively. */
    private var isTransformingSmartPunctuation: Boolean = false

    /** Armed single-step Backspace revert for the immediately preceding smart punctuation transform. */
    var pendingSmartUndo: PendingSmartUndo? = null
        private set

    var selectionStart: Int = 0
        private set
    var selectionEnd: Int = 0
        private set

    var composingStart: Int = -1
        private set
    var composingEnd: Int = -1
        private set

    private var composingOriginStart: Int = -1
    private var composingOriginEnd: Int = -1
    private var composingActive: Boolean = false

    var batchDepth: Int = 0
        private set
    private var dirtyDuringBatch: Boolean = false
    private var committedDuringBatch: Boolean = false
    private var selectionChangedDuringBatch: Boolean = false

    val selMin: Int get() = minOf(selectionStart, selectionEnd)
    val selMax: Int get() = maxOf(selectionStart, selectionEnd)
    val cursorOffset: Int get() = selectionEnd
    val hasSelection: Boolean get() = selectionStart != selectionEnd
    val hasComposing: Boolean get() = composingActive && composingStart >= 0 && composingEnd >= composingStart

    // -------------------------------------------------------------- lifecycle

    /** Replaces the bound document (external change: clears composing and restarts input). */
    @JvmOverloads
    fun bindDocument(newDocument: TertapDocument, initialCursor: Int = 0) {
        clearComposingFlagsOnly()
        pendingSmartUndo = null
        document = newDocument
        val safe = snapFloor(initialCursor.coerceIn(0, document.length))
        selectionStart = safe
        selectionEnd = safe
        batchDepth = 0
        dirtyDuringBatch = false
        committedDuringBatch = false
        selectionChangedDuringBatch = false
        callbacks.onDocumentChanged(contentCommitted = false)
        callbacks.onRequestRestartInput()
    }

    /** Restores a saved [EditorStateSnapshot] safely clamped to document bounds. */
    fun restoreState(snapshot: EditorStateSnapshot, maxScrollYPt: Float): EditorStateSnapshot {
        val clamped = snapshot.clampTo(document, maxScrollYPt)
        moveCursorExternally(clamped.cursorOffset)
        return clamped
    }

    /** Focus left the canvas (e.g. user swiped to command bar): finish composing & sync IME. */
    fun onFocusLost() {
        val hadComposing = composingActive || document.hasComposingPreview
        if (hadComposing) {
            val committed = document.commitComposingPreview() != null
            clearComposingFlagsOnly()
            if (committed) callbacks.onDocumentChanged(contentCommitted = true)
            callbacks.onRequestRestartInput()
        }
    }

    fun closeConnection() {
        batchDepth = 0
        dirtyDuringBatch = false
        committedDuringBatch = false
        selectionChangedDuringBatch = false
        if (composingActive || document.hasComposingPreview) {
            finishComposingText()
        }
    }

    // -------------------------------------------------------------- IME ops

    fun beginBatchEdit(): Boolean {
        batchDepth++
        return true
    }

    fun endBatchEdit(): Boolean {
        if (batchDepth > 0) batchDepth--
        if (batchDepth == 0) {
            flushBatchNotifications()
        }
        return batchDepth > 0
    }

    fun commitText(text: CharSequence?, newCursorPosition: Int): Boolean {
        if (readOnly) return false
        val clean = TurkishTextRules.normalize(text?.toString().orEmpty())
        pendingSmartUndo = null

        val replaceStart: Int
        val replaceEnd: Int
        if (composingActive) {
            if (document.hasComposingPreview) {
                document.discardComposingPreview()
                replaceStart = composingOriginStart.coerceIn(0, document.length)
                replaceEnd = composingOriginEnd.coerceIn(replaceStart, document.length)
            } else {
                replaceStart = composingStart.coerceIn(0, document.length)
                replaceEnd = composingEnd.coerceIn(replaceStart, document.length)
            }
            clearComposingFlagsOnly()
        } else {
            replaceStart = selMin.coerceIn(0, document.length)
            replaceEnd = selMax.coerceIn(replaceStart, document.length)
        }

        // Layer 8: Live single-character Turkish typographic punctuation (with re-entrancy guard).
        if (smartPunctuationEnabled &&
            !isTransformingSmartPunctuation &&
            clean.length == 1 &&
            newCursorPosition == 1
        ) {
            val pIdx = document.paragraphIndexAt(replaceStart)
            val base = document.paragraphStart(pIdx)
            val paraText = document.paragraph(pIdx).text
            val localOffset = (replaceStart - base).coerceIn(0, paraText.length)
            val smart = TurkishSmartPunctuation.evaluate(
                paragraphText = paraText,
                localOffset = localOffset,
                typedChar = clean[0],
                hasSelection = replaceEnd > replaceStart,
            )
            if (smart != null) {
                isTransformingSmartPunctuation = true
                try {
                    val effStart = (replaceStart - smart.deleteBefore).coerceAtLeast(base)
                    document.replace(effStart, replaceEnd, smart.replacement)
                    val newEnd = snapFloor((effStart + smart.replacement.length).coerceIn(0, document.length))
                    selectionStart = newEnd
                    selectionEnd = newEnd
                    if (smart.rawAsciiForUndo.isNotEmpty()) {
                        pendingSmartUndo = PendingSmartUndo(
                            startOffset = effStart,
                            endOffset = newEnd,
                            transformedText = smart.replacement,
                            rawAscii = smart.rawAsciiForUndo,
                        )
                    }
                    notifyEdit(committed = true)
                    return true
                } finally {
                    isTransformingSmartPunctuation = false
                }
            }
        }

        val prevLen = document.length
        document.replace(replaceStart, replaceEnd, clean)
        val actualInsertedLen = (document.length - prevLen) + (replaceEnd - replaceStart)
        val rawCaret = if (newCursorPosition > 0) {
            replaceStart + actualInsertedLen + newCursorPosition - 1
        } else {
            replaceStart + newCursorPosition
        }
        val safeCaret = snapFloor(rawCaret.coerceIn(0, document.length))
        selectionStart = safeCaret
        selectionEnd = safeCaret

        notifyEdit(committed = true)
        return true
    }

    fun setComposingText(text: CharSequence?, newCursorPosition: Int): Boolean {
        if (readOnly) return false
        pendingSmartUndo = null
        val clean = TurkishTextRules.normalize(text?.toString().orEmpty())

        if (!composingActive) {
            composingOriginStart = selMin.coerceIn(0, document.length)
            composingOriginEnd = selMax.coerceIn(composingOriginStart, document.length)
            composingActive = true
        }

        val newEnd = document.updateComposingPreview(composingOriginStart, composingOriginEnd, clean)
        if (newEnd > composingOriginStart) {
            composingStart = composingOriginStart
            composingEnd = newEnd
        } else if (composingOriginStart == composingOriginEnd && !document.hasComposingPreview) {
            // Back to original empty insertion point -> no active composing underline.
            clearComposingFlagsOnly()
        } else {
            // Preview deleted original region to empty; keep composingActive until finish/commit.
            composingStart = composingOriginStart
            composingEnd = composingOriginStart
        }

        val rawCaret = if (newCursorPosition > 0) {
            newEnd + newCursorPosition - 1
        } else {
            composingOriginStart + newCursorPosition
        }
        val safeCaret = snapFloor(rawCaret.coerceIn(0, document.length))
        selectionStart = safeCaret
        selectionEnd = safeCaret

        notifyEdit(committed = false)
        return true
    }

    fun setComposingRegion(start: Int, end: Int): Boolean {
        if (readOnly) return false
        val committedPrev = document.commitComposingPreview() != null
        val lo = minOf(start, end).coerceIn(0, document.length)
        val hi = maxOf(start, end).coerceIn(0, document.length)
        val safeStart = snapFloor(lo)
        val safeEnd = snapCeil(hi)
        if (safeStart < safeEnd) {
            composingActive = true
            composingStart = safeStart
            composingEnd = safeEnd
            composingOriginStart = safeStart
            composingOriginEnd = safeEnd
        } else {
            clearComposingFlagsOnly()
        }
        if (committedPrev) {
            notifyEdit(committed = true)
        } else {
            notifySelectionOnly()
        }
        return true
    }

    fun finishComposingText(): Boolean {
        val committed = document.commitComposingPreview() != null
        val hadComposing = composingActive
        clearComposingFlagsOnly()
        if (committed) {
            notifyEdit(committed = true)
        } else if (hadComposing) {
            notifySelectionOnly()
        }
        return true
    }

    /**
     * Deletes [beforeLength] UTF-16 units before and [afterLength] UTF-16 units after selection,
     * expanding OUTWARD to `BreakIterator` grapheme boundaries so surrogate pairs, emojis, and
     * combining Turkish marks are NEVER split.
     */
    fun deleteSurroundingText(beforeLength: Int, afterLength: Int): Boolean {
        if (readOnly) return false
        val before = beforeLength.coerceAtLeast(0)
        val after = afterLength.coerceAtLeast(0)
        if (before == 0 && after == 0) return true

        val hadPreview = document.commitComposingPreview() != null
        clearComposingFlagsOnly()

        if (!hadPreview && before == 1 && after == 0 && !hasSelection && tryRevertPendingSmartUndo()) {
            return true
        }
        pendingSmartUndo = null

        val curMin = selMin.coerceIn(0, document.length)
        val curMax = selMax.coerceIn(curMin, document.length)
        val delBeforeStart = if (before > 0) snapFloor((curMin - before).coerceAtLeast(0)) else curMin
        val delAfterEnd = if (after > 0) snapCeil((curMax + after).coerceAtMost(document.length)) else curMax

        if (delBeforeStart == curMin && delAfterEnd == curMax) {
            if (hadPreview) notifyEdit(committed = true)
            return true
        }

        val selectedLen = curMax - curMin
        document.transaction("deleteSurrounding") {
            if (delAfterEnd > curMax) delete(curMax, delAfterEnd)
            if (curMin > delBeforeStart) delete(delBeforeStart, curMin)
        }
        selectionStart = delBeforeStart
        selectionEnd = (delBeforeStart + selectedLen).coerceIn(0, document.length)
        notifyEdit(committed = true)
        return true
    }

    /**
     * Deletes [beforeLength] Unicode code points before and [afterLength] code points after
     * selection, snapped outward to full `BreakIterator` grapheme boundaries.
     */
    fun deleteSurroundingTextInCodePoints(beforeLength: Int, afterLength: Int): Boolean {
        if (readOnly) return false
        val beforeCp = beforeLength.coerceAtLeast(0)
        val afterCp = afterLength.coerceAtLeast(0)
        if (beforeCp == 0 && afterCp == 0) return true

        document.commitComposingPreview()
        clearComposingFlagsOnly()

        val curMin = selMin.coerceIn(0, document.length)
        val curMax = selMax.coerceIn(curMin, document.length)

        var targetStart = curMin
        repeat(beforeCp) {
            if (targetStart <= 0) return@repeat
            targetStart = stepBackCodePoint(targetStart)
        }
        targetStart = snapFloor(targetStart)

        var targetEnd = curMax
        repeat(afterCp) {
            if (targetEnd >= document.length) return@repeat
            targetEnd = stepForwardCodePoint(targetEnd)
        }
        targetEnd = snapCeil(targetEnd)

        val beforeUtf16 = curMin - targetStart
        val afterUtf16 = targetEnd - curMax
        return deleteSurroundingText(beforeUtf16, afterUtf16)
    }

    fun setSelection(start: Int, end: Int): Boolean {
        pendingSmartUndo = null
        val safeStart = snapFloor(start.coerceIn(0, document.length))
        val safeEnd = snapFloor(end.coerceIn(0, document.length))
        if (safeStart == selectionStart && safeEnd == selectionEnd) return true
        selectionStart = safeStart
        selectionEnd = safeEnd
        notifySelectionOnly()
        return true
    }

    /** Windowed read before cursor; NEVER copies the whole document. */
    @JvmOverloads
    fun getTextBeforeCursor(n: Int, maxWindow: Int = MAX_IME_WINDOW_CHARS): String {
        if (n <= 0) return ""
        val count = n.coerceAtMost(maxWindow)
        val end = selMin.coerceIn(0, document.length)
        val start = (end - count).coerceAtLeast(0)
        return document.text(start, end)
    }

    /** Windowed read after cursor; NEVER copies the whole document. */
    @JvmOverloads
    fun getTextAfterCursor(n: Int, maxWindow: Int = MAX_IME_WINDOW_CHARS): String {
        if (n <= 0) return ""
        val count = n.coerceAtMost(maxWindow)
        val start = selMax.coerceIn(0, document.length)
        val end = (start + count).coerceAtMost(document.length)
        return document.text(start, end)
    }

    /** Returns selected slice (window-capped for IME), or `null` when selection is collapsed. */
    fun getSelectedText(): String? {
        val s = selMin.coerceIn(0, document.length)
        val e = selMax.coerceIn(s, document.length)
        if (s == e) return null
        val cappedEnd = minOf(e, s + MAX_IME_WINDOW_CHARS)
        return document.text(s, cappedEnd)
    }

    /** Returns the full selected slice without IME window truncation (for clipboard Copy/Cut). */
    fun getFullSelectedText(): String? {
        val s = selMin.coerceIn(0, document.length)
        val e = selMax.coerceIn(s, document.length)
        if (s == e) return null
        return document.text(s, e)
    }

    /** Returns a bounded window around the caret for `EditorInfoCompat.setInitialSurroundingSubText`. */
    @JvmOverloads
    fun surroundingWindow(radius: Int = INITIAL_SURROUNDING_RADIUS): SurroundingWindow {
        val s = selMin.coerceIn(0, document.length)
        val e = selMax.coerceIn(s, document.length)
        val winStart = (s - radius).coerceAtLeast(0)
        val winEnd = (e + radius).coerceAtMost(document.length)
        val slice = document.text(winStart, winEnd)
        return SurroundingWindow(
            text = slice,
            startOffsetInDocument = winStart,
            selectionStartInWindow = s - winStart,
            selectionEndInWindow = e - winStart,
        )
    }

    // --------------------------------------------------- external interventions

    /**
     * Moves caret due to user tap, DPAD, or state restoration.
     * Clears active composing cleanly and fires `onRequestRestartInput()` so Samsung Keyboard
     * never pastes its old composing buffer at the new caret position.
     */
    fun moveCursorExternally(offset: Int) {
        pendingSmartUndo = null
        val committed = document.commitComposingPreview() != null
        val hadComposing = composingActive
        clearComposingFlagsOnly()
        val safe = snapFloor(offset.coerceIn(0, document.length))
        val moved = safe != selectionStart || safe != selectionEnd
        selectionStart = safe
        selectionEnd = safe
        if (committed) {
            callbacks.onDocumentChanged(contentCommitted = true)
        }
        if (hadComposing || moved || committed) {
            callbacks.onRequestRestartInput()
        }
    }

    /**
     * Updates selection range from custom handle dragging or Select All (clamped to `0..length`
     * and snapped to grapheme boundaries; commits any active composing preview first).
     */
    fun setSelectionExternally(start: Int, end: Int) {
        pendingSmartUndo = null
        val committed = document.commitComposingPreview() != null
        val hadComposing = composingActive
        clearComposingFlagsOnly()
        val safeStart = snapFloor(start.coerceIn(0, document.length))
        val safeEnd = snapFloor(end.coerceIn(0, document.length))
        val changed = safeStart != selectionStart || safeEnd != selectionEnd
        selectionStart = safeStart
        selectionEnd = safeEnd
        if (committed) {
            callbacks.onDocumentChanged(contentCommitted = true)
        }
        if (hadComposing || committed) {
            callbacks.onRequestRestartInput()
        } else if (changed) {
            notifySelectionOnly()
        }
    }

    /**
     * Selects the Turkish word surrounding [docOffset] (recognizing `çğıöşüÇĞİÖŞÜâîû`).
     * Safely returns `false` without crashing on empty documents or blank whitespace.
     */
    fun selectWordAt(docOffset: Int): Boolean {
        pendingSmartUndo = null
        val committed = document.commitComposingPreview() != null
        val hadComposing = composingActive
        clearComposingFlagsOnly()
        if (committed) callbacks.onDocumentChanged(contentCommitted = true)
        if (document.length == 0) {
            selectionStart = 0
            selectionEnd = 0
            if (hadComposing || committed) callbacks.onRequestRestartInput()
            return false
        }
        val clamped = docOffset.coerceIn(0, document.length)
        val pIdx = document.paragraphIndexAt(clamped)
        val base = document.paragraphStart(pIdx)
        val paraText = document.paragraph(pIdx).text
        val local = (clamped - base).coerceIn(0, paraText.length)
        val range = TurkishSmartPunctuation.wordBoundsAt(paraText, local)
        if (range == null) {
            if (hadComposing || committed) callbacks.onRequestRestartInput()
            return false
        }
        selectionStart = snapFloor((base + range.first).coerceIn(0, document.length))
        selectionEnd = snapCeil((base + range.last + 1).coerceIn(selectionStart, document.length))
        if (hadComposing || committed) {
            callbacks.onRequestRestartInput()
        } else {
            notifySelectionOnly()
        }
        return selectionEnd > selectionStart
    }

    fun moveLeft() = moveCursorExternally(if (hasSelection) selMin else previousGrapheme(cursorOffset))

    fun moveRight() = moveCursorExternally(if (hasSelection) selMax else nextGrapheme(cursorOffset))

    fun performUndo(): Boolean {
        if (readOnly) return false
        pendingSmartUndo = null
        document.commitComposingPreview()
        clearComposingFlagsOnly()
        val op = document.undo() ?: return false
        val safe = snapFloor(op.caretAfterUndo.coerceIn(0, document.length))
        selectionStart = safe
        selectionEnd = safe
        callbacks.onDocumentChanged(contentCommitted = true)
        callbacks.onRequestRestartInput()
        return true
    }

    fun performRedo(): Boolean {
        if (readOnly) return false
        pendingSmartUndo = null
        document.commitComposingPreview()
        clearComposingFlagsOnly()
        val op = document.redo() ?: return false
        val safe = snapFloor(op.caretAfterRedo.coerceIn(0, document.length))
        selectionStart = safe
        selectionEnd = safe
        callbacks.onDocumentChanged(contentCommitted = true)
        callbacks.onRequestRestartInput()
        return true
    }

    /** Programmatic insertion from toolbar keys (`— `, `"`, `'`, `…`). Never runs smart punctuation. */
    fun insertProgrammatically(text: String) {
        if (readOnly) return
        pendingSmartUndo = null
        document.commitComposingPreview()
        clearComposingFlagsOnly()
        val s = selMin.coerceIn(0, document.length)
        val e = selMax.coerceIn(s, document.length)
        val clean = TurkishTextRules.normalize(text)
        val prevLen = document.length
        document.replace(s, e, clean)
        val insertedLen = (document.length - prevLen) + (e - s)
        val safe = snapFloor((s + insertedLen).coerceIn(0, document.length))
        selectionStart = safe
        selectionEnd = safe
        callbacks.onDocumentChanged(contentCommitted = true)
        callbacks.onRequestRestartInput()
    }

    /** Pastes clipboard text verbatim (normalized NFC/LF, strictly bypassing smart punctuation). */
    fun pasteText(text: String) = insertProgrammatically(text)

    /** Cuts the active selection, returning the removed text (or `null` when read-only / no selection). */
    fun deleteSelectionForCut(): String? {
        if (readOnly || !hasSelection) return null
        pendingSmartUndo = null
        document.commitComposingPreview()
        clearComposingFlagsOnly()
        val s = selMin.coerceIn(0, document.length)
        val e = selMax.coerceIn(s, document.length)
        if (s == e) return null
        val cut = document.text(s, e)
        document.delete(s, e)
        selectionStart = s
        selectionEnd = s
        callbacks.onDocumentChanged(contentCommitted = true)
        callbacks.onRequestRestartInput()
        return cut
    }

    // --------------------------------------------------------- raw KeyEvent ops

    /** Raw `KEYCODE_DEL`: reverts armed smart punctuation or deletes selection / one grapheme before caret. */
    fun handleBackspaceKey(): Boolean {
        if (readOnly) return false
        val hadPreview = document.commitComposingPreview() != null
        clearComposingFlagsOnly()
        if (hasSelection) {
            pendingSmartUndo = null
            val s = selMin.coerceIn(0, document.length)
            val e = selMax.coerceIn(s, document.length)
            document.delete(s, e)
            selectionStart = s
            selectionEnd = s
            notifyEdit(committed = true)
            return true
        }
        if (!hadPreview && tryRevertPendingSmartUndo()) {
            return true
        }
        pendingSmartUndo = null
        val cur = cursorOffset.coerceIn(0, document.length)
        if (cur == 0) return true
        val prev = previousGrapheme(cur)
        document.delete(prev, cur)
        selectionStart = prev
        selectionEnd = prev
        notifyEdit(committed = true)
        return true
    }

    /** Raw `KEYCODE_FORWARD_DEL`: deletes selection or one full grapheme after caret. */
    fun handleForwardDeleteKey(): Boolean {
        if (readOnly) return false
        pendingSmartUndo = null
        document.commitComposingPreview()
        clearComposingFlagsOnly()
        if (hasSelection) {
            val s = selMin.coerceIn(0, document.length)
            val e = selMax.coerceIn(s, document.length)
            document.delete(s, e)
            selectionStart = s
            selectionEnd = s
            notifyEdit(committed = true)
            return true
        }
        val cur = cursorOffset.coerceIn(0, document.length)
        if (cur >= document.length) return true
        val next = nextGrapheme(cur)
        document.delete(cur, next)
        selectionStart = cur
        selectionEnd = cur
        notifyEdit(committed = true)
        return true
    }

    /** Reverts an immediately preceding smart punctuation replacement back to its raw ASCII text. */
    private fun tryRevertPendingSmartUndo(): Boolean {
        val pending = pendingSmartUndo ?: return false
        pendingSmartUndo = null
        if (isTransformingSmartPunctuation || hasSelection) return false
        val cur = cursorOffset
        if (cur != pending.endOffset) return false
        if (pending.startOffset < 0 || pending.endOffset > document.length) return false
        if (document.text(pending.startOffset, pending.endOffset) != pending.transformedText) return false

        isTransformingSmartPunctuation = true
        try {
            document.replace(pending.startOffset, pending.endOffset, pending.rawAscii)
            val restoredCaret = snapFloor((pending.startOffset + pending.rawAscii.length).coerceIn(0, document.length))
            selectionStart = restoredCaret
            selectionEnd = restoredCaret
            notifyEdit(committed = true)
            return true
        } finally {
            isTransformingSmartPunctuation = false
        }
    }

    fun handleEnterKey(): Boolean = commitText("\n", 1)

    fun handleUnicodeChar(codePoint: Int): Boolean {
        if (readOnly || codePoint <= 0) return false
        return commitText(String(Character.toChars(codePoint)), 1)
    }

    // --------------------------------------------------- grapheme helpers

    fun snapFloor(offset: Int): Int {
        val clamped = offset.coerceIn(0, document.length)
        val p = document.paragraphIndexAt(clamped)
        val base = document.paragraphStart(p)
        val paraText = document.paragraph(p).text
        return base + Graphemes.floor(paraText, clamped - base)
    }

    fun snapCeil(offset: Int): Int {
        val clamped = offset.coerceIn(0, document.length)
        val p = document.paragraphIndexAt(clamped)
        val base = document.paragraphStart(p)
        val paraText = document.paragraph(p).text
        return base + Graphemes.ceil(paraText, clamped - base)
    }

    fun previousGrapheme(offset: Int): Int {
        val clamped = offset.coerceIn(0, document.length)
        if (clamped == 0) return 0
        val p = document.paragraphIndexAt(clamped)
        val base = document.paragraphStart(p)
        val local = clamped - base
        if (local == 0) return clamped - 1 // cross '\n' to end of previous paragraph
        return base + Graphemes.previous(document.paragraph(p).text, local)
    }

    fun nextGrapheme(offset: Int): Int {
        val clamped = offset.coerceIn(0, document.length)
        if (clamped >= document.length) return document.length
        val p = document.paragraphIndexAt(clamped)
        val base = document.paragraphStart(p)
        val paraText = document.paragraph(p).text
        val local = clamped - base
        if (local >= paraText.length) return clamped + 1 // cross '\n' to start of next paragraph
        return base + Graphemes.next(paraText, local)
    }

    // --------------------------------------------------------- internals

    private fun stepBackCodePoint(offset: Int): Int {
        if (offset <= 0) return 0
        val p = document.paragraphIndexAt(offset)
        val base = document.paragraphStart(p)
        val local = offset - base
        if (local == 0) return offset - 1
        val text = document.paragraph(p).text
        val cp = Character.codePointBefore(text, local)
        return (offset - Character.charCount(cp)).coerceAtLeast(0)
    }

    private fun stepForwardCodePoint(offset: Int): Int {
        if (offset >= document.length) return document.length
        val p = document.paragraphIndexAt(offset)
        val base = document.paragraphStart(p)
        val text = document.paragraph(p).text
        val local = offset - base
        if (local >= text.length) return offset + 1
        val cp = Character.codePointAt(text, local)
        return (offset + Character.charCount(cp)).coerceAtMost(document.length)
    }

    private fun clearComposingFlagsOnly() {
        composingActive = false
        composingStart = -1
        composingEnd = -1
        composingOriginStart = -1
        composingOriginEnd = -1
    }

    private fun notifyEdit(committed: Boolean) {
        if (batchDepth > 0) {
            dirtyDuringBatch = true
            if (committed) committedDuringBatch = true
            selectionChangedDuringBatch = true
            return
        }
        callbacks.onDocumentChanged(contentCommitted = committed)
        emitSelectionUpdate()
    }

    private fun notifySelectionOnly() {
        if (batchDepth > 0) {
            selectionChangedDuringBatch = true
            return
        }
        emitSelectionUpdate()
    }

    private fun flushBatchNotifications() {
        val dirty = dirtyDuringBatch
        val committed = committedDuringBatch
        val selChanged = selectionChangedDuringBatch
        dirtyDuringBatch = false
        committedDuringBatch = false
        selectionChangedDuringBatch = false

        if (dirty) callbacks.onDocumentChanged(contentCommitted = committed)
        if (selChanged) emitSelectionUpdate()
    }

    private fun emitSelectionUpdate() {
        val cStart = if (hasComposing && composingStart < composingEnd) composingStart else -1
        val cEnd = if (hasComposing && composingStart < composingEnd) composingEnd else -1
        callbacks.onUpdateSelection(selectionStart, selectionEnd, cStart, cEnd)
    }

    companion object {
        const val MAX_IME_WINDOW_CHARS: Int = 4096
        const val INITIAL_SURROUNDING_RADIUS: Int = 1024

        private val NO_OP_CALLBACKS = object : ImeHostCallbacks {
            override fun onDocumentChanged(contentCommitted: Boolean) {}
            override fun onUpdateSelection(selStart: Int, selEnd: Int, composingStart: Int, composingEnd: Int) {}
            override fun onRequestRestartInput() {}
        }
    }
}
