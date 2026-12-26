package com.tertap.core.editor

import com.tertap.core.document.RunStyle
import com.tertap.core.document.StyledParagraph
import com.tertap.core.document.TertapDocument
import com.tertap.core.text.Graphemes
import com.tertap.core.typography.TertapTypography

/**
 * A single positioned slice of a paragraph, ready for zero-allocation
 * `canvas.drawText(paragraph.text, run.startInParagraph, run.endInParagraph, run.xPt, run.baselineYPt, paint)`.
 *
 * Coordinates use the single unit of the active [ViewportLayoutConfig] (`px` on live screen,
 * `pt` on A5 export). [wdth] and [letterSpacingEm] are pre-wired for Layer 5 (`TertapHzEngine`).
 */
data class PositionedRun(
    val startInParagraph: Int,
    val endInParagraph: Int,
    val docStart: Int,
    val docEnd: Int,
    val style: RunStyle,
    val fontSizePt: Float,
    val xPt: Float,
    val baselineYPt: Float,
    val widthPt: Float,
    val wdth: Float = TertapTypography.DEFAULT_WDTH,
    val letterSpacingEm: Float = 0f,
) {
    val length: Int get() = endInParagraph - startInParagraph
}

/**
 * One visual line inside a [ParagraphLayout].
 *
 * [endsWithHyphen] / [hasVirtualHyphen] is a **virtual** visual-only hyphen flag
 * (drawn at [hyphenX] in `onDraw`); no `-` character is ever added to [TertapDocument].
 *
 * Layer 5 hooks ([actualSpaceScale], [adjustmentRatio], [naturalWidth], [targetWidth],
 * [spaceCount], [needsMicroTypography]) are populated by [KnuthPlassLayoutProvider]
 * without modifying `wdth` or `letterSpacingEm` in Layer 4.
 */
data class VisualLine(
    val lineIndexInParagraph: Int,
    val startInParagraph: Int,
    val endInParagraph: Int,
    val docStart: Int,
    val docEnd: Int,
    val topYPt: Float,
    val baselineYPt: Float,
    val heightPt: Float,
    val widthPt: Float,
    val runs: List<PositionedRun>,
    val lineLeftX: Float = 0f,
    val endsWithHyphen: Boolean = false,
    val hyphenX: Float = 0f,
    val hyphenStyle: RunStyle = RunStyle.NORMAL,
    val hyphenFontSize: Float = 0f,
    val isDivider: Boolean = false,
    val actualSpaceScale: Float = 1.0f,
    val adjustmentRatio: Float = 0f,
    val naturalWidth: Float = widthPt,
    val targetWidth: Float = widthPt,
    val spaceCount: Int = 0,
    val needsMicroTypography: Boolean = false,
    /** Finalized Layer 5 OpenType `wdth` step (`97.0..103.0`, step `0.5`; `100.0` when inactive). */
    val lineWdth: Float = TertapTypography.DEFAULT_WDTH,
    /** Layer 6 left-edge optical margin protrusion (hanging opening quote/dash), clamped to 70% of left padding. */
    val leftProtrusionPx: Float = 0f,
    /** Layer 6 right-edge optical margin protrusion (hanging punctuation/hyphen), clamped to 70% of right padding. */
    val rightProtrusionPx: Float = 0f,
) {
    val bottomYPt: Float get() = topYPt + heightPt

    /** Alias for [endsWithHyphen] for Layer 4/5 consumers. */
    val hasVirtualHyphen: Boolean get() = endsWithHyphen

    /** Effective target layout width including optical margin protrusions (`targetWidth + left + right`). */
    val effectiveTargetWidth: Float get() = targetWidth + leftProtrusionPx + rightProtrusionPx
}

/**
 * Layout result of one [StyledParagraph]. Always contains at least one [VisualLine]
 * (even when the paragraph is empty) so cursor positioning and hit-testing are total.
 */
data class ParagraphLayout(
    val paragraphIndex: Int,
    val docStart: Int,
    val docEnd: Int,
    val topYPt: Float,
    val heightPt: Float,
    val lines: List<VisualLine>,
    val paragraphSpacingAfterPt: Float,
    val headingPrefixLength: Int = 0,
) {
    val bottomYPt: Float get() = topYPt + heightPt
    val totalHeightWithSpacingPt: Float get() = heightPt + paragraphSpacingAfterPt

    /** Shifts vertical and document offsets without re-measuring any text. */
    fun shifted(deltaDocOffset: Int, deltaY: Float, newParagraphIndex: Int): ParagraphLayout {
        if (deltaDocOffset == 0 && deltaY == 0f && newParagraphIndex == paragraphIndex) return this
        val shiftedLines = ArrayList<VisualLine>(lines.size)
        for (line in lines) {
            val shiftedRuns = if (line.runs.isEmpty()) emptyList() else ArrayList<PositionedRun>(line.runs.size).also { out ->
                for (run in line.runs) {
                    out.add(
                        run.copy(
                            docStart = run.docStart + deltaDocOffset,
                            docEnd = run.docEnd + deltaDocOffset,
                            baselineYPt = run.baselineYPt + deltaY,
                        ),
                    )
                }
            }
            shiftedLines.add(
                line.copy(
                    docStart = line.docStart + deltaDocOffset,
                    docEnd = line.docEnd + deltaDocOffset,
                    topYPt = line.topYPt + deltaY,
                    baselineYPt = line.baselineYPt + deltaY,
                    runs = shiftedRuns,
                ),
            )
        }
        return copy(
            paragraphIndex = newParagraphIndex,
            docStart = docStart + deltaDocOffset,
            docEnd = docEnd + deltaDocOffset,
            topYPt = topYPt + deltaY,
            lines = shiftedLines,
        )
    }
}

