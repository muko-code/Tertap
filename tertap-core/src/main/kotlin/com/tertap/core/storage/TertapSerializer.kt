package com.tertap.core.storage

import com.tertap.core.document.RunStyle
import com.tertap.core.document.StyledParagraph
import com.tertap.core.document.StyledRun
import com.tertap.core.document.TertapDocument
import com.tertap.core.text.TurkishTextRules
import com.tertap.core.typography.FontMode
import java.nio.charset.StandardCharsets
import java.security.MessageDigest

/**
 * Lossless UTF-8 JSON serializer/deserializer for `.tertap` files.
 *
 * Guarantees:
 * - Preserves Layer 1 [TertapDocument] paragraphs and intra-word mixed [RunStyle]s.
 * - Preserves Unicode NFC while NEVER stripping or altering invisible typography
 *   characters (`\u00A0` NBSP, `\u2011` non-breaking hyphen, `\u00AD` soft hyphen).
 * - Computes deterministic SHA-256 [computeContentHash] strictly from canonical
 *   `(title, settings, paragraphs)` — never from `updatedAt`, `deviceId`, or cursor/scroll.
 * - Preserves unknown extra JSON fields at root, `settings`, and paragraph levels verbatim.
 */
object TertapSerializer {
    private const val KEY_SCHEMA_VERSION = "schemaVersion"
    private const val KEY_DOCUMENT_ID = "documentId"
    private const val KEY_TITLE = "title"
    private const val KEY_CREATED_AT = "createdAt"
    private const val KEY_UPDATED_AT = "updatedAt"
    private const val KEY_CONTENT_HASH = "contentHash"
    private const val KEY_DEVICE_ID = "deviceId"
    private const val KEY_SETTINGS = "settings"
    private const val KEY_PARAGRAPHS = "paragraphs"

    private const val KEY_FONT_MODE = "fontMode"
    private const val KEY_RUNS = "runs"
    private const val KEY_TEXT = "text"
    private const val KEY_STYLE = "style"

    private val KNOWN_ROOT_KEYS = setOf(
        KEY_SCHEMA_VERSION,
        KEY_DOCUMENT_ID,
        KEY_TITLE,
        KEY_CREATED_AT,
        KEY_UPDATED_AT,
        KEY_CONTENT_HASH,
        KEY_DEVICE_ID,
        KEY_SETTINGS,
        KEY_PARAGRAPHS,
    )

    private val KNOWN_SETTINGS_KEYS = setOf(KEY_FONT_MODE)
    private val KNOWN_PARAGRAPH_KEYS = setOf(KEY_RUNS, KEY_TEXT)

    /**
     * Computes deterministic lowercase hex SHA-256 over the canonical document content:
     * `title`, `settings` (fontMode + any unknown settings keys), and `paragraphs`
     * (runs + any unknown paragraph keys).
     *
     * Explicitly EXCLUDES `updatedAt`, `createdAt`, `deviceId`, `documentId`,
     * `schemaVersion`, `contentHash`, and any cursor/scroll session data.
     */
    @JvmStatic
    fun computeContentHash(file: TertapFile): String {
        val canonicalObj = JsonValue.Obj(
            linkedMapOf(
                KEY_PARAGRAPHS to paragraphsToJson(file.document, file.paragraphExtras),
                KEY_SETTINGS to settingsToJson(file.settings),
                KEY_TITLE to JsonValue.Str(TurkishTextRules.nfc(file.title)),
            ),
        )
        val canonicalBytes = canonicalObj.toCanonicalJson().toByteArray(StandardCharsets.UTF_8)
        val digest = MessageDigest.getInstance("SHA-256").digest(canonicalBytes)
        val hex = StringBuilder(digest.size * 2)
        for (b in digest) {
            val v = b.toInt() and 0xFF
            hex.append(HEX_CHARS[v ushr 4])
            hex.append(HEX_CHARS[v and 0x0F])
        }
        return hex.toString()
    }

    /** Serializes [file] to human-readable UTF-8 `.tertap` JSON string (recomputing `contentHash`). */
    @JvmStatic
    fun serializeToString(file: TertapFile): String = toJson(file).toPrettyJson()

    /** Serializes [file] to UTF-8 bytes. */
    @JvmStatic
    fun serialize(file: TertapFile): ByteArray = serializeToString(file).toByteArray(StandardCharsets.UTF_8)

