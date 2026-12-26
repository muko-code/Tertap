package com.tertap.core.storage

import com.tertap.core.document.RunStyle
import com.tertap.core.document.TertapDocument
import com.tertap.core.typography.FontMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.File
import java.nio.charset.StandardCharsets

class TertapStorageTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun atomicSaveBackupRecoveryAndCorruptPrimaryNeverOverwritesHealthyBackup() {
        val baseDir = tempFolder.newFolder("app-data")
        val storage = TertapStorage(baseDir)

        val v1Doc = TertapDocument.fromText("Birinci sürüm metni")
        v1Doc.applyStyle(0, 7, RunStyle.ITALIC, true)
        val v1 = TertapFile(
            documentId = "book-001",
            title = "İlk Roman",
            createdAt = 1000L,
            updatedAt = 1000L,
            settings = TertapSettings(FontMode.BOOK),
            document = v1Doc,
        )

        // First save creates documents/book-001.tertap (no .bak yet).
        val saved1 = storage.save(v1)
        assertTrue(storage.primaryFile("book-001").isFile)
        assertFalse(storage.backupFile("book-001").exists())

        // Second save promotes v1 to .bak and atomically replaces primary with v2.
        val v2 = saved1.copy(
            updatedAt = 2000L,
            document = TertapDocument.fromText("İkinci sürüm metni"),
        )
        storage.save(v2)
        assertTrue(storage.primaryFile("book-001").isFile)
        assertTrue(storage.backupFile("book-001").isFile)
        val bakBytesBeforeCorruption = storage.backupFile("book-001").readBytes()

        // Corrupt primary .tertap (truncated half-written JSON).
        storage.primaryFile("book-001").writeText("{ \"schemaVersion\": 1, \"docum", StandardCharsets.UTF_8)

        // Saving while primary is corrupt MUST NOT overwrite the healthy .bak with corrupt data!
        val v3 = v2.copy(
            updatedAt = 3000L,
            document = TertapDocument.fromText("Üçüncü sürüm metni"),
        )
        storage.save(v3)
        assertEquals(
            String(bakBytesBeforeCorruption, StandardCharsets.UTF_8),
            storage.backupFile("book-001").readText(StandardCharsets.UTF_8),
        )

        // Now corrupt primary again and verify automatic recovery from .bak + primary repair.
        storage.primaryFile("book-001").writeText("CORRUPT!!!", StandardCharsets.UTF_8)
        val recovered = storage.load("book-001")
        assertTrue("Expected LoadedFromBackup, got $recovered", recovered is LoadResult.LoadedFromBackup)
        val recoveredFile = (recovered as LoadResult.LoadedFromBackup).file
        assertEquals("Birinci sürüm metni", recoveredFile.document.text())
        assertEquals(RunStyle.ITALIC, recoveredFile.document.styleAt(0))

