package com.tertap.core.storage

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.util.UUID

/** Result of loading a document from [TertapStorage]. */
sealed class LoadResult {
    /** Primary `.tertap` file loaded cleanly. */
    data class Loaded(val file: TertapFile) : LoadResult()

    /**
     * Primary `.tertap` file was missing, empty, or corrupted; the document was
     * recovered intact from `.tertap.bak` and the primary file has been repaired.
     */
    data class LoadedFromBackup(val file: TertapFile, val primaryError: String) : LoadResult()

    /** Neither primary nor `.bak` could be recovered. */
    data class Failed(val documentId: String, val reason: String) : LoadResult()
}

/** Reason an external `.tertap` import was rejected. */
enum class ImportRejectCode {
    FILE_TOO_LARGE,
    EMPTY_FILE,
    INVALID_UTF8,
    INVALID_JSON,
    INVALID_SCHEMA,
    IO_ERROR,
}

/** Result of importing an external `.tertap` payload into [TertapStorage]. */
sealed class ImportResult {
    /** Imported directly (or already present locally with identical `contentHash`). */
    data class Imported(val file: TertapFile, val deduplicated: Boolean = false) : ImportResult()

    /**
     * A local document with the same `documentId` already existed with a DIFFERENT
     * `contentHash`; imported safely under a brand-new UUID without touching local data.
     */
    data class ImportedAsCopy(val file: TertapFile, val originalDocumentId: String) : ImportResult()

    /** External payload failed validation or size check; no local files were modified. */
    data class Rejected(val reason: String, val code: ImportRejectCode) : ImportResult()
}

/**
 * Local `.tertap` File & Safety Engine (Layer 2).
 *
 * Pure JVM (zero `android.*` dependencies). Manages:
 * - Multi-document layout: `documents/{documentId}.tertap` and `documents/{documentId}.tertap.bak`.
 * - Atomic crash-safe writes: `.tmp` → `flush()` + `fd.sync()` → safe `.bak.tmp` → `fsync` → `.bak`
 *   (ONLY if the existing primary parses validly) → atomic move `.tmp` → `.tertap`.
 * - Startup cleanup of stale `*.tmp` files.
 * - Automatic `.bak` recovery and primary repair (`LoadResult.LoadedFromBackup`).
 * - Safe external import with max-size enforcement (10 MB default), strict UTF-8/JSON/schema
 *   validation, and conflict protection (`ImportResult.ImportedAsCopy`).
 */
