package wormhole.core.crypto.encryption

import wormhole.core.crypto.api.CryptoError
import wormhole.core.crypto.api.MessageCodec

/**
 * Wire codec for Wormhole mailbox phases at pinned upstream `e2c3f35`.
 *
 * ## JSON: mirror Python `dict_to_bytes` exactly
 *
 * Upstream `util.py:56-60` is literally:
 *
 * ```python
 * def dict_to_bytes(d):
 *     return json.dumps(d).encode("utf-8")
 * ```
 *
 * That means **Python `json.dumps` defaults**:
 *   - separators `", "` and `": "` (a space after every comma and colon),
 *     NOT compact JSON;
 *   - insertion order preserved (no `sort_keys`) — the caller builds a
 *     `LinkedHashMap`-equivalent ordered map;
 *   - `ensure_ascii=True`: all non-ASCII code points are emitted as `\uXXXX`
 *     escapes (surrogate pairs for astral characters), so output is pure ASCII;
 *   - control characters use short escapes (`\b \f \n \r \t`) or `\u00xx`;
 *   - `null` for nulls, `true`/`false` for booleans.
 *
 * This is confirmed by `notes2/team_a/A4_encryption_revalidation.md` §3 (and
 * `experiments/a4/vectors.txt` V2):
 * `dict_to_bytes({'app_versions': {}, 'motd': 'hello'})` ==
 * `b'{"app_versions": {}, "motd": "hello"}'`.
 *
 * NOTE: the Stage 2 task brief's phrase "keys sorted, compact separators —
 * mirror Python `dict_to_bytes`" is self-contradictory: `dict_to_bytes` does
 * neither. The verified upstream behavior above is implemented. Callers must
 * supply an insertion-ordered map (`LinkedHashMap`) matching the Python dict
 * construction order when byte-exactness matters.
 *
 * `decodeJson` accepts any standard JSON object (whitespace/order agnostic),
 * mirroring Python `json.loads`. Hex helpers mirror `binascii.hexlify` /
 * `unhexlify` (lowercase ASCII, strict).
 *
 * Stateless and thread-safe; no secret material is logged.
 */
class MessageCodecImpl : MessageCodec {

    override fun encodeJson(fields: Map<String, Any?>): ByteArray =
        JsonWriter().writeObject(fields).toByteArray(Charsets.UTF_8)

    override fun decodeJson(bytes: ByteArray): Map<String, Any?> {
        val parser = JsonParser(String(bytes, Charsets.UTF_8))
        val value = parser.parseDocument()
        if (value !is Map<*, *>) {
            throw CryptoError.InvalidInput("json body must be an object")
        }
        @Suppress("UNCHECKED_CAST")
        return value as Map<String, Any?>
    }

    override fun encodeHex(bytes: ByteArray): String {
        val out = StringBuilder(bytes.size * 2)
        for (b in bytes) {
            val v = b.toInt() and 0xff
            out.append(HEX_DIGITS[v ushr 4])
            out.append(HEX_DIGITS[v and 0x0f])
        }
        return out.toString()
    }

    override fun decodeHex(hex: String): ByteArray {
        if (hex.length % 2 != 0) {
            throw CryptoError.InvalidInput("hex string has odd length")
        }
        val out = ByteArray(hex.length / 2)
        for (i in out.indices) {
            val hi = hexDigit(hex[2 * i])
            val lo = hexDigit(hex[2 * i + 1])
            if (hi < 0 || lo < 0) {
                throw CryptoError.InvalidInput("hex string contains non-hex character")
            }
            out[i] = ((hi shl 4) or lo).toByte()
        }
        return out
    }

    private fun hexDigit(c: Char): Int = when (c) {
        in '0'..'9' -> c - '0'
        in 'a'..'f' -> c - 'a' + 10
        in 'A'..'F' -> c - 'A' + 10
        else -> -1
    }

    private companion object {
        const val HEX_DIGITS = "0123456789abcdef"
    }

    /** Minimal serializer reproducing Python `json.dumps` defaults. */
    private class JsonWriter {
        private val sb = StringBuilder()

        fun writeObject(obj: Map<*, *>): String {
            sb.append('{')
            var first = true
            for ((key, value) in obj) {
                if (!first) sb.append(", ") // Python default item separator
                first = false
                writeString(key.toString())
                sb.append(": ") // Python default key separator
                writeValue(value)
            }
            sb.append('}')
            return sb.toString()
        }