    /** Converts [file] to its [JsonValue.Obj] representation, preserving all unknown fields. */
    @JvmStatic
    fun toJson(file: TertapFile): JsonValue.Obj {
        require(TertapFileFormat.isValidDocumentId(file.documentId)) {
            "Invalid documentId: '${file.documentId}'"
        }
        val effectiveTitle = TertapFileFormat.resolveTitle(file.title, file.document)
        val normalizedFile = file.copy(title = effectiveTitle)
        val hash = computeContentHash(normalizedFile)

        val root = LinkedHashMap<String, JsonValue>()
        root[KEY_SCHEMA_VERSION] = JsonValue.Num.of(normalizedFile.schemaVersion)
        root[KEY_DOCUMENT_ID] = JsonValue.Str(normalizedFile.documentId)
        root[KEY_TITLE] = JsonValue.Str(effectiveTitle)
        root[KEY_CREATED_AT] = JsonValue.Num.of(normalizedFile.createdAt)
        root[KEY_UPDATED_AT] = JsonValue.Num.of(normalizedFile.updatedAt)
        root[KEY_CONTENT_HASH] = JsonValue.Str(hash)
        root[KEY_DEVICE_ID] = JsonValue.Str(normalizedFile.deviceId)
        root[KEY_SETTINGS] = settingsToJson(normalizedFile.settings)
        root[KEY_PARAGRAPHS] = paragraphsToJson(normalizedFile.document, normalizedFile.paragraphExtras)

        for ((k, v) in normalizedFile.extraFields) {
            if (k !in KNOWN_ROOT_KEYS) root[k] = v
        }
        return JsonValue.Obj(root)
    }

    /** Strictly decodes UTF-8 bytes and parses a `.tertap` file. */
    @JvmStatic
    fun deserialize(bytes: ByteArray): TertapFile {
        if (bytes.isEmpty()) throw TertapFormatException("Empty .tertap file")
        val value = try {
            JsonValue.parseUtf8(bytes)
        } catch (e: JsonParseException) {
            throw TertapFormatException("Invalid JSON in .tertap file: ${e.message}", e)
        }
        return fromJson(value)
    }

    /** Parses a `.tertap` JSON string. */
    @JvmStatic
    fun deserializeFromString(json: String): TertapFile {
        if (json.isBlank()) throw TertapFormatException("Empty .tertap JSON")
        val value = try {
            JsonValue.parse(json)
        } catch (e: JsonParseException) {
            throw TertapFormatException("Invalid JSON in .tertap file: ${e.message}", e)
        }
        return fromJson(value)
    }

    /** Validates and converts a [JsonValue] into a [TertapFile]. */
    @JvmStatic
    fun fromJson(value: JsonValue): TertapFile {
        val root = value as? JsonValue.Obj
            ?: throw TertapFormatException("Root of .tertap file must be a JSON object")

        val schemaVersion = root.intOrNull(KEY_SCHEMA_VERSION)
            ?: throw TertapFormatException("Missing or invalid '$KEY_SCHEMA_VERSION'")
        if (schemaVersion < 1) {
            throw TertapFormatException("Unsupported '$KEY_SCHEMA_VERSION': $schemaVersion")
        }

        val documentId = root.stringOrNull(KEY_DOCUMENT_ID)?.trim()
            ?: throw TertapFormatException("Missing or invalid '$KEY_DOCUMENT_ID'")
        if (!TertapFileFormat.isValidDocumentId(documentId)) {
            throw TertapFormatException("Unsafe or invalid '$KEY_DOCUMENT_ID': '$documentId'")
        }

        val createdAt = root.longOrNull(KEY_CREATED_AT)
            ?: throw TertapFormatException("Missing or invalid '$KEY_CREATED_AT'")
        val updatedAt = root.longOrNull(KEY_UPDATED_AT)
            ?: throw TertapFormatException("Missing or invalid '$KEY_UPDATED_AT'")
        val deviceId = root.stringOrNull(KEY_DEVICE_ID)
            ?: throw TertapFormatException("Missing or invalid '$KEY_DEVICE_ID'")

        val settingsObj = root.objOrNull(KEY_SETTINGS)
            ?: throw TertapFormatException("Missing or invalid '$KEY_SETTINGS' object")
        val settings = parseSettings(settingsObj)

        val paragraphsArr = root.arrOrNull(KEY_PARAGRAPHS)
            ?: throw TertapFormatException("Missing or invalid '$KEY_PARAGRAPHS' array")

        val paragraphs = ArrayList<StyledParagraph>(maxOf(1, paragraphsArr.items.size))
        val paragraphExtras = ArrayList<Map<String, JsonValue>>(paragraphsArr.items.size)
        for ((index, item) in paragraphsArr.items.withIndex()) {
            val pObj = item as? JsonValue.Obj
                ?: throw TertapFormatException("Paragraph at index $index must be an object")
            val (paragraph, extras) = parseParagraph(pObj, index)
            paragraphs.add(paragraph)
            paragraphExtras.add(extras)
        }
        if (paragraphs.isEmpty()) {
            paragraphs.add(StyledParagraph.EMPTY)
            paragraphExtras.add(emptyMap())
        }

        val document = TertapDocument(paragraphs)
        val rawTitle = root.stringOrNull(KEY_TITLE)
        val title = TertapFileFormat.resolveTitle(rawTitle, document)

        val extraRoot = LinkedHashMap<String, JsonValue>()
        for ((k, v) in root.entries) {
            if (k !in KNOWN_ROOT_KEYS) extraRoot[k] = v
        }

        val assembled = TertapFile(
            schemaVersion = schemaVersion,
            documentId = documentId,
            title = title,
            createdAt = createdAt,
            updatedAt = updatedAt,
            deviceId = deviceId,
            settings = settings,
            document = document,
            contentHash = "",
            paragraphExtras = paragraphExtras,
            extraFields = extraRoot,
        )
        // Always compute canonical contentHash (and validate stored hash format if present).
        val computedHash = computeContentHash(assembled)
        val storedHash = root[KEY_CONTENT_HASH]
        if (storedHash != null && storedHash !is JsonValue.Str) {
            throw TertapFormatException("'$KEY_CONTENT_HASH' must be a string")
        }
        return assembled.copy(contentHash = computedHash)
    }