        // Primary must now be repaired so subsequent load returns normal Loaded.
        val afterRepair = storage.load("book-001")
        assertTrue("Expected repaired primary to load normally", afterRepair is LoadResult.Loaded)
        assertEquals("Birinci sürüm metni", (afterRepair as LoadResult.Loaded).file.document.text())
    }

    @Test
    fun startupCleansStaleTmpFiles() {
        val baseDir = tempFolder.newFolder("tmp-cleanup")
        val docsDir = File(baseDir, TertapStorage.DOCUMENTS_DIR_NAME).apply { mkdirs() }
        val stale1 = File(docsDir, "abc.tertap.tmp").apply { writeText("partial") }
        val stale2 = File(docsDir, "abc.tertap.bak.tmp").apply { writeText("partial-bak") }
        val staleSession = File(baseDir, "${TertapSessionStore.SESSION_FILE_NAME}.tmp").apply { writeText("{") }
        val realDoc = File(docsDir, "keep.tertap").apply { writeText("{}") }

        val storage = TertapStorage(baseDir)
        assertFalse(stale1.exists())
        assertFalse(stale2.exists())
        assertFalse(staleSession.exists())
        assertTrue(realDoc.exists())
        assertEquals(0, storage.cleanupStaleTempFiles())
    }

    @Test
    fun externalImportHandlesIdConflictSafelyAndRejectsCorruptOrOversizedFiles() {
        val baseDir = tempFolder.newFolder("import-safety")
        val storage = TertapStorage(baseDir)

        val local = storage.save(
            TertapFile(
                documentId = "shared-id-1",
                title = "Yerel Kitap",
                document = TertapDocument.fromText("Yerel içerik asla ezilmemeli."),
            ),
        )

        // 1. Same documentId + DIFFERENT contentHash -> ImportedAsCopy with new UUID; local untouched!
        val conflicting = TertapFile(
            documentId = "shared-id-1",
            title = "Gelen Kitap",
            document = TertapDocument.fromText("Dışarıdan gelen farklı içerik."),
        )
        val conflictResult = storage.importBytes(TertapSerializer.serialize(conflicting))
        assertTrue("Expected ImportedAsCopy, got $conflictResult", conflictResult is ImportResult.ImportedAsCopy)
        val copied = conflictResult as ImportResult.ImportedAsCopy
        assertEquals("shared-id-1", copied.originalDocumentId)
        assertNotEquals("shared-id-1", copied.file.documentId)
        assertEquals("Dışarıdan gelen farklı içerik.", copied.file.document.text())

        // Verify original local document is 100% untouched.
        val localReloaded = storage.load("shared-id-1") as LoadResult.Loaded
        assertEquals("Yerel içerik asla ezilmemeli.", localReloaded.file.document.text())

        // 2. Same documentId + IDENTICAL contentHash -> deduplicated without creating a copy.
        val sameContent = local.copy(updatedAt = local.updatedAt + 99_999L, deviceId = "other-phone")
        val dedupResult = storage.importBytes(TertapSerializer.serialize(sameContent))
        assertTrue(dedupResult is ImportResult.Imported)
        assertTrue((dedupResult as ImportResult.Imported).deduplicated)
        assertEquals(2, storage.listDocumentIds().size)

        // 3. Corrupted JSON -> Rejected(INVALID_JSON), no crash.
        val badJson = storage.importBytes("{ not valid json".toByteArray(StandardCharsets.UTF_8))
        assertTrue(badJson is ImportResult.Rejected)
        assertEquals(ImportRejectCode.INVALID_JSON, (badJson as ImportResult.Rejected).code)

        // 4. Invalid UTF-8 bytes -> Rejected(INVALID_UTF8).
        val badUtf8 = storage.importBytes(byteArrayOf(0xFF.toByte(), 0xFE.toByte(), 0x80.toByte()))
        assertTrue(badUtf8 is ImportResult.Rejected)
        assertEquals(ImportRejectCode.INVALID_UTF8, (badUtf8 as ImportResult.Rejected).code)

        // 5. Path traversal documentId -> Rejected(INVALID_SCHEMA).
        val evilSchema = """
            {
              "schemaVersion": 1,
              "documentId": "../../evil",
              "title": "X",
              "createdAt": 1,
              "updatedAt": 1,
              "contentHash": "",
              "deviceId": "d",
              "settings": { "fontMode": "kitap" },
              "paragraphs": []
            }
        """.trimIndent().toByteArray(StandardCharsets.UTF_8)
        val evilResult = storage.importBytes(evilSchema)
        assertTrue(evilResult is ImportResult.Rejected)
        assertEquals(ImportRejectCode.INVALID_SCHEMA, (evilResult as ImportResult.Rejected).code)

        // 6. Over-limit file -> Rejected(FILE_TOO_LARGE) without OOM.
        val oversized = ByteArray(2048) { 'a'.code.toByte() }
        val limitResult = storage.importStream(ByteArrayInputStream(oversized), maxBytes = 1024L)
        assertTrue(limitResult is ImportResult.Rejected)
        assertEquals(ImportRejectCode.FILE_TOO_LARGE, (limitResult as ImportResult.Rejected).code)
    }

    @Test
    fun sessionStoreKeepsDeviceIdLastDocumentIdAndCursorSeparateFromTertapFile() {
        val baseDir = tempFolder.newFolder("session-store")
        val storage = TertapStorage(baseDir)
        val dev1 = storage.sessionStore.deviceId()
        storage.sessionStore.setLastDocumentId("doc-42")
        storage.sessionStore.saveSession("doc-42", DocumentSession(pageIndex = 2, paragraphIndex = 5, cursorOffset = 17, scrollY = 340))

        // Reload fresh store from same directory.
        val reloaded = TertapSessionStore(baseDir)
        assertEquals(dev1, reloaded.deviceId())
        assertEquals("doc-42", reloaded.lastDocumentId())
        assertEquals(DocumentSession(2, 5, 17, 340), reloaded.sessionFor("doc-42"))
    }
}