        private fun writeValue(value: Any?) {
            when (value) {
                null -> sb.append("null")
                is Boolean -> sb.append(if (value) "true" else "false")
                is String -> writeString(value)
                is Number -> writeNumber(value)
                is Map<*, *> -> writeObject(value)
                is Iterable<*> -> {
                    sb.append('[')
                    var first = true
                    for (item in value) {
                        if (!first) sb.append(", ")
                        first = false
                        writeValue(item)
                    }
                    sb.append(']')
                }
                is ByteArray -> writeString(String(value, Charsets.UTF_8))
                else -> throw CryptoError.InvalidInput(
                    "unsupported json value: ${value.javaClass.simpleName}"
                )
            }
        }

        private fun writeNumber(value: Number) {
            // Python json.dumps: integers have no decimal point; floats use
            // repr()-style output. Kotlin integral types are emitted plainly.
            when (value) {
                is Byte, is Short, is Int, is Long -> sb.append(value.toString())
                else -> {
                    val s = value.toString()
                    if (s == "NaN" || s == "Infinity" || s == "-Infinity") {
                        // Python emits these tokens by default (allow_nan=True).
                        sb.append(s)
                    } else {
                        sb.append(s)
                    }
                }
            }
        }

        /**
         * Python `json.dumps(..., ensure_ascii=True)` escaping: quotes,
         * backslash, short control escapes, `\u00xx` for other C0 controls,
         * and `\uXXXX` (surrogate pair where needed) for non-ASCII.
         */
        private fun writeString(s: String) {
            sb.append('"')
            for (ch in s) {
                when (ch) {
                    '"' -> sb.append("\\\"")
                    '\\' -> sb.append("\\\\")
                    '\b' -> sb.append("\\b")
                    '\u000c' -> sb.append("\\f")
                    '\n' -> sb.append("\\n")
                    '\r' -> sb.append("\\r")
                    '\t' -> sb.append("\\t")
                    else -> {
                        val code = ch.code
                        if (code < 0x20 || code > 0x7e) {
                            appendUnicodeEscape(code)
                        } else {
                            sb.append(ch)
                        }
                    }
                }
            }
            sb.append('"')
        }

        private fun appendUnicodeEscape(codePoint: Int) {
            if (codePoint <= 0xffff) {
                appendHex4(codePoint)
            } else {
                // Astral plane: UTF-16 surrogate pair, as Python emits.
                val v = codePoint - 0x10000
                appendHex4(0xd800 + (v shr 10))
                appendHex4(0xdc00 + (v and 0x3ff))
            }
        }

        private fun appendHex4(value: Int) {
            sb.append("\\u")
            for (shift in intArrayOf(12, 8, 4, 0)) {
                sb.append(HEX_DIGITS[(value shr shift) and 0xf])
            }
        }
    }

    /** Minimal strict JSON parser returning Map/List/String/Number/Boolean/null. */
    private class JsonParser(private val s: String) {
        private var pos = 0

        fun parseDocument(): Any? {
            skipWs()
            val value = parseValue()
            skipWs()
            if (pos != s.length) throw CryptoError.InvalidInput("trailing characters in json")
            return value
        }

        private fun skipWs() {
            while (pos < s.length && s[pos] in charArrayOf(' ', '\t', '\n', '\r')) pos++
        }

        private fun parseValue(): Any? {
            skipWs()
            if (pos >= s.length) throw CryptoError.InvalidInput("unexpected end of json")
            return when (s[pos]) {
                '{' -> parseObject()
                '[' -> parseArray()
                '"' -> parseString()
                't' -> { expectLiteral("true"); true }
                'f' -> { expectLiteral("false"); false }
                'n' -> { expectLiteral("null"); null }
                else -> parseNumber()
            }
        }

        private fun parseObject(): Map<String, Any?> {
            pos++ // {
            val out = LinkedHashMap<String, Any?>()
            skipWs()
            if (pos < s.length && s[pos] == '}') { pos++; return out }
            while (true) {
                skipWs()
                if (pos >= s.length || s[pos] != '"') {
                    throw CryptoError.InvalidInput("expected string json key")
                }
                val key = parseString()
                skipWs()
                if (pos >= s.length || s[pos] != ':') {
                    throw CryptoError.InvalidInput("expected ':' in json object")
                }
                pos++
                out[key] = parseValue()
                skipWs()
                if (pos >= s.length) throw CryptoError.InvalidInput("unterminated json object")
                when (s[pos]) {
                    ',' -> pos++
                    '}' -> { pos++; return out }
                    else -> throw CryptoError.InvalidInput("expected ',' or '}' in json object")
                }
            }
        }