/** Mutable pre-allocated cursor geometry holder so `onDraw` allocates zero objects. */
class CursorGeometry {
    var xPt: Float = 0f
    var topYPt: Float = 0f
    var bottomYPt: Float = 0f
    var baselineYPt: Float = 0f
    var paragraphIndex: Int = 0
    var lineIndexInParagraph: Int = 0
}

/**
 * Paragraph layout provider contract:
 * - Layer 3: [SimpleGreedyLayoutProvider] with dynamic virtual Turkish hyphenation & alignment
 * - Layer 4/5: drop-in Knuth–Plass + `hyph-tr` + HZ `wdth` justification engine
 */
interface TertapLayoutProvider {
    fun layoutParagraph(
        paragraph: StyledParagraph,
        paragraphIndex: Int,
        docStart: Int,
        topY: Float,
        config: ViewportLayoutConfig,
        measurer: TextMeasurer,
        format: ParagraphFormat = ParagraphFormat.DEFAULT,
        hyphenator: WordHyphenator? = null,
        hyphenationEnabled: Boolean = false,
    ): ParagraphLayout

    /** Compatibility bridge for fixed A5 print metrics. */
    fun layoutParagraph(
        paragraph: StyledParagraph,
        paragraphIndex: Int,
        docStart: Int,
        topYPt: Float,
        metrics: A5PageMetrics,
        measurer: TextMeasurer,
    ): ParagraphLayout = layoutParagraph(
        paragraph = paragraph,
        paragraphIndex = paragraphIndex,
        docStart = docStart,
        topY = topYPt,
        config = metrics.toLayoutConfig(),
        measurer = measurer,
        format = ParagraphFormat(ParagraphAlign.LEFT, firstLineIndent = false),
        hyphenator = null,
        hyphenationEnabled = false,
    )
}

/**
 * Greedy reflow line wrapper with:
 * - Live viewport reflow for any width/font size (`10pt..32pt`)
 * - Dynamic virtual Turkish hyphenation via [WordHyphenator] (never mutates [TertapDocument])
 * - Intra-word mixed-style preservation (`*Tertap*'tan`)
 * - Paragraph alignment (`JUSTIFY`, `LEFT`, `CENTER`, `RIGHT`) and first-line indent (`TAB`)
 * - Empty paragraph (`\n\n`) and scene divider (`---`) support
 */
class SimpleGreedyLayoutProvider : TertapLayoutProvider {

