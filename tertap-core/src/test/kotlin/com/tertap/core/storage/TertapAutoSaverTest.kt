package com.tertap.core.storage

import com.tertap.core.document.TertapDocument
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class TertapAutoSaverTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private class ManualScheduler : AutoSaveScheduler {
        var lastDelayMs: Long = -1L
        var scheduledCount: Int = 0
        var cancelledCount: Int = 0
        private var currentTask: Runnable? = null

        override fun schedule(delayMs: Long, task: Runnable): Cancellable {
            lastDelayMs = delayMs
            scheduledCount++
            currentTask = task
            return Cancellable {
                if (currentTask === task) {
                    currentTask = null
                    cancelledCount++
                }
            }
        }

        fun firePending() {
            val task = currentTask
            currentTask = null
            task?.run()
        }

        val hasTask: Boolean get() = currentTask != null
    }

    @Test
    fun skipsDiskWriteWhenHashIsUnchangedAndFlushesImmediatelyOnFlushNow() {
        val storage = TertapStorage(tempFolder.newFolder("autosave"))
        val scheduler = ManualScheduler()
        var now = 10_000L

        val initial = storage.save(
            TertapFile(
                documentId = "auto-1",
                title = "Taslak",
                createdAt = now,
                updatedAt = now,
                document = TertapDocument.fromText("İlk satır"),
            ),
        )
        val initialLastModified = storage.primaryFile("auto-1").lastModified()
        val initialUpdatedAt = initial.updatedAt

        val outcomes = ArrayList<SaveOutcome>()
        val autoSaver = TertapAutoSaver(
            storage = storage,
            debounceMs = TertapAutoSaver.DEFAULT_DEBOUNCE_MS,
            scheduler = scheduler,
            clock = { now },
            onOutcome = { outcomes.add(it) },
        )
        autoSaver.bind(initial)

        // 1. Mark dirty with IDENTICAL content -> debounce fires after 1500ms, NO disk write, updatedAt unchanged!
        now = 20_000L
        autoSaver.markDirty { initial.copy(updatedAt = now) }
        assertEquals(1500L, scheduler.lastDelayMs)
        assertTrue(autoSaver.hasPendingChanges)

        scheduler.firePending()
        assertFalse(autoSaver.hasPendingChanges)
        assertEquals(SaveOutcome.Unchanged, outcomes.last())
        val loadedAfterNoop = (storage.load("auto-1") as LoadResult.Loaded).file
        assertEquals(initialUpdatedAt, loadedAfterNoop.updatedAt)
        assertEquals(initialLastModified, storage.primaryFile("auto-1").lastModified())
        // Backup should still NOT exist because no second disk write occurred.
        assertFalse(storage.backupFile("auto-1").exists())

        // 2. Edit text -> markDirty twice (debounce resets) -> flushNow() writes immediately without waiting!
        now = 30_000L
        val edited1 = initial.copy(document = TertapDocument.fromText("İlk satır düzenlendi"))
        autoSaver.markDirty { edited1 }
        val edited2 = initial.copy(document = TertapDocument.fromText("İlk satır son hali"))
        autoSaver.markDirty { edited2 }
        assertEquals(1, scheduler.cancelledCount)
        assertTrue(scheduler.hasTask)

        val flushOutcome = autoSaver.flushNow()
        assertFalse(scheduler.hasTask)
        assertFalse(autoSaver.hasPendingChanges)
        assertTrue(flushOutcome is SaveOutcome.Saved)
        assertEquals(30_000L, (flushOutcome as SaveOutcome.Saved).file.updatedAt)
        assertEquals("İlk satır son hali", (storage.load("auto-1") as LoadResult.Loaded).file.document.text())
        assertTrue("Second write should create .bak", storage.backupFile("auto-1").exists())
    }
}