class TertapStorage @JvmOverloads constructor(
    val baseDir: File,
    val sessionStore: TertapSessionStore = TertapSessionStore(baseDir),
    autoCleanupTemp: Boolean = true,
) {
    val documentsDir: File = File(baseDir, DOCUMENTS_DIR_NAME)
    private val ioLock = Any()

    init {
        if (autoCleanupTemp) {
            cleanupStaleTempFiles()
        }
    }

    /** Returns `documents/{documentId}.tertap`. */
    fun primaryFile(documentId: String): File {
        require(TertapFileFormat.isValidDocumentId(documentId)) { "Invalid documentId: '$documentId'" }
        return File(documentsDir, "$documentId${TertapFileFormat.FILE_EXTENSION}")
    }

    /** Returns `documents/{documentId}.tertap.bak`. */
    fun backupFile(documentId: String): File {
        require(TertapFileFormat.isValidDocumentId(documentId)) { "Invalid documentId: '$documentId'" }
        return File(documentsDir, "$documentId${TertapFileFormat.BACKUP_EXTENSION}")
    }

    /** Deletes leftover `*.tmp` files in `documents/` (and session temp) from interrupted writes. */
    fun cleanupStaleTempFiles(): Int = synchronized(ioLock) {
        var cleaned = 0
        if (sessionStore.cleanupStaleTemp()) cleaned++
        val files = documentsDir.listFiles() ?: return cleaned
        for (f in files) {
            if (f.isFile && f.name.endsWith(TMP_SUFFIX)) {
                if (f.delete()) cleaned++
            }
        }
        cleaned
    }

    /** Lists all unique document IDs that have a `.tertap` or `.tertap.bak` file. */
    fun listDocumentIds(): List<String> = synchronized(ioLock) {
        val files = documentsDir.listFiles() ?: return emptyList()
        val ids = LinkedHashSet<String>()
        for (f in files) {
            if (!f.isFile) continue
            val name = f.name
            val id = when {
                name.endsWith(TertapFileFormat.FILE_EXTENSION) ->
                    name.removeSuffix(TertapFileFormat.FILE_EXTENSION)
                name.endsWith(TertapFileFormat.BACKUP_EXTENSION) ->
                    name.removeSuffix(TertapFileFormat.BACKUP_EXTENSION)
                else -> null
            }
            if (id != null && TertapFileFormat.isValidDocumentId(id)) {
                ids.add(id)
            }
        }
        ids.toList()
    }

    /** Returns `true` if either `.tertap` or `.tertap.bak` exists for [documentId]. */
    fun exists(documentId: String): Boolean = synchronized(ioLock) {
        if (!TertapFileFormat.isValidDocumentId(documentId)) return false
        primaryFile(documentId).isFile || backupFile(documentId).isFile
    }

    /**
     * Atomically writes [file] to `documents/{documentId}.tertap`.
     *
     * Flow:
     * 1. Write new UTF-8 JSON to `{id}.tertap.tmp`, `flush()`, `fd.sync()`.
     * 2. If `{id}.tertap` already exists AND parses as a valid `.tertap` file,
     *    atomically copy its bytes into `{id}.tertap.bak` via `{id}.tertap.bak.tmp` + `fd.sync()`.
     *    (A corrupted primary NEVER overwrites a healthy `.bak`!)
     * 3. Atomically move `{id}.tertap.tmp` → `{id}.tertap`.
     *
     * @return the saved [TertapFile] with canonical [TertapFile.contentHash] and resolved `deviceId`/`title`.
     */
    @Throws(IOException::class)
    fun save(file: TertapFile): TertapFile = synchronized(ioLock) {
        require(TertapFileFormat.isValidDocumentId(file.documentId)) {
            "Invalid documentId: '${file.documentId}'"
        }
        ensureDocumentsDir()

        val resolvedDeviceId = file.deviceId.ifBlank { sessionStore.deviceId() }
        val resolvedTitle = TertapFileFormat.resolveTitle(file.title, file.document)
        val prepared = file.copy(
            title = resolvedTitle,
            deviceId = resolvedDeviceId,
        ).withComputedHash()
        val newBytes = TertapSerializer.serialize(prepared)

        val primary = primaryFile(prepared.documentId)
        val backup = backupFile(prepared.documentId)
        val primaryTmp = File(documentsDir, "${prepared.documentId}${TertapFileFormat.FILE_EXTENSION}$TMP_SUFFIX")
        val backupTmp = File(documentsDir, "${prepared.documentId}${TertapFileFormat.BACKUP_EXTENSION}$TMP_SUFFIX")

        // Step 1: Write new content to temp file and fsync.
        writeAndSync(primaryTmp, newBytes)

        try {
            // Step 2: Update shadow .bak ONLY if existing primary is intact & valid.
            if (primary.isFile) {
                val existingBytes = runCatching { primary.readBytes() }.getOrNull()
                if (existingBytes != null && isValidTertapPayload(existingBytes, prepared.documentId)) {
                    writeAndSync(backupTmp, existingBytes)
                    atomicMove(backupTmp, backup)
                }
            }

            // Step 3: Atomically replace primary .tertap with the synced temp file.
            atomicMove(primaryTmp, primary)
            syncDirectoryBestEffort(documentsDir)
        } catch (t: Throwable) {
            primaryTmp.delete()
            backupTmp.delete()
            if (t is IOException) throw t
            throw IOException("Atomic save failed for ${prepared.documentId}: ${t.message}", t)
        }
        prepared
    }

    /**
     * Loads `documents/{documentId}.tertap`. If the primary file is missing, empty,
     * or corrupted, automatically falls back to `.tertap.bak`, repairs the primary
     * atomically (without touching `.bak`), and returns [LoadResult.LoadedFromBackup].
     */
    fun load(documentId: String): LoadResult = synchronized(ioLock) {
        if (!TertapFileFormat.isValidDocumentId(documentId)) {
            return LoadResult.Failed(documentId, "Geçersiz belge kimliği")
        }
        val primary = primaryFile(documentId)
        val backup = backupFile(documentId)

        var primaryError: String? = null
        if (primary.isFile) {
            try {
                val parsed = TertapSerializer.deserialize(primary.readBytes())
                if (parsed.documentId != documentId) {
                    throw TertapFormatException("Belge kimliği uyuşmuyor: '${parsed.documentId}' != '$documentId'")
                }
                return LoadResult.Loaded(parsed)
            } catch (e: Exception) {
                primaryError = e.message ?: e.javaClass.simpleName
            }
        } else {
            primaryError = "Ana belge dosyası bulunamadı"
        }

        // Primary failed or missing -> try shadow .bak recovery.
        if (backup.isFile) {
            try {
                val backupBytes = backup.readBytes()
                val recovered = TertapSerializer.deserialize(backupBytes)
                if (recovered.documentId != documentId) {
                    throw TertapFormatException("Yedek belge kimliği uyuşmuyor")
                }
                // Repair primary atomically from backup bytes (leave .bak untouched).
                repairPrimaryFromBytes(documentId, backupBytes)
                return LoadResult.LoadedFromBackup(recovered, primaryError)
            } catch (e: Exception) {
                return LoadResult.Failed(
                    documentId,
                    "Ana dosya ($primaryError) ve yedek (${e.message}) okunamadı",
                )
            }
        }

        LoadResult.Failed(documentId, primaryError)
    }

    /** Loads all documents in `documents/` and returns each [LoadResult]. */
    fun loadAll(): List<LoadResult> = synchronized(ioLock) {
        listDocumentIds().map { load(it) }
    }

    /** Deletes `.tertap`, `.tertap.bak`, any `.tmp`, and removes its session entry. */
    fun delete(documentId: String): Boolean = synchronized(ioLock) {
        if (!TertapFileFormat.isValidDocumentId(documentId)) return false
        val primary = primaryFile(documentId)
        val backup = backupFile(documentId)
        val primaryTmp = File(documentsDir, "$documentId${TertapFileFormat.FILE_EXTENSION}$TMP_SUFFIX")
        val backupTmp = File(documentsDir, "$documentId${TertapFileFormat.BACKUP_EXTENSION}$TMP_SUFFIX")

        var ok = true
        if (primary.exists() && !primary.delete()) ok = false
        if (backup.exists() && !backup.delete()) ok = false
        if (primaryTmp.exists()) primaryTmp.delete()
        if (backupTmp.exists()) backupTmp.delete()
        if (ok) sessionStore.removeSession(documentId)
        ok
    }

    /**
     * Safely validates and imports an external `.tertap` byte array.
     * See [importStream] for validation and conflict rules.
     */
    @JvmOverloads
    fun importBytes(
        bytes: ByteArray,
        maxBytes: Long = TertapFileFormat.DEFAULT_MAX_IMPORT_BYTES,
    ): ImportResult = synchronized(ioLock) {
        if (bytes.size.toLong() > maxBytes) {
            return ImportResult.Rejected(
                "Dosya boyutu en fazla ${formatMaxMb(maxBytes)} MB olabilir",
                ImportRejectCode.FILE_TOO_LARGE,
            )
        }
        if (bytes.isEmpty()) {
            return ImportResult.Rejected("Dosya boş", ImportRejectCode.EMPTY_FILE)
        }
        val parsed = parseExternalPayload(bytes)
        if (parsed is ImportResult.Rejected) return parsed
        val imported = (parsed as ParsedPayload).file
        commitImportLocked(imported)
    }

    /**
     * Safely streams, size-caps, validates, and imports an external `.tertap` stream
     * (from Android `ACTION_VIEW` Intent or SAF `ACTION_OPEN_DOCUMENT`).
     *
     * Never loads more than `maxBytes + 1` bytes into memory.
     * On `documentId` collision with different `contentHash`, imports under a new UUID
     * (`ImportResult.ImportedAsCopy`) so local books are never overwritten.
     */
    @JvmOverloads
    fun importStream(
        input: InputStream,
        maxBytes: Long = TertapFileFormat.DEFAULT_MAX_IMPORT_BYTES,
    ): ImportResult {
        val bytes = try {
            readBounded(input, maxBytes)
        } catch (_: FileTooLargeException) {
            return ImportResult.Rejected(
                "Dosya boyutu en fazla ${formatMaxMb(maxBytes)} MB olabilir",
                ImportRejectCode.FILE_TOO_LARGE,
            )
        } catch (e: IOException) {
            return ImportResult.Rejected(
                "Dosya okunamadı: ${e.message ?: "G/Ç hatası"}",
                ImportRejectCode.IO_ERROR,
            )
        }
        return importBytes(bytes, maxBytes)
    }

    private sealed class ParseStep
    private class ParsedPayload(val file: TertapFile) : ParseStep()

    private fun parseExternalPayload(bytes: ByteArray): Any {
        val json = try {
            JsonValue.parseUtf8(bytes)
        } catch (e: JsonParseException) {
            val code = if (e.cause is java.nio.charset.CharacterCodingException) {
                ImportRejectCode.INVALID_UTF8
            } else {
                ImportRejectCode.INVALID_JSON
            }
            val msg = if (code == ImportRejectCode.INVALID_UTF8) {
                "Dosya geçerli UTF-8 değil"
            } else {
                "Geçersiz JSON biçimi: ${e.message}"
            }
            return ImportResult.Rejected(msg, code)
        }

        val file = try {
            TertapSerializer.fromJson(json)
        } catch (e: TertapFormatException) {
            return ImportResult.Rejected("Geçersiz .tertap şeması: ${e.message}", ImportRejectCode.INVALID_SCHEMA)
        }
        return ParsedPayload(file)
    }

    private fun commitImportLocked(imported: TertapFile): ImportResult {
        return try {
            if (!exists(imported.documentId)) {
                val saved = save(imported)
                ImportResult.Imported(saved, deduplicated = false)
            } else {
                val localResult = load(imported.documentId)
                val localFile = when (localResult) {
                    is LoadResult.Loaded -> localResult.file
                    is LoadResult.LoadedFromBackup -> localResult.file
                    is LoadResult.Failed -> null
                }
                if (localFile != null && localFile.contentHash == imported.contentHash) {
                    ImportResult.Imported(localFile, deduplicated = true)
                } else {
                    val newId = UUID.randomUUID().toString()
                    val copy = imported.copy(
                        documentId = newId,
                        deviceId = sessionStore.deviceId(),
                    )
                    val savedCopy = save(copy)
                    ImportResult.ImportedAsCopy(savedCopy, originalDocumentId = imported.documentId)
                }
            }
        } catch (e: IOException) {
            ImportResult.Rejected("İçe aktarma kaydedilemedi: ${e.message}", ImportRejectCode.IO_ERROR)
        }
    }

    private fun isValidTertapPayload(bytes: ByteArray, expectedDocId: String): Boolean {
        if (bytes.isEmpty()) return false
        return try {
            val parsed = TertapSerializer.deserialize(bytes)
            parsed.documentId == expectedDocId
        } catch (_: Exception) {
            false
        }
    }

    private fun repairPrimaryFromBytes(documentId: String, backupBytes: ByteArray) {
        val primary = primaryFile(documentId)
        val tmp = File(documentsDir, "$documentId${TertapFileFormat.FILE_EXTENSION}$TMP_SUFFIX")
        try {
            writeAndSync(tmp, backupBytes)
            atomicMove(tmp, primary)
            syncDirectoryBestEffort(documentsDir)
        } catch (_: IOException) {
            tmp.delete()
        }
    }

    private fun ensureDocumentsDir() {
        if (!documentsDir.exists() && !documentsDir.mkdirs() && !documentsDir.isDirectory) {
            throw IOException("Could not create documents directory: ${documentsDir.absolutePath}")
        }
    }

    private class FileTooLargeException : IOException()

    private fun readBounded(input: InputStream, maxBytes: Long): ByteArray {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(16384)
        var total = 0L
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            total += n
            if (total > maxBytes) throw FileTooLargeException()
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }

    private fun formatMaxMb(bytes: Long): String {
        val mb = bytes / (1024.0 * 1024.0)
        return if (bytes % (1024L * 1024L) == 0L) (bytes / (1024L * 1024L)).toString() else String.format(java.util.Locale.ROOT, "%.1f", mb)
    }

    companion object {
        const val DOCUMENTS_DIR_NAME = "documents"
        private const val TMP_SUFFIX = ".tmp"

        @Throws(IOException::class)
        internal fun writeAndSync(target: File, bytes: ByteArray) {
            FileOutputStream(target).use { out ->
                out.write(bytes)
                out.flush()
                out.fd.sync()
            }
        }

        /**
         * Moves [source] to [target] atomically within the same directory.
         * Uses NIO `Files.move(ATOMIC_MOVE, REPLACE_EXISTING)` on JVM and Android API 26+,
         * falling back safely to POSIX `File.renameTo` on Android API 21–25 or filesystems
         * without `ATOMIC_MOVE`.
         */
        @Throws(IOException::class)
        internal fun atomicMove(source: File, target: File) {
            try {
                Files.move(
                    source.toPath(),
                    target.toPath(),
                    StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING,
                )
                return
            } catch (_: LinkageError) {
                // Android API 21–25 does not include java.nio.file.Files.
            } catch (_: UnsupportedOperationException) {
                try {
                    Files.move(
                        source.toPath(),
                        target.toPath(),
                        StandardCopyOption.REPLACE_EXISTING,
                    )
                    return
                } catch (_: Exception) {
                    // Fall through to File.renameTo.
                }
            }
            if (!source.renameTo(target)) {
                throw IOException("Failed to move ${source.name} to ${target.name}")
            }
        }

        internal fun syncDirectoryBestEffort(dir: File) {
            try {
                FileChannel.open(dir.toPath(), StandardOpenOption.READ).use { channel ->
                    channel.force(true)
                }
            } catch (_: Throwable) {
                // Directory fsync is best-effort (unsupported on some filesystems / API 21–25).
            }
        }
    }
}
