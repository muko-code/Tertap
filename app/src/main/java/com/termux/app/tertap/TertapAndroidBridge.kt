package com.termux.app.tertap

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import androidx.core.content.FileProvider
import com.tertap.core.document.StyledParagraph
import com.tertap.core.document.TertapDocument
import com.tertap.core.storage.DocumentSession
import com.tertap.core.storage.ImportRejectCode
import com.tertap.core.storage.ImportResult
import com.tertap.core.storage.JsonValue
import com.tertap.core.storage.TertapFile
import com.tertap.core.storage.TertapFileFormat
import com.tertap.core.storage.TertapSerializer
import com.tertap.core.storage.TertapSettings
import com.tertap.core.storage.TertapStorage
import com.tertap.core.typography.FontMode
import com.termux.BuildConfig
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.UUID

/**
 * Android Layer 2 bridge:
 * - Converts between the current UI [Book] model and Layer 2 [TertapFile] without losing
 *   unknown JSON fields or polluting `.tertap` with cursor/scroll state.
 * - Safely resolves `OpenableColumns.DISPLAY_NAME` and size from `content://` URIs.
 * - Imports external `.tertap` URIs (from `ACTION_VIEW` or SAF `ACTION_OPEN_DOCUMENT`) with
 *   strict size caps and schema validation.
 * - Exports `.tertap` files via SAF `ACTION_CREATE_DOCUMENT`.
 * - Shares `.tertap` files via `FileProvider` with human-readable sanitized filenames (`gönder tertap`).
 */
internal object TertapAndroidBridge {
    private const val EXTRA_AUTHOR = "author"
    private const val EXTRA_STATUS = "status"
    private const val EXTRA_ALIGN = "align"
    private const val EXTRA_INDENT = "indent"
    private const val EXTRA_PAGE_ID = "pageId"

    @JvmStatic
    fun bookToTertapFile(
        book: Book,
        fontMode: FontMode,
        deviceId: String,
        preserved: TertapFile? = null,
    ): TertapFile {
        val paragraphs = ArrayList<StyledParagraph>()
        val paragraphExtras = ArrayList<Map<String, JsonValue>>()

        var globalIndex = 0
        for (page in book.pages) {
            for (p in page.lines) {
                val preservedPara = preserved?.document?.takeIf { globalIndex < it.paragraphCount }
                    ?.paragraph(globalIndex)
                val styled = if (preservedPara != null && preservedPara.text == p.text) {
                    preservedPara
                } else {
                    StyledParagraph.plain(p.text)
                }
                paragraphs.add(styled)

                val pExtra = LinkedHashMap<String, JsonValue>()
                preserved?.paragraphExtra(globalIndex)?.let { pExtra.putAll(it) }
                pExtra[EXTRA_ALIGN] = JsonValue.Str(p.align.name)
                pExtra[EXTRA_INDENT] = JsonValue.Bool(p.indent)
                pExtra[EXTRA_PAGE_ID] = JsonValue.Str(page.id)
                paragraphExtras.add(pExtra)
                globalIndex++
            }
        }
        if (paragraphs.isEmpty()) {
            paragraphs.add(StyledParagraph.EMPTY)
            paragraphExtras.add(emptyMap())
        }

        val rootExtras = LinkedHashMap<String, JsonValue>()
        preserved?.extraFields?.let { rootExtras.putAll(it) }
        if (book.author.isNotEmpty()) {
            rootExtras[EXTRA_AUTHOR] = JsonValue.Str(book.author)
        } else {
            rootExtras.remove(EXTRA_AUTHOR)
        }
        rootExtras[EXTRA_STATUS] = JsonValue.Str(book.status.name)

        val settings = TertapSettings(
            fontMode = fontMode,
            extraFields = preserved?.settings?.extraFields ?: emptyMap(),
        )

        return TertapFile(
            schemaVersion = preserved?.schemaVersion ?: TertapFileFormat.CURRENT_SCHEMA_VERSION,
            documentId = book.id,
            title = book.title,
            createdAt = book.createdAt,
            updatedAt = book.updatedAt,
            deviceId = deviceId,
            settings = settings,
            document = TertapDocument(paragraphs),
            paragraphExtras = paragraphExtras,
            extraFields = rootExtras,
        ).withComputedHash()
    }

