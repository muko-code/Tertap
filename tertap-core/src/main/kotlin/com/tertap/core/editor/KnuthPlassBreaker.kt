package com.tertap.core.editor

import com.tertap.core.document.RunStyle
import com.tertap.core.document.StyledParagraph
import com.tertap.core.text.Graphemes
import kotlin.math.abs

/**
 * Pure-Kotlin, unit-agnostic Knuth–Plass optimal line-breaking engine (`Layer 4`).
 *
 * Works identically in pixels (`px`, live Termux-style writing canvas) and typographic points
 * (`pt`, A5 print export).
 *
 * ### Three-Pass Strategy
 * 1. **Pass 1 (Tight, No Auto-Hyphenation):** Searches for an optimal break sequence without
 *    automatic `hyph-tr` hyphenation (explicit `\u00AD` soft hyphens are still honored), keeping
 *    justified inter-word spacing strictly within `0.78x – 1.20x` and below a low badness cutoff.
 * 2. **Pass 2 (`hyph-tr` Hyphenated Optimal Pass):** If Pass 1 finds no acceptable solution
 *    (or cannot satisfy a non-zero [looseness]), activates `hyph-tr` syllable breaks with
 *    consecutive-hyphen demerits and 4-class fitness transition demerits, still honoring `0.78x – 1.20x`.
 * 3. **Pass 3 (Emergency Safe Fallback — Zero Crash / Zero Overflow):** When extreme width,
 *    `32pt` font, or an unbreakable URL makes `0.78x – 1.20x` mathematically impossible, relaxes
 *    tolerance cleanly (and force-splits at `BreakIterator` grapheme boundaries if an indivisible
 *    token exceeds the full column width) while marking affected lines with `needsMicroTypography = true`.
 *
 * ### Scope Lock (Layer 4 Only)
 * Never modifies `wdth` (`100f`) or `letterSpacingEm` (`0f`); never adds `-` to document text.
 */
object KnuthPlassBreaker {

    /** Tightest allowed inter-word space multiplier (`1.0 - 0.22 = 0.78x`). */
    const val MIN_SPACE_SCALE: Float = 0.78f

    /** Widest allowed inter-word space multiplier (`1.0 + 0.20 = 1.20x`). */
    const val MAX_SPACE_SCALE: Float = 1.20f

    const val MAX_SHRINK_FACTOR: Float = 1.0f - MIN_SPACE_SCALE // 0.22f
    const val MAX_STRETCH_FACTOR: Float = MAX_SPACE_SCALE - 1.0f // 0.20f

    /** Pass 1 (pretolerance) ratio cap: prefers clean unhyphenated spacing before turning on `hyph-tr`. */
    private const val PASS1_MAX_RATIO: Float = 0.85f
    private const val PASS2_MAX_RATIO: Float = 1.0f
    private const val PASS3_MAX_RATIO: Float = 8.0f

    private const val LINE_PENALTY: Float = 10f
    private const val SOFT_HYPHEN_PENALTY: Float = 15f
    private const val SEPARATOR_PENALTY: Float = 35f
    private const val AUTO_HYPHEN_PENALTY: Float = 50f
    private const val CONSECUTIVE_HYPHEN_DEMERIT: Float = 3000f
    private const val FITNESS_DEMERIT: Float = 1000f
    private const val INF_PENALTY: Float = 10_000f
    private const val INF_STRETCH: Float = 100_000f

    /** Safety cap on active DP nodes per breakpoint to keep long paragraphs responsive. */
    private const val MAX_ACTIVE_NODES: Int = 96

    /** Threshold near the `0.78x–1.20x` edges where Layer 5 micro-typography is flagged. */
    private const val MICRO_TYPO_RATIO_THRESHOLD: Float = 0.95f

    /** Which pass produced the paragraph's layout (useful for diagnostics & tests). */
    enum class PassUsed {
        PASS_1_TIGHT,
        PASS_2_HYPHENATED,
        PASS_3_EMERGENCY,
        RAGGED,
    }

    /** Box–Glue–Penalty stream item. */
    sealed class Item {
        data class Box(
            val startInPara: Int,
            val endInPara: Int,
            val width: Float,
        ) : Item()

        data class Glue(
            val startInPara: Int,
            val endInPara: Int,
            val width: Float,
            val stretch: Float,
            val shrink: Float,
        ) : Item()

        data class Penalty(
            val splitIndexInPara: Int,
            val width: Float,
            val penalty: Float,
            val flagged: Boolean,
            val needsHyphen: Boolean,
            val hyphenStyle: RunStyle,
            val isSoftHyphen: Boolean = false,
        ) : Item()
    }

    /** Result of breaking one non-empty paragraph. */
    data class BreakResult(
        val lines: List<VisualLine>,
        val passUsed: PassUsed,
        val optimalLineCount: Int,
    )

    private class ActiveNode(
        val position: Int,
        val lineStartItem: Int,
        val line: Int,
        val fitness: Int,
        val totalWidth: Float,
        val totalBoxWidth: Float,
        val totalStretch: Float,
        val totalShrink: Float,
        val demerits: Float,
        val ratio: Float,
        val flagged: Boolean,
        val previous: ActiveNode?,
    )

