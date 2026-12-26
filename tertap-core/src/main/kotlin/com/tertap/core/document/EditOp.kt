package com.tertap.core.document

/**
 * Exact, reversible record of one paragraph-level change: the paragraphs in
 * `[index, index + removed.size)` were replaced by [inserted].
 *
 * Paragraphs are immutable, so storing them is cheap and undo restores the
 * previous state bit for bit (including NFC merges done by the entry gate).
 */
internal class ParagraphSplice(
    val index: Int,
    val removed: List<StyledParagraph>,
    val inserted: List<StyledParagraph>,
) {
    fun redo(paragraphs: MutableList<StyledParagraph>) = swap(paragraphs, removed, inserted)
    fun undo(paragraphs: MutableList<StyledParagraph>) = swap(paragraphs, inserted, removed)

    private fun swap(paragraphs: MutableList<StyledParagraph>, from: List<StyledParagraph>, to: List<StyledParagraph>) {
        check(index + from.size <= paragraphs.size) { "History out of sync with document" }
        for (k in from.indices) check(paragraphs[index + k] === from[k]) { "History out of sync with document" }
        val window = paragraphs.subList(index, index + from.size)
        window.clear()
        window.addAll(to)
    }
}

/** An undoable document operation. */
sealed class EditOp {
    /** Suggested caret offset after this operation is undone. */
    abstract val caretAfterUndo: Int

    /** Suggested caret offset after this operation is (re)done. */
    abstract val caretAfterRedo: Int

    internal abstract fun redo(paragraphs: MutableList<StyledParagraph>)
    internal abstract fun undo(paragraphs: MutableList<StyledParagraph>)
}

/** Shared plumbing for single operations that own exactly one splice. */
sealed class SpliceOp : EditOp() {
    internal abstract val splice: ParagraphSplice
    override fun redo(paragraphs: MutableList<StyledParagraph>) = splice.redo(paragraphs)
    override fun undo(paragraphs: MutableList<StyledParagraph>) = splice.undo(paragraphs)
}

/** Insertion of [text] (already normalized) at [offset] with [style]. */
class InsertOp internal constructor(
    val offset: Int,
    val text: String,
    val style: RunStyle,
    /** Caret right after the inserted text, in the post-edit document. */
    val caretAfter: Int,
    override val splice: ParagraphSplice,
) : SpliceOp() {
    override val caretAfterUndo: Int get() = offset
    override val caretAfterRedo: Int get() = caretAfter
    override fun toString() = "InsertOp(offset=$offset, text=\"$text\", style=$style)"
}

/** Deletion of `[start, end)`; [deleted] is the removed plain text (paragraph breaks as `\n`). */
class DeleteOp internal constructor(
    val start: Int,
    val end: Int,
    val deleted: String,
    override val splice: ParagraphSplice,
) : SpliceOp() {
    override val caretAfterUndo: Int get() = end
    override val caretAfterRedo: Int get() = start
    override fun toString() = "DeleteOp(start=$start, end=$end, deleted=\"$deleted\")"
}

/** [style] switched on/off over `[start, end)` (snapped outward to grapheme boundaries). */
class StyleOp internal constructor(
    val start: Int,
    val end: Int,
    val style: RunStyle,
    val enabled: Boolean,
    override val splice: ParagraphSplice,
) : SpliceOp() {
    override val caretAfterUndo: Int get() = end
    override val caretAfterRedo: Int get() = end
    override fun toString() = "StyleOp(start=$start, end=$end, style=$style, enabled=$enabled)"
}

/**
 * Several operations undone and redone as one step, produced by
 * [TertapDocument.beginTransaction] / [TertapDocument.endTransaction].
 */
class GroupOp internal constructor(val label: String?, val ops: List<EditOp>) : EditOp() {
    init {
        require(ops.isNotEmpty()) { "Empty group" }
    }

    override val caretAfterUndo: Int get() = ops.first().caretAfterUndo
    override val caretAfterRedo: Int get() = ops.last().caretAfterRedo

    override fun redo(paragraphs: MutableList<StyledParagraph>) = ops.forEach { it.redo(paragraphs) }
    override fun undo(paragraphs: MutableList<StyledParagraph>) = ops.asReversed().forEach { it.undo(paragraphs) }
    override fun toString() = "GroupOp(label=$label, ops=$ops)"
}