    override fun layoutParagraph(
        paragraph: StyledParagraph,
        paragraphIndex: Int,
        docStart: Int,
        topY: Float,
        config: ViewportLayoutConfig,
        measurer: TextMeasurer,
        format: ParagraphFormat,
        hyphenator: WordHyphenator?,
        hyphenationEnabled: Boolean,
    ): ParagraphLayout {
        val text = paragraph.text
        val headingLevel = paragraph.headingLevel
        val headingPrefix = if (headingLevel > 0) (headingLevel + 1).coerceAtMost(text.length) else 0
        val isDivider = text == "---"
        val fontSize = config.fontSizeForHeading(headingLevel)
        val lineHeight = config.lineHeightForHeading(headingLevel)
        val baseStyle = if (headingLevel > 0) RunStyle.BOLD else RunStyle.NORMAL
        val fontMetrics = measurer.lineMetrics(baseStyle, fontSize)
        val leading = (lineHeight - fontMetrics.heightPt).coerceAtLeast(0f)
        val baselineOffset = (leading * 0.5f) + fontMetrics.ascentPt

        val leftMargin = config.paddingLeft
        val contentWidth = config.contentWidth
        val indent = if (format.firstLineIndent && !isDivider) {
            config.firstLineIndent.coerceAtMost((contentWidth - 1f).coerceAtLeast(0f))
        } else 0f
        val effectiveAlign = if (isDivider) ParagraphAlign.CENTER else format.align

        if (text.isEmpty()) {
            val startX = leftMargin + indent
            val emptyLine = VisualLine(
                lineIndexInParagraph = 0,
                startInParagraph = 0,
                endInParagraph = 0,
                docStart = docStart,
                docEnd = docStart,
                topYPt = topY,
                baselineYPt = topY + baselineOffset,
                heightPt = lineHeight,
                widthPt = 0f,
                runs = emptyList(),
                lineLeftX = startX,
            )
            return ParagraphLayout(
                paragraphIndex = paragraphIndex,
                docStart = docStart,
                docEnd = docStart,
                topYPt = topY,
                heightPt = lineHeight,
                lines = listOf(emptyLine),
                paragraphSpacingAfterPt = config.paragraphSpacing,
                headingPrefixLength = 0,
            )
        }

        if (isDivider) {
            val starsWidth = measurer.measureText("* * *", 0, 5, RunStyle.NORMAL, fontSize)
            val centeredX = leftMargin + ((contentWidth - starsWidth) * 0.5f).coerceAtLeast(0f)
            val dividerLine = VisualLine(
                lineIndexInParagraph = 0,
                startInParagraph = 0,
                endInParagraph = text.length,
                docStart = docStart,
                docEnd = docStart + text.length,
                topYPt = topY,
                baselineYPt = topY + baselineOffset,
                heightPt = lineHeight,
                widthPt = starsWidth,
                runs = listOf(
                    PositionedRun(
                        startInParagraph = 0,
                        endInParagraph = text.length,
                        docStart = docStart,
                        docEnd = docStart + text.length,
                        style = RunStyle.NORMAL,
                        fontSizePt = fontSize,
                        xPt = centeredX,
                        baselineYPt = topY + baselineOffset,
                        widthPt = starsWidth,
                    ),
                ),
                lineLeftX = centeredX,
                isDivider = true,
            )
            return ParagraphLayout(
                paragraphIndex = paragraphIndex,
                docStart = docStart,
                docEnd = docStart + text.length,
                topYPt = topY,
                heightPt = lineHeight,
                lines = listOf(dividerLine),
                paragraphSpacingAfterPt = config.paragraphSpacing,
                headingPrefixLength = 0,
            )
        }

        // Flat run lookup arrays for fast style slicing.
        val runStarts = IntArray(paragraph.runs.size)
        val runEnds = IntArray(paragraph.runs.size)
        val runStyles = Array(paragraph.runs.size) { RunStyle.NORMAL }
        var rPos = 0
        for (i in paragraph.runs.indices) {
            val r = paragraph.runs[i]
            runStarts[i] = rPos
            rPos += r.length
            runEnds[i] = rPos
            runStyles[i] = if (headingLevel > 0) r.style.with(RunStyle.BOLD, true) else r.style
        }

        fun findRun(offset: Int): Int {
            var lo = 0
            var hi = runStarts.size - 1
            while (lo <= hi) {
                val mid = (lo + hi) ushr 1
                if (offset < runStarts[mid]) hi = mid - 1
                else if (offset >= runEnds[mid]) lo = mid + 1
                else return mid
            }
            return runStarts.size
        }

        fun styleAtLocal(offset: Int): RunStyle {
            val r = findRun(offset.coerceIn(0, text.length - 1))
            return if (r < runStyles.size) runStyles[r] else baseStyle
        }

        fun measureSlice(sliceStart: Int, sliceEnd: Int): Float {
            if (sliceStart >= sliceEnd) return 0f
            var total = 0f
            var pos = sliceStart
            var rIdx = findRun(pos)
            while (pos < sliceEnd && rIdx < runStarts.size) {
                val segEnd = minOf(sliceEnd, runEnds[rIdx])
                total += measurer.measureText(text, pos, segEnd, runStyles[rIdx], fontSize)
                pos = segEnd
                rIdx++
            }
            return total
        }

        // Line builder state.
        val rawLines = ArrayList<VisualLine>()
        var lineIndex = 0
        var lineTopY = topY
        var lineBaselineY = lineTopY + baselineOffset
        var lineStart = 0
        var lineStartX = leftMargin + indent
        var lineX = lineStartX
        val rightEdge = leftMargin + contentWidth
        var currentRuns = ArrayList<PositionedRun>()

        // Keep whitespace runs separate when JUSTIFY is requested so inter-word slack can be distributed cleanly.
        val separateSpaces = effectiveAlign == ParagraphAlign.JUSTIFY

        fun appendStyledSlice(sliceStart: Int, sliceEnd: Int, isSpaceRun: Boolean) {
            var pos = sliceStart
            var rIdx = findRun(pos)
            while (pos < sliceEnd && rIdx < runStarts.size) {
                val segEnd = minOf(sliceEnd, runEnds[rIdx])
                val style = runStyles[rIdx]
                val w = measurer.measureText(text, pos, segEnd, style, fontSize)
                val last = currentRuns.lastOrNull()
                val canMerge = !separateSpaces &&
                    !isSpaceRun &&
                    last != null &&
                    last.style == style &&
                    last.endInParagraph == pos &&
                    // Don't merge across heading prefix boundary so onDraw can dim `# ` cleanly.
                    !(last.startInParagraph < headingPrefix && segEnd > headingPrefix)
                if (canMerge && last != null) {
                    currentRuns[currentRuns.size - 1] = last.copy(
                        endInParagraph = segEnd,
                        docEnd = docStart + segEnd,
                        widthPt = last.widthPt + w,
                    )
                    lineX += w
                } else if (headingPrefix > pos && headingPrefix < segEnd) {
                    // Split right at headingPrefix so `# ` can be drawn in muted gray without allocating substrings.
                    val wPrefix = measurer.measureText(text, pos, headingPrefix, style, fontSize)
                    currentRuns.add(
                        PositionedRun(pos, headingPrefix, docStart + pos, docStart + headingPrefix, style, fontSize, lineX, lineBaselineY, wPrefix),
                    )
                    lineX += wPrefix
                    val wRest = measurer.measureText(text, headingPrefix, segEnd, style, fontSize)
                    currentRuns.add(
                        PositionedRun(headingPrefix, segEnd, docStart + headingPrefix, docStart + segEnd, style, fontSize, lineX, lineBaselineY, wRest),
                    )
                    lineX += wRest
                } else {
                    currentRuns.add(
                        PositionedRun(
                            startInParagraph = pos,
                            endInParagraph = segEnd,
                            docStart = docStart + pos,
                            docEnd = docStart + segEnd,
                            style = style,
                            fontSizePt = fontSize,
                            xPt = lineX,
                            baselineYPt = lineBaselineY,
                            widthPt = w,
                        ),
                    )
                    lineX += w
                }
                pos = segEnd
                rIdx++
            }
        }

        fun emitLine(
            endInPara: Int,
            withHyphen: Boolean,
            hyphenStyle: RunStyle,
            dashWidth: Float,
        ) {
            val hX = if (withHyphen) lineX else 0f
            val usedWidth = ((if (withHyphen) lineX + dashWidth else lineX) - lineStartX).coerceAtLeast(0f)
            rawLines.add(
                VisualLine(
                    lineIndexInParagraph = lineIndex,
                    startInParagraph = lineStart,
                    endInParagraph = endInPara,
                    docStart = docStart + lineStart,
                    docEnd = docStart + endInPara,
                    topYPt = lineTopY,
                    baselineYPt = lineBaselineY,
                    heightPt = lineHeight,
                    widthPt = usedWidth,
                    runs = currentRuns,
                    lineLeftX = lineStartX,
                    endsWithHyphen = withHyphen,
                    hyphenX = hX,
                    hyphenStyle = hyphenStyle,
                    hyphenFontSize = if (withHyphen) fontSize else 0f,
                ),
            )
            lineIndex++
            lineTopY += lineHeight
            lineBaselineY = lineTopY + baselineOffset
            lineStart = endInPara
            lineStartX = leftMargin
            lineX = lineStartX
            currentRuns = ArrayList()
        }

        var idx = 0
        val len = text.length
        while (idx < len) {
            val isSpace = text[idx] == ' ' || text[idx] == '\t'
            var tokenEnd = idx + 1
            while (tokenEnd < len && (text[tokenEnd] == ' ' || text[tokenEnd] == '\t') == isSpace) {
                tokenEnd++
            }

            if (isSpace) {
                appendStyledSlice(idx, tokenEnd, isSpaceRun = true)
                idx = tokenEnd
                continue
            }

            // Word token [idx, tokenEnd) — may contain multiple StyledRuns (*Tertap*'tan)
            // and may be hyphenated dynamically across lines without mutating text!
            var wordFrom = idx
            var cuts: List<Int>? = null
            var cutIdx = 0

            while (wordFrom < tokenEnd) {
                val remWidth = measureSlice(wordFrom, tokenEnd)
                val available = (rightEdge - lineX).coerceAtLeast(0f)

                if (remWidth <= available + 0.01f) {
                    appendStyledSlice(wordFrom, tokenEnd, isSpaceRun = false)
                    break
                }

                // Try Turkish dynamic hyphenation on the remaining room of the current line.
                var bestCut = wordFrom
                var bestDash = false
                var bestDashW = 0f
                var bestStyle = baseStyle

                if (hyphenationEnabled && hyphenator != null && available > 0f) {
                    if (cuts == null) {
                        cuts = hyphenator.breaks(text.substring(idx, tokenEnd))
                    }
                    while (cutIdx < cuts.size && idx + cuts[cutIdx] < wordFrom + 2) {
                        cutIdx++
                    }
                    for (k in cutIdx until cuts.size) {
                        val cut = idx + cuts[k]
                        if (cut >= tokenEnd) break
                        val needsDash = hyphenator.needsHyphen(text, cut)
                        val cutStyle = styleAtLocal(cut - 1)
                        val dashW = if (needsDash) measurer.measureText("-", 0, 1, cutStyle, fontSize) else 0f
                        val partW = measureSlice(wordFrom, cut)
                        if (partW + dashW <= available + 0.01f) {
                            bestCut = cut
                            bestDash = needsDash
                            bestDashW = dashW
                            bestStyle = cutStyle
                        } else {
                            break
                        }
                    }
                }

                if (bestCut > wordFrom) {
                    appendStyledSlice(wordFrom, bestCut, isSpaceRun = false)
                    emitLine(bestCut, bestDash, bestStyle, bestDashW)
                    wordFrom = bestCut
                    continue
                }

                // If line already has content, push whole remainder to a fresh line and retry!
                if (currentRuns.isNotEmpty()) {
                    emitLine(wordFrom, withHyphen = false, hyphenStyle = baseStyle, dashWidth = 0f)
                    continue
                }

                // Line is empty and word/remainder still exceeds full column width:
                // force-break strictly at BreakIterator grapheme boundaries.
                var gEnd = Graphemes.next(text, wordFrom).coerceAtMost(tokenEnd)
                if (gEnd <= wordFrom) gEnd = (wordFrom + 1).coerceAtMost(tokenEnd)
                var chunkW = measureSlice(wordFrom, gEnd)
                val fullWidth = (rightEdge - lineStartX).coerceAtLeast(1f)
                while (gEnd < tokenEnd) {
                    val nextEnd = Graphemes.next(text, gEnd).coerceAtMost(tokenEnd)
                    if (nextEnd <= gEnd) break
                    val nextW = measureSlice(gEnd, nextEnd)
                    if (chunkW + nextW > fullWidth) break
                    chunkW += nextW
                    gEnd = nextEnd
                }
                appendStyledSlice(wordFrom, gEnd, isSpaceRun = false)
                wordFrom = gEnd
                if (wordFrom < tokenEnd) {
                    emitLine(wordFrom, withHyphen = false, hyphenStyle = baseStyle, dashWidth = 0f)
                }
            }
            idx = tokenEnd
        }

        emitLine(len, withHyphen = false, hyphenStyle = baseStyle, dashWidth = 0f)

        // Apply paragraph alignment (CENTER, RIGHT, JUSTIFY) cleanly onto the finalized lines.
        val alignedLines = applyAlignment(rawLines, text, leftMargin, contentWidth, effectiveAlign)
        val totalHeight = alignedLines.size * lineHeight
        return ParagraphLayout(
            paragraphIndex = paragraphIndex,
            docStart = docStart,
            docEnd = docStart + len,
            topYPt = topY,
            heightPt = totalHeight,
            lines = alignedLines,
            paragraphSpacingAfterPt = config.paragraphSpacing,
            headingPrefixLength = headingPrefix,
        )
    }