    /**
     * Breaks a non-empty [paragraph] into positioned [VisualLine]s.
     *
     * @param looseness Layer 7 hook (`0` = optimal line count; `-1` / `+1` selects the lowest-demerit
     *   solution with `optimalLineCount + looseness` lines when feasible).
     */
    fun breakParagraph(
        paragraph: StyledParagraph,
        docStart: Int,
        topY: Float,
        fontSize: Float,
        lineHeight: Float,
        baselineOffset: Float,
        leftMargin: Float,
        contentWidth: Float,
        firstLineIndent: Float,
        align: ParagraphAlign,
        monospaceMode: Boolean,
        measurer: TextMeasurer,
        hyphenator: WordHyphenator?,
        hyphenationEnabled: Boolean,
        looseness: Int = 0,
        microTypographyEnabled: Boolean = false,
        opticalMarginEnabled: Boolean = false,
        paddingRight: Float = leftMargin,
    ): BreakResult {
        val text = paragraph.text
        val headingLevel = paragraph.headingLevel
        val headingPrefix = if (headingLevel > 0) (headingLevel + 1).coerceAtMost(text.length) else 0
        val baseStyle = if (headingLevel > 0) RunStyle.BOLD else RunStyle.NORMAL

        // Flat run lookup arrays for fast intra-word mixed-style slicing (*Tertap*'tan).
        val runCount = paragraph.runs.size
        val runStarts = IntArray(runCount)
        val runEnds = IntArray(runCount)
        val runStyles = Array(runCount) { RunStyle.NORMAL }
        var rPos = 0
        for (i in 0 until runCount) {
            val r = paragraph.runs[i]
            runStarts[i] = rPos
            rPos += r.length
            runEnds[i] = rPos
            runStyles[i] = if (headingLevel > 0) r.style.with(RunStyle.BOLD, true) else r.style
        }

        val effectiveJustify = align == ParagraphAlign.JUSTIFY && headingLevel == 0 && !monospaceMode
        val effectiveMicroTypo = microTypographyEnabled && effectiveJustify
        val effectiveOpticalMargin = opticalMarginEnabled && !monospaceMode && headingLevel == 0 && align != ParagraphAlign.CENTER

        val ctx = ParaContext(
            text = text,
            docStart = docStart,
            topY = topY,
            fontSize = fontSize,
            lineHeight = lineHeight,
            baselineOffset = baselineOffset,
            leftMargin = leftMargin,
            paddingRight = paddingRight,
            contentWidth = contentWidth.coerceAtLeast(1f),
            firstLineIndent = firstLineIndent.coerceIn(0f, (contentWidth - 1f).coerceAtLeast(0f)),
            headingLevel = headingLevel,
            headingPrefix = headingPrefix,
            baseStyle = baseStyle,
            runStarts = runStarts,
            runEnds = runEnds,
            runStyles = runStyles,
            measurer = measurer,
            align = align,
            monospaceMode = monospaceMode,
            microTypographyEnabled = effectiveMicroTypo,
            opticalMarginEnabled = effectiveOpticalMargin,
        )

        if (!effectiveJustify) {
            // LEFT, CENTER, RIGHT, headings (# BLM / ##), or font terminal (monospace):
            // ALWAYS keep natural 1.0x inter-word spacing while honoring UAX #14, NBSP, NBHYPHEN, SHY, and hyphenation.
            val items = buildItems(
                ctx = ctx,
                justify = false,
                hyphenator = hyphenator,
                allowAutoHyphen = hyphenationEnabled && hyphenator != null,
            )
            val lines = breakRagged(ctx, items, align)
            return BreakResult(lines = lines, passUsed = PassUsed.RAGGED, optimalLineCount = lines.size)
        }

        // --- JUSTIFY: 3-Pass Knuth–Plass ---
        val canAutoHyphen = hyphenationEnabled && hyphenator != null

        // Pass 1: Tight unhyphenated pass (honors explicit '\u00AD' soft hyphens only).
        val pass1Items = buildItems(
            ctx = ctx,
            justify = true,
            hyphenator = hyphenator,
            allowAutoHyphen = false,
        )
        val pass1Best = solveDp(
            ctx = ctx,
            items = pass1Items,
            maxRatio = PASS1_MAX_RATIO,
            looseness = looseness,
            requireExactLooseness = looseness != 0,
            allowMicroBudget = !canAutoHyphen,
        )
        if (pass1Best != null) {
            val lines = materializeLines(ctx, pass1Items, pass1Best.chosen, justify = true, align = align, isEmergency = false)
            return BreakResult(lines = lines, passUsed = PassUsed.PASS_1_TIGHT, optimalLineCount = pass1Best.optimalLineCount)
        }

        // If hyphenation is disabled, still try full 0.78x–1.20x tolerance (ratio <= 1.0) without auto-hyphens.
        if (!canAutoHyphen) {
            val noHyphenStrict = solveDp(
                ctx = ctx,
                items = pass1Items,
                maxRatio = PASS2_MAX_RATIO,
                looseness = looseness,
                requireExactLooseness = false,
            )
            if (noHyphenStrict != null) {
                val lines = materializeLines(ctx, pass1Items, noHyphenStrict.chosen, justify = true, align = align, isEmergency = false)
                return BreakResult(lines = lines, passUsed = PassUsed.PASS_1_TIGHT, optimalLineCount = noHyphenStrict.optimalLineCount)
            }
        }

        // Pass 2: Full hyph-tr hyphenated optimal pass within strict 0.78x–1.20x (r in [-1.0, +1.0]).
        val pass2Items = if (canAutoHyphen) {
            buildItems(
                ctx = ctx,
                justify = true,
                hyphenator = hyphenator,
                allowAutoHyphen = true,
            )
        } else {
            pass1Items
        }

        if (canAutoHyphen) {
            val pass2Best = solveDp(
                ctx = ctx,
                items = pass2Items,
                maxRatio = PASS2_MAX_RATIO,
                looseness = looseness,
                requireExactLooseness = false,
            )
            if (pass2Best != null) {
                val lines = materializeLines(ctx, pass2Items, pass2Best.chosen, justify = true, align = align, isEmergency = false)
                return BreakResult(lines = lines, passUsed = PassUsed.PASS_2_HYPHENATED, optimalLineCount = pass2Best.optimalLineCount)
            }
        }

        // Pass 3a: Relaxed-tolerance Knuth–Plass (handles narrow columns / giant 32pt font cleanly).
        val pass3Relaxed = solveDp(
            ctx = ctx,
            items = pass2Items,
            maxRatio = PASS3_MAX_RATIO,
            looseness = looseness,
            requireExactLooseness = false,
        )
        if (pass3Relaxed != null) {
            val lines = materializeLines(ctx, pass2Items, pass3Relaxed.chosen, justify = true, align = align, isEmergency = true)
            return BreakResult(lines = lines, passUsed = PassUsed.PASS_3_EMERGENCY, optimalLineCount = pass3Relaxed.optimalLineCount)
        }

        // Pass 3b: Guaranteed zero-crash / zero-overflow grapheme-safe emergency breaker
        // (e.g. an indivisible URL wider than the entire viewport).
        val emergencyLines = breakEmergency(ctx, pass2Items, justify = true, align = align)
        return BreakResult(lines = emergencyLines, passUsed = PassUsed.PASS_3_EMERGENCY, optimalLineCount = emergencyLines.size)
    }

    // --------------------------------------------------- Paragraph Context

