package com.tertap.core.editor

import com.tertap.core.document.RunStyle
import com.tertap.core.document.StyledParagraph

/**
 * Layer 4 live Turkish typesetting layout provider (`TertapLayoutEngine`):
 * combines [TurkishHyphenationEngine] (`hyph-tr` + TDK) with [KnuthPlassBreaker]
 * (3-pass Knuth–Plass optimal word spacing `0.78x – 1.20x`).
 *
 * Implements [TertapLayoutProvider] cleanly as a drop-in replacement for
 * [SimpleGreedyLayoutProvider], working identically in screen pixels (`px`) and
 * A5 print points (`pt`).
 *
 * Scope Lock (Layer 4 only):
 * - Keeps `PositionedRun.wdth = 100f` and `letterSpacingEm = 0f` fixed (Layer 5 untouched).
 * - Populates Layer 5 [VisualLine] hooks (`actualSpaceScale`, `adjustmentRatio`, `naturalWidth`,
 *   `targetWidth`, `spaceCount`, `needsMicroTypography`, `hasVirtualHyphen`) and exposes Layer 7's
 *   [looseness] hook.
 */
class KnuthPlassLayoutProvider : TertapLayoutProvider {

    /** Diagnostic metadata from the most recently laid-out paragraph. */
    var lastPassUsed: KnuthPlassBreaker.PassUsed = KnuthPlassBreaker.PassUsed.RAGGED
        private set

    var lastOptimalLineCount: Int = 0
        private set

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
    ): ParagraphLayout = layoutParagraph(
        paragraph = paragraph,
        paragraphIndex = paragraphIndex,
        docStart = docStart,
        topY = topY,
        config = config,
        measurer = measurer,
        format = format,
        hyphenator = hyphenator,
        hyphenationEnabled = hyphenationEnabled,
        looseness = 0,
    )

    /**
     * Full Layer 4 entry point with Layer 7 [looseness] hook (`0` = optimal line count,
     * `-1` / `+1` = tighten/loosen paragraph by one line when feasible within bounds).
     */
    fun layoutParagraph(
        paragraph: StyledParagraph,
        paragraphIndex: Int,
        docStart: Int,
        topY: Float,
        config: ViewportLayoutConfig,
        measurer: TextMeasurer,
        format: ParagraphFormat = ParagraphFormat.DEFAULT,
        hyphenator: WordHyphenator? = null,
        hyphenationEnabled: Boolean = true,
        looseness: Int = 0,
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

        if (text.isEmpty()) {
            lastPassUsed = KnuthPlassBreaker.PassUsed.RAGGED
            lastOptimalLineCount = 1
            val startX = leftMargin + indent
            val targetW = (contentWidth - indent).coerceAtLeast(1f)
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
                actualSpaceScale = 1.0f,
                adjustmentRatio = 0f,
                naturalWidth = 0f,
                targetWidth = targetW,
                spaceCount = 0,
                needsMicroTypography = false,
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
            lastPassUsed = KnuthPlassBreaker.PassUsed.RAGGED
            lastOptimalLineCount = 1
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
                actualSpaceScale = 1.0f,
                adjustmentRatio = 0f,
                naturalWidth = starsWidth,
                targetWidth = contentWidth,
                spaceCount = 0,
                needsMicroTypography = false,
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

        val result = KnuthPlassBreaker.breakParagraph(
            paragraph = paragraph,
            docStart = docStart,
            topY = topY,
            fontSize = fontSize,
            lineHeight = lineHeight,
            baselineOffset = baselineOffset,
            leftMargin = leftMargin,
            contentWidth = contentWidth,
            firstLineIndent = indent,
            align = format.align,
            monospaceMode = config.monospaceMode,
            measurer = measurer,
            hyphenator = hyphenator,
            hyphenationEnabled = hyphenationEnabled,
            looseness = looseness,
            microTypographyEnabled = config.microTypographyEnabled,
            opticalMarginEnabled = config.opticalMarginEnabled,
            paddingRight = config.paddingRight,
        )
        lastPassUsed = result.passUsed
        lastOptimalLineCount = result.optimalLineCount

        val lines = result.lines
        return ParagraphLayout(
            paragraphIndex = paragraphIndex,
            docStart = docStart,
            docEnd = docStart + text.length,
            topYPt = topY,
            heightPt = lines.size * lineHeight,
            lines = lines,
            paragraphSpacingAfterPt = config.paragraphSpacing,
            headingPrefixLength = headingPrefix,
        )
    }
}