    private fun settingsToJson(settings: TertapSettings): JsonValue.Obj {
        val map = LinkedHashMap<String, JsonValue>()
        map[KEY_FONT_MODE] = JsonValue.Str(settings.fontMode.id)
        for ((k, v) in settings.extraFields) {
            if (k !in KNOWN_SETTINGS_KEYS) map[k] = v
        }
        return JsonValue.Obj(map)
    }

    private fun parseSettings(obj: JsonValue.Obj): TertapSettings {
        val rawFontMode = obj.stringOrNull(KEY_FONT_MODE)
        val fontMode = FontMode.fromId(rawFontMode) ?: FontMode.DEFAULT
        val extra = LinkedHashMap<String, JsonValue>()
        for ((k, v) in obj.entries) {
            if (k !in KNOWN_SETTINGS_KEYS) extra[k] = v
        }
        return TertapSettings(fontMode = fontMode, extraFields = extra)
    }

    private fun paragraphsToJson(
        document: TertapDocument,
        paragraphExtras: List<Map<String, JsonValue>>,
    ): JsonValue.Arr {
        val items = ArrayList<JsonValue>(document.paragraphCount)
        for (i in 0 until document.paragraphCount) {
            val p = document.paragraph(i)
            val pMap = LinkedHashMap<String, JsonValue>()
            val runsArr = p.runs.map { run ->
                JsonValue.Obj(
                    linkedMapOf(
                        KEY_TEXT to JsonValue.Str(TurkishTextRules.nfc(run.text)),
                        KEY_STYLE to JsonValue.Str(run.style.name),
                    ),
                )
            }
            pMap[KEY_RUNS] = JsonValue.Arr(runsArr)
            val extras = if (i in paragraphExtras.indices) paragraphExtras[i] else emptyMap()
            for ((k, v) in extras) {
                if (k !in KNOWN_PARAGRAPH_KEYS) pMap[k] = v
            }
            items.add(JsonValue.Obj(pMap))
        }
        return JsonValue.Arr(items)
    }

    private fun parseParagraph(obj: JsonValue.Obj, index: Int): Pair<StyledParagraph, Map<String, JsonValue>> {
        val runsArr = obj.arrOrNull(KEY_RUNS)
        val paragraph = if (runsArr != null) {
            val runs = ArrayList<StyledRun>(runsArr.items.size)
            for ((rIdx, item) in runsArr.items.withIndex()) {
                val rObj = item as? JsonValue.Obj
                    ?: throw TertapFormatException("Run $rIdx in paragraph $index must be an object")
                val rawText = rObj.stringOrNull(KEY_TEXT)
                    ?: throw TertapFormatException("Run $rIdx in paragraph $index missing '$KEY_TEXT'")
                if (rawText.any { it == '\n' || it == '\r' || it == '\u2028' || it == '\u2029' }) {
                    throw TertapFormatException("Run $rIdx in paragraph $index contains line break")
                }
                val styleName = rObj.stringOrNull(KEY_STYLE) ?: RunStyle.NORMAL.name
                val style = parseRunStyle(styleName)
                // Preserve NFC while leaving U+00A0, U+2011, U+00AD untouched (NFC never alters them).
                runs.add(StyledRun(TurkishTextRules.nfc(rawText), style))
            }
            StyledParagraph.of(runs).normalized()
        } else {
            val plainText = obj.stringOrNull(KEY_TEXT)
                ?: throw TertapFormatException("Paragraph $index missing '$KEY_RUNS' (and '$KEY_TEXT')")
            if (plainText.any { it == '\n' || it == '\r' || it == '\u2028' || it == '\u2029' }) {
                throw TertapFormatException("Paragraph $index text contains line break")
            }
            StyledParagraph.plain(TurkishTextRules.nfc(plainText)).normalized()
        }

        val extras = LinkedHashMap<String, JsonValue>()
        for ((k, v) in obj.entries) {
            if (k !in KNOWN_PARAGRAPH_KEYS) extras[k] = v
        }
        return paragraph to extras
    }

    private fun parseRunStyle(name: String): RunStyle = when (name.uppercase(java.util.Locale.ROOT)) {
        "NORMAL" -> RunStyle.NORMAL
        "ITALIC" -> RunStyle.ITALIC
        "BOLD" -> RunStyle.BOLD
        "BOLD_ITALIC" -> RunStyle.BOLD_ITALIC
        else -> RunStyle.NORMAL // Forward-compatible fallback for unknown future style names.
    }

    private const val HEX_CHARS = "0123456789abcdef"
}