    private fun applyAlignment(
        lines: List<VisualLine>,
        text: String,
        leftMargin: Float,
        contentWidth: Float,
        align: ParagraphAlign,
    ): List<VisualLine> {
        if (align == ParagraphAlign.LEFT || lines.isEmpty()) return lines
        val rightEdge = leftMargin + contentWidth
        val out = ArrayList<VisualLine>(lines.size)

        for (i in lines.indices) {
            val line = lines[i]
            val isLast = i == lines.size - 1
            if (line.runs.isEmpty()) {
                out.add(line)
                continue
            }

            // Exclude trailing spaces from visible right edge when computing alignment slack.
            var lastVisibleIdx = line.runs.size - 1
            while (lastVisibleIdx >= 0 && isAllSpace(text, line.runs[lastVisibleIdx])) {
                lastVisibleIdx--
            }
            if (lastVisibleIdx < 0) {
                out.add(line)
                continue
            }
            val visibleRight = if (line.endsWithHyphen) {
                line.lineLeftX + line.widthPt
            } else {
                val lastVis = line.runs[lastVisibleIdx]
                lastVis.xPt + lastVis.widthPt
            }
            val slack = (rightEdge - visibleRight).coerceAtLeast(0f)
            if (slack <= 0.01f) {
                out.add(line)
                continue
            }

            when (align) {
                ParagraphAlign.CENTER -> {
                    val shift = slack * 0.5f
                    out.add(shiftLineHorizontally(line, shift))
                }
                ParagraphAlign.RIGHT -> {
                    out.add(shiftLineHorizontally(line, slack))
                }
                ParagraphAlign.JUSTIFY -> {
                    if (isLast) {
                        out.add(line)
                    } else {
                        // Count inter-word space runs strictly between first and last visible runs.
                        var gapCount = 0
                        for (r in 1 until lastVisibleIdx) {
                            if (isAllSpace(text, line.runs[r])) gapCount++
                        }
                        if (gapCount == 0) {
                            out.add(line)
                        } else {
                            val extraPerGap = slack / gapCount
                            var accumShift = 0f
                            val adjusted = ArrayList<PositionedRun>(line.runs.size)
                            for (r in line.runs.indices) {
                                val run = line.runs[r]
                                if (r in 1 until lastVisibleIdx && isAllSpace(text, run)) {
                                    adjusted.add(run.copy(xPt = run.xPt + accumShift, widthPt = run.widthPt + extraPerGap))
                                    accumShift += extraPerGap
                                } else {
                                    adjusted.add(run.copy(xPt = run.xPt + accumShift))
                                }
                            }
                            out.add(
                                line.copy(
                                    runs = adjusted,
                                    widthPt = line.widthPt + accumShift,
                                    hyphenX = if (line.endsWithHyphen) line.hyphenX + accumShift else 0f,
                                ),
                            )
                        }
                    }
                }
                ParagraphAlign.LEFT -> out.add(line)
            }
        }
        return out
    }

