package com.tertap.core.storage

import java.math.BigDecimal
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets

/** Thrown when input is not valid UTF-8 or does not conform to RFC 8259 JSON. */
class JsonParseException(message: String, cause: Throwable? = null) : RuntimeException(message, cause)

/**
 * Dependency-free RFC 8259 JSON AST used by Layer 2 for:
 * - strict validation of external `.tertap` files;
 * - lossless preservation of unknown future fields at root, `settings` and paragraph levels;
 * - deterministic canonical serialization for `contentHash`.
 */
sealed class JsonValue {
    data class Obj(val entries: Map<String, JsonValue>) : JsonValue() {
        operator fun get(key: String): JsonValue? = entries[key]
        fun stringOrNull(key: String): String? = (entries[key] as? Str)?.value
        fun longOrNull(key: String): Long? = (entries[key] as? Num)?.longOrNull()
        fun intOrNull(key: String): Int? = (entries[key] as? Num)?.intOrNull()
        fun boolOrNull(key: String): Boolean? = (entries[key] as? Bool)?.value
        fun objOrNull(key: String): Obj? = entries[key] as? Obj
        fun arrOrNull(key: String): Arr? = entries[key] as? Arr
    }

    data class Arr(val items: List<JsonValue>) : JsonValue()
    data class Str(val value: String) : JsonValue()

    data class Num(val raw: String) : JsonValue() {
        init {
            require(raw.isNotEmpty()) { "Empty JSON number" }
        }

        fun longOrNull(): Long? = raw.toLongOrNull()
        fun intOrNull(): Int? = raw.toIntOrNull()
        fun doubleValue(): Double = raw.toDouble()
        fun bigDecimal(): BigDecimal = BigDecimal(raw)

        companion object {
            fun of(value: Int): Num = Num(value.toString())
            fun of(value: Long): Num = Num(value.toString())
        }
    }

    data class Bool(val value: Boolean) : JsonValue()
    object Null : JsonValue() {
        override fun toString(): String = "JsonValue.Null"
    }

    /** Human-readable UTF-8 JSON with 2-space indentation. */
    fun toPrettyJson(): String = StringBuilder(256).also { writeTo(it, pretty = true, canonical = false, depth = 0) }.toString()

    /** Compact, key-sorted canonical JSON for deterministic hashing. */
    fun toCanonicalJson(): String = StringBuilder(256).also { writeTo(it, pretty = false, canonical = true, depth = 0) }.toString()

    private fun writeTo(sb: StringBuilder, pretty: Boolean, canonical: Boolean, depth: Int) {
        when (this) {
            Null -> sb.append("null")
            is Bool -> sb.append(if (value) "true" else "false")
            is Num -> sb.append(if (canonical) canonicalNumber(raw) else raw)
            is Str -> writeString(sb, value)
            is Arr -> {
                if (items.isEmpty()) {
                    sb.append("[]")
                    return
                }
                sb.append('[')
                for (i in items.indices) {
                    if (i > 0) sb.append(',')
                    if (pretty) {
                        sb.append('\n')
                        indent(sb, depth + 1)
                    }
                    items[i].writeTo(sb, pretty, canonical, depth + 1)
                }
                if (pretty) {
                    sb.append('\n')
                    indent(sb, depth)
                }
                sb.append(']')
            }
            is Obj -> {
                if (entries.isEmpty()) {
                    sb.append("{}")
                    return
                }
                val ordered = if (canonical) entries.entries.sortedBy { it.key } else entries.entries.toList()
                sb.append('{')
                for (i in ordered.indices) {
                    if (i > 0) sb.append(',')
                    if (pretty) {
                        sb.append('\n')
                        indent(sb, depth + 1)
                    }
                    writeString(sb, ordered[i].key)
                    sb.append(if (pretty) ": " else ":")
                    ordered[i].value.writeTo(sb, pretty, canonical, depth + 1)
                }
                if (pretty) {
                    sb.append('\n')
                    indent(sb, depth)
                }
                sb.append('}')
            }
        }
    }

    companion object {
        private const val MAX_DEPTH = 64

        /** Strictly decodes UTF-8 bytes (rejects malformed sequences) and parses JSON. */
        @JvmStatic
        fun parseUtf8(bytes: ByteArray): JsonValue {
            val text = try {
                val decoder = StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                decoder.decode(ByteBuffer.wrap(bytes)).toString()
            } catch (e: CharacterCodingException) {
                throw JsonParseException("Invalid UTF-8 encoding", e)
            }
            // Strip optional UTF-8 BOM at byte 0 if present.
            val clean = if (text.isNotEmpty() && text[0] == '\uFEFF') text.substring(1) else text
            return parse(clean)
        }

        /** Strictly parses RFC 8259 JSON; rejects trailing tokens or excessive nesting. */
        @JvmStatic
        fun parse(text: String): JsonValue {
            val parser = Parser(text)
            val value = parser.parseValue(0)
            parser.skipWhitespace()
            if (!parser.eof()) {
                throw JsonParseException("Unexpected trailing character at index ${parser.pos}")
            }
            return value
        }

        private fun indent(sb: StringBuilder, depth: Int) {
            repeat(depth) { sb.append("  ") }
        }

        private fun canonicalNumber(raw: String): String {
            val bd = BigDecimal(raw).stripTrailingZeros()
            return if (bd.signum() == 0) "0" else bd.toPlainString()
        }

        private fun writeString(sb: StringBuilder, s: String) {
            sb.append('"')
            for (i in 0 until s.length) {
                val c = s[i]
                when (c) {
                    '"' -> sb.append("\\\"")
                    '\\' -> sb.append("\\\\")
                    '\b' -> sb.append("\\b")
                    '\u000C' -> sb.append("\\f")
                    '\n' -> sb.append("\\n")
                    '\r' -> sb.append("\\r")
                    '\t' -> sb.append("\\t")
                    else -> if (c.code < 0x20) {
                        sb.append("\\u")
                        val hex = c.code.toString(16).padStart(4, '0')
                        sb.append(hex)
                    } else {
                        sb.append(c)
                    }
                }
            }
            sb.append('"')
        }
    }