    @JvmStatic
    fun tertapFileToBook(file: TertapFile, session: DocumentSession?): Book {
        val book = Book(file.documentId, file.title)
        book.author = (file.extraFields[EXTRA_AUTHOR] as? JsonValue.Str)?.value ?: ""
        val statusName = (file.extraFields[EXTRA_STATUS] as? JsonValue.Str)?.value
        book.status = try {
            if (statusName != null) Book.Status.valueOf(statusName) else Book.Status.ACTIVE
        } catch (_: IllegalArgumentException) {
            Book.Status.ACTIVE
        }
        book.createdAt = file.createdAt
        book.updatedAt = file.updatedAt

        var currentPageId: String? = null
        var currentLines: MutableList<Book.Paragraph>? = null

        for (i in 0 until file.document.paragraphCount) {
            val sp = file.document.paragraph(i)
            val extras = file.paragraphExtra(i)
            val pageId = (extras[EXTRA_PAGE_ID] as? JsonValue.Str)?.value
            val align = parseAlign((extras[EXTRA_ALIGN] as? JsonValue.Str)?.value)
            val indent = (extras[EXTRA_INDENT] as? JsonValue.Bool)?.value ?: false

            val effectivePageId = pageId ?: currentPageId ?: UUID.randomUUID().toString()
            if (currentLines == null || effectivePageId != currentPageId) {
                if (currentLines != null && currentPageId != null) {
                    book.pages.add(Book.Page(currentPageId, currentLines))
                }
                currentPageId = effectivePageId
                currentLines = ArrayList()
            }
            currentLines.add(Book.Paragraph(sp.text, align, indent))
        }
        if (currentLines != null && currentPageId != null) {
            book.pages.add(Book.Page(currentPageId, currentLines))
        }
        if (book.pages.isEmpty()) {
            book.pages.add(Book.Page())
        }

        if (session != null) {
            book.position(session.pageIndex, session.paragraphIndex, session.cursorOffset)
        } else {
            book.position(0, 0, 0)
        }
        return book
    }

    private fun parseAlign(raw: String?): Book.Align = try {
        if (raw != null) Book.Align.valueOf(raw) else Book.Align.J
    } catch (_: IllegalArgumentException) {
        Book.Align.J
    }

