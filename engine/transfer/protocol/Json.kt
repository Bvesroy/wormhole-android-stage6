package wormhole.core.transfer.protocol

import wormhole.core.transfer.api.TransferError

/**
 * Minimal, dependency-free JSON value model + parser/serializer for the
 * original file-transfer application messages.
 *
 * Rationale: org.json ships with Android but is absent from the JVM test
 * toolchain; a self-contained codec keeps core free of platform deps while
 * preserving exact wire encoding (compact JSON, UTF-8). It handles the JSON
 * subset produced by upstream's `dict_to_bytes`: objects, arrays, strings,
 * numbers, booleans, null. Unknown keys are preserved as typed values.
 */
sealed class JsonValue {
    data object Null : JsonValue()
    data class Bool(val value: Boolean) : JsonValue()
    data class Num(val value: Double, val raw: String) : JsonValue()
    data class Str(val value: String) : JsonValue()
    data class Arr(val items: List<JsonValue>) : JsonValue()
    data class Obj(val fields: LinkedHashMap<String, JsonValue>) : JsonValue() {
        operator fun get(key: String): JsonValue? = fields[key]
        fun optString(key: String): String? = (fields[key] as? Str)?.value
        fun optLong(key: String, default: Long = -1): Long = when (val v = fields[key]) {
            is Num -> v.value.toLong()
            is Str -> v.value.toLongOrNull() ?: default
            else -> default
        }
        fun optInt(key: String, default: Int = -1): Int = optLong(key, default.toLong()).toInt()
        fun obj(key: String): Obj? = fields[key] as? Obj
        fun arr(key: String): List<JsonValue>? = (fields[key] as? Arr)?.items
    }
}

object Json {
    fun parse(input: String): JsonValue {
        val parser = Parser(input)
        val value = parser.parseValue()
        parser.skipWs()
        if (!parser.atEnd()) throw TransferError.ProtocolViolation("trailing JSON content")
        return value
    }

    fun stringify(value: JsonValue): String = StringBuilder().also { write(value, it) }.toString()

    fun obj(vararg pairs: Pair<String, JsonValue>): JsonValue.Obj =
        JsonValue.Obj(LinkedHashMap<String, JsonValue>().apply { pairs.forEach { put(it.first, it.second) } })

    fun str(value: String): JsonValue = JsonValue.Str(value)
    fun num(value: Long): JsonValue = JsonValue.Num(value.toDouble(), value.toString())
    fun bool(value: Boolean): JsonValue = JsonValue.Bool(value)

    private fun write(v: JsonValue, out: StringBuilder) {
        when (v) {
            JsonValue.Null -> out.append("null")
            is JsonValue.Bool -> out.append(if (v.value) "true" else "false")
            is JsonValue.Num -> out.append(v.raw)
            is JsonValue.Str -> writeString(v.value, out)
            is JsonValue.Arr -> {
                out.append('[')
                v.items.forEachIndexed { i, item -> if (i > 0) out.append(','); write(item, out) }
                out.append(']')
            }
            is JsonValue.Obj -> {
                out.append('{')
                var first = true
                for ((k, value) in v.fields) {
                    if (!first) out.append(',')
                    first = false
                    writeString(k, out)
                    out.append(':')
                    write(value, out)
                }
                out.append('}')
            }
        }
    }

    private fun writeString(s: String, out: StringBuilder) {
        out.append('"')
        for (c in s) when (c) {
            '"' -> out.append("\\\"")
            '\\' -> out.append("\\\\")
            '\n' -> out.append("\\n")
            '\r' -> out.append("\\r")
            '\t' -> out.append("\\t")
            '\b' -> out.append("\\b")
            '\u000C' -> out.append("\\f")
            else -> if (c < ' ') out.append("\\u%04x".format(c.code)) else out.append(c)
        }
        out.append('"')
    }

    private class Parser(private val src: String) {
        private var pos = 0
        fun atEnd(): Boolean = pos >= src.length
        fun skipWs() { while (pos < src.length && src[pos] in " \t\r\n") pos++ }

        fun parseValue(): JsonValue {
            skipWs()
            if (atEnd()) throw TransferError.ProtocolViolation("unexpected end of JSON")
            return when (src[pos]) {
                '{' -> parseObject()
                '[' -> parseArray()
                '"' -> JsonValue.Str(parseString())
                't' -> { expect("true"); JsonValue.Bool(true) }
                'f' -> { expect("false"); JsonValue.Bool(false) }
                'n' -> { expect("null"); JsonValue.Null }
                else -> parseNumber()
            }
        }

        private fun expect(word: String) {
            if (!src.startsWith(word, pos)) throw TransferError.ProtocolViolation("invalid JSON literal")
            pos += word.length
        }

        private fun parseObject(): JsonValue.Obj {
            pos++ // {
            val fields = LinkedHashMap<String, JsonValue>()
            skipWs()
            if (pos < src.length && src[pos] == '}') { pos++; return JsonValue.Obj(fields) }
            while (true) {
                skipWs()
                if (atEnd() || src[pos] != '"') throw TransferError.ProtocolViolation("expected JSON key")
                val key = parseString()
                skipWs()
                if (atEnd() || src[pos] != ':') throw TransferError.ProtocolViolation("expected ':'")
                pos++
                fields[key] = parseValue()
                skipWs()
                if (atEnd()) throw TransferError.ProtocolViolation("unterminated JSON object")
                if (src[pos] == '}') { pos++; return JsonValue.Obj(fields) }
                if (src[pos] != ',') throw TransferError.ProtocolViolation("expected ',' or '}'")
                pos++
            }
        }

        private fun parseArray(): JsonValue.Arr {
            pos++ // [
            val items = ArrayList<JsonValue>()
            skipWs()
            if (pos < src.length && src[pos] == ']') { pos++; return JsonValue.Arr(items) }
            while (true) {
                items.add(parseValue())
                skipWs()
                if (atEnd()) throw TransferError.ProtocolViolation("unterminated JSON array")
                if (src[pos] == ']') { pos++; return JsonValue.Arr(items) }
                if (src[pos] != ',') throw TransferError.ProtocolViolation("expected ',' or ']'")
                pos++
            }
        }

        private fun parseString(): String {
            pos++ // opening quote
            val out = StringBuilder()
            while (pos < src.length) {
                val c = src[pos++]
                when (c) {
                    '"' -> return out.toString()
                    '\\' -> {
                        if (atEnd()) break
                        when (val esc = src[pos++]) {
                            '"', '\\', '/' -> out.append(esc)
                            'n' -> out.append('\n')
                            'r' -> out.append('\r')
                            't' -> out.append('\t')
                            'b' -> out.append('\b')
                            'f' -> out.append('\u000C')
                            'u' -> {
                                if (pos + 4 > src.length) throw TransferError.ProtocolViolation("bad unicode escape")
                                val hex = src.substring(pos, pos + 4)
                                val code = hex.toIntOrNull(16) ?: throw TransferError.ProtocolViolation("bad unicode escape")
                                out.append(code.toChar())
                                pos += 4
                            }
                            else -> throw TransferError.ProtocolViolation("bad JSON escape")
                        }
                    }
                    else -> out.append(c)
                }
            }
            throw TransferError.ProtocolViolation("unterminated JSON string")
        }

        private fun parseNumber(): JsonValue.Num {
            val start = pos
            while (pos < src.length && src[pos] in "-+0123456789.eE") pos++
            val raw = src.substring(start, pos)
            val value = raw.toDoubleOrNull() ?: throw TransferError.ProtocolViolation("bad JSON number")
            return JsonValue.Num(value, raw)
        }
    }
}
