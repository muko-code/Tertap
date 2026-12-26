package com.tertap.core.storage

import com.tertap.core.document.TertapDocument
import com.tertap.core.text.TurkishTextRules
import com.tertap.core.typography.FontMode
import java.text.Normalizer
import java.util.UUID

/** Thrown when a `.tertap` payload violates the expected schema or safety rules. */
class TertapFormatException(message: String, cause: Throwable? = null) : RuntimeException(message, cause)

/**
 * Document-level settings persisted inside `.tertap` (`settings` object).
 *
 * Unknown future keys (e.g., Layer 7 `pageMode`, margins, etc.) are retained
 * verbatim in [extraFields] so forward/backward compatibility never drops data.
 */
data class TertapSettings @JvmOverloads constructor(
    val fontMode: FontMode = FontMode.DEFAULT,
    val extraFields: Map<String, JsonValue> = emptyMap(),
)

/**
 * In-memory representation of a versioned `.tertap` document file.
 *
 * Designed for local atomic persistence, conflict-safe import, and future cloud
 * sync readiness (Layer 7+):
 * - [contentHash] depends ONLY on canonical `(title, settings, paragraphs)` content;
 *   [updatedAt], [deviceId], and transient cursor/scroll state are excluded.
 * - [extraFields] (root), [settings].extraFields, and [paragraphExtras] preserve
 *   unknown JSON fields verbatim across read/write cycles.
 */
data class TertapFile @JvmOverloads constructor(
    val schemaVersion: Int = TertapFileFormat.CURRENT_SCHEMA_VERSION,
    val documentId: String = UUID.randomUUID().toString(),
    val title: String = TertapFileFormat.DEFAULT_TITLE,
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = createdAt,
    val deviceId: String = "",
    val settings: TertapSettings = TertapSettings(),
    val document: TertapDocument = TertapDocument(),
    val contentHash: String = "",
    val paragraphExtras: List<Map<String, JsonValue>> = emptyList(),
    val extraFields: Map<String, JsonValue> = emptyMap(),
) {
    /** Returns a copy with [contentHash] recomputed canonically from current content. */
    fun withComputedHash(): TertapFile = copy(contentHash = TertapSerializer.computeContentHash(this))

    /** Returns the unknown-field map for paragraph [index], or empty map if none. */
    fun paragraphExtra(index: Int): Map<String, JsonValue> =
        if (index in paragraphExtras.indices) paragraphExtras[index] else emptyMap()
}

/** Constants, title derivation, documentId validation, and safe share-filename rules for `.tertap`. */
object TertapFileFormat {
    const val CURRENT_SCHEMA_VERSION: Int = 1
    const val FILE_EXTENSION: String = ".tertap"
    const val BACKUP_EXTENSION: String = ".tertap.bak"
    const val MIME_TYPE_TERTAP: String = "application/vnd.tertap+json"
    const val DEFAULT_TITLE: String = "Adsız Belge"
    const val DEFAULT_SHARE_BASENAME: String = "Tertap_Belge"
    const val DEFAULT_MAX_IMPORT_BYTES: Long = 10L * 1024L * 1024L // 10 MB

    private val SAFE_DOCUMENT_ID = Regex("^[A-Za-z0-9][A-Za-z0-9_-]{0,127}$")
    private const val MAX_SHARE_STEM_LENGTH = 64

    /** Validates that [documentId] cannot traverse directories or break filenames. */
    @JvmStatic
    fun isValidDocumentId(documentId: String?): Boolean =
        documentId != null && SAFE_DOCUMENT_ID.matches(documentId)

    /**
     * Resolves a document title:
     * 1. Non-blank [explicitTitle] (trimmed + NFC), otherwise
     * 2. First `#` (level 1) heading in [document], or first non-blank heading of any level, otherwise
     * 3. [DEFAULT_TITLE] (`"Adsız Belge"`).
     */
    @JvmStatic
    fun resolveTitle(explicitTitle: String?, document: TertapDocument): String {
        val trimmed = explicitTitle?.let { TurkishTextRules.nfc(it).trim() }.orEmpty()
        if (trimmed.isNotEmpty()) return trimmed
        val headings = document.headings()
        val h1 = headings.firstOrNull { it.level == 1 && it.title.isNotBlank() }
        if (h1 != null) return h1.title
        val anyHeading = headings.firstOrNull { it.title.isNotBlank() }
        if (anyHeading != null) return anyHeading.title
        return DEFAULT_TITLE
    }

    /**
     * Generates a filesystem-safe, human-readable `.tertap` share filename from [title].
     *
     * Examples:
     * - `"Kitap Adı"` → `"Kitap_Adi.tertap"`
     * - `""` / `"   "` / `"///"` → `"Tertap_Belge.tertap"`
     */
    @JvmStatic
    fun safeShareFileName(title: String?): String {
        val raw = title?.trim().orEmpty()
        if (raw.isEmpty()) return "$DEFAULT_SHARE_BASENAME$FILE_EXTENSION"

        val transliterated = StringBuilder(raw.length)
        for (ch in TurkishTextRules.nfc(raw)) {
            when (ch) {
                'ç' -> transliterated.append('c')
                'Ç' -> transliterated.append('C')
                'ğ' -> transliterated.append('g')
                'Ğ' -> transliterated.append('G')
                'ı' -> transliterated.append('i')
                'İ' -> transliterated.append('I')
                'ö' -> transliterated.append('o')
                'Ö' -> transliterated.append('O')
                'ş' -> transliterated.append('s')
                'Ş' -> transliterated.append('S')
                'ü' -> transliterated.append('u')
                'Ü' -> transliterated.append('U')
                else -> transliterated.append(ch)
            }
        }
        // Strip remaining combining diacritics (e.g. â -> a, ê -> e) for ASCII-safe filenames.
        val decomposed = Normalizer.normalize(transliterated.toString(), Normalizer.Form.NFD)
        val cleaned = StringBuilder(decomposed.length)
        var lastUnderscore = false
        for (ch in decomposed) {
            if (Character.getType(ch) == Character.NON_SPACING_MARK.toInt()) continue
            val isSafe = (ch in 'A'..'Z') || (ch in 'a'..'z') || (ch in '0'..'9') || ch == '-'
            if (isSafe) {
                cleaned.append(ch)
                lastUnderscore = false
            } else if (!lastUnderscore) {
                cleaned.append('_')
                lastUnderscore = true
            }
        }
        var stem = cleaned.toString().trim('_', '-', '.')
        if (stem.length > MAX_SHARE_STEM_LENGTH) {
            stem = stem.substring(0, MAX_SHARE_STEM_LENGTH).trim('_', '-', '.')
        }
        if (stem.isEmpty()) stem = DEFAULT_SHARE_BASENAME
        return "$stem$FILE_EXTENSION"
    }
}
