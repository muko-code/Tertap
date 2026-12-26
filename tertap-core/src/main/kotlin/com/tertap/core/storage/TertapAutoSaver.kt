package com.tertap.core.storage

import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit

/** Handle to cancel a scheduled debounce callback. */
fun interface Cancellable {
    fun cancel()
}

/** Abstraction over delayed scheduling so [TertapAutoSaver] is deterministically testable on JVM. */
fun interface AutoSaveScheduler {
    fun schedule(delayMs: Long, task: Runnable): Cancellable
}

/** Outcome of a [TertapAutoSaver.flushNow] or debounced save attempt. */
sealed class SaveOutcome {
    /** Content hash matched the last saved hash; disk was NOT touched and `updatedAt` was NOT changed. */
    object Unchanged : SaveOutcome()

    /** Content hash changed; document was atomically written to disk with updated `updatedAt`. */
    data class Saved(val file: TertapFile) : SaveOutcome()

    /** Write failed; pending flag remains set so the next flush retries. */
    data class Failed(val error: Throwable) : SaveOutcome()
}

/**
 * Silent debounced auto-saver (Layer 2) with process-death protection.
 *
 * - Waits [debounceMs] (default 1500 ms) after the last edit before writing.
 * - Compares canonical [TertapSerializer.computeContentHash] against the last saved hash;
 *   if unchanged, performs NO disk I/O and does NOT modify `updatedAt`.
 * - [flushNow] cancels any pending timer and writes synchronously without waiting
 *   (intended for `onPause()` / `onStop()` and document switching).
 */
class TertapAutoSaver @JvmOverloads constructor(
    private val storage: TertapStorage,
    val debounceMs: Long = DEFAULT_DEBOUNCE_MS,
    private val scheduler: AutoSaveScheduler? = null,
    private val clock: () -> Long = System::currentTimeMillis,
    private val onOutcome: ((SaveOutcome) -> Unit)? = null,
) {
    private val ownedExecutor: ScheduledExecutorService? =
        if (scheduler == null) Executors.newSingleThreadScheduledExecutor { r ->
            Thread(r, "tertap-autosave").apply { isDaemon = true }
        } else null

    private val activeScheduler: AutoSaveScheduler = scheduler ?: AutoSaveScheduler { delay, task ->
        val future = ownedExecutor!!.schedule(task, delay, TimeUnit.MILLISECONDS)
        Cancellable { future.cancel(false) }
    }

    private val lock = Any()
    private var activeDocumentId: String? = null
    private var lastSavedHash: String? = null
    private var pendingSnapshotProvider: (() -> TertapFile?)? = null
    private var scheduledTask: Cancellable? = null
    private var pending: Boolean = false

    val hasPendingChanges: Boolean get() = synchronized(lock) { pending }

    /**
     * Binds [file] as the active baseline so unchanged edits do not trigger redundant writes.
     */
    fun bind(file: TertapFile) = synchronized(lock) {
        scheduledTask?.cancel()
        scheduledTask = null
        activeDocumentId = file.documentId
        lastSavedHash = TertapSerializer.computeContentHash(file)
        pendingSnapshotProvider = null
        pending = false
    }

    /** Clears the bound document (e.g. when returning to library desk). */
    fun unbind() = synchronized(lock) {
        scheduledTask?.cancel()
        scheduledTask = null
        activeDocumentId = null
        lastSavedHash = null
        pendingSnapshotProvider = null
        pending = false
    }

    /**
     * Marks the active document dirty and (re)schedules a silent write after [debounceMs].
     */
    fun markDirty(snapshotProvider: () -> TertapFile?) = synchronized(lock) {
        pending = true
        pendingSnapshotProvider = snapshotProvider
        scheduledTask?.cancel()
        scheduledTask = activeScheduler.schedule(debounceMs) {
            flushNow()
        }
    }

    /**
     * Immediately writes any pending change synchronously (for `onPause()`, `onStop()`, etc.).
     * If [snapshotOverride] is provided, evaluates that snapshot; otherwise uses the latest
     * provider passed to [markDirty].
     *
     * Skips disk I/O and preserves `updatedAt` when canonical `contentHash` is unchanged.
     */
    @JvmOverloads
    fun flushNow(snapshotOverride: TertapFile? = null): SaveOutcome {
        val snapshot: TertapFile
        val previousHash: String?
        synchronized(lock) {
            scheduledTask?.cancel()
            scheduledTask = null
            val candidate = snapshotOverride ?: pendingSnapshotProvider?.invoke()
            if (candidate == null) {
                pending = false
                return SaveOutcome.Unchanged
            }
            snapshot = candidate
            previousHash = if (activeDocumentId == snapshot.documentId) lastSavedHash else null
        }

        val currentHash = TertapSerializer.computeContentHash(snapshot)
        if (previousHash != null && previousHash == currentHash) {
            synchronized(lock) {
                pending = false
            }
            onOutcome?.invoke(SaveOutcome.Unchanged)
            return SaveOutcome.Unchanged
        }

        val toWrite = snapshot.copy(
            updatedAt = clock(),
            contentHash = currentHash,
        )
        return try {
            val saved = storage.save(toWrite)
            synchronized(lock) {
                activeDocumentId = saved.documentId
                lastSavedHash = saved.contentHash
                pending = false
            }
            val outcome = SaveOutcome.Saved(saved)
            onOutcome?.invoke(outcome)
            outcome
        } catch (t: Throwable) {
            synchronized(lock) {
                pending = true
            }
            val outcome = SaveOutcome.Failed(t)
            onOutcome?.invoke(outcome)
            outcome
        }
    }

    fun shutdown() {
        synchronized(lock) {
            scheduledTask?.cancel()
            scheduledTask = null
        }
        ownedExecutor?.shutdown()
    }

    companion object {
        const val DEFAULT_DEBOUNCE_MS: Long = 1500L
    }
}
