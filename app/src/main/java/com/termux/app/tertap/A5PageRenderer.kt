package com.termux.app.tertap

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.pdf.PdfDocument
import android.text.TextPaint
import com.tertap.core.document.RunStyle
import com.tertap.core.document.StyledParagraph
import com.tertap.core.editor.A5CoverPage
import com.tertap.core.editor.A5Page
import com.tertap.core.editor.A5PaginationResult
import com.tertap.core.editor.A5Paginator
import com.tertap.core.editor.A5PrintSpec
import com.tertap.core.editor.A5SourceParagraph
import com.tertap.core.editor.FontLineMetrics
import com.tertap.core.editor.KnuthPlassBreaker
import com.tertap.core.editor.ParagraphAlign
import com.tertap.core.editor.TextMeasurer
import com.tertap.core.editor.TurkishHyphenationEngine
import com.tertap.core.text.TurkishTextRules
import com.tertap.core.typography.FontMode
import com.tertap.core.typography.FontState
import com.tertap.core.typography.TertapTypography
import java.io.IOException
import java.io.OutputStream
import kotlin.math.roundToInt

/**
 * Immutable snapshot of an open [Book] taken on the UI thread before running
 * Layer 7 A5 pagination and PDF/PNG rendering on a background worker thread.
 */
data class A5BookExportSnapshot(
    val title: String,
    val author: String,
    val paragraphs: List<A5SourceParagraph>,
    val cursorCharOffset: Int,
    val hyphenationEnabled: Boolean,
    val microTypographyEnabled: Boolean,
)

/**
 * Print-dedicated [TextMeasurer] for Layer 7 A5 output (`10.5 pt` Roboto Serif, `GRAD 0`,
 * white paper `#FFFFFF`, dark ink `#111111`).
 *
 * Uses its own isolated [TertapFontManager] and [TextPaint] so background export threads never
 * share mutable [Paint] state with `TertapEditorView.onDraw` or clear the live dark-theme font pool.
 *
 * The exact same [TextPaint] flags (`ANTI_ALIAS_FLAG | SUBPIXEL_TEXT_FLAG | LINEAR_TEXT_FLAG`)
 * are used for both pagination measurement and PDF/PNG drawing, guaranteeing zero line overflow.
 */
internal class A5PrintTextMeasurer(
    private val fontManager: TertapFontManager,
) : TextMeasurer {

    private val paint: TextPaint = TextPaint(
        Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG or Paint.LINEAR_TEXT_FLAG,
    ).apply {
        hinting = Paint.HINTING_OFF
        textLocale = TurkishTextRules.TR_LOCALE
        color = INK_COLOR
        textScaleX = 1.0f
    }

    private val reusableMetrics = Paint.FontMetrics()
    private var lastStyle: RunStyle? = null
    private var lastSizePt: Float = -1f
    private var lastWdth: Float = -1f
    private var lastLetterSpacing: Float = Float.NaN
    private var lastColor: Int = 0

    fun paintFor(
        style: RunStyle,
        fontSizePt: Float,
        wdth: Float = TertapTypography.DEFAULT_WDTH,
        letterSpacingEm: Float = 0f,
        colorArgb: Int = INK_COLOR,
    ): TextPaint {
        if (lastStyle != style ||
            lastSizePt != fontSizePt ||
            lastWdth != wdth ||
            lastLetterSpacing != letterSpacingEm ||
            lastColor != colorArgb
        ) {
            val state = FontState(
                mode = FontMode.BOOK,
                sizeSp = fontSizePt,
                darkTheme = false,
                wdth = wdth,
            )
            paint.textSize = fontSizePt
            paint.letterSpacing = letterSpacingEm
            paint.color = colorArgb
            paint.textAlign = Paint.Align.LEFT
            fontManager.applyToPaint(paint, state, style, fontSizePt)
            lastStyle = style
            lastSizePt = fontSizePt
            lastWdth = wdth
            lastLetterSpacing = letterSpacingEm
            lastColor = colorArgb
        }
        return paint
    }

    override fun measureText(
        text: CharSequence,
        start: Int,
        end: Int,
        style: RunStyle,
        fontSizePt: Float,
        wdth: Float,
        letterSpacingEm: Float,
    ): Float {
        if (start >= end) return 0f
        return paintFor(style, fontSizePt, wdth, letterSpacingEm).measureText(text, start, end)
    }

    override fun lineMetrics(style: RunStyle, fontSizePt: Float): FontLineMetrics {
        val p = paintFor(style, fontSizePt)
        p.getFontMetrics(reusableMetrics)
        val ascent = (-reusableMetrics.ascent).coerceAtLeast(fontSizePt * 0.7f)
        val descent = reusableMetrics.descent.coerceAtLeast(fontSizePt * 0.15f)
        return FontLineMetrics(ascentPt = ascent, descentPt = descent)
    }

    companion object {
        const val INK_COLOR: Int = 0xFF111111.toInt()
        const val MUTED_INK_COLOR: Int = 0xFF333333.toInt()
        const val RULE_COLOR: Int = 0xFF888888.toInt()
    }
}

