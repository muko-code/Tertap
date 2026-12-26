package com.tertap.core.document

import com.tertap.core.text.Graphemes
import com.tertap.core.text.TurkishTextRules
import java.util.ArrayDeque
import java.util.Collections

/**
 * Pure Kotlin document core of Tertap (no `android.*` dependency).
 *
 * The document is a list of [StyledParagraph]s. It is addressed with a single
 * linear UTF-16 offset space in which paragraphs are joined by one `\n`, i.e.
 * offsets match [text] exactly.
 *
 * Invariants:
 * - there is always at least one (possibly empty) paragraph;
 * - all text is Unicode NFC; every insertion passes the
 *   [TurkishTextRules.normalize] gate and the touched paragraphs are re-normalized,
 *   so combining marks typed separately merge into their base letter;
 * - runs are canonical (see [StyledParagraph.of]).
 *
 * Every mutation is recorded as an [EditOp] on an undo stack. A new edit clears
 * the redo stack. [beginTransaction] / [endTransaction] group several edits
 * into one undo step (hook for word/pause based grouping of the input layer).
 */
class TertapDocument @JvmOverloads constructor(
    initial: List<StyledParagraph> = listOf(StyledParagraph.EMPTY),
    /** Maximum number of undo steps kept; the oldest are discarded first. */
    val maxUndo: Int = DEFAULT_MAX_UNDO,
) {
    private val paragraphs = ArrayList<StyledParagraph>()
    private val past = ArrayDeque<EditOp>()
    private val future = ArrayDeque<EditOp>()

    private var starts: IntArray? = null
    private var headingIndex: List<Heading>? = null

    private var transactionDepth = 0
    private var transactionLabel: String? = null
    private val transactionOps = ArrayList<EditOp>()

    private var composingPreviewOp: EditOp? = null
    private var capturingPreview = false
    private val previewOps = ArrayList<EditOp>()

    /** True while an uncommitted IME composing preview is active. */
    val hasComposingPreview: Boolean get() = composingPreviewOp != null

    /** Incremented on every change of content (edits, undo, redo). */
    var version: Long = 0
        private set

    init {
        require(maxUndo > 0) { "maxUndo must be positive" }
        initial.mapTo(paragraphs) { it.normalized() }
        if (paragraphs.isEmpty()) paragraphs.add(StyledParagraph.EMPTY)
    }

    // ------------------------------------------------------------------ reading

    /** Live read-only view of the paragraphs. */
    val paragraphList: List<StyledParagraph> = Collections.unmodifiableList(paragraphs)

    val paragraphCount: Int get() = paragraphs.size

    /** Total length in UTF-16 units, paragraph separators included. */
    val length: Int get() = paragraphStarts().let { it[it.size - 1] + paragraphs.last().length }

    fun paragraph(index: Int): StyledParagraph = paragraphs[index]

    /** Whole document text, paragraphs separated by `\n`. */
    fun text(): String = paragraphs.joinToString("\n") { it.text }

    /** Text of `[start, end)`. */
    fun text(start: Int, end: Int): String {
        checkRange(start, end)
        return fragment(start, end).joinToString("\n") { it.text }
    }

    /** Document offset of the first character of paragraph [index]. */
    fun paragraphStart(index: Int): Int = paragraphStarts()[index]

    /** Index of the paragraph containing [offset] (an offset at a paragraph end belongs to that paragraph). */
    fun paragraphIndexAt(offset: Int): Int {
        checkOffset(offset)
        val s = paragraphStarts()
        var lo = 0
        var hi = s.size - 1
        while (lo < hi) {
            val mid = (lo + hi + 1) ushr 1
            if (s[mid] <= offset) lo = mid else hi = mid - 1
        }
        return lo
    }

    /** Style of the character at [offset] (at a paragraph end, the style of its last character). */
    fun styleAt(offset: Int): RunStyle {
        val p = paragraphIndexAt(offset)
        return paragraphs[p].styleAt(offset - paragraphStart(p))
    }

    /** The styled content of `[start, end)`, one entry per touched paragraph. */
    fun fragment(start: Int, end: Int): List<StyledParagraph> {
        checkRange(start, end)
        val first = paragraphIndexAt(start)
        val last = paragraphIndexAt(end)
        return (first..last).map { i ->
            val p = paragraphs[i]
            val base = paragraphStart(i)
            val s = if (i == first) start - base else 0
            val e = if (i == last) end - base else p.length
            StyledParagraph.of(p.slice(s, e))
        }
    }

    /** Live index of `#`, `##`, `###` paragraphs, in document order. */
    fun headings(): List<Heading> {
        headingIndex?.let { return it }
        val out = ArrayList<Heading>()
        val s = paragraphStarts()
        for (i in paragraphs.indices) {
            val p = paragraphs[i]
            val level = p.headingLevel
            if (level == 0) continue
            var titleStart = level
            while (titleStart < p.length && (p.text[titleStart] == ' ' || p.text[titleStart] == '\t')) titleStart++
            val raw = p.text.substring(titleStart)
            val title = raw.trim()
            val lead = raw.length - raw.trimStart().length
            out.add(Heading(level, title, i, s[i], s[i] + titleStart + lead))
        }
        return Collections.unmodifiableList(out).also { headingIndex = it }
    }

    // ---------------------------------------------------------------- mutations

    /**
     * Inserts [text] at [offset]. The text is NFC-normalized and its line breaks
     * (`\r\n`, `\r`, U+2028, U+2029, `\n`) split paragraphs.
     *
     * @param style style of the new text; `null` inherits [StyledParagraph.insertionStyle].
     * @return the recorded operation, or `null` when [text] is empty.
     */
    @JvmOverloads
    fun insert(offset: Int, text: String, style: RunStyle? = null): InsertOp? {
        checkOffset(offset)
        checkSurrogate(offset)
        val clean = TurkishTextRules.normalize(text)
        if (clean.isEmpty()) return null
        val index = paragraphIndexAt(offset)
        val base = paragraphStart(index)
        val local = offset - base
        val old = paragraphs[index]
        val runStyle = style ?: old.insertionStyle(local)
        val left = old.slice(0, local)
        val right = old.slice(local, old.length)
        val lines = clean.split('\n')

        val created = ArrayList<StyledParagraph>(lines.size)
        if (lines.size == 1) {
            created.add(StyledParagraph.of(left + StyledRun(lines[0], runStyle) + right).normalized())
        } else {
            created.add(StyledParagraph.of(left + StyledRun(lines[0], runStyle)).normalized())
            for (k in 1 until lines.size - 1) created.add(StyledParagraph.plain(lines[k], runStyle).normalized())
            created.add(StyledParagraph.of(listOf(StyledRun(lines.last(), runStyle)) + right).normalized())
        }

        val last = created.last()
        val rightText = old.text.substring(local)
        val caretInLast = if (last.text.endsWith(rightText)) last.length - rightText.length
        else minOf(last.length, TurkishTextRules.nfc(
            (if (lines.size == 1) old.text.substring(0, local) else "") + lines.last()).length)
        var caret = base
        for (k in 0 until created.size - 1) caret += created[k].length + 1
        caret += caretInLast

        val op = InsertOp(offset, clean, runStyle, caret, ParagraphSplice(index, listOf(old), created))
        record(op)
        return op
    }

    /**
     * Deletes `[start, end)`, joining paragraphs when the range spans a separator.
     * @return the recorded operation, or `null` for an empty range.
     */
    fun delete(start: Int, end: Int): DeleteOp? {
        checkRange(start, end)
        if (start == end) return null
        checkSurrogate(start)
        checkSurrogate(end)
        val first = paragraphIndexAt(start)
        val last = paragraphIndexAt(end)
        val a = paragraphs[first]
        val b = paragraphs[last]
        val merged = StyledParagraph.of(
            a.slice(0, start - paragraphStart(first)) + b.slice(end - paragraphStart(last), b.length)
        ).normalized()
        val deleted = text(start, end)
        val op = DeleteOp(start, end, deleted, ParagraphSplice(first, ArrayList(paragraphs.subList(first, last + 1)), listOf(merged)))
        record(op)
        return op
    }

    /**
     * Switches [style] on ([enabled] = true) or off over `[start, end)`; see [RunStyle.with].
     * The range is widened to grapheme boundaries so a style never splits a character.
     * @return the recorded operation, or `null` when nothing changes.
     */
    fun applyStyle(start: Int, end: Int, style: RunStyle, enabled: Boolean): StyleOp? {
        checkRange(start, end)
        if (start == end) return null
        val first = paragraphIndexAt(start)
        val last = paragraphIndexAt(end)
        val before = ArrayList(paragraphs.subList(first, last + 1))
        val after = before.mapIndexed { k, p ->
            val i = first + k
            val base = paragraphStart(i)
            var s = if (i == first) start - base else 0
            var e = if (i == last) end - base else p.length
            if (s < e) {
                s = Graphemes.floor(p.text, s)
                e = Graphemes.ceil(p.text, e)
            }
            if (s < e) p.restyle(s, e) { it.with(style, enabled) } else p
        }
        if (after == before) return null
        val op = StyleOp(start, end, style, enabled, ParagraphSplice(first, before, after))
        record(op)
        return op
    }

    /**
     * Replaces `[start, end)` with [text] as one undo step. Without an explicit
     * [style], the new text takes the style of the first replaced character.
     * @return `true` when the document changed.
     */
    @JvmOverloads
    fun replace(start: Int, end: Int, text: String, style: RunStyle? = null): Boolean {
        checkRange(start, end)
        val inherited = style ?: if (start < end) styleAt(start) else null
        return transaction("replace") {
            val removed = delete(start, end) != null
            insert(start, text, inherited) != null || removed
        }
    }

    // -------------------------------------------------------- composing preview

    /**
     * Stages an IME composing edit replacing `[originStart, originEnd)` (in pre-composing
     * coordinates) with [text] WITHOUT pushing onto the Undo stack or clearing Redo.
     *
     * Calling this repeatedly (e.g. during Samsung Keyboard / Gboard word composition)
     * reverts the previous preview and replaces it cleanly, so intermediate composing
     * steps never bloat Undo history. Call [commitComposingPreview] when composing ends.
     *
     * @return the document offset right after the previewed text.
     */
    @JvmOverloads
    fun updateComposingPreview(
        originStart: Int,
        originEnd: Int,
        text: String,
        style: RunStyle? = null,
    ): Int {
        check(transactionDepth == 0) { "Cannot update composing preview inside a transaction" }
        discardComposingPreview()
        checkRange(originStart, originEnd)
        val clean = TurkishTextRules.normalize(text)
        if (clean == text(originStart, originEnd)) {
            return originStart + clean.length
        }
        val inherited = style ?: if (originStart < originEnd) styleAt(originStart) else null
        capturingPreview = true
        previewOps.clear()
        val endOffset: Int
        try {
            delete(originStart, originEnd)
            val ins = insert(originStart, clean, inherited)
            endOffset = ins?.caretAfter ?: originStart
        } finally {
            capturingPreview = false
        }
        composingPreviewOp = when (previewOps.size) {
            0 -> null
            1 -> previewOps[0]
            else -> GroupOp("composing", ArrayList(previewOps))
        }
        previewOps.clear()
        return endOffset
    }

    /**
     * Promotes the active composing preview into a single clean Undo step and clears Redo.
     * @return the committed [EditOp], or `null` if no preview was active.
     */
    fun commitComposingPreview(): EditOp? {
        val op = composingPreviewOp ?: return null
        composingPreviewOp = null
        future.clear()
        if (transactionDepth > 0) transactionOps.add(op) else push(op)
        return op
    }

    /**
     * Reverts the active composing preview cleanly without touching Undo or Redo stacks.
     * @return `true` if a preview was reverted.
     */
    fun discardComposingPreview(): Boolean {
        val op = composingPreviewOp ?: return false
        composingPreviewOp = null
        op.undo(paragraphs)
        changed()
        return true
    }

    // ------------------------------------------------------------- undo / redo

    val canUndo: Boolean get() = transactionDepth == 0 && (past.isNotEmpty() || composingPreviewOp != null)
    val canRedo: Boolean get() = transactionDepth == 0 && composingPreviewOp == null && future.isNotEmpty()
    val undoDepth: Int get() = past.size
    val redoDepth: Int get() = future.size

    /** Undoes the last step. @return the undone operation (for caret placement) or `null`. */
    fun undo(): EditOp? {
        check(transactionDepth == 0) { "Cannot undo inside a transaction" }
        commitComposingPreview()
        val op = past.poll() ?: return null
        op.undo(paragraphs)
        future.push(op)
        changed()
        return op
    }

    /** Redoes the last undone step. @return the redone operation or `null`. */
    fun redo(): EditOp? {
        check(transactionDepth == 0) { "Cannot redo inside a transaction" }
        commitComposingPreview()
        val op = future.poll() ?: return null
        op.redo(paragraphs)
        past.push(op)
        changed()
        return op
    }

    /** Forgets all undo/redo history (e.g. after loading a file). */
    fun clearHistory() {
        check(transactionDepth == 0) { "Cannot clear history inside a transaction" }
        commitComposingPreview()
        past.clear()
        future.clear()
    }

    /**
     * Starts grouping edits into a single undo step. Calls nest; only the
     * outermost [endTransaction] commits the group.
     */
    @JvmOverloads
    fun beginTransaction(label: String? = null) {
        if (transactionDepth == 0 && !capturingPreview) {
            commitComposingPreview()
        }
        if (transactionDepth++ == 0) {
            transactionLabel = label
            transactionOps.clear()
        }
    }

    /** Ends the innermost transaction; the outermost one pushes the group onto the undo stack. */
    fun endTransaction() {
        check(transactionDepth > 0) { "endTransaction without beginTransaction" }
        if (--transactionDepth > 0) return
        when (transactionOps.size) {
            0 -> Unit
            1 -> push(transactionOps[0])
            else -> push(GroupOp(transactionLabel, ArrayList(transactionOps)))
        }
        transactionOps.clear()
        transactionLabel = null
    }

    val inTransaction: Boolean get() = transactionDepth > 0

    /** Runs [block] inside [beginTransaction] / [endTransaction]. */
    inline fun <T> transaction(label: String? = null, block: TertapDocument.() -> T): T {
        beginTransaction(label)
        try {
            return block()
        } finally {
            endTransaction()
        }
    }

    // ---------------------------------------------------------------- internals

    private fun record(op: EditOp) {
        if (capturingPreview) {
            op.redo(paragraphs)
            previewOps.add(op)
            changed()
            return
        }
        if (composingPreviewOp != null) {
            commitComposingPreview()
        }
        op.redo(paragraphs)
        future.clear()
        if (transactionDepth > 0) transactionOps.add(op) else push(op)
        changed()
    }

    private fun push(op: EditOp) {
        past.push(op)
        while (past.size > maxUndo) past.removeLast()
    }

    private fun changed() {
        starts = null
        headingIndex = null
        version++
    }

    private fun paragraphStarts(): IntArray {
        starts?.let { return it }
        val s = IntArray(paragraphs.size)
        var pos = 0
        for (i in paragraphs.indices) {
            s[i] = pos
            pos += paragraphs[i].length + 1
        }
        starts = s
        return s
    }

    private fun checkOffset(offset: Int) {
        if (offset < 0 || offset > length) throw IndexOutOfBoundsException("offset $offset outside 0..$length")
    }

    private fun checkRange(start: Int, end: Int) {
        if (start < 0 || end > length || start > end) throw IndexOutOfBoundsException("range $start..$end outside 0..$length")
    }

    private fun checkSurrogate(offset: Int) {
        val p = paragraphIndexAt(offset)
        val local = offset - paragraphStart(p)
        val t = paragraphs[p].text
        require(local == 0 || local == t.length || !(t[local - 1].isHighSurrogate() && t[local].isLowSurrogate())) {
            "offset $offset splits a surrogate pair"
        }
    }

    override fun toString(): String = "TertapDocument(${paragraphs.size} paragraphs, length=$length)"

    companion object {
        const val DEFAULT_MAX_UNDO = 1000

        /** Plain document from [text]; line breaks become paragraphs, text passes the NFC gate. */
        @JvmStatic
        fun fromText(text: String): TertapDocument =
            TertapDocument(TurkishTextRules.normalize(text).split('\n').map { StyledParagraph.plain(it) })
    }
}