    /** Safely reads `OpenableColumns.DISPLAY_NAME` for a `content://` or `file://` URI. */
    @JvmStatic
    fun resolveDisplayName(context: Context, uri: Uri): String? {
        if ("content".equals(uri.scheme, ignoreCase = true)) {
            try {
                context.contentResolver.query(
                    uri,
                    arrayOf(OpenableColumns.DISPLAY_NAME),
                    null,
                    null,
                    null,
                )?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        if (idx >= 0 && !cursor.isNull(idx)) {
                            val name = cursor.getString(idx)
                            if (!name.isNullOrBlank()) return name
                        }
                    }
                }
            } catch (_: Exception) {
                // Fall back to URI path segment below.
            }
        }
        return uri.lastPathSegment?.substringAfterLast('/')?.takeIf { it.isNotBlank() }
    }

    /** Safely reads `OpenableColumns.SIZE` if the provider reports it, or `-1L` if unknown. */
    @JvmStatic
    fun resolveFileSize(context: Context, uri: Uri): Long {
        if ("content".equals(uri.scheme, ignoreCase = true)) {
            try {
                context.contentResolver.query(
                    uri,
                    arrayOf(OpenableColumns.SIZE),
                    null,
                    null,
                    null,
                )?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val idx = cursor.getColumnIndex(OpenableColumns.SIZE)
                        if (idx >= 0 && !cursor.isNull(idx)) {
                            return cursor.getLong(idx)
                        }
                    }
                }
            } catch (_: Exception) {
                return -1L
            }
        } else if ("file".equals(uri.scheme, ignoreCase = true)) {
            val path = uri.path
            if (path != null) {
                val f = File(path)
                if (f.isFile) return f.length()
            }
        }
        return -1L
    }

    /**
     * Validates and safely imports an external `.tertap` URI via `ContentResolver` + [TertapStorage].
     * Enforces [maxBytes] (10 MB default), strict UTF-8/JSON/schema checks, and conflict copies.
     */
    @JvmStatic
    @JvmOverloads
    fun importFromUri(
        context: Context,
        storage: TertapStorage,
        uri: Uri,
        maxBytes: Long = TertapFileFormat.DEFAULT_MAX_IMPORT_BYTES,
    ): ImportResult {
        val reportedSize = resolveFileSize(context, uri)
        if (reportedSize > maxBytes) {
            return ImportResult.Rejected(
                "Dosya boyutu en fazla ${maxBytes / (1024 * 1024)} MB olabilir",
                ImportRejectCode.FILE_TOO_LARGE,
            )
        }
        return try {
            val stream = context.contentResolver.openInputStream(uri)
                ?: return ImportResult.Rejected("Dosya açılamadı", ImportRejectCode.IO_ERROR)
            stream.use { input ->
                storage.importStream(input, maxBytes)
            }
        } catch (e: SecurityException) {
            ImportResult.Rejected("Dosya okuma izni alınamadı", ImportRejectCode.IO_ERROR)
        } catch (e: Exception) {
            ImportResult.Rejected("Dosya okunamadı: ${e.message ?: "Hata"}", ImportRejectCode.IO_ERROR)
        }
    }

    /** Writes [file] as UTF-8 `.tertap` JSON to a SAF `ACTION_CREATE_DOCUMENT` URI. */
    @JvmStatic
    @Throws(IOException::class)
    fun exportToUri(context: Context, uri: Uri, file: TertapFile) {
        val bytes = TertapSerializer.serialize(file)
        val out = context.contentResolver.openOutputStream(uri, "wt")
            ?: throw IOException("Hedef dosya açılamadı")
        out.use { stream ->
            stream.write(bytes)
            stream.flush()
        }
    }

    /** Creates an SAF `ACTION_OPEN_DOCUMENT` intent for picking a `.tertap` file. */
    @JvmStatic
    fun createOpenDocumentIntent(): Intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
        addCategory(Intent.CATEGORY_OPENABLE)
        type = "*/*"
        putExtra(
            Intent.EXTRA_MIME_TYPES,
            arrayOf(
                TertapFileFormat.MIME_TYPE_TERTAP,
                "application/octet-stream",
                "application/json",
                "text/plain",
            ),
        )
    }

    /** Creates an SAF `ACTION_CREATE_DOCUMENT` intent prefilled with a safe `.tertap` filename. */
    @JvmStatic
    fun createExportDocumentIntent(title: String?): Intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
        addCategory(Intent.CATEGORY_OPENABLE)
        type = "application/octet-stream"
        putExtra(Intent.EXTRA_TITLE, TertapFileFormat.safeShareFileName(title))
    }

    /**
     * Stages a fresh UTF-8 `.tertap` copy under `cacheDir/shared/{safeShareFileName}` and builds
     * a `FileProvider`-backed `ACTION_SEND` intent for the `gönder tertap` command.
     */
    @JvmStatic
    @Throws(IOException::class)
    fun createShareIntent(context: Context, file: TertapFile): Intent {
        val shareDir = File(context.cacheDir, "shared")
        if (!shareDir.exists() && !shareDir.mkdirs() && !shareDir.isDirectory) {
            throw IOException("Paylaşım önbelleği oluşturulamadı")
        }
        val fileName = TertapFileFormat.safeShareFileName(file.title)
        val staged = File(shareDir, fileName)
        val bytes = TertapSerializer.serialize(file)
        FileOutputStream(staged).use { out ->
            out.write(bytes)
            out.flush()
            out.fd.sync()
        }

        val authority = "${BuildConfig.APPLICATION_ID}.fileprovider"
        val contentUri = FileProvider.getUriForFile(context, authority, staged)

        return Intent(Intent.ACTION_SEND).apply {
            type = "application/octet-stream"
            putExtra(Intent.EXTRA_STREAM, contentUri)
            putExtra(Intent.EXTRA_SUBJECT, file.title)
            putExtra(Intent.EXTRA_TITLE, fileName)
            clipData = ClipData.newRawUri(fileName, contentUri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }

    /**
     * Stages a UTF-8 plain-text `.txt` copy under `cacheDir/shared/{safeName}.txt` and builds
     * a `FileProvider`-backed `ACTION_SEND` intent for the `gönder txt` command.
     */
    @JvmStatic
    @Throws(IOException::class)
    fun createShareTxtIntent(context: Context, title: String?, plainText: String): Intent {
        val shareDir = File(context.cacheDir, "shared")
        if (!shareDir.exists() && !shareDir.mkdirs() && !shareDir.isDirectory) {
            throw IOException("Paylaşım önbelleği oluşturulamadı")
        }
        val tertapName = TertapFileFormat.safeShareFileName(title)
        val txtName = if (tertapName.endsWith(TertapFileFormat.FILE_EXTENSION)) {
            tertapName.removeSuffix(TertapFileFormat.FILE_EXTENSION) + ".txt"
        } else {
            "$tertapName.txt"
        }
        val staged = File(shareDir, txtName)
        val bytes = plainText.toByteArray(Charsets.UTF_8)
        FileOutputStream(staged).use { out ->
            out.write(bytes)
            out.flush()
            out.fd.sync()
        }

        val authority = "${BuildConfig.APPLICATION_ID}.fileprovider"
        val contentUri = FileProvider.getUriForFile(context, authority, staged)

        return Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_STREAM, contentUri)
            putExtra(Intent.EXTRA_SUBJECT, title ?: "Tertap")
            putExtra(Intent.EXTRA_TITLE, txtName)
            clipData = ClipData.newRawUri(txtName, contentUri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }

    /** Creates an SAF `ACTION_CREATE_DOCUMENT` intent prefilled with a safe A5 `.pdf` filename. */
    @JvmStatic
    fun createExportPdfIntent(title: String?): Intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
        addCategory(Intent.CATEGORY_OPENABLE)
        type = "application/pdf"
        putExtra(Intent.EXTRA_TITLE, com.tertap.core.editor.A5Paginator.safePdfFileName(title))
    }

    /** Creates an SAF `ACTION_CREATE_DOCUMENT` intent prefilled with a safe 300 DPI `.png` filename. */
    @JvmStatic
    fun createExportPngIntent(title: String?, pageNumber: Int): Intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
        addCategory(Intent.CATEGORY_OPENABLE)
        type = "image/png"
        putExtra(Intent.EXTRA_TITLE, com.tertap.core.editor.A5Paginator.safePngFileName(title, pageNumber))
    }

    /** Removes old temporary `.pdf` / `.png` files from `cacheDir/shared/` before staging a fresh export. */
    @JvmStatic
    fun cleanupTempExports(shareDir: File) {
        val existing = shareDir.listFiles() ?: return
        for (f in existing) {
            if (!f.isFile) continue
            val lower = f.name.lowercase(java.util.Locale.US)
            if (lower.endsWith(".pdf") || lower.endsWith(".png")) {
                f.delete()
            }
        }
    }

    /** Stages a print-ready A5 `.pdf` under `cacheDir/shared/` and builds a `FileProvider` share Intent. */
    @JvmStatic
    @Throws(IOException::class)
    fun createSharePdfIntent(
        context: Context,
        title: String?,
        result: com.tertap.core.editor.A5PaginationResult,
        renderer: A5PageRenderer,
    ): Intent {
        val shareDir = ensureShareDir(context)
        cleanupTempExports(shareDir)
        val fileName = com.tertap.core.editor.A5Paginator.safePdfFileName(title)
        val staged = File(shareDir, fileName)
        FileOutputStream(staged).use { out ->
            renderer.renderPdf(result, out)
            out.fd.sync()
        }
        return buildShareFileIntent(context, staged, "application/pdf", title ?: "Tertap", fileName)
    }

    /** Stages a 300 DPI A5 `.png` under `cacheDir/shared/` and builds a `FileProvider` share Intent. */
    @JvmStatic
    @Throws(IOException::class)
    fun createSharePngIntent(
        context: Context,
        title: String?,
        page: com.tertap.core.editor.A5Page,
        spec: com.tertap.core.editor.A5PrintSpec,
        renderer: A5PageRenderer,
    ): Intent {
        val shareDir = ensureShareDir(context)
        cleanupTempExports(shareDir)
        val fileName = com.tertap.core.editor.A5Paginator.safePngFileName(title, page.pageNumber)
        val staged = File(shareDir, fileName)
        FileOutputStream(staged).use { out ->
            renderer.renderPng(page, spec, out)
            out.fd.sync()
        }
        return buildShareFileIntent(context, staged, "image/png", title ?: "Tertap", fileName)
    }

    private fun ensureShareDir(context: Context): File {
        val shareDir = File(context.cacheDir, "shared")
        if (!shareDir.exists() && !shareDir.mkdirs() && !shareDir.isDirectory) {
            throw IOException("Paylaşım önbelleği oluşturulamadı")
        }
        return shareDir
    }

    private fun buildShareFileIntent(
        context: Context,
        staged: File,
        mimeType: String,
        subject: String,
        fileName: String,
    ): Intent {
        val authority = "${BuildConfig.APPLICATION_ID}.fileprovider"
        val contentUri = FileProvider.getUriForFile(context, authority, staged)
        return Intent(Intent.ACTION_SEND).apply {
            type = mimeType
            putExtra(Intent.EXTRA_STREAM, contentUri)
            putExtra(Intent.EXTRA_SUBJECT, subject)
            putExtra(Intent.EXTRA_TITLE, fileName)
            clipData = ClipData.newRawUri(fileName, contentUri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }
}