        private fun parseArray(): List<Any?> {
            pos++ // [
            val out = ArrayList<Any?>()
            skipWs()
            if (pos < s.length && s[pos] == ']') { pos++; return out }
            while (true) {
                out.add(parseValue())
                skipWs()
                if (pos >= s.length) throw CryptoError.InvalidInput("unterminated json array")
                when (s[pos]) {
                    ',' -> pos++
                    ']' -> { pos++; return out }
                    else -> throw CryptoError.InvalidInput("expected ',' or ']' in json array")
                }
            }
        }

        private fun parseString(): String {
            pos++ // opening quote
            val sb = StringBuilder()
            while (pos < s.length) {
                val c = s[pos++]
                when {
                    c == '"' -> return sb.toString()
                    c == '\\' -> {
                        if (pos >= s.length) throw CryptoError.InvalidInput("bad json escape")
                        val e = s[pos++]
                        when (e) {
                            '"' -> sb.append('"')
                            '\\' -> sb.append('\\')
                            '/' -> sb.append('/')
                            'b' -> sb.append('\b')
                            'f' -> sb.append('\u000c')
                            'n' -> sb.append('\n')
                            'r' -> sb.append('\r')
                            't' -> sb.append('\t')
                            'u' -> {
                                if (pos + 4 > s.length) {
                                    throw CryptoError.InvalidInput("truncated unicode escape")
                                }
                                var cp = 0
                                repeat(4) {
                                    val d = hexDigit(s[pos++])
                                    if (d < 0) throw CryptoError.InvalidInput("bad unicode escape")
                                    cp = (cp shl 4) or d
                                }
                                if (cp in 0xd800..0xdbff && pos + 6 <= s.length &&
                                    s[pos] == '\\' && s[pos + 1] == 'u'
                                ) {
                                    val save = pos
                                    pos += 2
                                    var low = 0
                                    var ok = true
                                    repeat(4) {
                                        val d = hexDigit(s[pos++])
                                        if (d < 0) ok = false else low = (low shl 4) or d
                                    }
                                    if (ok && low in 0xdc00..0xdfff) {
                                        cp = 0x10000 + ((cp - 0xd800) shl 10) + (low - 0xdc00)
                                    } else {
                                        pos = save
                                    }
                                }
                                sb.append(Character.toChars(cp))
                            }
                            else -> throw CryptoError.InvalidInput("bad json escape")
                        }
                    }
                    c.code < 0x20 -> throw CryptoError.InvalidInput("control character in json string")
                    else -> sb.append(c)
                }
            }
            throw CryptoError.InvalidInput("unterminated json string")
        }

        private fun parseNumber(): Number {
            val start = pos
            if (pos < s.length && s[pos] == '-') pos++
            while (pos < s.length && s[pos] in '0'..'9') pos++
            var isFloat = false
            if (pos < s.length && s[pos] == '.') { isFloat = true; pos++ }
            while (pos < s.length && s[pos] in '0'..'9') pos++
            if (pos < s.length && (s[pos] == 'e' || s[pos] == 'E')) {
                isFloat = true
                pos++
                if (pos < s.length && (s[pos] == '+' || s[pos] == '-')) pos++
                while (pos < s.length && s[pos] in '0'..'9') pos++
            }
            val token = s.substring(start, pos)
            if (token.isEmpty()) throw CryptoError.InvalidInput("invalid json number")
            return try {
                if (isFloat) token.toDouble() else token.toLong()
            } catch (e: NumberFormatException) {
                throw CryptoError.InvalidInput("invalid json number")
            }
        }

        private fun expectLiteral(literal: String) {
            if (!s.startsWith(literal, pos)) {
                throw CryptoError.InvalidInput("invalid json literal")
            }
            pos += literal.length
        }

        private fun hexDigit(c: Char): Int = when (c) {
            in '0'..'9' -> c - '0'
            in 'a'..'f' -> c - 'a' + 10
            in 'A'..'F' -> c - 'A' + 10
            else -> -1
        }
    }
}
