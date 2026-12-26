package com.tertap.core.editor

/**
 * Fixed A5 logical coordinate space (`419.5pt × 595.3pt`) shared across Layers 3–8.
 *
 * All dimensions are in typographic points (`pt`), completely independent of the
 * device's screen density, resolution, or Android's `fontScale` / `sp` setting.
 *
 * Book proportions tuned for Layer 7's A5 book layout:
 * - Page size: `419.5pt × 595.3pt` (148 mm × 210 mm)
 * - Body size: `10.2pt`, line height: `14.2pt`
 * - Content height: `595.3 - 60.0 - 66.7 = 468.6pt` → `468.6 / 14.2 = 33` lines/page
 * - Content width: `419.5 - 54.0 - 54.0 = 311.5pt` → ~58–63 characters/line in Roboto Serif
 */
data class A5PageMetrics(
    val pageWidthPt: Float = A5_WIDTH_PT,
    val pageHeightPt: Float = A5_HEIGHT_PT,
    val marginLeftPt: Float = 54.0f,
    val marginRightPt: Float = 54.0f,
    val marginTopPt: Float = 60.0f,
    val marginBottomPt: Float = 66.7f,
    val bodyFontSizePt: Float = 10.2f,
    val lineHeightPt: Float = 14.2f,
    val paragraphSpacingPt: Float = 5.0f,
    val h1FontSizePt: Float = 15.0f,
    val h1LineHeightPt: Float = 20.4f,
    val h2FontSizePt: Float = 12.6f,
    val h2LineHeightPt: Float = 17.2f,
    val h3FontSizePt: Float = 11.2f,
    val h3LineHeightPt: Float = 15.4f,
    val cursorWidthPt: Float = 1.2f,
    val composingUnderlineThicknessPt: Float = 0.7f,
    val composingUnderlineOffsetPt: Float = 2.0f,
) {
    init {
        require(pageWidthPt > 0f && pageHeightPt > 0f) { "Page dimensions must be positive" }
        require(contentWidthPt > 0f && contentHeightPt > 0f) { "Content area must be positive" }
        require(bodyFontSizePt > 0f && lineHeightPt > 0f) { "Font and line height must be positive" }
    }

    /** Printable text column width in logical `pt` (`311.5pt` by default). */
    val contentWidthPt: Float get() = pageWidthPt - marginLeftPt - marginRightPt

    /** Printable text column height in logical `pt` (`468.6pt` by default). */
    val contentHeightPt: Float get() = pageHeightPt - marginTopPt - marginBottomPt

    /** Target lines per A5 page (`33` by default). */
    val linesPerPage: Int get() = (contentHeightPt / lineHeightPt).toInt()

    /** Returns logical `pt` font size for heading level (0 = body, 1..3 = `#`..`###`). */
    fun fontSizeForHeading(level: Int): Float = when (level) {
        1 -> h1FontSizePt
        2 -> h2FontSizePt
        3 -> h3FontSizePt
        else -> bodyFontSizePt
    }

    /** Returns logical `pt` line height for heading level (0 = body, 1..3 = `#`..`###`). */
    fun lineHeightForHeading(level: Int): Float = when (level) {
        1 -> h1LineHeightPt
        2 -> h2LineHeightPt
        3 -> h3LineHeightPt
        else -> lineHeightPt
    }

    /**
     * Canvas scale factor mapping the fixed `419.5pt` A5 width onto [viewWidthPx].
     * Never multiplies by Android's `fontScale` or `scaledDensity`.
     */
    fun scaleForViewWidth(viewWidthPx: Int): Float =
        if (viewWidthPx <= 0) 1f else viewWidthPx.toFloat() / pageWidthPt

    fun pxToPt(px: Float, viewWidthPx: Int): Float = px / scaleForViewWidth(viewWidthPx)

    fun ptToPx(pt: Float, viewWidthPx: Int): Float = pt * scaleForViewWidth(viewWidthPx)

    fun screenToDocumentXPt(xPx: Float, viewWidthPx: Int): Float = pxToPt(xPx, viewWidthPx)

    fun screenToDocumentYPt(yPx: Float, viewWidthPx: Int, scrollYPt: Float): Float =
        pxToPt(yPx, viewWidthPx) + scrollYPt

    fun documentToScreenXPx(xPt: Float, viewWidthPx: Int): Float = ptToPx(xPt, viewWidthPx)

    fun documentToScreenYPx(yPt: Float, viewWidthPx: Int, scrollYPt: Float): Float =
        ptToPx(yPt - scrollYPt, viewWidthPx)

    fun viewportHeightPt(viewHeightPx: Int, viewWidthPx: Int): Float =
        if (viewHeightPx <= 0 || viewWidthPx <= 0) pageHeightPt else pxToPt(viewHeightPx.toFloat(), viewWidthPx)

    /** Converts this A5 print page specification into a [ViewportLayoutConfig] (in `pt`). */
    fun toLayoutConfig(): ViewportLayoutConfig = ViewportLayoutConfig(
        viewportWidth = pageWidthPt,
        paddingLeft = marginLeftPt,
        paddingRight = marginRightPt,
        paddingTop = marginTopPt,
        paddingBottom = marginBottomPt,
        firstLineIndent = 18.0f,
        bodyFontSize = bodyFontSizePt,
        lineHeight = lineHeightPt,
        paragraphSpacing = paragraphSpacingPt,
        h1FontSize = h1FontSizePt,
        h1LineHeight = h1LineHeightPt,
        h2FontSize = h2FontSizePt,
        h2LineHeight = h2LineHeightPt,
        h3FontSize = h3FontSizePt,
        h3LineHeight = h3LineHeightPt,
        cursorWidth = cursorWidthPt,
        composingUnderlineThickness = composingUnderlineThicknessPt,
        composingUnderlineOffset = composingUnderlineOffsetPt,
        logicalFontSizePt = bodyFontSizePt,
    )

    companion object {
        const val A5_WIDTH_PT: Float = 419.5f
        const val A5_HEIGHT_PT: Float = 595.3f

        @JvmField
        val DEFAULT = A5PageMetrics()
    }
}
