package com.tertap.core.storage

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.util.UUID

/**
 * Transient per-document viewing/editing position kept OUTSIDE `.tertap` files
 * so cursor and scroll movements never dirty the document or alter `contentHash`.
 */
data class DocumentSession @JvmOverloads constructor(
    val pageIndex: Int = 0,
    val paragraphIndex: Int = 0,
    val cursorOffset: Int = 0,
    val scrollY: Int = 0,
    val scrollYPt: Float = 0f,
)

/**
 * Lightweight local session store (`tertap_session.json`) completely decoupled
 * from `.tertap` document files.
 *
 * Persists:
 * - [deviceId]: anonymous installation UUID generated once per install;
 * - [lastDocumentId]: the last opened document for seamless restart recovery;
 * - per-document [DocumentSession] (page, paragraph, cursor offset, logical scroll Y in pt).
 */
class TertapSessionStore(baseDir: File) {
    private val sessionFile = File(baseDir, SESSION_FILE_NAME)
    private val tempFile = File(baseDir, "$SESSION_FILE_NAME.tmp")
    private val lock = Any()

    private var cachedDeviceId: String? = null
    private var cachedLastDocumentId: String? = null
    private val sessions = LinkedHashMap<String, DocumentSession>()
    private var loaded = false

    /** Returns the persistent anonymous installation UUID, generating it once if absent. */
    fun deviceId(): String = synchronized(lock) {
        ensureLoaded()
        cachedDeviceId?.takeIf { it.isNotBlank() }?.let { return it }
        val generated = UUID.randomUUID().toString()
        cachedDeviceId = generated
        persistLocked()
        generated
    }

    /** Returns the last opened documentId, or `null` if none / closed. */
    fun lastDocumentId(): String? = synchronized(lock) {
        ensureLoaded()
        cachedLastDocumentId
    }

    /** Updates [lastDocumentId] and persists atomically. */
    fun setLastDocumentId(documentId: String?) = synchronized(lock) {
        ensureLoaded()
        if (cachedLastDocumentId == documentId) return
        cachedLastDocumentId = documentId
        persistLocked()
    }

    /** Returns the stored cursor/scroll session for [documentId], or `null`. */
    fun sessionFor(documentId: String): DocumentSession? = synchronized(lock) {
        ensureLoaded()
        sessions[documentId]
    }

    /** Updates the cursor/scroll session for [documentId] and persists atomically. */
    fun saveSession(documentId: String, session: DocumentSession) = synchronized(lock) {
        ensureLoaded()
        if (sessions[documentId] == session) return
        sessions[documentId] = session
        persistLocked()
    }

    /** Removes session data for a deleted document. */
    fun removeSession(documentId: String) = synchronized(lock) {
        ensureLoaded()
        val removed = sessions.remove(documentId) != null
        val clearedLast = if (cachedLastDocumentId == documentId) {
            cachedLastDocumentId = null
            true
        } else false
        if (removed || clearedLast) persistLocked()
    }

    /** Removes any leftover `tertap_session.json.tmp` file on startup. */
    fun cleanupStaleTemp(): Boolean = synchronized(lock) {
        tempFile.exists() && tempFile.delete()
    }

    private fun ensureLoaded() {
        if (loaded) return
        loaded = true
        if (!sessionFile.isFile) return
        try {
            val root = JsonValue.parseUtf8(sessionFile.readBytes()) as? JsonValue.Obj ?: return
            cachedDeviceId = root.stringOrNull("deviceId")?.takeIf { it.isNotBlank() }
            cachedLastDocumentId = root.stringOrNull("lastDocumentId")?.takeIf { it.isNotBlank() }
            val mapObj = root.objOrNull("sessions")
            if (mapObj != null) {
                for ((docId, raw) in mapObj.entries) {
                    val obj = raw as? JsonValue.Obj ?: continue
                    val scrollPt = (obj["scrollYPt"] as? JsonValue.Num)?.doubleValue()?.toFloat() ?: 0f
                    sessions[docId] = DocumentSession(
                        pageIndex = obj.intOrNull("pageIndex") ?: 0,
                        paragraphIndex = obj.intOrNull("paragraphIndex") ?: 0,
                        cursorOffset = obj.intOrNull("cursorOffset") ?: 0,
                        scrollY = obj.intOrNull("scrollY") ?: 0,
                        scrollYPt = if (scrollPt.isFinite() && scrollPt >= 0f) scrollPt else 0f,
                    )
                }
            }
        } catch (_: Exception) {
            // Corrupted session file is non-fatal: document files remain untouched.
        }
    }

    private fun persistLocked() {
        val parent = sessionFile.parentFile
        if (parent != null && !parent.exists()) parent.mkdirs()
        val sessionsJson = LinkedHashMap<String, JsonValue>()
        for ((docId, s) in sessions) {
            val safeScrollPt = if (s.scrollYPt.isFinite() && s.scrollYPt >= 0f) s.scrollYPt else 0f
            sessionsJson[docId] = JsonValue.Obj(
                linkedMapOf(
                    "pageIndex" to JsonValue.Num.of(s.pageIndex),
                    "paragraphIndex" to JsonValue.Num.of(s.paragraphIndex),
                    "cursorOffset" to JsonValue.Num.of(s.cursorOffset),
                    "scrollY" to JsonValue.Num.of(s.scrollY),
                    "scrollYPt" to JsonValue.Num(String.format(java.util.Locale.ROOT, "%.2f", safeScrollPt)),
                ),
            )
        }
        val root = LinkedHashMap<String, JsonValue>()
        cachedDeviceId?.let { root["deviceId"] = JsonValue.Str(it) }
        cachedLastDocumentId?.let { root["lastDocumentId"] = JsonValue.Str(it) }
        root["sessions"] = JsonValue.Obj(sessionsJson)

        val bytes = JsonValue.Obj(root).toPrettyJson().toByteArray(StandardCharsets.UTF_8)
        try {
            FileOutputStream(tempFile).use { out ->
                out.write(bytes)
                out.flush()
                out.fd.sync()
            }
            TertapStorage.atomicMove(tempFile, sessionFile)
        } catch (_: IOException) {
            tempFile.delete()
        }
    }

    companion object {
        const val SESSION_FILE_NAME = "tertap_session.json"
    }
}