    private fun shiftLineHorizontally(line: VisualLine, shift: Float): VisualLine = line.copy(
        runs = line.runs.map { it.copy(xPt = it.xPt + shift) },
        lineLeftX = line.lineLeftX + shift,
        hyphenX = if (line.endsWithHyphen) line.hyphenX + shift else 0f,
    )

    private fun isAllSpace(text: String, run: PositionedRun): Boolean {
        for (i in run.startInParagraph until run.endInParagraph) {
            val c = text[i]
            if (c != ' ' && c != '\t') return false
        }
        return true
    }
}

/**
 * Full laid-out document cache supporting:
 * - Single-unit layout ([ViewportLayoutConfig]: `px` on live screen, `pt` on A5 export)
 * - Incremental relayout of only the modified paragraph range (shifting trailing paragraphs without re-measuring)
 * - `O(log N)` binary-search viewport culling with primitive `Int` returns (zero allocations in `onDraw`)
 * - Dynamic virtual Turkish hyphenation via [WordHyphenator]
 * - Grapheme-safe hit-testing, cursor geometry, and vertical line navigation
 */
class TertapDocumentLayout {
    var config: ViewportLayoutConfig
    var layoutProvider: TertapLayoutProvider
    var hyphenator: WordHyphenator? = null
    var hyphenationEnabled: Boolean = false

    /** Optional font identity signature included in [IncrementalParagraphLayoutCache] invalidation. */
    var fontSignature: String = ""

    /** Layer 6 bounded paragraph-relative LRU layout cache shared with background typesetting. */
    val paragraphCache: IncrementalParagraphLayoutCache

    private var paragraphFormats: List<ParagraphFormat> = emptyList()
    private val layouts = ArrayList<ParagraphLayout>()
    private val cachedParagraphs = ArrayList<StyledParagraph>()
    private val cachedFormats = ArrayList<ParagraphFormat>()

    /** Total height of the document in the active config's unit (`px` on screen, `pt` on A5). */
    var totalHeightPt: Float
        private set

    /** Diagnostic counter of how many paragraphs were actually typeset (cache misses) on the last update. */
    var lastMeasuredParagraphCount: Int = 0
        private set

    @JvmOverloads
    constructor(
        config: ViewportLayoutConfig,
        layoutProvider: TertapLayoutProvider = SimpleGreedyLayoutProvider(),
        paragraphCache: IncrementalParagraphLayoutCache = IncrementalParagraphLayoutCache(),
    ) {
        this.config = config
        this.layoutProvider = layoutProvider
        this.paragraphCache = paragraphCache
        this.totalHeightPt = config.paddingTop + config.lineHeight + config.paddingBottom
    }

    /** Compatibility constructor for fixed A5 print metrics (Layer 3/7). */
    @JvmOverloads
    constructor(
        metrics: A5PageMetrics = A5PageMetrics.DEFAULT,
        layoutProvider: TertapLayoutProvider = SimpleGreedyLayoutProvider(),
    ) : this(metrics.toLayoutConfig(), layoutProvider)

