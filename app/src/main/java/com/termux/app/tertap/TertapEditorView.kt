package com.termux.app.tertap

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.os.Parcel
import android.os.Parcelable
import android.util.AttributeSet
import android.view.GestureDetector
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputMethodManager
import android.widget.OverScroller
import com.tertap.core.document.TertapDocument
import com.tertap.core.editor.A5PageMetrics
import com.tertap.core.editor.CursorGeometry
import com.tertap.core.editor.EditorStateSnapshot
import com.tertap.core.editor.ImeHostCallbacks
import com.tertap.core.editor.KnuthPlassLayoutProvider
import com.tertap.core.editor.ParagraphFormat
import com.tertap.core.editor.PinchZoomAccumulator
import com.tertap.core.editor.TertapDocumentLayout
import com.tertap.core.editor.TertapImeController
import com.tertap.core.editor.TertapLayoutProvider
import com.tertap.core.editor.TextMeasurer
import com.tertap.core.editor.TurkishHyphenationEngine
import com.tertap.core.editor.ViewportLayoutConfig
import com.tertap.core.editor.ViewportVisibilityMath
import com.tertap.core.editor.WordHyphenator
import com.tertap.core.typography.FontMode
import com.tertap.core.typography.FontState
import com.tertap.core.typography.TertapTypography

/**
 * Custom `android.view.View` live writing canvas (Layers 3 & 4):
 *
 * - Termux-spacious live writing layout operating in a single consistent coordinate unit (`px`),
 *   completely independent of Android's system `fontScale` / `sp` setting.
 *   (`A5PageMetrics` stays preserved in `:tertap-core` for future Layer 7 print/PDF export.)
 * - Layer 4 [KnuthPlassLayoutProvider] + [TurkishHyphenationEngine] (`hyph-tr` + TDK) for
 *   optimal 3-pass Knuth–Plass word spacing (`0.78x–1.20x` in `font kitap`, `1.0x` in `font terminal`)
 *   with virtual-only trailing hyphens (never mutating [TertapDocument]).
 * - Termux-style two-finger pinch-to-zoom (`ScaleGestureDetector` + hysteresis accumulator)
 *   that changes actual font size (`10pt..32pt`) and performs live text reflow.
 * - Single-unit `px` `scrollY` strictly clamped to `0f..maxScrollY` (always `0f` on short text),
 *   with overlap-only IME viewport calculation so `adjustResize` NEVER double-subtracts the keyboard.
 * - Print-quality `Paint` (`ANTI_ALIAS_FLAG`, `SUBPIXEL_TEXT_FLAG`, `HINTING_OFF`), zero-allocation
 *   `onDraw(Canvas)`, `O(log N)` binary-search viewport culling, Samsung Keyboard [TertapInputConnection],
 *   leak-free ~530ms blinking cursor, and `onSaveInstanceState`/`onRestoreInstanceState`.
 */
class TertapEditorView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : View(context, attrs, defStyleAttr), ImeHostCallbacks {

    interface Listener {
        fun onDocumentEdited(document: TertapDocument, cursorOffset: Int, committed: Boolean)
        fun onCursorOrScrollChanged(cursorOffset: Int, scrollYPx: Float)
        fun onFontSizeChanged(newFontSizePt: Float)
    }

    val fontManager: TertapFontManager = TertapFontManager(context)
    private val displayDensity: Float = context.resources.displayMetrics.density.coerceAtLeast(1f)

    /** Logical font size in `pt` (`10pt..32pt`, default `15pt`), independent of system `fontScale`. */
    var fontSizePt: Float = ViewportLayoutConfig.DEFAULT_FONT_SIZE_PT
        private set

    /** Layer 5 user preference (`Harf esnekliği`, default ON). Active only in `BOOK` mode on API 26+. */
    var microTypographyEnabled: Boolean = true
        private set

    private fun effectiveMicroTypography(mode: FontMode): Boolean =
        microTypographyEnabled && mode == FontMode.BOOK && fontManager.supportsVariableWidth()

    /** Single-unit (`px`) live screen layout configuration. */
    var layoutConfig: ViewportLayoutConfig = ViewportLayoutConfig.forScreen(
        viewWidthPx = 0,
        density = displayDensity,
        fontSizePt = fontSizePt,
        monospaceMode = FontMode.DEFAULT == FontMode.TERMINAL,
        microTypographyEnabled = effectiveMicroTypography(FontMode.DEFAULT),
    )
        private set

    /** Preserved A5 print metrics reference for Layer 7 export interoperability. */
    val pageMetrics: A5PageMetrics = A5PageMetrics.DEFAULT

    val textMeasurer: AndroidTextMeasurer = AndroidTextMeasurer(fontManager, FontState(), layoutConfig)
    internal var activeMeasurer: TextMeasurer = textMeasurer
    val documentLayout: TertapDocumentLayout = TertapDocumentLayout(layoutConfig, KnuthPlassLayoutProvider())
    val imeController: TertapImeController = TertapImeController(TertapDocument(), this)

    private var customExecutorForTest: java.util.concurrent.Executor? = null
    private var customMainPosterForTest: ((Runnable) -> Unit)? = null
    private var backgroundParagraphThreshold: Int = BackgroundTypesetPipeline.DEFAULT_BACKGROUND_PARAGRAPH_THRESHOLD
    private var backgroundCharThreshold: Int = BackgroundTypesetPipeline.DEFAULT_BACKGROUND_CHAR_THRESHOLD