/**
 * Shared print-ready Layer 7 A5 renderer for both vector [PdfDocument] and 300 DPI PNG
 * (`1748 × 2480 px`) outputs.
 *
 * Draws on crisp white paper (`#FFFFFF`) in dark ink (`#111111`), positioning every word/run
 * directly from [A5Paginator]'s Knuth–Plass / Layer 5 `wdth` / Layer 6 optical-margin coordinates.
 */
class A5PageRenderer(context: Context) {
    private val fontManager: TertapFontManager = TertapFontManager(context.applicationContext)
    internal val measurer: A5PrintTextMeasurer = A5PrintTextMeasurer(fontManager)

    private val rulePaint: Paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = A5PrintTextMeasurer.RULE_COLOR
        strokeWidth = 0.6f
        style = Paint.Style.STROKE
    }

    /** Paginates [snapshot] using the exact same print [TextMeasurer] used for drawing. */
    @JvmOverloads
    fun paginate(
        snapshot: A5BookExportSnapshot,
        spec: A5PrintSpec = A5PrintSpec.DEFAULT,
    ): A5PaginationResult = A5Paginator.paginate(
        paragraphs = snapshot.paragraphs,
        measurer = measurer,
        title = snapshot.title,
        author = snapshot.author,
        spec = spec,
        hyphenator = TurkishHyphenationEngine.defaultEngine(),
        hyphenationEnabled = snapshot.hyphenationEnabled,
        microTypographyEnabled = snapshot.microTypographyEnabled && fontManager.supportsVariableWidth(),
        opticalMarginEnabled = true,
    )

    /** Draws the minimalist cover/title page (`#FFFFFF` paper, no page number). */
    fun drawCoverPage(canvas: Canvas, cover: A5CoverPage, spec: A5PrintSpec = A5PrintSpec.DEFAULT) {
        canvas.drawColor(Color.WHITE)
        val centerX = cover.widthPt * 0.5f
        val contentWidth = spec.contentWidthPt
        val leftMargin = (cover.widthPt - contentWidth) * 0.5f

        val titleSize = 21f
        val titleLineHeight = 28f
        val titleFm = measurer.lineMetrics(RunStyle.BOLD, titleSize)
        val titleBaselineOffset = ((titleLineHeight - titleFm.heightPt).coerceAtLeast(0f) * 0.5f) + titleFm.ascentPt
        val titlePara = StyledParagraph.plain(cover.title)
        val titleLines = KnuthPlassBreaker.breakParagraph(
            paragraph = titlePara,
            docStart = 0,
            topY = 198f,
            fontSize = titleSize,
            lineHeight = titleLineHeight,
            baselineOffset = titleBaselineOffset,
            leftMargin = leftMargin,
            contentWidth = contentWidth,
            firstLineIndent = 0f,
            align = ParagraphAlign.CENTER,
            monospaceMode = false,
            measurer = measurer,
            hyphenator = null,
            hyphenationEnabled = false,
            looseness = 0,
            microTypographyEnabled = false,
            opticalMarginEnabled = false,
            paddingRight = leftMargin,
        ).lines

        val titlePaint = measurer.paintFor(RunStyle.BOLD, titleSize, colorArgb = A5PrintTextMeasurer.INK_COLOR)
        var lastBottomY = 226f
        for (line in titleLines) {
            for (run in line.runs) {
                if (run.widthPt <= 0f) continue
                canvas.drawText(
                    cover.title,
                    run.startInParagraph,
                    run.endInParagraph,
                    run.xPt,
                    run.baselineYPt,
                    titlePaint,
                )
            }
            lastBottomY = line.bottomYPt
        }

        val ruleY = lastBottomY + 18f
        canvas.drawLine(centerX - 24f, ruleY, centerX + 24f, ruleY, rulePaint)

        if (cover.author.isNotEmpty()) {
            val authorSize = 11.5f
            val authorPaint = measurer.paintFor(
                RunStyle.ITALIC,
                authorSize,
                colorArgb = A5PrintTextMeasurer.MUTED_INK_COLOR,
            )
            val authorW = authorPaint.measureText(cover.author)
            val authorX = (cover.widthPt - authorW) * 0.5f
            canvas.drawText(cover.author, authorX, ruleY + 26f, authorPaint)
        }
    }

    /** Draws one paginated A5 body page on `#FFFFFF` paper with centered footer page number. */
    fun drawBodyPage(canvas: Canvas, page: A5Page, spec: A5PrintSpec = A5PrintSpec.DEFAULT) {
        canvas.drawColor(Color.WHITE)

        for (placed in page.lines) {
            val line = placed.visualLine
            if (line.isDivider) {
                val divPaint = measurer.paintFor(
                    style = RunStyle.NORMAL,
                    fontSizePt = spec.bodyFontSizePt,
                    colorArgb = A5PrintTextMeasurer.INK_COLOR,
                )
                canvas.drawText(DIVIDER_DISPLAY, 0, DIVIDER_DISPLAY.length, line.lineLeftX, line.baselineYPt, divPaint)
                continue
            }

            val paraText = placed.paragraphText
            for (run in line.runs) {
                if (run.widthPt <= 0f) continue
                val runPaint = measurer.paintFor(
                    style = run.style,
                    fontSizePt = run.fontSizePt,
                    wdth = run.wdth,
                    letterSpacingEm = run.letterSpacingEm,
                    colorArgb = A5PrintTextMeasurer.INK_COLOR,
                )
                canvas.drawText(
                    paraText,
                    run.startInParagraph,
                    run.endInParagraph,
                    run.xPt,
                    run.baselineYPt,
                    runPaint,
                )
            }

            if (line.endsWithHyphen) {
                val hPaint = measurer.paintFor(
                    style = line.hyphenStyle,
                    fontSizePt = line.hyphenFontSize,
                    wdth = line.lineWdth,
                    colorArgb = A5PrintTextMeasurer.INK_COLOR,
                )
                canvas.drawText(VIRTUAL_HYPHEN, 0, 1, line.hyphenX, line.baselineYPt, hPaint)
            }
        }

        // Centered plain page number in the 62 pt bottom margin (e.g., y = 567 pt).
        val pageLabel = page.pageNumber.toString()
        val footerPaint = measurer.paintFor(
            style = RunStyle.NORMAL,
            fontSizePt = spec.footerFontSizePt,
            colorArgb = A5PrintTextMeasurer.MUTED_INK_COLOR,
        )
        val labelWidth = footerPaint.measureText(pageLabel)
        val footerX = (page.widthPt - labelWidth) * 0.5f
        canvas.drawText(pageLabel, footerX, spec.footerBaselineYPt, footerPaint)
    }

    /** Renders the complete book as vector text into a multi-page A5 [PdfDocument]. */
    @Throws(IOException::class)
    fun renderPdf(result: A5PaginationResult, outputStream: OutputStream) {
        val override = pdfWriterOverrideForTest
        if (override != null) {
            override.write(result, outputStream, this)
            return
        }
        writeWithAndroidPdfDocument(result, outputStream)
    }

    @Throws(IOException::class)
    private fun writeWithAndroidPdfDocument(result: A5PaginationResult, outputStream: OutputStream) {
        val spec = result.spec
        val pageW = spec.pageWidthPt.roundToInt()
        val pageH = spec.pageHeightPt.roundToInt()
        val pdf = PdfDocument()
        try {
            var pdfPageNumber = 1
            result.coverPage?.let { cover ->
                val info = PdfDocument.PageInfo.Builder(pageW, pageH, pdfPageNumber++).create()
                val pdfPage = pdf.startPage(info)
                try {
                    drawCoverPage(pdfPage.canvas, cover, spec)
                } finally {
                    pdf.finishPage(pdfPage)
                }
            }
            for (bodyPage in result.pages) {
                val info = PdfDocument.PageInfo.Builder(pageW, pageH, pdfPageNumber++).create()
                val pdfPage = pdf.startPage(info)
                try {
                    drawBodyPage(pdfPage.canvas, bodyPage, spec)
                } finally {
                    pdf.finishPage(pdfPage)
                }
            }
            pdf.writeTo(outputStream)
            outputStream.flush()
        } finally {
            pdf.close()
        }
    }

    /**
     * Renders a single A5 body [page] as a 300 DPI PNG (`1748 × 2480 px`, `ARGB_8888`, `#FFFFFF`)
     * using uniform scaling centered on the bitmap and guarantees `Bitmap.recycle()` in `finally`.
     */
    @Throws(IOException::class)
    @JvmOverloads
    fun renderPng(
        page: A5Page,
        spec: A5PrintSpec = A5PrintSpec.DEFAULT,
        outputStream: OutputStream,
    ) {
        val outW = A5PrintSpec.PNG_300DPI_WIDTH_PX
        val outH = A5PrintSpec.PNG_300DPI_HEIGHT_PX
        val bitmap = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
        try {
            val canvas = Canvas(bitmap)
            canvas.drawColor(Color.WHITE)
            val scale = minOf(outW.toFloat() / spec.pageWidthPt, outH.toFloat() / spec.pageHeightPt)
            val offsetX = (outW - spec.pageWidthPt * scale) * 0.5f
            val offsetY = (outH - spec.pageHeightPt * scale) * 0.5f
            canvas.save()
            canvas.translate(offsetX, offsetY)
            canvas.scale(scale, scale)
            drawBodyPage(canvas, page, spec)
            canvas.restore()
            if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, outputStream)) {
                throw IOException("PNG sıkıştırma başarısız")
            }
            outputStream.flush()
        } finally {
            bitmap.recycle()
        }
    }

    fun interface PdfWriter {
        @Throws(java.io.IOException::class)
        fun write(
            result: A5PaginationResult,
            outputStream: OutputStream,
            renderer: A5PageRenderer,
        )
    }

    companion object {
        private const val DIVIDER_DISPLAY = "* * *"
        private const val VIRTUAL_HYPHEN = "-"

        @Volatile
        private var pdfWriterOverrideForTest: PdfWriter? = null

        /** Test-only hook for Robolectric environments where native Skia `PdfDocument` is unavailable. */
        @JvmStatic
        fun setPdfWriterForTest(writer: PdfWriter?) {
            pdfWriterOverrideForTest = writer
        }
    }
}