    /** Compatibility setter for fixed A5 print metrics. */
    var metrics: A5PageMetrics
        get() = A5PageMetrics(
            pageWidthPt = config.viewportWidth,
            marginLeftPt = config.paddingLeft,
            marginRightPt = config.paddingRight,
            marginTopPt = config.paddingTop,
            marginBottomPt = config.paddingBottom,
            bodyFontSizePt = config.bodyFontSize,
            lineHeightPt = config.lineHeight,
            paragraphSpacingPt = config.paragraphSpacing,
        )
        set(value) {
            config = value.toLayoutConfig()
        }

    val paragraphCount: Int get() = layouts.size

    fun paragraphLayout(index: Int): ParagraphLayout = layouts[index]

    fun setParagraphFormats(formats: List<ParagraphFormat>) {
        paragraphFormats = formats
    }

    /** Returns an immutable snapshot of per-paragraph formats for background typesetting. */
    fun snapshotFormats(count: Int): List<ParagraphFormat> {
        val out = ArrayList<ParagraphFormat>(count)
        for (i in 0 until count) {
            out.add(formatAt(i))
        }
        return out
    }

    /** Builds the current [LayoutConfigSignature] used by [paragraphCache]. */
    fun currentConfigSignature(): LayoutConfigSignature = LayoutConfigSignature(
        config = config,
        hyphenationEnabled = hyphenationEnabled,
        hasHyphenator = hyphenator != null,
        fontSignature = fontSignature,
        providerKey = layoutProvider::class.java.name,
    )

    private fun formatAt(index: Int): ParagraphFormat =
        if (index in paragraphFormats.indices) paragraphFormats[index] else ParagraphFormat.DEFAULT

    /** Maximum valid vertical scroll offset for [viewportHeight]; strictly `0f` when content fits! */
    fun maxScrollYPt(viewportHeight: Float): Float =
        (totalHeightPt - viewportHeight).coerceAtLeast(0f)

    /**
     * Atomically installs a precomputed [ParagraphLayout] list produced on a background worker thread.
     * Must be called on the UI thread.
     */
    fun applyPrecomputedLayout(
        snapshotParagraphs: List<StyledParagraph>,
        snapshotFormats: List<ParagraphFormat>,
        precomputedLayouts: List<ParagraphLayout>,
    ) {
        layouts.clear()
        layouts.addAll(precomputedLayouts)
        cachedParagraphs.clear()
        cachedParagraphs.addAll(snapshotParagraphs)
        cachedFormats.clear()
        cachedFormats.addAll(snapshotFormats)
        lastMeasuredParagraphCount = precomputedLayouts.size
        updateTotalHeight()
    }

    /** Full rebuild of all paragraphs (reusing [paragraphCache] whenever signature & paragraph match). */
    fun rebuildAll(document: TertapDocument, measurer: TextMeasurer) {
        layouts.clear()
        cachedParagraphs.clear()
        cachedFormats.clear()
        val sig = currentConfigSignature()
        var y = config.paddingTop
        var docPos = 0
        var computedCount = 0
        val count = document.paragraphCount
        for (i in 0 until count) {
            val p = document.paragraph(i)
            val fmt = formatAt(i)
            val pl = paragraphCache.getOrCompute(
                paragraph = p,
                format = fmt,
                signature = sig,
                paragraphIndex = i,
                docStart = docPos,
                topY = y,
            ) {
                computedCount++
                layoutProvider.layoutParagraph(
                    paragraph = p,
                    paragraphIndex = 0,
                    docStart = 0,
                    topY = 0f,
                    config = config,
                    measurer = measurer,
                    format = fmt,
                    hyphenator = hyphenator,
                    hyphenationEnabled = hyphenationEnabled,
                )
            }
            layouts.add(pl)
            cachedParagraphs.add(p)
            cachedFormats.add(fmt)
            y += pl.totalHeightWithSpacingPt
            docPos += p.length + 1
        }
        lastMeasuredParagraphCount = computedCount
        updateTotalHeight()
    }

    /**
     * Incrementally updates layout after [document] or paragraph formatting changed.
     * Re-measures ONLY the modified middle range (consulting [paragraphCache]) and shifts trailing paragraphs in O(1).
     */
    fun syncWithDocument(document: TertapDocument, measurer: TextMeasurer) {
        val newCount = document.paragraphCount
        val oldCount = cachedParagraphs.size
        val sig = currentConfigSignature()
        if (oldCount == 0 || layouts.size != oldCount || cachedFormats.size != oldCount ||
            (paragraphCache.currentSignature != null && paragraphCache.currentSignature != sig)
        ) {
            rebuildAll(document, measurer)
            return
        }

        var prefix = 0
        val minCount = minOf(oldCount, newCount)
        while (
            prefix < minCount &&
            cachedParagraphs[prefix] === document.paragraph(prefix) &&
            cachedFormats[prefix] == formatAt(prefix)
        ) {
            prefix++
        }

        var suffix = 0
        while (
            suffix < (minCount - prefix) &&
            cachedParagraphs[oldCount - 1 - suffix] === document.paragraph(newCount - 1 - suffix) &&
            cachedFormats[oldCount - 1 - suffix] == formatAt(newCount - 1 - suffix)
        ) {
            suffix++
        }

        if (prefix == oldCount && prefix == newCount) {
            lastMeasuredParagraphCount = 0
            return
        }

        val oldEndExclusive = oldCount - suffix
        val newEndExclusive = newCount - suffix

        var y = if (prefix == 0) config.paddingTop else {
            val prev = layouts[prefix - 1]
            prev.topYPt + prev.totalHeightWithSpacingPt
        }
        var docPos = if (prefix == 0) 0 else layouts[prefix - 1].docEnd + 1

        var computedCount = 0
        val rebuiltMiddle = ArrayList<ParagraphLayout>(newEndExclusive - prefix)
        for (i in prefix until newEndExclusive) {
            val p = document.paragraph(i)
            val fmt = formatAt(i)
            val pl = paragraphCache.getOrCompute(
                paragraph = p,
                format = fmt,
                signature = sig,
                paragraphIndex = i,
                docStart = docPos,
                topY = y,
            ) {
                computedCount++
                layoutProvider.layoutParagraph(
                    paragraph = p,
                    paragraphIndex = 0,
                    docStart = 0,
                    topY = 0f,
                    config = config,
                    measurer = measurer,
                    format = fmt,
                    hyphenator = hyphenator,
                    hyphenationEnabled = hyphenationEnabled,
                )
            }
            rebuiltMiddle.add(pl)
            y += pl.totalHeightWithSpacingPt
            docPos += p.length + 1
        }
        lastMeasuredParagraphCount = computedCount

        val shiftedSuffix = ArrayList<ParagraphLayout>(suffix)
        if (suffix > 0) {
            val firstOldSuffix = layouts[oldEndExclusive]
            val deltaDoc = docPos - firstOldSuffix.docStart
            val deltaY = y - firstOldSuffix.topYPt
            for (k in 0 until suffix) {
                val oldPl = layouts[oldEndExclusive + k]
                shiftedSuffix.add(oldPl.shifted(deltaDoc, deltaY, newEndExclusive + k))
            }
        }

        layouts.subList(prefix, oldCount).clear()
        layouts.addAll(rebuiltMiddle)
        layouts.addAll(shiftedSuffix)

        cachedParagraphs.subList(prefix, oldCount).clear()
        cachedFormats.subList(prefix, oldCount).clear()
        for (i in prefix until newCount) {
            cachedParagraphs.add(document.paragraph(i))
            cachedFormats.add(formatAt(i))
        }
        updateTotalHeight()
    }