    /** Layer 6 background typesetting pipeline (fast-path on UI for single-para edits, worker for heavy relayouts). */
    var typesetPipeline: BackgroundTypesetPipeline = createDefaultPipeline()
        private set

    var listener: Listener? = null

    /** Vertical scroll position in `px`, strictly clamped to `0f..maxScrollYPx()`. */
    var scrollYPx: Float = 0f
        private set

    /** Alias kept for session/state callers (holds single-unit `scrollYPx` on live screen). */
    val scrollYPt: Float get() = scrollYPx

    private var imeBottomInsetPx: Int = 0
    private var imeWindowHeightPx: Int = 0
    private var cursorVisible: Boolean = true
    private var desiredVerticalXPx: Float = -1f
    private var pendingRestoredState: EditorStateSnapshot? = null

    // Pinch-to-zoom state: suppresses single-finger tap/scroll/fling until ALL fingers lift!
    private val pinchAccumulator = PinchZoomAccumulator()
    private var isPinching: Boolean = false

    // Pre-allocated drawing tools & scratch structs so onDraw allocates ZERO objects.
    private val cursorGeom = CursorGeometry()
    private val windowLocation = IntArray(2)
    private val cursorPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = TertapTypography.TERMINAL_TEXT_COLOR_ARGB
        style = Paint.Style.FILL
    }
    private val composingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xAAFFFFFF.toInt()
        style = Paint.Style.STROKE
        strokeWidth = layoutConfig.composingUnderlineThickness
    }

    private val scroller = OverScroller(context)

    private val scaleGestureDetector = ScaleGestureDetector(
        context,
        object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScaleBegin(detector: ScaleGestureDetector): Boolean {
                isPinching = true
                pinchAccumulator.reset()
                if (!scroller.isFinished) scroller.abortAnimation()
                parent?.requestDisallowInterceptTouchEvent(true)
                return true
            }

            override fun onScale(detector: ScaleGestureDetector): Boolean {
                val stepped = pinchAccumulator.onScale(detector.scaleFactor, fontSizePt)
                if (stepped != null) {
                    applyLiveFontSize(stepped, anchorYPx = detector.focusY, notifyListener = true)
                }
                return true
            }

            override fun onScaleEnd(detector: ScaleGestureDetector) {
                pinchAccumulator.reset()
            }
        },
    ).apply {
        isQuickScaleEnabled = false
    }

    private val gestureDetector = GestureDetector(
        context,
        object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent): Boolean {
                if (!scroller.isFinished) scroller.abortAnimation()
                return true
            }

            override fun onSingleTapUp(e: MotionEvent): Boolean {
                if (isPinching) return true
                handleTap(e.x, e.y)
                return true
            }

            override fun onScroll(
                e1: MotionEvent?,
                e2: MotionEvent,
                distanceX: Float,
                distanceY: Float,
            ): Boolean {
                if (isPinching || e2.pointerCount >= 2) return true
                setScrollYPx(scrollYPx + distanceY)
                return true
            }

            override fun onFling(
                e1: MotionEvent?,
                e2: MotionEvent,
                velocityX: Float,
                velocityY: Float,
            ): Boolean {
                if (isPinching || e2.pointerCount >= 2) return true
                val maxPx = Math.round(maxScrollYPx())
                if (maxPx <= 0) return true
                scroller.fling(0, Math.round(scrollYPx), 0, Math.round(-velocityY), 0, 0, 0, maxPx)
                postInvalidateOnAnimation()
                return true
            }
        },
    )

    private val blinkRunnable = object : Runnable {
        override fun run() {
            if (!isFocused || imeController.readOnly) {
                cursorVisible = false
                invalidate()
                return
            }
            cursorVisible = !cursorVisible
            invalidate()
            postDelayed(this, CURSOR_BLINK_MS)
        }
    }

    init {
        isFocusable = true
        isFocusableInTouchMode = true
        isClickable = true
        setBackgroundColor(TertapTypography.AMOLED_BACKGROUND_ARGB)
        documentLayout.hyphenator = loadTurkishHyphenator(context)
        documentLayout.hyphenationEnabled = true
        documentLayout.rebuildAll(imeController.document, activeMeasurer)
    }

    // -------------------------------------------------------- public API

    val document: TertapDocument get() = imeController.document
    val cursorOffset: Int get() = imeController.cursorOffset
    val fontState: FontState get() = textMeasurer.fontState
    val hyphenationEnabled: Boolean get() = documentLayout.hyphenationEnabled

    var readOnly: Boolean
        get() = imeController.readOnly
        set(value) {
            imeController.readOnly = value
            if (value) stopCursorBlink()
            invalidate()
        }

    fun setLayoutProvider(provider: TertapLayoutProvider) {
        documentLayout.layoutProvider = provider
        documentLayout.paragraphCache.clear()
        rebuildLayoutForCurrentDocument(preserveScroll = true)
    }

    fun setTextMeasurerForTest(measurer: TextMeasurer) {
        activeMeasurer = measurer
        documentLayout.paragraphCache.clear()
        recreatePipeline()
        typesetPipeline.bumpRevision()
        documentLayout.fontSignature = fontSignatureFor(fontState)
        documentLayout.rebuildAll(document, activeMeasurer)
        clampScroll()
        invalidate()
    }

    /** Injects a deterministic [Executor] and thresholds for Layer 6 pipeline unit tests. */
    @JvmOverloads
    fun setBackgroundTypesetExecutorForTest(
        executor: java.util.concurrent.Executor,
        mainThreadPoster: ((Runnable) -> Unit)? = null,
        paragraphThreshold: Int = 1,
        charThreshold: Int = 1,
    ) {
        customExecutorForTest = executor
        customMainPosterForTest = mainThreadPoster
        backgroundParagraphThreshold = paragraphThreshold
        backgroundCharThreshold = charThreshold
        recreatePipeline()
    }

    fun setHyphenator(hyphenator: WordHyphenator?) {
        documentLayout.hyphenator = hyphenator
        documentLayout.paragraphCache.clear()
        rebuildLayoutForCurrentDocument(preserveScroll = true)
    }

    fun setHyphenationEnabled(enabled: Boolean) {
        if (enabled && documentLayout.hyphenator == null) {
            documentLayout.hyphenator = loadTurkishHyphenator(context)
        }
        val changed = documentLayout.hyphenationEnabled != enabled
        documentLayout.hyphenationEnabled = enabled
        if (changed) {
            textMeasurer.clearCaches()
            documentLayout.paragraphCache.clear()
            rebuildLayoutForCurrentDocument(preserveScroll = true)
        }
    }

    /** Updates Layer 5 `Harf esnekliği` setting, clears pooled font caches, and immediately relayouts. */
    fun setMicroTypographyEnabled(enabled: Boolean) {
        val nextEffective = enabled && fontState.mode == FontMode.BOOK && fontManager.supportsVariableWidth()
        val changed = microTypographyEnabled != enabled || layoutConfig.microTypographyEnabled != nextEffective
        microTypographyEnabled = enabled
        if (!changed) return
        textMeasurer.clearCaches()
        documentLayout.paragraphCache.clear()
        layoutConfig = ViewportLayoutConfig.forScreen(
            viewWidthPx = width,
            density = displayDensity,
            fontSizePt = fontSizePt,
            monospaceMode = fontState.mode == FontMode.TERMINAL,
            microTypographyEnabled = nextEffective,
            opticalMarginEnabled = fontState.mode == FontMode.BOOK,
        )
        documentLayout.config = layoutConfig
        textMeasurer.updateConfiguration(fontState.copy(sizeSp = fontSizePt), layoutConfig)
        rebuildLayoutForCurrentDocument(preserveScroll = true)
    }

    fun setParagraphFormats(formats: List<ParagraphFormat>) {
        documentLayout.setParagraphFormats(formats)
        typesetPipeline.bumpRevision()
        documentLayout.fontSignature = fontSignatureFor(fontState)
        documentLayout.syncWithDocument(document, activeMeasurer)
        clampScroll()
        invalidate()
    }

    /** Updates font mode (`kitap`/`terminal`) and/or font size (`10pt..32pt`), reflowing live. */
    fun setFontState(newState: FontState) {
        val targetPt = newState.sizeSp.coerceIn(
            ViewportLayoutConfig.MIN_FONT_SIZE_PT,
            ViewportLayoutConfig.MAX_FONT_SIZE_PT,
        )
        val sizeChanged = targetPt != fontSizePt
        val cursorWasVisible = isFocused && width > 0 && height > 0 && documentLayout.paragraphCount > 0 && run {
            documentLayout.computeCursorGeometry(document, cursorOffset, activeMeasurer, cursorGeom)
            cursorGeom.bottomYPt >= scrollYPx && cursorGeom.topYPt <= scrollYPx + visibleViewportHeightPx()
        }
        fontSizePt = targetPt
        layoutConfig = ViewportLayoutConfig.forScreen(
            viewWidthPx = width,
            density = displayDensity,
            fontSizePt = fontSizePt,
            monospaceMode = newState.mode == FontMode.TERMINAL,
            microTypographyEnabled = effectiveMicroTypography(newState.mode),
            opticalMarginEnabled = newState.mode == FontMode.BOOK,
        )
        composingPaint.strokeWidth = layoutConfig.composingUnderlineThickness
        documentLayout.config = layoutConfig
        documentLayout.fontSignature = fontSignatureFor(newState)
        textMeasurer.updateConfiguration(newState.copy(sizeSp = fontSizePt), layoutConfig)
        cursorPaint.color = newState.textColor(heading = false)
        rebuildLayoutForCurrentDocument(preserveScroll = true, ensureCursorOnDone = sizeChanged && cursorWasVisible)
    }

    /** Live pinch/command font-size change that reflows text while keeping the reading anchor stable. */
    fun applyLiveFontSize(newSizePt: Float, anchorYPx: Float = -1f, notifyListener: Boolean = false) {
        val clampedPt = newSizePt.coerceIn(
            ViewportLayoutConfig.MIN_FONT_SIZE_PT,
            ViewportLayoutConfig.MAX_FONT_SIZE_PT,
        )
        if (clampedPt == fontSizePt) return

        // Anchor either the pinch focus point or the active caret so reading position doesn't jump.
        val anchorOffset: Int
        val anchorScreenY: Float
        if (width > 0 && height > 0 && documentLayout.paragraphCount > 0) {
            if (anchorYPx >= 0f) {
                anchorOffset = documentLayout.hitTest(document, layoutConfig.paddingLeft, scrollYPx + anchorYPx, activeMeasurer)
                anchorScreenY = anchorYPx
            } else {
                documentLayout.computeCursorGeometry(document, cursorOffset, activeMeasurer, cursorGeom)
                anchorOffset = cursorOffset
                anchorScreenY = cursorGeom.topYPt - scrollYPx
            }
        } else {
            anchorOffset = cursorOffset
            anchorScreenY = 0f
        }

        fontSizePt = clampedPt
        layoutConfig = ViewportLayoutConfig.forScreen(
            viewWidthPx = width,
            density = displayDensity,
            fontSizePt = fontSizePt,
            monospaceMode = fontState.mode == FontMode.TERMINAL,
            microTypographyEnabled = effectiveMicroTypography(fontState.mode),
            opticalMarginEnabled = fontState.mode == FontMode.BOOK,
        )
        composingPaint.strokeWidth = layoutConfig.composingUnderlineThickness
        documentLayout.config = layoutConfig
        documentLayout.fontSignature = fontSignatureFor(fontState)
        textMeasurer.updateConfiguration(fontState.copy(sizeSp = fontSizePt), layoutConfig)

        val applyAnchor = {
            if (width > 0 && height > 0 && documentLayout.paragraphCount > 0) {
                documentLayout.computeCursorGeometry(document, anchorOffset, activeMeasurer, cursorGeom)
                scrollYPx = (cursorGeom.topYPt - anchorScreenY).coerceIn(0f, maxScrollYPx())
            } else {
                clampScroll()
            }
            invalidate()
        }

        if (shouldRunInBackground(document)) {
            submitBackgroundTypeset(document, onAppliedExtra = applyAnchor)
        } else {
            typesetPipeline.bumpRevision()
            documentLayout.rebuildAll(document, activeMeasurer)
            applyAnchor()
        }
        if (notifyListener) {
            listener?.onFontSizeChanged(fontSizePt)
        }
    }

    /**
     * Records the window's bottom IME inset. [visibleViewportHeightPx] subtracts ONLY the
     * overlap (if any) between this view's window bottom and the IME top, preventing the
     * double-subtraction bug when `adjustResize` or root padding already resized this view.
     */
    @JvmOverloads
    fun setImeBottomInsetPx(insetPx: Int, windowHeightPx: Int = 0) {
        val safeInset = insetPx.coerceAtLeast(0)
        val safeWinH = windowHeightPx.coerceAtLeast(0)
        if (imeBottomInsetPx != safeInset || imeWindowHeightPx != safeWinH) {
            imeBottomInsetPx = safeInset
            imeWindowHeightPx = safeWinH
            clampScroll()
            if (isFocused) ensureCursorVisible()
        }
    }

    /** Binds a [TertapDocument] and restores optional cursor + scroll offset (`px`). */
    @JvmOverloads
    fun bindDocument(
        newDocument: TertapDocument,
        initialCursorOffset: Int = 0,
        initialScrollYPx: Float = 0f,
        formats: List<ParagraphFormat> = emptyList(),
    ) {
        if (!scroller.isFinished) scroller.abortAnimation()
        documentLayout.setParagraphFormats(formats)
        documentLayout.fontSignature = fontSignatureFor(fontState)
        imeController.bindDocument(newDocument, initialCursorOffset)

        val snapshot = pendingRestoredState ?: EditorStateSnapshot(initialCursorOffset, initialScrollYPx)
        pendingRestoredState = null

        if (shouldRunInBackground(newDocument)) {
            // Preserve target scrollY until background typesetting finishes; never jump to 0.
            scrollYPx = if (snapshot.scrollYPt.isFinite()) snapshot.scrollYPt.coerceAtLeast(0f) else 0f
            desiredVerticalXPx = -1f
            submitBackgroundTypeset(newDocument) {
                val clamped = imeController.restoreState(
                    EditorStateSnapshot(imeController.cursorOffset, scrollYPx),
                    maxScrollYPx(),
                )
                scrollYPx = clamped.scrollYPt.coerceIn(0f, maxScrollYPx())
                resetCursorBlink()
                invalidate()
            }
            resetCursorBlink()
            invalidate()
        } else {
            typesetPipeline.bumpRevision()
            documentLayout.rebuildAll(newDocument, activeMeasurer)
            val clamped = imeController.restoreState(snapshot, maxScrollYPx())
            scrollYPx = clamped.scrollYPt.coerceIn(0f, maxScrollYPx())
            desiredVerticalXPx = -1f
            resetCursorBlink()
            invalidate()
        }
    }

    /** Explicitly schedules a background typesetting pass for the current document (preserving scrollY). */
    fun requestBackgroundTypeset(): Long =
        submitBackgroundTypeset(document)

    private fun shouldRunInBackground(doc: TertapDocument): Boolean =
        !typesetPipeline.isShutDown &&
            (doc.paragraphCount > backgroundParagraphThreshold || doc.length > backgroundCharThreshold)

    private fun rebuildLayoutForCurrentDocument(
        preserveScroll: Boolean,
        ensureCursorOnDone: Boolean = false,
    ) {
        documentLayout.fontSignature = fontSignatureFor(fontState)
        if (shouldRunInBackground(document)) {
            val savedScroll = scrollYPx
            submitBackgroundTypeset(document) {
                if (preserveScroll) {
                    scrollYPx = savedScroll.coerceIn(0f, maxScrollYPx())
                } else {
                    clampScroll()
                }
                if (ensureCursorOnDone) ensureCursorVisible()
                invalidate()
            }
        } else {
            typesetPipeline.bumpRevision()
            documentLayout.rebuildAll(document, activeMeasurer)
            clampScroll()
            if (ensureCursorOnDone) ensureCursorVisible()
            invalidate()
        }
    }

    private fun submitBackgroundTypeset(
        doc: TertapDocument,
        onAppliedExtra: (() -> Unit)? = null,
    ): Long {
        val paraCount = doc.paragraphCount
        val paraSnapshot = ArrayList<com.tertap.core.document.StyledParagraph>(paraCount)
        for (i in 0 until paraCount) {
            paraSnapshot.add(doc.paragraph(i))
        }
        val formatSnapshot = documentLayout.snapshotFormats(paraCount)
        val configSnapshot = layoutConfig
        val fontSnapshot = fontState.copy(sizeSp = fontSizePt)
        val sig = fontSignatureFor(fontSnapshot)
        return typesetPipeline.submit(
            paragraphs = paraSnapshot,
            formats = formatSnapshot,
            config = configSnapshot,
            fontState = fontSnapshot,
            hyphenationEnabled = documentLayout.hyphenationEnabled,
            hyphenator = documentLayout.hyphenator,
            fontSignature = sig,
            providerTemplate = documentLayout.layoutProvider,
        ) { result ->
            // Final UI-thread guard: ensure view hasn't switched documents or been detached.
            if (typesetPipeline.isShutDown) return@submit
            documentLayout.config = result.config
            documentLayout.applyPrecomputedLayout(result.paragraphs, result.formats, result.layouts)
            clampScroll()
            onAppliedExtra?.invoke()
            invalidate()
        }
    }

    private fun fontSignatureFor(state: FontState): String =
        "${state.mode.id}:${state.darkTheme}"

    private fun createDefaultPipeline(): BackgroundTypesetPipeline {
        val poster: (Runnable) -> Unit = customMainPosterForTest ?: { r -> post(r) }
        val customMeasurerFactory: ((FontState, ViewportLayoutConfig) -> TextMeasurer)? =
            if (activeMeasurer !== textMeasurer) { _, _ -> activeMeasurer } else null
        return BackgroundTypesetPipeline(
            fontManager = fontManager,
            paragraphCache = documentLayout.paragraphCache,
            mainThreadPoster = poster,
            externalExecutor = customExecutorForTest,
            workerMeasurerFactory = customMeasurerFactory,
        )
    }

    private fun recreatePipeline() {
        typesetPipeline.shutdown()
        typesetPipeline = createDefaultPipeline()
    }

    fun setScrollYPx(valuePx: Float) {
        val safe = if (valuePx.isFinite()) valuePx.coerceIn(0f, maxScrollYPx()) else 0f
        if (safe != scrollYPx) {
            scrollYPx = safe
            listener?.onCursorOrScrollChanged(cursorOffset, scrollYPx)
            invalidate()
        }
    }

    /** Compatibility alias for callers using `setScrollYPt` (now single-unit `px` on screen). */
    fun setScrollYPt(value: Float) = setScrollYPx(value)

    /**
     * Actual visible viewport height in `px`, subtracting ONLY any pixels by which the IME
     * actually overlaps this view in window coordinates (0px when `adjustResize`/padding already resized it).
     */
    fun visibleViewportHeightPx(): Float {
        if (height <= 0) return layoutConfig.lineHeight
        var viewBottomInWindow = 0
        var windowHeight = 0
        if (imeBottomInsetPx > 0) {
            getLocationInWindow(windowLocation)
            viewBottomInWindow = windowLocation[1] + height
            windowHeight = if (imeWindowHeightPx > 0) imeWindowHeightPx else (rootView?.height ?: 0)
            // If the reported window height is smaller than this view's bottom or IME, layout hasn't settled.
            if (windowHeight < viewBottomInWindow || imeBottomInsetPx >= windowHeight) {
                windowHeight = 0
            }
        }
        return ViewportVisibilityMath.computeVisibleHeightPx(
            viewHeightPx = height,
            viewBottomInWindowPx = viewBottomInWindow,
            windowHeightPx = windowHeight,
            imeBottomInsetPx = imeBottomInsetPx,
            minFloorPx = layoutConfig.lineHeight,
        )
    }

    fun maxScrollYPx(): Float = documentLayout.maxScrollYPt(visibleViewportHeightPx())

    private fun clampScroll() {
        val max = maxScrollYPx()
        if (scrollYPx > max || scrollYPx < 0f || !scrollYPx.isFinite()) {
            scrollYPx = if (scrollYPx.isFinite()) scrollYPx.coerceIn(0f, max) else 0f
        }
    }

    /**
     * Scrolls smoothly so the active caret never hides beneath the viewport or soft keyboard.
     * When the document fits in the visible viewport (`maxScrollYPx() == 0f`), `scrollYPx`
     * always stays strictly locked at `0f` so short text can NEVER scroll off the top.
     */
    fun ensureCursorVisible() {
        if (width <= 0 || height <= 0) return
        val maxScroll = maxScrollYPx()
        if (maxScroll <= 0f) {
            if (scrollYPx != 0f) {
                scrollYPx = 0f
                listener?.onCursorOrScrollChanged(cursorOffset, scrollYPx)
                invalidate()
            }
            return
        }
        documentLayout.computeCursorGeometry(document, cursorOffset, activeMeasurer, cursorGeom)
        val viewHeight = visibleViewportHeightPx()
        val pad = minOf(layoutConfig.lineHeight * 0.5f, viewHeight * 0.25f)
        val topLimit = scrollYPx + pad
        val bottomLimit = scrollYPx + viewHeight - pad

        val targetScroll = when {
            cursorGeom.topYPt < topLimit -> cursorGeom.topYPt - pad
            cursorGeom.bottomYPt > bottomLimit -> cursorGeom.bottomYPt - viewHeight + pad
            else -> scrollYPx
        }.coerceIn(0f, maxScroll)

        if (targetScroll != scrollYPx) {
            scrollYPx = targetScroll
            listener?.onCursorOrScrollChanged(cursorOffset, scrollYPx)
            invalidate()
        }
    }

    fun performUndo(): Boolean = imeController.performUndo()

    fun performRedo(): Boolean = imeController.performRedo()

    fun insertProgrammatically(text: String) = imeController.insertProgrammatically(text)

    fun finishComposingAndBlur() {
        imeController.onFocusLost()
        stopCursorBlink()
        clearFocus()
    }

    // --------------------------------------------------- View & IME hooks

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w > 0 && w != oldw) {
            layoutConfig = ViewportLayoutConfig.forScreen(
                viewWidthPx = w,
                density = displayDensity,
                fontSizePt = fontSizePt,
                monospaceMode = fontState.mode == FontMode.TERMINAL,
                microTypographyEnabled = effectiveMicroTypography(fontState.mode),
                opticalMarginEnabled = fontState.mode == FontMode.BOOK,
            )
            composingPaint.strokeWidth = layoutConfig.composingUnderlineThickness
            documentLayout.config = layoutConfig
            textMeasurer.updateConfiguration(fontState.copy(sizeSp = fontSizePt), layoutConfig)
            rebuildLayoutForCurrentDocument(preserveScroll = true, ensureCursorOnDone = h > 0 && h < oldh && isFocused)
            return
        }
        clampScroll()
        if (h > 0 && h < oldh && isFocused) {
            ensureCursorVisible()
        }
        invalidate()
    }

    override fun onCheckIsTextEditor(): Boolean = true

    override fun onCreateInputConnection(outAttrs: EditorInfo): InputConnection {
        TertapInputConnection.configureEditorInfo(outAttrs, imeController)
        return TertapInputConnection(this, imeController)
    }

    override fun onFocusChanged(gainFocus: Boolean, direction: Int, previouslyFocusedRect: Rect?) {
        super.onFocusChanged(gainFocus, direction, previouslyFocusedRect)
        if (gainFocus) {
            resetCursorBlink()
        } else {
            imeController.onFocusLost()
            stopCursorBlink()
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (typesetPipeline.isShutDown) {
            typesetPipeline = createDefaultPipeline()
        }
    }

    override fun onDetachedFromWindow() {
        stopCursorBlink()
        if (!scroller.isFinished) scroller.abortAnimation()
        typesetPipeline.shutdown()
        super.onDetachedFromWindow()
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val action = event.actionMasked
        if (action == MotionEvent.ACTION_DOWN) {
            isPinching = false
            pinchAccumulator.reset()
        }
        if (!isPinching && event.pointerCount >= 2) {
            isPinching = true
            pinchAccumulator.reset()
            if (!scroller.isFinished) scroller.abortAnimation()
            val cancel = MotionEvent.obtain(event)
            cancel.action = MotionEvent.ACTION_CANCEL
            gestureDetector.onTouchEvent(cancel)
            cancel.recycle()
            parent?.requestDisallowInterceptTouchEvent(true)
        }

        scaleGestureDetector.onTouchEvent(event)

        if (isPinching) {
            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                isPinching = false
                pinchAccumulator.reset()
                parent?.requestDisallowInterceptTouchEvent(false)
            }
            return true
        }

        val handled = gestureDetector.onTouchEvent(event)
        return handled || super.onTouchEvent(event)
    }

    override fun computeScroll() {
        if (scroller.computeScrollOffset()) {
            setScrollYPx(scroller.currY.toFloat())
            postInvalidateOnAnimation()
        }
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (handleEditorKeyDown(keyCode, event)) return true
        return super.onKeyDown(keyCode, event)
    }

    internal fun handleEditorKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        when (keyCode) {
            KeyEvent.KEYCODE_DEL -> {
                desiredVerticalXPx = -1f
                return imeController.handleBackspaceKey()
            }
            KeyEvent.KEYCODE_FORWARD_DEL -> {
                desiredVerticalXPx = -1f
                return imeController.handleForwardDeleteKey()
            }
            KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                desiredVerticalXPx = -1f
                return imeController.handleEnterKey()
            }
            KeyEvent.KEYCODE_DPAD_LEFT -> {
                desiredVerticalXPx = -1f
                imeController.moveLeft()
                ensureCursorVisible()
                return true
            }
            KeyEvent.KEYCODE_DPAD_RIGHT -> {
                desiredVerticalXPx = -1f
                imeController.moveRight()
                ensureCursorVisible()
                return true
            }
            KeyEvent.KEYCODE_DPAD_UP -> {
                moveVertically(-1)
                return true
            }
            KeyEvent.KEYCODE_DPAD_DOWN -> {
                moveVertically(1)
                return true
            }
            else -> {
                val unicode = event.unicodeChar
                if (unicode != 0 && !event.isCtrlPressed && !event.isAltPressed) {
                    desiredVerticalXPx = -1f
                    return imeController.handleUnicodeChar(unicode)
                }
            }
        }
        return false
    }

    // --------------------------------------------------- ImeHostCallbacks

    override fun onDocumentChanged(contentCommitted: Boolean) {
        typesetPipeline.bumpRevision()
        documentLayout.fontSignature = fontSignatureFor(fontState)
        documentLayout.syncWithDocument(document, activeMeasurer)
        clampScroll()
        resetCursorBlink()
        ensureCursorVisible()
        invalidate()
        listener?.onDocumentEdited(document, cursorOffset, contentCommitted)
    }

    override fun onUpdateSelection(selStart: Int, selEnd: Int, composingStart: Int, composingEnd: Int) {
        resetCursorBlink()
        invalidate()
        listener?.onCursorOrScrollChanged(selEnd, scrollYPx)
        imm()?.updateSelection(this, selStart, selEnd, composingStart, composingEnd)
    }

    override fun onRequestRestartInput() {
        resetCursorBlink()
        invalidate()
        listener?.onCursorOrScrollChanged(cursorOffset, scrollYPx)
        imm()?.restartInput(this)
    }

    // ------------------------------------------ Zero-allocation onDraw(Canvas)

    override fun onDraw(canvas: Canvas) {
        val viewW = width
        val viewH = height
        if (viewW <= 0 || viewH <= 0) return

        val viewportTop = scrollYPx
        val viewportBottom = scrollYPx + viewH.toFloat()

        canvas.save()
        canvas.translate(0f, -scrollYPx)

        val firstPara = documentLayout.firstVisibleParagraph(viewportTop)
        val lastPara = documentLayout.lastVisibleParagraph(viewportBottom)

        val hasComp = imeController.hasComposing && imeController.composingStart < imeController.composingEnd
        val compStart = imeController.composingStart
        val compEnd = imeController.composingEnd

        if (firstPara >= 0 && lastPara >= firstPara) {
            val doc = document
            val safeLastPara = minOf(lastPara, doc.paragraphCount - 1, documentLayout.paragraphCount - 1)
            for (pIdx in firstPara..safeLastPara) {
                val pl = documentLayout.paragraphLayout(pIdx)
                val para = doc.paragraph(pIdx)
                val paraText = para.text
                if (pl.docEnd - pl.docStart > paraText.length) continue
                val isHeading = para.headingLevel > 0
                val headingPrefix = pl.headingPrefixLength
                val lines = pl.lines
                val lineCount = lines.size

                for (lIdx in 0 until lineCount) {
                    val line = lines[lIdx]
                    if (line.bottomYPt < viewportTop) continue
                    if (line.topYPt > viewportBottom) break

                    if (line.isDivider) {
                        val divPaint = textMeasurer.paintFor(
                            style = com.tertap.core.document.RunStyle.NORMAL,
                            fontSizePx = layoutConfig.bodyFontSize,
                        )
                        canvas.drawText(DIVIDER_DISPLAY, 0, DIVIDER_DISPLAY.length, line.lineLeftX, line.baselineYPt, divPaint)
                        continue
                    }

                    val runs = line.runs
                    val runCount = runs.size
                    for (rIdx in 0 until runCount) {
                        val run = runs[rIdx]
                        if (run.widthPt <= 0f) continue
                        val mutedPrefix = headingPrefix > 0 && run.startInParagraph < headingPrefix
                        val paint = textMeasurer.paintFor(
                            style = run.style,
                            fontSizePx = run.fontSizePt,
                            wdth = run.wdth,
                            letterSpacingEm = run.letterSpacingEm,
                            heading = isHeading,
                            mutedPrefix = mutedPrefix,
                        )
                        canvas.drawText(
                            paraText,
                            run.startInParagraph,
                            run.endInParagraph,
                            run.xPt,
                            run.baselineYPt,
                            paint,
                        )

                        if (hasComp && compEnd > run.docStart && compStart < run.docEnd) {
                            val overlapStartInPara = (maxOf(compStart, run.docStart) - pl.docStart)
                                .coerceIn(run.startInParagraph, run.endInParagraph)
                            val overlapEndInPara = (minOf(compEnd, run.docEnd) - pl.docStart)
                                .coerceIn(overlapStartInPara, run.endInParagraph)
                            if (overlapEndInPara > overlapStartInPara) {
                                val startX = if (overlapStartInPara == run.startInParagraph) {
                                    run.xPt
                                } else {
                                    run.xPt + paint.measureText(paraText, run.startInParagraph, overlapStartInPara)
                                }
                                val endX = if (overlapEndInPara == run.endInParagraph) {
                                    run.xPt + run.widthPt
                                } else {
                                    run.xPt + paint.measureText(paraText, run.startInParagraph, overlapEndInPara)
                                }
                                val underlineY = run.baselineYPt + layoutConfig.composingUnderlineOffset
                                canvas.drawLine(startX, underlineY, endX, underlineY, composingPaint)
                            }
                        }
                    }

                    // Draw virtual hyphen ONLY in visual canvas (never stored in TertapDocument).
                    if (line.endsWithHyphen) {
                        val hPaint = textMeasurer.paintFor(
                            style = line.hyphenStyle,
                            fontSizePx = line.hyphenFontSize,
                            wdth = line.lineWdth,
                            heading = isHeading,
                        )
                        canvas.drawText(VIRTUAL_HYPHEN, 0, 1, line.hyphenX, line.baselineYPt, hPaint)
                    }
                }
            }
        }

        if (isFocused && cursorVisible && !imeController.readOnly) {
            documentLayout.computeCursorGeometry(document, cursorOffset, activeMeasurer, cursorGeom)
            if (cursorGeom.bottomYPt >= viewportTop && cursorGeom.topYPt <= viewportBottom) {
                canvas.drawRect(
                    cursorGeom.xPt,
                    cursorGeom.topYPt,
                    cursorGeom.xPt + layoutConfig.cursorWidth,
                    cursorGeom.bottomYPt,
                    cursorPaint,
                )
            }
        }

        canvas.restore()
    }

    // ---------------------------------------- Process Death State Restoration

    override fun onSaveInstanceState(): Parcelable {
        val superState = super.onSaveInstanceState()
        return SavedState(superState, cursorOffset, scrollYPx)
    }

    override fun onRestoreInstanceState(state: Parcelable?) {
        if (state !is SavedState) {
            super.onRestoreInstanceState(state)
            return
        }
        super.onRestoreInstanceState(state.superState)
        val snapshot = EditorStateSnapshot(state.cursorOffset, state.scrollYPx)
        pendingRestoredState = snapshot
        val clamped = imeController.restoreState(snapshot, maxScrollYPx())
        scrollYPx = clamped.scrollYPt.coerceIn(0f, maxScrollYPx())
        invalidate()
    }

    private class SavedState : BaseSavedState {
        val cursorOffset: Int
        val scrollYPx: Float

        constructor(superState: Parcelable?, cursorOffset: Int, scrollYPx: Float) : super(superState) {
            this.cursorOffset = cursorOffset
            this.scrollYPx = scrollYPx
        }

        private constructor(source: Parcel) : super(source) {
            cursorOffset = source.readInt()
            scrollYPx = source.readFloat()
        }

        override fun writeToParcel(out: Parcel, flags: Int) {
            super.writeToParcel(out, flags)
            out.writeInt(cursorOffset)
            out.writeFloat(scrollYPx)
        }

        companion object {
            @JvmField
            val CREATOR: Parcelable.Creator<SavedState> = object : Parcelable.Creator<SavedState> {
                override fun createFromParcel(source: Parcel): SavedState = SavedState(source)
                override fun newArray(size: Int): Array<SavedState?> = arrayOfNulls(size)
            }
        }
    }

    // -------------------------------------------------------- internals

    private fun handleTap(xPx: Float, yPx: Float) {
        val offset = documentLayout.hitTest(document, xPx, scrollYPx + yPx, activeMeasurer)
        desiredVerticalXPx = -1f
        imeController.moveCursorExternally(offset)
        if (!imeController.readOnly) {
            requestFocus()
            imm()?.showSoftInput(this, 0)
        }
        ensureCursorVisible()
    }

    private fun moveVertically(deltaLines: Int) {
        if (desiredVerticalXPx < 0f) {
            documentLayout.computeCursorGeometry(document, cursorOffset, activeMeasurer, cursorGeom)
            desiredVerticalXPx = cursorGeom.xPt
        }
        val nextOffset = documentLayout.moveOffsetVertically(
            document,
            cursorOffset,
            deltaLines,
            desiredVerticalXPx,
            activeMeasurer,
        )
        imeController.moveCursorExternally(nextOffset)
        ensureCursorVisible()
    }

    private fun resetCursorBlink() {
        removeCallbacks(blinkRunnable)
        if (isFocused && !imeController.readOnly) {
            cursorVisible = true
            postDelayed(blinkRunnable, CURSOR_BLINK_MS)
        } else {
            cursorVisible = false
        }
    }

    private fun stopCursorBlink() {
        removeCallbacks(blinkRunnable)
        cursorVisible = false
        invalidate()
    }

    private fun imm(): InputMethodManager? =
        context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager

    companion object {
        const val CURSOR_BLINK_MS: Long = 530L
        private const val VIRTUAL_HYPHEN = "-"
        private const val DIVIDER_DISPLAY = "* * *"

        internal fun loadTurkishHyphenator(context: Context): WordHyphenator? =
            try {
                TurkishHyphenationEngine.defaultEngine()
            } catch (_: Exception) {
                try {
                    context.applicationContext.assets.open("hyph-tr.pat.txt").use { stream ->
                        TurkishHyphenationEngine(stream)
                    }
                } catch (_: Exception) {
                    null
                }
            }
    }
}