    private class Parser(private val src: String) {
        var pos: Int = 0

        fun eof(): Boolean = pos >= src.length

        fun skipWhitespace() {
            while (pos < src.length) {
                when (src[pos]) {
                    ' ', '\t', '\r', '\n' -> pos++
                    else -> return
                }
            }
        }

        fun parseValue(depth: Int): JsonValue {
            if (depth > MAX_DEPTH) throw JsonParseException("JSON nesting depth exceeds $MAX_DEPTH")
            skipWhitespace()
            if (eof()) throw JsonParseException("Unexpected end of JSON input")
            return when (val c = src[pos]) {
                '{' -> parseObject(depth + 1)
                '[' -> parseArray(depth + 1)
                '"' -> Str(parseString())
                't' -> parseLiteral("true", Bool(true))
                'f' -> parseLiteral("false", Bool(false))
                'n' -> parseLiteral("null", Null)
                '-', in '0'..'9' -> parseNumber()
                else -> throw JsonParseException("Unexpected character '$c' at index $pos")
            }
        }

        private fun parseObject(depth: Int): Obj {
            pos++ // '{'
            skipWhitespace()
            val map = LinkedHashMap<String, JsonValue>()
            if (!eof() && src[pos] == '}') {
                pos++
                return Obj(map)
            }
            while (true) {
                skipWhitespace()
                if (eof() || src[pos] != '"') throw JsonParseException("Expected object key at index $pos")
                val key = parseString()
                skipWhitespace()
                if (eof() || src[pos] != ':') throw JsonParseException("Expected ':' after key '$key' at index $pos")
                pos++
                val value = parseValue(depth)
                map[key] = value
                skipWhitespace()
                if (eof()) throw JsonParseException("Unterminated JSON object")
                when (src[pos]) {
                    ',' -> pos++
                    '}' -> {
                        pos++
                        return Obj(map)
                    }
                    else -> throw JsonParseException("Expected ',' or '}' at index $pos")
                }
            }
        }

        private fun parseArray(depth: Int): Arr {
            pos++ // '['
            skipWhitespace()
            val list = ArrayList<JsonValue>()
            if (!eof() && src[pos] == ']') {
                pos++
                return Arr(list)
            }
            while (true) {
                list.add(parseValue(depth))
                skipWhitespace()
                if (eof()) throw JsonParseException("Unterminated JSON array")
                when (src[pos]) {
                    ',' -> pos++
                    ']' -> {
                        pos++
                        return Arr(list)
                    }
                    else -> throw JsonParseException("Expected ',' or ']' at index $pos")
                }
            }
        }

        private fun parseString(): String {
            pos++ // opening '"'
            val sb = StringBuilder()
            while (pos < src.length) {
                val c = src[pos++]
                when {
                    c == '"' -> return sb.toString()
                    c == '\\' -> {
                        if (eof()) throw JsonParseException("Unterminated escape sequence")
                        when (val esc = src[pos++]) {
                            '"' -> sb.append('"')
                            '\\' -> sb.append('\\')
                            '/' -> sb.append('/')
                            'b' -> sb.append('\b')
                            'f' -> sb.append('\u000C')
                            'n' -> sb.append('\n')
                            'r' -> sb.append('\r')
                            't' -> sb.append('\t')
                            'u' -> {
                                if (pos + 4 > src.length) throw JsonParseException("Truncated \\u escape at index $pos")
                                val hex = src.substring(pos, pos + 4)
                                val code = hex.toIntOrNull(16)
                                    ?: throw JsonParseException("Invalid \\u escape '\\u$hex' at index $pos")
                                sb.append(code.toChar())
                                pos += 4
                            }
                            else -> throw JsonParseException("Invalid escape '\\$esc' at index ${pos - 1}")
                        }
                    }
                    c.code < 0x20 -> throw JsonParseException("Unescaped control character U+${c.code.toString(16)} at index ${pos - 1}")
                    else -> sb.append(c)
                }
            }
            throw JsonParseException("Unterminated JSON string")
        }

        private fun parseNumber(): Num {
            val start = pos
            if (src[pos] == '-') pos++
            if (eof()) throw JsonParseException("Invalid number at index $start")
            if (src[pos] == '0') {
                pos++
            } else if (src[pos] in '1'..'9') {
                while (!eof() && src[pos] in '0'..'9') pos++
            } else {
                throw JsonParseException("Invalid number at index $pos")
            }
            if (!eof() && src[pos] == '.') {
                pos++
                if (eof() || src[pos] !in '0'..'9') throw JsonParseException("Invalid fractional number at index $pos")
                while (!eof() && src[pos] in '0'..'9') pos++
            }
            if (!eof() && (src[pos] == 'e' || src[pos] == 'E')) {
                pos++
                if (!eof() && (src[pos] == '+' || src[pos] == '-')) pos++
                if (eof() || src[pos] !in '0'..'9') throw JsonParseException("Invalid exponent at index $pos")
                while (!eof() && src[pos] in '0'..'9') pos++
            }
            return Num(src.substring(start, pos))
        }

        private fun parseLiteral(expected: String, result: JsonValue): JsonValue {
            if (!src.startsWith(expected, pos)) {
                throw JsonParseException("Expected '$expected' at index $pos")
            }
            pos += expected.length
            return result
        }
    }
}