    /** `O(log N)` binary search for the first paragraph extending below [viewportTop]. Zero allocations. */
    fun firstVisibleParagraph(viewportTop: Float): Int {
        val n = layouts.size
        if (n == 0) return -1
        var lo = 0
        var hi = n - 1
        var result = -1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            if (layouts[mid].bottomYPt > viewportTop) {
                result = mid
                hi = mid - 1
            } else {
                lo = mid + 1
            }
        }
        return result
    }

    /** `O(log N)` binary search for the last paragraph starting above [viewportBottom]. Zero allocations. */
    fun lastVisibleParagraph(viewportBottom: Float): Int {
        val n = layouts.size
        if (n == 0) return -1
        var lo = 0
        var hi = n - 1
        var result = -1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            if (layouts[mid].topYPt < viewportBottom) {
                result = mid
                lo = mid + 1
            } else {
                hi = mid - 1
            }
        }
        return result
    }

    /** Populates [out] with the exact caret geometry at [docOffset]. Zero allocations when reused. */
    fun computeCursorGeometry(
        document: TertapDocument,
        docOffset: Int,
        measurer: TextMeasurer,
        out: CursorGeometry,
    ) {
        if (layouts.isEmpty()) {
            out.xPt = config.paddingLeft
            out.topYPt = config.paddingTop
            out.bottomYPt = config.paddingTop + config.lineHeight
            out.baselineYPt = config.paddingTop + config.bodyFontSize
            out.paragraphIndex = 0
            out.lineIndexInParagraph = 0
            return
        }
        val clamped = docOffset.coerceIn(0, document.length)
        val pIdx = document.paragraphIndexAt(clamped).coerceIn(0, layouts.size - 1)
        val pl = layouts[pIdx]
        val paraText = document.paragraph(pIdx).text
        val local = (clamped - pl.docStart).coerceIn(0, paraText.length)

        val line = findLineForLocalOffset(pl, local)
        out.paragraphIndex = pIdx
        out.lineIndexInParagraph = line.lineIndexInParagraph
        out.topYPt = line.topYPt
        out.bottomYPt = line.bottomYPt
        out.baselineYPt = line.baselineYPt
        out.xPt = xForLocalOffset(paraText, line, local, measurer)
    }

    /** Maps coordinates `(x, y)` in the active config's unit to the nearest valid grapheme offset. */
    fun hitTest(
        document: TertapDocument,
        x: Float,
        y: Float,
        measurer: TextMeasurer,
    ): Int {
        if (layouts.isEmpty()) return 0
        val pIdx = findParagraphForY(y)
        val pl = layouts[pIdx]
        val line = findLineForY(pl, y)
        if (line.runs.isEmpty()) return line.docStart
        if (x <= line.lineLeftX) return line.docStart
        if (line.isDivider) {
            return if (x < line.lineLeftX + line.widthPt * 0.5f) line.docStart else line.docEnd
        }

        val paraText = document.paragraph(pIdx).text
        var lastRun: PositionedRun? = null
        for (run in line.runs) {
            val runRight = run.xPt + run.widthPt
            if (x <= runRight) {
                if (run.widthPt <= 0f) {
                    return run.docStart.coerceIn(0, document.length)
                }
                return hitTestRun(paraText, pl.docStart, run, x, measurer)
            }
            lastRun = run
        }
        val endOffset = if (lastRun != null && lastRun.widthPt <= 0f) {
            lastRun.docStart
        } else {
            lastRun?.docEnd ?: line.docEnd
        }
        return endOffset.coerceIn(0, document.length)
    }

    /** Moves [docOffset] up (`deltaLines = -1`) or down (`deltaLines = +1`) by one visual line. */
    fun moveOffsetVertically(
        document: TertapDocument,
        docOffset: Int,
        deltaLines: Int,
        desiredX: Float,
        measurer: TextMeasurer,
    ): Int {
        if (layouts.isEmpty() || deltaLines == 0) return docOffset.coerceIn(0, document.length)
        val geom = CursorGeometry()
        computeCursorGeometry(document, docOffset, measurer, geom)
        val targetX = if (desiredX >= 0f) desiredX else geom.xPt
        var pIdx = geom.paragraphIndex
        var lIdx = geom.lineIndexInParagraph + deltaLines

        while (lIdx < 0 && pIdx > 0) {
            pIdx--
            lIdx += layouts[pIdx].lines.size
        }
        while (pIdx < layouts.size - 1 && lIdx >= layouts[pIdx].lines.size) {
            lIdx -= layouts[pIdx].lines.size
            pIdx++
        }

        if (lIdx < 0) return 0
        if (lIdx >= layouts[pIdx].lines.size) return document.length
        val targetLine = layouts[pIdx].lines[lIdx]
        val midY = (targetLine.topYPt + targetLine.bottomYPt) * 0.5f
        return hitTest(document, targetX, midY, measurer)
    }

    private fun updateTotalHeight() {
        totalHeightPt = if (layouts.isEmpty()) {
            config.paddingTop + config.lineHeight + config.paddingBottom
        } else {
            layouts.last().bottomYPt + config.paddingBottom
        }
    }

    private fun findParagraphForY(y: Float): Int {
        val n = layouts.size
        if (y <= layouts[0].topYPt) return 0
        if (y >= layouts[n - 1].bottomYPt) return n - 1
        var lo = 0
        var hi = n - 1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            val pl = layouts[mid]
            val slotBottom = pl.topYPt + pl.totalHeightWithSpacingPt
            when {
                y < pl.topYPt -> hi = mid - 1
                y >= slotBottom -> lo = mid + 1
                else -> return mid
            }
        }
        return lo.coerceIn(0, n - 1)
    }

    private fun findLineForY(pl: ParagraphLayout, y: Float): VisualLine {
        val lines = pl.lines
        if (y <= lines[0].topYPt) return lines[0]
        if (y >= lines.last().bottomYPt) return lines.last()
        for (line in lines) {
            if (y < line.bottomYPt) return line
        }
        return lines.last()
    }

    private fun findLineForLocalOffset(pl: ParagraphLayout, localOffset: Int): VisualLine {
        val lines = pl.lines
        for (i in lines.indices) {
            val line = lines[i]
            val isLast = i == lines.size - 1
            if (localOffset < line.endInParagraph || (isLast && localOffset <= line.endInParagraph)) {
                return line
            }
        }
        return lines.last()
    }

    private fun xForLocalOffset(
        paraText: String,
        line: VisualLine,
        localOffset: Int,
        measurer: TextMeasurer,
    ): Float {
        if (line.runs.isEmpty() || localOffset <= line.startInParagraph) {
            return line.lineLeftX
        }
        if (line.isDivider) {
            return if (localOffset >= line.endInParagraph) line.lineLeftX + line.widthPt else line.lineLeftX
        }
        for (run in line.runs) {
            if (localOffset <= run.startInParagraph) return run.xPt
            if (localOffset < run.endInParagraph) {
                if (run.widthPt <= 0f) return run.xPt
                val fullW = measureRunSlice(paraText, run.startInParagraph, run.endInParagraph, run, measurer)
                val prefixW = measureRunSlice(paraText, run.startInParagraph, localOffset, run, measurer)
                val scale = if (fullW > 0f && kotlin.math.abs(fullW - run.widthPt) > 0.01f) {
                    run.widthPt / fullW
                } else {
                    1f
                }
                return run.xPt + (prefixW * scale).coerceAtMost(run.widthPt)
            }
            if (localOffset == run.endInParagraph) {
                return run.xPt + run.widthPt
            }
        }
        val last = line.runs.last()
        return last.xPt + last.widthPt
    }

    private fun hitTestRun(
        paraText: String,
        paraDocStart: Int,
        run: PositionedRun,
        x: Float,
        measurer: TextMeasurer,
    ): Int {
        if (run.widthPt <= 0f) return paraDocStart + run.startInParagraph
        val fullW = measureRunSlice(paraText, run.startInParagraph, run.endInParagraph, run, measurer)
        val scale = if (fullW > 0f && kotlin.math.abs(fullW - run.widthPt) > 0.01f) {
            run.widthPt / fullW
        } else {
            1f
        }
        var pos = run.startInParagraph
        var curX = run.xPt
        while (pos < run.endInParagraph) {
            var next = Graphemes.next(paraText, pos).coerceAtMost(run.endInParagraph)
            if (next <= pos) next = (pos + 1).coerceAtMost(run.endInParagraph)
            val w = measureRunSlice(paraText, pos, next, run, measurer) * scale
            if (x < curX + w * 0.5f) {
                return paraDocStart + pos
            }
            curX += w
            pos = next
        }
        return paraDocStart + run.endInParagraph
    }

    /** Measures `[start, end)` skipping invisible `\u00AD` soft hyphens so JVM & Android metrics agree. */
    private fun measureRunSlice(
        text: String,
        start: Int,
        end: Int,
        run: PositionedRun,
        measurer: TextMeasurer,
    ): Float {
        if (start >= end) return 0f
        var total = 0f
        var segStart = start
        var i = start
        while (i < end) {
            if (text[i] == TurkishHyphenationEngine.SOFT_HYPHEN) {
                if (i > segStart) {
                    total += measurer.measureText(
                        text, segStart, i, run.style, run.fontSizePt, run.wdth, run.letterSpacingEm,
                    )
                }
                segStart = i + 1
            }
            i++
        }
        if (end > segStart) {
            total += measurer.measureText(
                text, segStart, end, run.style, run.fontSizePt, run.wdth, run.letterSpacingEm,
            )
        }
        return total
    }
}