    private class ParaContext(
        val text: String,
        val docStart: Int,
        val topY: Float,
        val fontSize: Float,
        val lineHeight: Float,
        val baselineOffset: Float,
        val leftMargin: Float,
        val paddingRight: Float,
        val contentWidth: Float,
        val firstLineIndent: Float,
        val headingLevel: Int,
        val headingPrefix: Int,
        val baseStyle: RunStyle,
        val runStarts: IntArray,
        val runEnds: IntArray,
        val runStyles: Array<RunStyle>,
        val measurer: TextMeasurer,
        val align: ParagraphAlign,
        val monospaceMode: Boolean,
        val microTypographyEnabled: Boolean = false,
        val opticalMarginEnabled: Boolean = false,
    ) {
        val maxRightProtrusion: Float = if (opticalMarginEnabled) {
            minOf(
                (paddingRight * OpticalMarginTable.MAX_PADDING_FRACTION).coerceAtLeast(0f),
                fontSize * 0.85f,
            )
        } else 0f

        fun lineWidth(lineNo: Int): Float =
            if (lineNo == 0) (contentWidth - firstLineIndent).coerceAtLeast(1f) else contentWidth

        fun lineLeft(lineNo: Int): Float =
            if (lineNo == 0) leftMargin + firstLineIndent else leftMargin

        fun leftProtrusion(sliceStart: Int, sliceEnd: Int): Float {
            if (!opticalMarginEnabled || sliceStart < 0 || sliceEnd <= sliceStart) return 0f
            return OpticalMarginTable.computeLeftProtrusion(
                text = text,
                lineStart = sliceStart,
                lineEnd = sliceEnd,
                align = align,
                headingLevel = headingLevel,
                opticalMarginEnabled = opticalMarginEnabled,
                monospaceMode = monospaceMode,
                paddingLeft = leftMargin,
                fontSize = fontSize,
                measurer = measurer,
                styleAt = ::styleAt,
            )
        }

        fun rightProtrusion(
            sliceStart: Int,
            sliceEnd: Int,
            isJustifiedLine: Boolean,
            withHyphen: Boolean,
            hyphenStyle: RunStyle,
        ): Float {
            if (!opticalMarginEnabled) return 0f
            if (!withHyphen && (sliceStart < 0 || sliceEnd <= sliceStart)) return 0f
            return OpticalMarginTable.computeRightProtrusion(
                text = text,
                lineStart = sliceStart.coerceAtLeast(0),
                lineEnd = sliceEnd.coerceAtLeast(0),
                align = align,
                isJustifiedLine = isJustifiedLine,
                endsWithVirtualHyphen = withHyphen,
                hyphenStyle = hyphenStyle,
                headingLevel = headingLevel,
                opticalMarginEnabled = opticalMarginEnabled,
                monospaceMode = monospaceMode,
                paddingRight = paddingRight,
                fontSize = fontSize,
                measurer = measurer,
                styleAt = ::styleAt,
            )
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

        fun styleAt(offset: Int): RunStyle {
            if (text.isEmpty() || runStyles.isEmpty()) return baseStyle
            val r = findRun(offset.coerceIn(0, text.length - 1))
            return if (r < runStyles.size) runStyles[r] else baseStyle
        }

        /** Measures `[start, end)` across mixed styles at [wdth] while treating `\u00AD` soft hyphens as zero-width. */
        fun measureClean(start: Int, end: Int, wdth: Float = TertapHzEngine.DEFAULT_WDTH): Float {
            if (start >= end) return 0f
            var total = 0f
            var pos = start
            var rIdx = findRun(pos)
            while (pos < end && rIdx < runStarts.size) {
                val segEnd = minOf(end, runEnds[rIdx])
                val style = runStyles[rIdx]
                var subStart = pos
                var i = pos
                while (i < segEnd) {
                    if (text[i] == TurkishHyphenationEngine.SOFT_HYPHEN) {
                        if (i > subStart) {
                            total += measurer.measureText(text, subStart, i, style, fontSize, wdth)
                        }
                        subStart = i + 1
                    }
                    i++
                }
                if (segEnd > subStart) {
                    total += measurer.measureText(text, subStart, segEnd, style, fontSize, wdth)
                }
                pos = segEnd
                rIdx++
            }
            return total
        }

        fun measureDash(style: RunStyle, wdth: Float = TertapHzEngine.DEFAULT_WDTH): Float =
            measurer.measureText("-", 0, 1, style, fontSize, wdth)
    }

    // --------------------------------------------------- Box-Glue-Penalty Builder

    private data class RawToken(
        val start: Int,
        val end: Int,
        val isSpace: Boolean,
    )

    private fun buildItems(
        ctx: ParaContext,
        justify: Boolean,
        hyphenator: WordHyphenator?,
        allowAutoHyphen: Boolean,
    ): List<Item> {
        val text = ctx.text
        val len = text.length
        val tokens = ArrayList<RawToken>()

        var i = 0
        while (i < len) {
            val isSp = isBreakableSpace(text[i])
            var end = i + 1
            while (end < len && isBreakableSpace(text[end]) == isSp) {
                end++
            }
            tokens.add(RawToken(i, end, isSp))
            i = end
        }

        val items = ArrayList<Item>(tokens.size * 2 + 2)
        val trEngine = hyphenator as? TurkishHyphenationEngine

        for (tIdx in tokens.indices) {
            val tok = tokens[tIdx]
            if (tok.isSpace) {
                val prevTok = if (tIdx > 0) tokens[tIdx - 1] else null
                val nextTok = if (tIdx + 1 < tokens.size) tokens[tIdx + 1] else null
                val prevPrevTok = if (tIdx > 1) tokens[tIdx - 2] else null
                val spaceW = ctx.measureClean(tok.start, tok.end)

                // UAX #14 & Turkish typography glue protection:
                // 1) Leading spaces at paragraph start stay as fixed Box (never broken/dropped)
                // 2) Space after dialogue dash (`— `, `– `, `- `) at paragraph start or sentence lead stays glued to next word
                // 3) Space right after lone opening quote/bracket (`“ `, `( `, `« `) stays glued
                // 4) Space right before closing punctuation (` ?`, ` !`, ` .`, ` ,`, ` ”`, ` )`, ` »`) stays glued
                val keepUnbroken = prevTok == null ||
                    nextTok == null ||
                    isDialogueDashToken(text, prevTok, prevPrevTok) ||
                    isOpeningPunctToken(text, prevTok) ||
                    startsWithClosingPunct(text, nextTok)

                if (keepUnbroken) {
                    items.add(Item.Box(tok.start, tok.end, spaceW))
                } else {
                    val stretch = if (justify) spaceW * MAX_STRETCH_FACTOR else 0f
                    val shrink = if (justify) spaceW * MAX_SHRINK_FACTOR else 0f
                    items.add(Item.Glue(tok.start, tok.end, spaceW, stretch, shrink))
                }
                continue
            }

            // Word / non-space token (may include mixed styles like *Tertap*'tan, '\u00A0', '\u2011', '\u00AD').
            val wordStr = text.substring(tok.start, tok.end)
            val breaks: List<HyphenBreak> = collectWordBreaks(
                wordStr = wordStr,
                trEngine = trEngine,
                hyphenator = hyphenator,
                allowAutoHyphen = allowAutoHyphen,
            )

            if (breaks.isEmpty()) {
                items.add(Item.Box(tok.start, tok.end, ctx.measureClean(tok.start, tok.end)))
            } else {
                var prev = tok.start
                for (hb in breaks) {
                    val absCut = tok.start + hb.offset
                    if (absCut <= prev || absCut >= tok.end) continue
                    items.add(Item.Box(prev, absCut, ctx.measureClean(prev, absCut)))
                    val hStyle = ctx.styleAt(absCut - 1)
                    val dashW = if (hb.needsHyphen) ctx.measureDash(hStyle) else 0f
                    val pen = when {
                        hb.isSoftHyphen -> SOFT_HYPHEN_PENALTY
                        !hb.needsHyphen -> SEPARATOR_PENALTY
                        else -> AUTO_HYPHEN_PENALTY
                    }
                    items.add(
                        Item.Penalty(
                            splitIndexInPara = absCut,
                            width = dashW,
                            penalty = pen,
                            flagged = hb.needsHyphen,
                            needsHyphen = hb.needsHyphen,
                            hyphenStyle = hStyle,
                            isSoftHyphen = hb.isSoftHyphen,
                        ),
                    )
                    prev = absCut
                }
                if (prev < tok.end) {
                    items.add(Item.Box(prev, tok.end, ctx.measureClean(prev, tok.end)))
                }
            }
        }

        // Standard Knuth–Plass paragraph finisher: infinite-stretch finishing glue + forced break penalty.
        items.add(Item.Glue(len, len, width = 0f, stretch = INF_STRETCH, shrink = 0f))
        items.add(
            Item.Penalty(
                splitIndexInPara = len,
                width = 0f,
                penalty = -INF_PENALTY,
                flagged = false,
                needsHyphen = false,
                hyphenStyle = ctx.baseStyle,
            ),
        )
        return items
    }

    private fun collectWordBreaks(
        wordStr: String,
        trEngine: TurkishHyphenationEngine?,
        hyphenator: WordHyphenator?,
        allowAutoHyphen: Boolean,
    ): List<HyphenBreak> {
        // Explicit soft hyphens ('\u00AD') are always collected even in Pass 1!
        val hasSoftHyphen = wordStr.indexOf(TurkishHyphenationEngine.SOFT_HYPHEN) >= 0
        if (!allowAutoHyphen && !hasSoftHyphen) return emptyList()

        if (trEngine != null) {
            val all = trEngine.detailedBreaks(wordStr)
            return if (allowAutoHyphen) all else all.filter { it.isSoftHyphen }
        }
        if (allowAutoHyphen && hyphenator != null) {
            val raw = hyphenator.breaks(wordStr)
            if (raw.isEmpty() && !hasSoftHyphen) return emptyList()
            val byOff = LinkedHashMap<Int, HyphenBreak>()
            if (hasSoftHyphen) {
                for (k in wordStr.indices) {
                    if (wordStr[k] == TurkishHyphenationEngine.SOFT_HYPHEN && k > 0 && k + 1 < wordStr.length) {
                        byOff[k + 1] = HyphenBreak(k + 1, needsHyphen = true, isSoftHyphen = true)
                    }
                }
            }
            for (cut in raw) {
                if (!byOff.containsKey(cut)) {
                    byOff[cut] = HyphenBreak(
                        offset = cut,
                        needsHyphen = hyphenator.needsHyphen(wordStr, cut),
                        isSoftHyphen = false,
                    )
                }
            }
            return byOff.values.sortedBy { it.offset }
        }
        // No hyphenator, but explicit soft hyphens exist in text.
        val out = ArrayList<HyphenBreak>(2)
        for (k in wordStr.indices) {
            if (wordStr[k] == TurkishHyphenationEngine.SOFT_HYPHEN && k > 0 && k + 1 < wordStr.length) {
                out.add(HyphenBreak(k + 1, needsHyphen = true, isSoftHyphen = true))
            }
        }
        return out
    }

    // --------------------------------------------------- Knuth-Plass DP Solver

    private data class DpSolution(
        val chosen: ActiveNode,
        val optimalLineCount: Int,
    )

    private fun solveDp(
        ctx: ParaContext,
        items: List<Item>,
        maxRatio: Float,
        looseness: Int,
        requireExactLooseness: Boolean,
        allowMicroBudget: Boolean = true,
    ): DpSolution? {
        val n = items.size
        val sumW = FloatArray(n + 1)
        val sumBoxW = FloatArray(n + 1)
        val sumY = FloatArray(n + 1)
        val sumZ = FloatArray(n + 1)
        val prevBoxEnd = IntArray(n + 1) { -1 }
        val nextBoxStart = IntArray(n + 1) { -1 }
        var lastBoxEndSeen = -1
        for (i in 0 until n) {
            prevBoxEnd[i] = lastBoxEndSeen
            var w = 0f
            var bw = 0f
            var y = 0f
            var z = 0f
            when (val it = items[i]) {
                is Item.Box -> {
                    w = it.width
                    bw = it.width
                    lastBoxEndSeen = it.endInPara
                }
                is Item.Glue -> {
                    w = it.width
                    y = it.stretch
                    z = it.shrink
                }
                is Item.Penalty -> Unit
            }
            sumW[i + 1] = sumW[i] + w
            sumBoxW[i + 1] = sumBoxW[i] + bw
            sumY[i + 1] = sumY[i] + y
            sumZ[i + 1] = sumZ[i] + z
        }
        prevBoxEnd[n] = lastBoxEndSeen
        var nextBoxStartSeen = -1
        for (i in n - 1 downTo 0) {
            val it = items[i]
            if (it is Item.Box) nextBoxStartSeen = it.startInPara
            nextBoxStart[i] = nextBoxStartSeen
        }

        val active = ArrayList<ActiveNode>(16)
        active.add(
            ActiveNode(
                position = 0,
                lineStartItem = 0,
                line = 0,
                fitness = 1,
                totalWidth = 0f,
                totalBoxWidth = 0f,
                totalStretch = 0f,
                totalShrink = 0f,
                demerits = 0f,
                ratio = 0f,
                flagged = false,
                previous = null,
            ),
        )

        val finalIdx = n - 1
        // Collect all feasible ending nodes (grouped by line count) so `looseness` can pick cleanly.
        val finalCandidates = ArrayList<ActiveNode>(8)

        for (b in 0 until n) {
            val item = items[b]
            val isFeasibleBreak = when (item) {
                is Item.Box -> false
                is Item.Glue -> b > 0 && items[b - 1] is Item.Box && b < finalIdx - 1
                is Item.Penalty -> item.penalty < INF_PENALTY
            }
            if (!isFeasibleBreak) continue

            val isForcedBreak = item is Item.Penalty && item.penalty <= -INF_PENALTY
            val penaltyW = if (item is Item.Penalty) item.width else 0f
            val penaltyVal = if (item is Item.Penalty) item.penalty else 0f
            val isFlagged = item is Item.Penalty && item.flagged
            val isVirtualHyphen = item is Item.Penalty && item.needsHyphen
            val hyphenStyle = if (isVirtualHyphen) (item as Item.Penalty).hyphenStyle else ctx.baseStyle

            // Find index after skipping break-point glue / penalties for the next line's start.
            var afterSkip = b + 1
            while (afterSkip < n) {
                val nextItem = items[afterSkip]
                if (nextItem is Item.Box) break
                if (nextItem is Item.Penalty && nextItem.penalty <= -INF_PENALTY) break
                afterSkip++
            }
            val nextTotalW = sumW[afterSkip]
            val nextTotalBoxW = sumBoxW[afterSkip]
            val nextTotalY = sumY[afterSkip]
            val nextTotalZ = sumZ[afterSkip]

            // Best candidate per (lineNumber, fitnessClass) when looseness != 0, or per fitnessClass when looseness == 0.
            val bestByKey = HashMap<Long, ActiveNode>(8)
            var idx = 0
            while (idx < active.size) {
                val node = active[idx]
                val lineW = ctx.lineWidth(node.line)
                val actualW = (sumW[b] - node.totalWidth) + penaltyW
                val availStretch = sumY[b] - node.totalStretch
                val availShrink = sumZ[b] - node.totalShrink
                val lineBoxW = (sumBoxW[b] - node.totalBoxWidth) + penaltyW

                // Layer 6 optical margin protrusion: hanging opening/closing punctuation extends the effective line width.
                val sliceStart = if (node.lineStartItem < n) nextBoxStart[node.lineStartItem] else -1
                val sliceEnd = prevBoxEnd[b]
                val leftP = ctx.leftProtrusion(sliceStart, sliceEnd)
                val isJustifiedCandidate = b != finalIdx && availStretch > 0f
                val rightP = if (isJustifiedCandidate) {
                    ctx.rightProtrusion(
                        sliceStart = sliceStart,
                        sliceEnd = sliceEnd,
                        isJustifiedLine = true,
                        withHyphen = isVirtualHyphen,
                        hyphenStyle = hyphenStyle,
                    )
                } else {
                    0f
                }
                val effectiveLineW = lineW + leftP + rightP

                // Layer 5 fast DP elasticity: add ±2.5% wdth budget on multi-word lines without re-measuring fonts.
                val microBudget = if (allowMicroBudget && ctx.microTypographyEnabled && availStretch > 0f && b != finalIdx) {
                    lineBoxW * TertapHzEngine.DP_ELASTICITY_FRACTION
                } else {
                    0f
                }
                val effStretch = availStretch + microBudget
                val effShrink = availShrink + microBudget

                val r: Float = if (b == finalIdx) {
                    // Paragraph-ending line: MUST stay left-aligned at natural 1.0x and never overflow!
                    if (actualW <= lineW + leftP + 0.01f) 0f else Float.NEGATIVE_INFINITY
                } else {
                    val diff = effectiveLineW - actualW
                    when {
                        abs(diff) <= 0.001f -> 0f
                        diff > 0f -> if (effStretch > 0f) diff / effStretch else Float.POSITIVE_INFINITY
                        else -> if (effShrink > 0f) diff / effShrink else Float.NEGATIVE_INFINITY
                    }
                }

                // Prune nodes only when box+glue width WITHOUT penaltyW already exceeds lineW + effShrink + optical margin.
                val baseW = sumW[b] - node.totalWidth
                val tooTightWithoutPenalty = baseW > lineW + leftP + ctx.maxRightProtrusion + effShrink + 0.01f
                val deactivate = tooTightWithoutPenalty || isForcedBreak
                if (r >= -1.0f && r <= maxRatio) {
                    val badness = minOf(100f * abs(r) * abs(r) * abs(r), 1_000_000f)
                    val baseDemerit = when {
                        penaltyVal >= 0f -> {
                            val t = LINE_PENALTY + badness + penaltyVal
                            t * t
                        }
                        penaltyVal > -INF_PENALTY -> {
                            val t = LINE_PENALTY + badness
                            t * t - penaltyVal * penaltyVal
                        }
                        else -> {
                            val t = LINE_PENALTY + badness
                            t * t
                        }
                    }
                    val fitness = when {
                        r < -0.5f -> 0
                        r <= 0.5f -> 1
                        r <= 1.0f -> 2
                        else -> 3
                    }
                    var totalDemerit = node.demerits + baseDemerit
                    if (node.flagged && isFlagged) totalDemerit += CONSECUTIVE_HYPHEN_DEMERIT
                    if (abs(fitness - node.fitness) > 1) totalDemerit += FITNESS_DEMERIT

                    val newLineCount = node.line + 1
                    val candidate = ActiveNode(
                        position = b,
                        lineStartItem = afterSkip,
                        line = newLineCount,
                        fitness = fitness,
                        totalWidth = nextTotalW,
                        totalBoxWidth = nextTotalBoxW,
                        totalStretch = nextTotalY,
                        totalShrink = nextTotalZ,
                        demerits = totalDemerit,
                        ratio = r,
                        flagged = isFlagged,
                        previous = node,
                    )

                    if (b == finalIdx) {
                        finalCandidates.add(candidate)
                    } else {
                        val key = if (looseness != 0) {
                            (newLineCount.toLong() shl 3) or fitness.toLong()
                        } else {
                            fitness.toLong()
                        }
                        val prev = bestByKey[key]
                        if (prev == null || candidate.demerits < prev.demerits) {
                            bestByKey[key] = candidate
                        }
                    }
                }

                if (deactivate) {
                    active.removeAt(idx)
                } else {
                    idx++
                }
            }

            if (bestByKey.isNotEmpty()) {
                for (cand in bestByKey.values) {
                    active.add(cand)
                }
                val maxActive = if (looseness != 0) MAX_ACTIVE_NODES * 4 else MAX_ACTIVE_NODES
                if (active.size > maxActive) {
                    active.sortBy { it.demerits }
                    active.subList(maxActive, active.size).clear()
                }
            }

            if (active.isEmpty() && b < finalIdx) {
                return null
            }
        }

        if (finalCandidates.isEmpty()) return null

        // Determine optimal (minimum-demerit) line count.
        var optimal = finalCandidates[0]
        for (c in finalCandidates) {
            if (c.demerits < optimal.demerits) optimal = c
        }
        val optLines = optimal.line

        if (looseness == 0) {
            return DpSolution(chosen = optimal, optimalLineCount = optLines)
        }

        val targetLines = (optLines + looseness).coerceAtLeast(1)
        var exactBest: ActiveNode? = null
        for (c in finalCandidates) {
            if (c.line == targetLines) {
                if (exactBest == null || c.demerits < exactBest.demerits) exactBest = c
            }
        }
        if (exactBest != null) {
            return DpSolution(chosen = exactBest, optimalLineCount = optLines)
        }
        if (requireExactLooseness) return null

        // Best fallback closest to desired looseness direction.
        var best = optimal
        var bestDist = abs(optimal.line - targetLines)
        for (c in finalCandidates) {
            val dist = abs(c.line - targetLines)
            if (dist < bestDist || (dist == bestDist && c.demerits < best.demerits)) {
                best = c
                bestDist = dist
            }
        }
        return DpSolution(chosen = best, optimalLineCount = optLines)
    }

    // --------------------------------------------------- Materialize VisualLines

    private fun materializeLines(
        ctx: ParaContext,
        items: List<Item>,
        endNode: ActiveNode,
        justify: Boolean,
        align: ParagraphAlign,
        isEmergency: Boolean,
    ): List<VisualLine> {
        // Reconstruct break chain from start to end.
        val chain = ArrayList<ActiveNode>()
        var cur: ActiveNode? = endNode
        while (cur != null && cur.previous != null) {
            chain.add(cur)
            cur = cur.previous
        }
        chain.reverse()

        val lines = ArrayList<VisualLine>(chain.size)
        var lineStartItem = 0
        var lineTopY = ctx.topY

        for (lineIdx in chain.indices) {
            val breakNode = chain[lineIdx]
            val breakItemIdx = breakNode.position
            val isLastLine = lineIdx == chain.lastIndex
            val breakItem = items[breakItemIdx]

            val targetW = ctx.lineWidth(lineIdx)
            val baseLeftX = ctx.lineLeft(lineIdx)
            val baselineY = lineTopY + ctx.baselineOffset

            // Collect items strictly inside this line [lineStartItem, breakItemIdx).
            var naturalW = 0f
            var spaceCount = 0
            var totalGlueW = 0f
            var firstBoxStart = -1
            var lastBoxEnd = -1
            for (k in lineStartItem until breakItemIdx) {
                when (val it = items[k]) {
                    is Item.Box -> {
                        if (firstBoxStart < 0) firstBoxStart = it.startInPara
                        lastBoxEnd = it.endInPara
                        naturalW += it.width
                    }
                    is Item.Glue -> {
                        if (it.startInPara < it.endInPara) {
                            naturalW += it.width
                            totalGlueW += it.width
                            spaceCount++
                        }
                    }
                    is Item.Penalty -> Unit
                }
            }
            val withHyphen = breakItem is Item.Penalty && breakItem.needsHyphen
            val dashW = if (withHyphen) (breakItem as Item.Penalty).width else 0f
            val hyphenStyle = if (withHyphen) (breakItem as Item.Penalty).hyphenStyle else ctx.baseStyle
            naturalW += dashW

            // Compute actual inter-word space scale + Layer 5 co-balanced wdth + Layer 6 optical margins:
            // - Last line & single-word lines (spaceCount == 0): ALWAYS 1.0x space, wdth = 100.0, rightProtrusion = 0f!
            val shouldJustifyLine = justify && !isLastLine && spaceCount > 0 && totalGlueW > 0f
            val leftProtrusion = ctx.leftProtrusion(firstBoxStart, lastBoxEnd)
            val rightProtrusion = ctx.rightProtrusion(
                sliceStart = firstBoxStart,
                sliceEnd = lastBoxEnd,
                isJustifiedLine = shouldJustifyLine,
                withHyphen = withHyphen,
                hyphenStyle = hyphenStyle,
            )
            val startX = baseLeftX - leftProtrusion
            val effectiveTargetW = if (shouldJustifyLine) targetW + leftProtrusion + rightProtrusion else targetW

            val lineWdth: Float
            val actualScale: Float
            val ratio: Float
            val effectiveDashW: Float
            if (shouldJustifyLine && ctx.microTypographyEnabled) {
                val naturalTextW = (naturalW - totalGlueW).coerceAtLeast(0f)
                val balance = TertapHzEngine.solveLine(
                    targetWidth = effectiveTargetW,
                    naturalTextWidthAt100 = naturalTextW,
                    totalGlueWidth = totalGlueW,
                ) { candidateWdth ->
                    var wAtCandidate = 0f
                    for (k in lineStartItem until breakItemIdx) {
                        val it = items[k]
                        if (it is Item.Box) {
                            wAtCandidate += ctx.measureClean(it.startInPara, it.endInPara, candidateWdth)
                        }
                    }
                    if (withHyphen) {
                        wAtCandidate += ctx.measureDash(hyphenStyle, candidateWdth)
                    }
                    wAtCandidate
                }
                lineWdth = balance.wdth
                actualScale = balance.spaceScale
                effectiveDashW = if (withHyphen) ctx.measureDash(hyphenStyle, lineWdth) else 0f
                val remDelta = effectiveTargetW - (balance.measuredTextWidth + totalGlueW)
                ratio = when {
                    abs(remDelta) <= 0.001f -> 0f
                    remDelta > 0f -> remDelta / (totalGlueW * MAX_STRETCH_FACTOR)
                    else -> remDelta / (totalGlueW * MAX_SHRINK_FACTOR)
                }
            } else if (shouldJustifyLine) {
                lineWdth = TertapHzEngine.DEFAULT_WDTH
                effectiveDashW = dashW
                val delta = effectiveTargetW - naturalW
                actualScale = ((totalGlueW + delta) / totalGlueW).coerceAtLeast(0.5f)
                ratio = when {
                    abs(delta) <= 0.001f -> 0f
                    delta > 0f -> delta / (totalGlueW * MAX_STRETCH_FACTOR)
                    else -> delta / (totalGlueW * MAX_SHRINK_FACTOR)
                }
            } else {
                lineWdth = TertapHzEngine.DEFAULT_WDTH
                effectiveDashW = dashW
                actualScale = 1.0f
                ratio = 0f
            }

            // Build PositionedRuns with exact variable-space, optical margin, & finalized lineWdth coordinates.
            val runs = ArrayList<PositionedRun>()
            var x = startX
            var lineStartPara = -1
            var lineEndPara = -1

            for (k in lineStartItem until breakItemIdx) {
                when (val it = items[k]) {
                    is Item.Box -> {
                        if (lineStartPara < 0) lineStartPara = it.startInPara
                        lineEndPara = it.endInPara
                        x = appendBoxRuns(
                            ctx = ctx,
                            sliceStart = it.startInPara,
                            sliceEnd = it.endInPara,
                            startX = x,
                            baselineY = baselineY,
                            out = runs,
                            separateRuns = shouldJustifyLine,
                            wdth = lineWdth,
                        )
                    }
                    is Item.Glue -> {
                        if (it.startInPara < it.endInPara) {
                            if (lineStartPara < 0) lineStartPara = it.startInPara
                            lineEndPara = it.endInPara
                            val scaledW = it.width * actualScale
                            appendSpaceRun(ctx, it.startInPara, it.endInPara, x, baselineY, scaledW, runs, wdth = lineWdth)
                            x += scaledW
                        }
                    }
                    is Item.Penalty -> Unit
                }
            }

            val hyphenX = if (withHyphen) x else 0f
            val visualWidth = ((if (withHyphen) x + effectiveDashW else x) - startX).coerceAtLeast(0f)

            // Trailing break glue (space where the line broke): visual width = 0f so it NEVER overflows rightEdge,
            // while keeping the character offset cleanly reachable by cursor/hitTest!
            if (breakItem is Item.Glue && breakItem.startInPara < breakItem.endInPara) {
                if (lineStartPara < 0) lineStartPara = breakItem.startInPara
                lineEndPara = breakItem.endInPara
                appendSpaceRun(ctx, breakItem.startInPara, breakItem.endInPara, x, baselineY, 0f, runs, wdth = lineWdth)
            } else if (breakItem is Item.Penalty) {
                if (lineStartPara < 0) lineStartPara = breakItem.splitIndexInPara
                if (lineEndPara < breakItem.splitIndexInPara) lineEndPara = breakItem.splitIndexInPara
            }

            if (lineStartPara < 0) lineStartPara = 0
            if (lineEndPara < lineStartPara) lineEndPara = lineStartPara

            val needsMicro = (shouldJustifyLine && (
                actualScale < MIN_SPACE_SCALE + 0.005f ||
                    actualScale > MAX_SPACE_SCALE - 0.005f ||
                    abs(ratio) >= MICRO_TYPO_RATIO_THRESHOLD
                )) ||
                (!isLastLine && visualWidth > effectiveTargetW + 0.5f) ||
                (isEmergency && !isLastLine && spaceCount == 0 && visualWidth < targetW * 0.85f)

            var visualLine = VisualLine(
                lineIndexInParagraph = lineIdx,
                startInParagraph = lineStartPara,
                endInParagraph = lineEndPara,
                docStart = ctx.docStart + lineStartPara,
                docEnd = ctx.docStart + lineEndPara,
                topYPt = lineTopY,
                baselineYPt = baselineY,
                heightPt = ctx.lineHeight,
                widthPt = visualWidth,
                runs = runs,
                lineLeftX = startX,
                endsWithHyphen = withHyphen,
                hyphenX = hyphenX,
                hyphenStyle = hyphenStyle,
                hyphenFontSize = if (withHyphen) ctx.fontSize else 0f,
                actualSpaceScale = actualScale,
                adjustmentRatio = ratio,
                naturalWidth = naturalW,
                targetWidth = targetW,
                spaceCount = spaceCount,
                needsMicroTypography = needsMicro,
                lineWdth = lineWdth,
                leftProtrusionPx = leftProtrusion,
                rightProtrusionPx = rightProtrusion,
            )

            // Horizontal shift for CENTER / RIGHT alignments (not needed for JUSTIFY/LEFT).
            if (!justify && (align == ParagraphAlign.CENTER || align == ParagraphAlign.RIGHT)) {
                val targetRightSpan = if (align == ParagraphAlign.RIGHT) targetW + rightProtrusion else targetW
                val slack = (targetRightSpan - visualWidth).coerceAtLeast(0f)
                val shift = if (align == ParagraphAlign.CENTER) slack * 0.5f else slack
                if (shift > 0.01f) {
                    visualLine = visualLine.copy(
                        runs = visualLine.runs.map { it.copy(xPt = it.xPt + shift) },
                        lineLeftX = visualLine.lineLeftX + shift,
                        hyphenX = if (visualLine.endsWithHyphen) visualLine.hyphenX + shift else 0f,
                    )
                }
            }

            lines.add(visualLine)
            lineTopY += ctx.lineHeight

            // Advance to next line's first content item (skipping break glue/penalties).
            var nextStart = breakItemIdx + 1
            while (nextStart < items.size) {
                val nextItem = items[nextStart]
                if (nextItem is Item.Box) break
                if (nextItem is Item.Penalty && nextItem.penalty <= -INF_PENALTY) break
                nextStart++
            }
            lineStartItem = nextStart
        }

        return lines
    }

    // --------------------------------------------------- Ragged Mode (1.0x fixed spacing)

    private fun breakRagged(
        ctx: ParaContext,
        items: List<Item>,
        align: ParagraphAlign,
    ): List<VisualLine> = breakEmergency(ctx, items, justify = false, align = align, markEmergency = false)

    // --------------------------------------------------- Pass 3b Emergency & Ragged Greedy-Clean Breaker

    /**
     * Deterministic, zero-crash, zero-overflow line breaker that operates on the Box–Glue–Penalty
     * stream (preserving UAX #14 punctuation glueing, `\u00A0`, `\u2011`, `\u00AD`, `TAB` indent,
     * and `hyph-tr` hyphenation) and falls back to `BreakIterator` grapheme splitting if an
     * indivisible Box exceeds the full line width.
     */
    private fun breakEmergency(
        ctx: ParaContext,
        items: List<Item>,
        justify: Boolean,
        align: ParagraphAlign,
        markEmergency: Boolean = true,
    ): List<VisualLine> {
        val text = ctx.text
        val lines = ArrayList<VisualLine>()
        var lineIdx = 0
        var lineTopY = ctx.topY

        // Strip trailing synthetic finisher glue/penalty to iterate real items cleanly.
        val realEnd = (items.size - 2).coerceAtLeast(0)
        var cursor = 0

        while (cursor < realEnd) {
            val targetW = ctx.lineWidth(lineIdx)
            val baseLeftX = ctx.lineLeft(lineIdx)
            val baselineY = lineTopY + ctx.baselineOffset

            // Find furthest valid break point (end of paragraph, a Glue, or a Penalty) fitting targetW.
            var accW = 0f
            var bestBreakIdx = -1
            var bestBreakIsHyphen = false
            var bestDashW = 0f
            var bestHyphenStyle = ctx.baseStyle
            var i = cursor

            while (i < realEnd) {
                val it = items[i]
                when (it) {
                    is Item.Box -> {
                        if (accW + it.width <= targetW + 0.01f) {
                            accW += it.width
                            i++
                        } else {
                            break
                        }
                    }
                    is Item.Glue -> {
                        // Breaking at this Glue is valid if we already placed at least one item!
                        if (i > cursor) {
                            bestBreakIdx = i
                            bestBreakIsHyphen = false
                            bestDashW = 0f
                        }
                        accW += it.width
                        i++
                    }
                    is Item.Penalty -> {
                        if (i > cursor && accW + it.width <= targetW + 0.01f) {
                            bestBreakIdx = i
                            bestBreakIsHyphen = it.needsHyphen
                            bestDashW = if (it.needsHyphen) it.width else 0f
                            bestHyphenStyle = it.hyphenStyle
                        }
                        i++
                    }
                }
            }

            if (i >= realEnd) {
                // Entire remainder fits on this final line!
                lines.add(
                    buildSliceLine(
                        ctx = ctx,
                        items = items,
                        fromIdx = cursor,
                        toIdxExclusive = realEnd,
                        trailingBreakGlue = null,
                        withHyphen = false,
                        dashW = 0f,
                        hyphenStyle = ctx.baseStyle,
                        lineIdx = lineIdx,
                        lineTopY = lineTopY,
                        baselineY = baselineY,
                        baseLeftX = baseLeftX,
                        targetW = targetW,
                        justify = false, // last line NEVER stretched
                        align = align,
                        forceMicroFlag = false,
                    ),
                )
                break
            }

            if (bestBreakIdx >= cursor) {
                val breakItem = items[bestBreakIdx]
                val trailingGlue = breakItem as? Item.Glue
                lines.add(
                    buildSliceLine(
                        ctx = ctx,
                        items = items,
                        fromIdx = cursor,
                        toIdxExclusive = bestBreakIdx,
                        trailingBreakGlue = trailingGlue,
                        withHyphen = bestBreakIsHyphen,
                        dashW = bestDashW,
                        hyphenStyle = bestHyphenStyle,
                        lineIdx = lineIdx,
                        lineTopY = lineTopY,
                        baselineY = baselineY,
                        baseLeftX = baseLeftX,
                        targetW = targetW,
                        justify = justify,
                        align = align,
                        forceMicroFlag = markEmergency,
                    ),
                )
                lineIdx++
                lineTopY += ctx.lineHeight
                cursor = bestBreakIdx + 1
                while (cursor < realEnd && items[cursor] !is Item.Box) cursor++
                continue
            }

            // Nothing fit at all: the single Box at `cursor` exceeds `targetW`!
            // Force-split strictly at BreakIterator grapheme boundaries without overflowing targetW.
            val hugeBox = items[cursor] as? Item.Box
            if (hugeBox == null) {
                cursor++
                continue
            }
            var pos = hugeBox.startInPara
            val boxEnd = hugeBox.endInPara
            while (pos < boxEnd) {
                val curTargetW = ctx.lineWidth(lineIdx)
                val curLeftX = ctx.lineLeft(lineIdx)
                val curBaselineY = lineTopY + ctx.baselineOffset
                var end = Graphemes.next(text, pos).coerceAtMost(boxEnd)
                if (end <= pos) end = (pos + 1).coerceAtMost(boxEnd)
                var w = ctx.measureClean(pos, end)
                while (end < boxEnd) {
                    val nextEnd = Graphemes.next(text, end).coerceAtMost(boxEnd)
                    if (nextEnd <= end) break
                    val nextW = ctx.measureClean(end, nextEnd)
                    if (w + nextW > curTargetW + 0.01f) break
                    w += nextW
                    end = nextEnd
                }
                val runs = ArrayList<PositionedRun>()
                appendBoxRuns(ctx, pos, end, curLeftX, curBaselineY, runs, separateRuns = false)
                var line = VisualLine(
                    lineIndexInParagraph = lineIdx,
                    startInParagraph = pos,
                    endInParagraph = end,
                    docStart = ctx.docStart + pos,
                    docEnd = ctx.docStart + end,
                    topYPt = lineTopY,
                    baselineYPt = curBaselineY,
                    heightPt = ctx.lineHeight,
                    widthPt = w,
                    runs = runs,
                    lineLeftX = curLeftX,
                    actualSpaceScale = 1.0f,
                    adjustmentRatio = 0f,
                    naturalWidth = w,
                    targetWidth = curTargetW,
                    spaceCount = 0,
                    needsMicroTypography = markEmergency,
                )
                if (!justify && (align == ParagraphAlign.CENTER || align == ParagraphAlign.RIGHT)) {
                    val slack = (curTargetW - w).coerceAtLeast(0f)
                    val shift = if (align == ParagraphAlign.CENTER) slack * 0.5f else slack
                    if (shift > 0.01f) {
                        line = line.copy(
                            runs = line.runs.map { it.copy(xPt = it.xPt + shift) },
                            lineLeftX = line.lineLeftX + shift,
                        )
                    }
                }
                lines.add(line)
                pos = end
                lineIdx++
                lineTopY += ctx.lineHeight
            }
            cursor++
            while (cursor < realEnd && items[cursor] !is Item.Box) cursor++
        }

        return lines
    }

    private fun buildSliceLine(
        ctx: ParaContext,
        items: List<Item>,
        fromIdx: Int,
        toIdxExclusive: Int,
        trailingBreakGlue: Item.Glue?,
        withHyphen: Boolean,
        dashW: Float,
        hyphenStyle: RunStyle,
        lineIdx: Int,
        lineTopY: Float,
        baselineY: Float,
        baseLeftX: Float,
        targetW: Float,
        justify: Boolean,
        align: ParagraphAlign,
        forceMicroFlag: Boolean,
    ): VisualLine {
        var naturalW = dashW
        var spaceCount = 0
        var totalGlueW = 0f
        var firstBoxStart = -1
        var lastBoxEnd = -1
        for (k in fromIdx until toIdxExclusive) {
            when (val it = items[k]) {
                is Item.Box -> {
                    if (firstBoxStart < 0) firstBoxStart = it.startInPara
                    lastBoxEnd = it.endInPara
                    naturalW += it.width
                }
                is Item.Glue -> {
                    naturalW += it.width
                    totalGlueW += it.width
                    spaceCount++
                }
                is Item.Penalty -> Unit
            }
        }
        val shouldJustify = justify && spaceCount > 0 && totalGlueW > 0f
        val leftProtrusion = ctx.leftProtrusion(firstBoxStart, lastBoxEnd)
        val rightProtrusion = ctx.rightProtrusion(
            sliceStart = firstBoxStart,
            sliceEnd = lastBoxEnd,
            isJustifiedLine = shouldJustify,
            withHyphen = withHyphen,
            hyphenStyle = hyphenStyle,
        )
        val startX = baseLeftX - leftProtrusion
        val effectiveTargetW = if (shouldJustify) targetW + leftProtrusion + rightProtrusion else targetW

        val lineWdth: Float
        val actualScale: Float
        val ratio: Float
        val effectiveDashW: Float
        if (shouldJustify && ctx.microTypographyEnabled) {
            val naturalTextW = (naturalW - totalGlueW).coerceAtLeast(0f)
            val balance = TertapHzEngine.solveLine(
                targetWidth = effectiveTargetW,
                naturalTextWidthAt100 = naturalTextW,
                totalGlueWidth = totalGlueW,
            ) { candidateWdth ->
                var wAtCandidate = 0f
                for (k in fromIdx until toIdxExclusive) {
                    val it = items[k]
                    if (it is Item.Box) {
                        wAtCandidate += ctx.measureClean(it.startInPara, it.endInPara, candidateWdth)
                    }
                }
                if (withHyphen) {
                    wAtCandidate += ctx.measureDash(hyphenStyle, candidateWdth)
                }
                wAtCandidate
            }
            lineWdth = balance.wdth
            actualScale = balance.spaceScale
            effectiveDashW = if (withHyphen) ctx.measureDash(hyphenStyle, lineWdth) else 0f
            val remDelta = effectiveTargetW - (balance.measuredTextWidth + totalGlueW)
            ratio = when {
                abs(remDelta) <= 0.001f -> 0f
                remDelta > 0f -> remDelta / (totalGlueW * MAX_STRETCH_FACTOR)
                else -> remDelta / (totalGlueW * MAX_SHRINK_FACTOR)
            }
        } else if (shouldJustify) {
            lineWdth = TertapHzEngine.DEFAULT_WDTH
            effectiveDashW = dashW
            val delta = effectiveTargetW - naturalW
            actualScale = ((totalGlueW + delta) / totalGlueW).coerceAtLeast(0.5f)
            ratio = when {
                abs(delta) <= 0.001f -> 0f
                delta > 0f -> delta / (totalGlueW * MAX_STRETCH_FACTOR)
                else -> delta / (totalGlueW * MAX_SHRINK_FACTOR)
            }
        } else {
            lineWdth = TertapHzEngine.DEFAULT_WDTH
            effectiveDashW = dashW
            actualScale = 1.0f
            ratio = 0f
        }

        val runs = ArrayList<PositionedRun>()
        var x = startX
        var startPara = -1
        var endPara = -1
        for (k in fromIdx until toIdxExclusive) {
            when (val it = items[k]) {
                is Item.Box -> {
                    if (startPara < 0) startPara = it.startInPara
                    endPara = it.endInPara
                    x = appendBoxRuns(
                        ctx = ctx,
                        sliceStart = it.startInPara,
                        sliceEnd = it.endInPara,
                        startX = x,
                        baselineY = baselineY,
                        out = runs,
                        separateRuns = shouldJustify,
                        wdth = lineWdth,
                    )
                }
                is Item.Glue -> {
                    if (startPara < 0) startPara = it.startInPara
                    endPara = it.endInPara
                    val scaledW = it.width * actualScale
                    appendSpaceRun(ctx, it.startInPara, it.endInPara, x, baselineY, scaledW, runs, wdth = lineWdth)
                    x += scaledW
                }
                is Item.Penalty -> Unit
            }
        }

        val hyphenX = if (withHyphen) x else 0f
        val visualW = ((if (withHyphen) x + effectiveDashW else x) - startX).coerceAtLeast(0f)

        if (trailingBreakGlue != null) {
            if (startPara < 0) startPara = trailingBreakGlue.startInPara
            endPara = trailingBreakGlue.endInPara
            appendSpaceRun(ctx, trailingBreakGlue.startInPara, trailingBreakGlue.endInPara, x, baselineY, 0f, runs, wdth = lineWdth)
        }
        if (startPara < 0) startPara = 0
        if (endPara < startPara) endPara = startPara

        val needsMicro = forceMicroFlag ||
            (shouldJustify && (
                actualScale < MIN_SPACE_SCALE + 0.005f ||
                    actualScale > MAX_SPACE_SCALE - 0.005f ||
                    abs(ratio) >= MICRO_TYPO_RATIO_THRESHOLD
                ))

        var line = VisualLine(
            lineIndexInParagraph = lineIdx,
            startInParagraph = startPara,
            endInParagraph = endPara,
            docStart = ctx.docStart + startPara,
            docEnd = ctx.docStart + endPara,
            topYPt = lineTopY,
            baselineYPt = baselineY,
            heightPt = ctx.lineHeight,
            widthPt = visualW,
            runs = runs,
            lineLeftX = startX,
            endsWithHyphen = withHyphen,
            hyphenX = hyphenX,
            hyphenStyle = hyphenStyle,
            hyphenFontSize = if (withHyphen) ctx.fontSize else 0f,
            actualSpaceScale = actualScale,
            adjustmentRatio = ratio,
            naturalWidth = naturalW,
            targetWidth = targetW,
            spaceCount = spaceCount,
            needsMicroTypography = needsMicro,
            lineWdth = lineWdth,
            leftProtrusionPx = leftProtrusion,
            rightProtrusionPx = rightProtrusion,
        )

        if (!justify && (align == ParagraphAlign.CENTER || align == ParagraphAlign.RIGHT)) {
            val targetRightSpan = if (align == ParagraphAlign.RIGHT) targetW + rightProtrusion else targetW
            val slack = (targetRightSpan - visualW).coerceAtLeast(0f)
            val shift = if (align == ParagraphAlign.CENTER) slack * 0.5f else slack
            if (shift > 0.01f) {
                line = line.copy(
                    runs = line.runs.map { it.copy(xPt = it.xPt + shift) },
                    lineLeftX = line.lineLeftX + shift,
                    hyphenX = if (line.endsWithHyphen) line.hyphenX + shift else 0f,
                )
            }
        }
        return line
    }

    // --------------------------------------------------- Run Materialization Helpers

    private fun appendBoxRuns(
        ctx: ParaContext,
        sliceStart: Int,
        sliceEnd: Int,
        startX: Float,
        baselineY: Float,
        out: MutableList<PositionedRun>,
        separateRuns: Boolean,
        wdth: Float = TertapHzEngine.DEFAULT_WDTH,
    ): Float {
        var x = startX
        var pos = sliceStart
        var rIdx = ctx.findRun(pos)
        val headingPrefix = ctx.headingPrefix
        while (pos < sliceEnd && rIdx < ctx.runStarts.size) {
            val segEnd = minOf(sliceEnd, ctx.runEnds[rIdx])
            val style = ctx.runStyles[rIdx]
            if (headingPrefix > pos && headingPrefix < segEnd) {
                val w1 = ctx.measureClean(pos, headingPrefix, wdth)
                out.add(
                    PositionedRun(pos, headingPrefix, ctx.docStart + pos, ctx.docStart + headingPrefix, style, ctx.fontSize, x, baselineY, w1, wdth = wdth),
                )
                x += w1
                val w2 = ctx.measureClean(headingPrefix, segEnd, wdth)
                out.add(
                    PositionedRun(headingPrefix, segEnd, ctx.docStart + headingPrefix, ctx.docStart + segEnd, style, ctx.fontSize, x, baselineY, w2, wdth = wdth),
                )
                x += w2
            } else {
                val w = ctx.measureClean(pos, segEnd, wdth)
                val last = out.lastOrNull()
                val canMerge = !separateRuns &&
                    last != null &&
                    last.style == style &&
                    last.wdth == wdth &&
                    last.endInParagraph == pos &&
                    last.widthPt > 0f &&
                    !(last.startInParagraph < headingPrefix && segEnd > headingPrefix)
                if (canMerge) {
                    val prevRun = last!!
                    out[out.size - 1] = prevRun.copy(
                        endInParagraph = segEnd,
                        docEnd = ctx.docStart + segEnd,
                        widthPt = prevRun.widthPt + w,
                    )
                } else {
                    out.add(
                        PositionedRun(
                            startInParagraph = pos,
                            endInParagraph = segEnd,
                            docStart = ctx.docStart + pos,
                            docEnd = ctx.docStart + segEnd,
                            style = style,
                            fontSizePt = ctx.fontSize,
                            xPt = x,
                            baselineYPt = baselineY,
                            widthPt = w,
                            wdth = wdth,
                        ),
                    )
                }
                x += w
            }
            pos = segEnd
            rIdx++
        }
        return x
    }

    private fun appendSpaceRun(
        ctx: ParaContext,
        start: Int,
        end: Int,
        x: Float,
        baselineY: Float,
        width: Float,
        out: MutableList<PositionedRun>,
        wdth: Float = TertapHzEngine.DEFAULT_WDTH,
    ) {
        val style = ctx.styleAt(start)
        out.add(
            PositionedRun(
                startInParagraph = start,
                endInParagraph = end,
                docStart = ctx.docStart + start,
                docEnd = ctx.docStart + end,
                style = style,
                fontSizePt = ctx.fontSize,
                xPt = x,
                baselineYPt = baselineY,
                widthPt = width,
                wdth = wdth,
            ),
        )
    }

    // --------------------------------------------------- UAX #14 & Turkish Punctuation Rules

    private fun isBreakableSpace(c: Char): Boolean = c == ' ' || c == '\t'

    /** Dialogue dash (`—`, `–`, or `-`) at paragraph start or preceded by sentence-ending punctuation / space. */
    private fun isDialogueDashToken(text: String, tok: RawToken, prevPrev: RawToken?): Boolean {
        if (tok.end - tok.start != 1) return false
        val c = text[tok.start]
        if (c == '—' || c == '–') return true
        if (c == '-') return prevPrev == null
        return false
    }

    /** Opening quote/bracket token that must never be stranded at the end of a line. */
    private fun isOpeningPunctToken(text: String, tok: RawToken): Boolean {
        for (i in tok.start until tok.end) {
            if (!isOpeningPunct(text[i])) return false
        }
        return tok.end > tok.start
    }

    /** Token starting with closing punctuation that must never drop to the beginning of a new line. */
    private fun startsWithClosingPunct(text: String, tok: RawToken): Boolean =
        tok.start < tok.end && isClosingPunct(text[tok.start])

    private fun isOpeningPunct(c: Char): Boolean =
        c == '“' || c == '"' || c == '(' || c == '[' || c == '{' || c == '«' || c == '‘' || c == '‹'

    private fun isClosingPunct(c: Char): Boolean =
        c == '.' || c == ',' || c == ';' || c == ':' || c == '!' || c == '?' ||
            c == '…' || c == '”' || c == ')' || c == ']' || c == '}' || c == '»' || c == '’' || c == '›'
}
