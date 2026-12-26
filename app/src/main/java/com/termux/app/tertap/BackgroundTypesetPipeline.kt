package com.termux.app.tertap

import com.tertap.core.document.StyledParagraph
import com.tertap.core.editor.IncrementalParagraphLayoutCache
import com.tertap.core.editor.KnuthPlassLayoutProvider
import com.tertap.core.editor.ParagraphFormat
import com.tertap.core.editor.ParagraphLayout
import com.tertap.core.editor.TertapLayoutProvider
import com.tertap.core.editor.TextMeasurer
import com.tertap.core.editor.ViewportLayoutConfig
import com.tertap.core.editor.WordHyphenator
import com.tertap.core.typography.FontState
import java.util.concurrent.Executor
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Layer 6 background typesetting pipeline (`BackgroundTypesetPipeline`).
 *
 * Offloads heavy full-document layout passes (large document loads, multi-paragraph pastes,
 * or full-document config changes) onto a single-thread background worker while keeping
 * incremental single-paragraph typing on the UI fast-path via [IncrementalParagraphLayoutCache].
 *
 * ### Concurrency & Safety Guarantees
 * - **Immutable Snapshots:** Never touches live mutable document/Editable buffers from the worker;
 *   every job carries an immutable [TypesetSnapshot].
 * - **Shared Atomic Revision (Latest-Wins):** Both synchronous fast-path updates ([bumpRevision])
 *   and background submissions ([submit]) increment the exact same [AtomicLong] revision counter.
 *   Any worker result whose `revision != currentRevision` is silently discarded before touching UI.
 * - **Isolated Worker `Paint`:** Android `Paint` is NOT thread-safe. The worker uses its own
 *   dedicated [AndroidTextMeasurer] (never sharing `TertapEditorView`'s `onDraw` `Paint`) and
 *   shares only the thread-safe [TertapFontManager] `Typeface` pool.
 * - **Lifecycle Cleanup:** [shutdown] cancels pending futures, suppresses any late-arriving
 *   callbacks, and shuts down any internally owned [ExecutorService].
 * - **Deterministic Testing:** Accepts an injectable [Executor] and `mainThreadPoster`.
 */
class BackgroundTypesetPipeline(
    private val fontManager: TertapFontManager,
    private val paragraphCache: IncrementalParagraphLayoutCache,
    private val mainThreadPoster: (Runnable) -> Unit,
    externalExecutor: Executor? = null,
    private val workerMeasurerFactory: ((FontState, ViewportLayoutConfig) -> TextMeasurer)? = null,
) {
    /** Immutable snapshot handed to the background worker thread. */
    data class TypesetSnapshot(
        val revision: Long,
        val paragraphs: List<StyledParagraph>,
        val formats: List<ParagraphFormat>,
        val config: ViewportLayoutConfig,
        val fontState: FontState,
        val hyphenationEnabled: Boolean,
        val hyphenator: WordHyphenator?,
        val fontSignature: String,
        val providerTemplate: TertapLayoutProvider,
    )

    /** Completed background typesetting result ready to install on the UI thread. */
    data class TypesetResult(
        val revision: Long,
        val paragraphs: List<StyledParagraph>,
        val formats: List<ParagraphFormat>,
        val config: ViewportLayoutConfig,
        val layouts: List<ParagraphLayout>,
    )

    private val ownedExecutor: ExecutorService? = if (externalExecutor == null) {
        Executors.newSingleThreadExecutor { r ->
            Thread(r, "TertapTypesetWorker").apply {
                isDaemon = true
                priority = Thread.NORM_PRIORITY - 1
            }
        }
    } else {
        null
    }
    private val executor: Executor = externalExecutor ?: ownedExecutor!!

    private val revisionCounter = AtomicLong(0L)
    private val shutDown = AtomicBoolean(false)
    private val pendingLock = Any()
    private var pendingFuture: Future<*>? = null

    // Dedicated worker-only AndroidTextMeasurer (NEVER accessed by UI/onDraw thread).
    private var workerAndroidMeasurer: AndroidTextMeasurer? = null

    // Diagnostics for deterministic unit testing.
    private val submittedCounter = AtomicLong(0L)
    private val appliedCounter = AtomicLong(0L)
    private val droppedStaleCounter = AtomicLong(0L)

    val currentRevision: Long get() = revisionCounter.get()
    val isShutDown: Boolean get() = shutDown.get()
    val submittedCount: Long get() = submittedCounter.get()
    val appliedCount: Long get() = appliedCounter.get()
    val droppedStaleCount: Long get() = droppedStaleCounter.get()

    /**
     * Increments the shared atomic revision counter (used by UI fast-path edits so any
     * in-flight background relayout from an older revision is automatically discarded).
     */
    fun bumpRevision(): Long {
        val next = revisionCounter.incrementAndGet()
        cancelPendingFutureOnly()
        return next
    }

    /**
     * Submits a background full-document typesetting task for an immutable snapshot of
     * [paragraphs] and [config]. Invokes [onApplied] on the main thread ONLY if this task's
     * revision is still the latest and the pipeline has not been shut down.
     */
    fun submit(
        paragraphs: List<StyledParagraph>,
        formats: List<ParagraphFormat>,
        config: ViewportLayoutConfig,
        fontState: FontState,
        hyphenationEnabled: Boolean,
        hyphenator: WordHyphenator?,
        fontSignature: String,
        providerTemplate: TertapLayoutProvider,
        onApplied: (TypesetResult) -> Unit,
    ): Long {
        if (shutDown.get()) return revisionCounter.get()
        val rev = revisionCounter.incrementAndGet()
        submittedCounter.incrementAndGet()

        val snapshot = TypesetSnapshot(
            revision = rev,
            paragraphs = ArrayList(paragraphs),
            formats = ArrayList(formats),
            config = config,
            fontState = fontState,
            hyphenationEnabled = hyphenationEnabled,
            hyphenator = hyphenator,
            fontSignature = fontSignature,
            providerTemplate = providerTemplate,
        )

        val task = Runnable {
            if (shutDown.get() || snapshot.revision != revisionCounter.get()) {
                droppedStaleCounter.incrementAndGet()
                return@Runnable
            }
            val result = computeSnapshot(snapshot)
            if (shutDown.get() || snapshot.revision != revisionCounter.get()) {
                droppedStaleCounter.incrementAndGet()
                return@Runnable
            }
            mainThreadPoster(
                Runnable {
                    if (shutDown.get() || result.revision != revisionCounter.get()) {
                        droppedStaleCounter.incrementAndGet()
                        return@Runnable
                    }
                    appliedCounter.incrementAndGet()
                    onApplied(result)
                },
            )
        }

        synchronized(pendingLock) {
            pendingFuture?.cancel(false)
            pendingFuture = if (ownedExecutor != null) {
                if (ownedExecutor.isShutdown) null else ownedExecutor.submit(task)
            } else {
                executor.execute(task)
                null
            }
        }
        return rev
    }

    /** Cancels pending work and permanently shuts down any owned background worker thread. */
    fun shutdown() {
        if (!shutDown.compareAndSet(false, true)) return
        revisionCounter.incrementAndGet()
        synchronized(pendingLock) {
            pendingFuture?.cancel(false)
            pendingFuture = null
        }
        ownedExecutor?.shutdownNow()
    }

    private fun cancelPendingFutureOnly() {
        synchronized(pendingLock) {
            pendingFuture?.cancel(false)
            pendingFuture = null
        }
    }

    private fun computeSnapshot(snapshot: TypesetSnapshot): TypesetResult {
        val measurer = resolveWorkerMeasurer(snapshot.fontState, snapshot.config)
        // Use a dedicated provider instance if KnuthPlassLayoutProvider so mutable diagnostics never race with UI.
        val workerProvider: TertapLayoutProvider = if (snapshot.providerTemplate is KnuthPlassLayoutProvider) {
            KnuthPlassLayoutProvider()
        } else {
            snapshot.providerTemplate
        }
        val layouts = paragraphCache.layoutAll(
            paragraphs = snapshot.paragraphs,
            formats = snapshot.formats,
            config = snapshot.config,
            layoutProvider = workerProvider,
            measurer = measurer,
            hyphenator = snapshot.hyphenator,
            hyphenationEnabled = snapshot.hyphenationEnabled,
            fontSignature = snapshot.fontSignature,
        )
        return TypesetResult(
            revision = snapshot.revision,
            paragraphs = snapshot.paragraphs,
            formats = snapshot.formats,
            config = snapshot.config,
            layouts = layouts,
        )
    }

    private fun resolveWorkerMeasurer(fontState: FontState, config: ViewportLayoutConfig): TextMeasurer {
        workerMeasurerFactory?.let { return it(fontState, config) }
        val existing = workerAndroidMeasurer
        return if (existing != null) {
            existing.updateConfiguration(fontState, config)
            existing
        } else {
            AndroidTextMeasurer(fontManager, fontState, config).also {
                workerAndroidMeasurer = it
            }
        }
    }

    companion object {
        /** Documents above either threshold offload full relayouts to the background worker. */
        const val DEFAULT_BACKGROUND_PARAGRAPH_THRESHOLD: Int = 24
        const val DEFAULT_BACKGROUND_CHAR_THRESHOLD: Int = 6000
    }
}
