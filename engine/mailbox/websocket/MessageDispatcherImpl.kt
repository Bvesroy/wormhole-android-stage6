package wormhole.core.mailbox.websocket

import wormhole.core.mailbox.api.DispatchResult
import wormhole.core.mailbox.api.MailboxError
import wormhole.core.mailbox.api.MessageDispatcher
import wormhole.core.mailbox.api.OutboundCommand
import wormhole.core.mailbox.api.ServerEvent
import java.security.SecureRandom
import java.util.ArrayDeque

/**
 * Strict, self-contained MessageDispatcher for the Magic Wormhole mailbox
 * rendezvous protocol (Stage 3 Wormhole Beta).
 *
 * Scope / scope guard:
 *  - Implements ONLY [MessageDispatcher] from core/mailbox/api/MailboxApi.kt.
 *  - No org.json (or any other JSON library) dependency: the reader below is a
 *    small, strict recursive-descent JSON parser producing Map/List/String/
 *    Long/Double/Boolean/null. Output is serialized by hand.
 *  - Never logs frames or field values. Error details name keys only, never
 *    values, so no secret-bearing `body`/`phase` data can leak into logs.
 *
 * Protocol provenance (pinned sources; see notes3/team_a/A1 and A2):
 *  - Every C->S command goes through one helper that injects a fresh 4-hex-char
 *    id (2 random bytes) plus `type`  (`_rendezvous.py:272-283`).
 *  - `bind` carries `client_version` (`_rendezvous.py:194-199`; A1 C5/C10/C51).
 *  - `release` carries ONLY `nameplate` — no `mailbox` field (A1 C14/C49).
 *  - Completion is the inbound `closed` frame, not an `ack` (A1 C16/C50).
 *  - There is no mailbox-level `ping`: keepalive is WebSocket autoPing (A1 C20/C52).
 *  - All frames are UTF-8 **text** JSON (`server_websocket.py:374-378`; A2 §4).
 *  - `ack.id` is ALWAYS present and may be null (A2 §7 refinement 3).
 *  - All direct S->C responses carry `type` + `server_tx` (A2 §1).
 *
 * Deliberate shape tolerances, each backed by pinned evidence rather than
 * invention (all are still strictly type-checked):
 *  - `welcome`: the pinned client/server NEST the welcome dict under a `welcome`
 *    key (`_rendezvous.py:317-318`, A1 C21; `server_websocket.py:194-198`, A2 §2),
 *    while the Stage 3 brief lists the fields flat. Both shapes are accepted.
 *    `motd` is the canonical key (A2 §2); `mottd` from the brief is tolerated as
 *    an alias and mapped into [ServerEvent.Welcome.motd].
 *  - `released`: the pinned server sends only `type`/`server_tx` and the pinned
 *    client reads no fields (A2 §1, A1 C14/C42), while the brief lists
 *    `nameplate`. It is therefore optional; missing yields an empty-string
 *    sentinel, present must be a string.
 *  - `message`: `server_rx` is the add-arrival timestamp (A2 §1, `SidedMessage`);
 *    the brief says `server_tx`, which the server also sends. Either numeric key
 *    is accepted and coerced to Long for [ServerEvent.MessageReceived.serverRx].
 *  - `closed.mood` is server-recorded, not normally transmitted (A2 §1), so it
 *    is optional/nullable in [ServerEvent.Closed].
 *  - Unknown inbound `type` values are ignored (A1 C40), as in the pinned
 *    client; unknown KEYS are ignored (A1 C42). Missing/wrong-typed keys on
 *    KNOWN types are rejected with [MailboxError.MalformedResponse] or
 *    [MailboxError.ProtocolViolation].
 *
 * @param maxQueueSize hard bound on pending outbound frames (default matches
 *   [wormhole.core.mailbox.api.MailboxConfig.maxQueueSize]). When full,
 *   [enqueue] throws [MailboxError.Internal] rather than silently dropping a
 *   protocol-critical command such as `bind`.
 * @param secureRandom source for per-command random ids; injectable for tests.
 */
class MessageDispatcherImpl(
    private val maxQueueSize: Int = 1024,
    private val secureRandom: SecureRandom = SecureRandom(),
) : MessageDispatcher {

    init {
        require(maxQueueSize > 0) { "maxQueueSize must be positive" }
    }

    private val lock = Any()
    private val outbound = ArrayDeque<String>()

    // ---- MessageDispatcher -------------------------------------------------

    override fun onServerFrame(frame: String): DispatchResult = try {
        DispatchResult.Event(parseEvent(frame))
    } catch (e: UnknownInboundType) {
        // Pinned client behaviour: unknown types are logged and ignored
        // (_rendezvous.py:222-234, A1 C40); the app continues normally.
        DispatchResult.Ignored
    } catch (e: MailboxError) {
        DispatchResult.Error(e)
    } catch (e: Exception) {
        // Deliberately do NOT include e.message: it may contain frame content.
        DispatchResult.Error(
            MailboxError.MalformedResponse(detail = "unexpected parser failure (${e.javaClass.simpleName})")
        )
    }

    override fun nextOutbound(): String? = synchronized(lock) { outbound.pollFirst() }

    override fun enqueue(command: OutboundCommand) {
        val frame = encode(command)
        synchronized(lock) {
            if (outbound.size >= maxQueueSize) {
                throw MailboxError.Internal(detail = "outbound queue full (max=$maxQueueSize)")
            }
            outbound.addLast(frame)
        }
    }

    override fun clear() = synchronized(lock) { outbound.clear() }

    /** Number of frames currently pending; exposed for tests/observability. */
    val pendingOutbound: Int get() = synchronized(lock) { outbound.size }

    // ---- Inbound parsing / validation -------------------------------------

    private fun parseEvent(frame: String): ServerEvent {
        val obj = JsonReader.parseObject(frame)
        val type = obj["type"] as? String
            ?: throw MailboxError.MalformedResponse(detail = "missing or non-string 'type'")

        return when (type) {
            "welcome" -> parseWelcome(obj)
            "ack" -> {
                // A2 §7: id key is always serialized, value may be null.
                if (!obj.containsKey("id")) {
                    throw MailboxError.ProtocolViolation(detail = "ack missing 'id'")
                }
                ServerEvent.Ack(optionalString(obj, "id"))
            }
            "allocated" -> ServerEvent.Allocated(requireString(obj, "nameplate"))
            "claimed" -> ServerEvent.Claimed(requireString(obj, "mailbox"))
            "released" -> ServerEvent.Released(optionalString(obj, "nameplate") ?: "")
            "nameplates" -> parseNameplates(obj)
            "message" -> parseMessage(obj)
            "closed" -> ServerEvent.Closed(optionalString(obj, "mood"))
            "error" -> {
                val error = requireString(obj, "error")
                if (obj["orig"] != null && obj["orig"] !is Map<*, *>) {
                    throw MailboxError.ProtocolViolation(detail = "'orig' must be an object or null")
                }
                // No ServerEvent.Error variant exists in the frozen API; the
                // pinned client routes this through Boss.rx_error -> ServerError
                // (A1 C23/C27, A3 §9.2), represented by ServerRejection here.
                throw MailboxError.ServerRejection(error = error)
            }
            "pong" -> ServerEvent.Pong
            else -> throw UnknownInboundType()
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun parseWelcome(obj: Map<String, Any?>): ServerEvent.Welcome {
        // Nested payload is canonical on the wire; flat shape accepted too.
        val source = obj["welcome"]
        val w: Map<String, Any?> = when (source) {
            null -> obj
            is Map<*, *> -> source as Map<String, Any?>
            else -> throw MailboxError.ProtocolViolation(detail = "'welcome' must be an object")
        }

        val error = optionalString(w, "error")
        if (error != null) throw MailboxError.WelcomeError(error = error)

        val motd = optionalString(w, "motd") ?: optionalString(w, "mottd")
        val currentCliVersion = optionalString(w, "current_cli_version")
        val yourAddress = when (val addr = w["your-address"]) {
            null -> null
            is String -> addr
            is Map<*, *> -> (addr["ipv4"] ?: addr["ipv6"]) as? String
            else -> throw MailboxError.ProtocolViolation(detail = "'your-address' must be an object or string")
        }
        return ServerEvent.Welcome(motd, error, currentCliVersion, yourAddress)
    }

    @Suppress("UNCHECKED_CAST")
    private fun parseNameplates(obj: Map<String, Any?>): ServerEvent.Nameplates {
        val arr = obj["nameplates"] as? List<*>
            ?: throw MailboxError.ProtocolViolation(detail = "'nameplates' must be an array")
        val entries = arr.map { element ->
            if (element !is Map<*, *>) {
                throw MailboxError.ProtocolViolation(detail = "nameplates entry must be an object")
            }
            val entry = element as Map<String, Any?>
            if (entry["id"] !is String) {
                throw MailboxError.ProtocolViolation(detail = "nameplates entry 'id' must be a string")
            }
            entry
        }
        return ServerEvent.Nameplates(entries)
    }

    private fun parseMessage(obj: Map<String, Any?>): ServerEvent.MessageReceived {
        val side = requireString(obj, "side")
        if (!SIDE_10_HEX.matches(side)) {
            throw MailboxError.ProtocolViolation(detail = "'side' must be 10 lowercase hex chars")
        }
        val phase = requireString(obj, "phase")
        val bodyHex = requireLowerHex(obj, "body")
        val id = optionalString(obj, "id")
        val serverRx = when (val ts = obj["server_rx"] ?: obj["server_tx"]) {
            null -> null
            is Number -> ts.toLong()
            else -> throw MailboxError.ProtocolViolation(detail = "'server_rx' must be a number")
        }
        return ServerEvent.MessageReceived(side, phase, bodyHex, id, serverRx)
    }

    /** Sentinel signalling an unknown type, which the pinned client ignores. */
    private class UnknownInboundType : Exception("unknown inbound type")

    private fun requireString(obj: Map<String, Any?>, key: String): String =
        obj[key] as? String ?: throw MailboxError.ProtocolViolation(detail = "'$key' must be a string")

    private fun optionalString(obj: Map<String, Any?>, key: String): String? {
        val value = obj[key] ?: return null
        return value as? String ?: throw MailboxError.ProtocolViolation(detail = "'$key' must be a string or null")
    }

    private fun requireLowerHex(obj: Map<String, Any?>, key: String): String {
        val value = requireString(obj, key)
        if (!LOWER_HEX.matches(value)) {
            throw MailboxError.ProtocolViolation(detail = "'$key' must be lowercase hex")
        }
        return value
    }

    // ---- Outbound encoding -------------------------------------------------

    /** Every outbound command gets a fresh 4-hex id, exactly like upstream _tx(). */
    private fun encode(command: OutboundCommand): String {
        val id = newId()
        val fields = LinkedHashMap<String, String>()
        fields["id"] = quote(id)

        when (command) {
            is OutboundCommand.Bind -> {
                fields["type"] = quote("bind")
                fields["appid"] = quote(requireNonEmpty(command.appid, "appid"))
                fields["side"] = quote(requireLowerHexExact(command.side, 10, "side"))
                command.clientVersion?.let { versions ->
                    val encoded = versions.joinToString(",") { quote(requireNonEmpty(it, "client_version entry")) }
                    fields["client_version"] = "[$encoded]"
                }
            }
            is OutboundCommand.List -> fields["type"] = quote("list")
            is OutboundCommand.Allocate -> fields["type"] = quote("allocate")
            is OutboundCommand.Claim -> {
                fields["type"] = quote("claim")
                fields["nameplate"] = quote(requireNonEmpty(command.nameplate, "nameplate"))
            }
            is OutboundCommand.Release -> {
                fields["type"] = quote("release")
                fields["nameplate"] = quote(requireNonEmpty(command.nameplate, "nameplate"))
                // NO mailbox field (A1 C14/C49).
            }
            is OutboundCommand.Open -> {
                fields["type"] = quote("open")
                fields["mailbox"] = quote(requireNonEmpty(command.mailbox, "mailbox"))
            }
            is OutboundCommand.Add -> {
                fields["type"] = quote("add")
                fields["phase"] = quote(requireNonEmpty(command.phase, "phase"))
                fields["body"] = quote(requireLowerHexValue(command.bodyHex, "body"))
                // command.id is advisory in the frozen API; upstream generates a
                // fresh id for every add, so the freshly drawn `id` above wins.
            }
            is OutboundCommand.Close -> {
                fields["type"] = quote("close")
                command.mood?.let { fields["mood"] = quote(it) }
                // No mailbox field: server infers it from the prior open (A2 §1).
            }
        }

        // Put `type` first for readability; wire semantics do not depend on order.
        val ordered = LinkedHashMap<String, String>()
        ordered["type"] = fields.remove("type")!!
        ordered.putAll(fields)
        return ordered.entries.joinToString(",", "{", "}") { (key, value) ->
            "${quote(key)}:$value"
        }
    }

    private fun requireNonEmpty(value: String, what: String): String {
        if (value.isEmpty()) throw MailboxError.ProtocolViolation(detail = "'$what' must not be empty")
        return value
    }

    private fun requireLowerHexValue(value: String, what: String): String {
        if (!LOWER_HEX.matches(value)) {
            throw MailboxError.ProtocolViolation(detail = "'$what' must be lowercase hex")
        }
        return value
    }

    private fun requireLowerHexExact(value: String, length: Int, what: String): String {
        if (!Regex("^[0-9a-f]{$length}$").matches(value)) {
            throw MailboxError.ProtocolViolation(detail = "'$what' must be $length lowercase hex chars")
        }
        return value
    }

    private fun newId(): String {
        val bytes = ByteArray(2)
        secureRandom.nextBytes(bytes)
        return bytesToHex(bytes)
    }

    // ---- JSON string emission ---------------------------------------------

    private fun quote(value: String): String {
        val sb = StringBuilder(value.length + 2)
        sb.append('"')
        for (c in value) {
            when (c) {
                '"' -> sb.append("\\\"")
                '\\' -> sb.append("\\\\")
                '\b' -> sb.append("\\b")
                '\u000C' -> sb.append("\\f")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                else -> if (c.code < 0x20) {
                    sb.append("\\u").append(hex4(c.code))
                } else {
                    sb.append(c)
                }
            }
        }
        sb.append('"')
        return sb.toString()
    }

    private fun bytesToHex(bytes: ByteArray): String {
        val digits = "0123456789abcdef"
        val sb = StringBuilder(bytes.size * 2)
        for (b in bytes) {
            val v = b.toInt() and 0xff
            sb.append(digits[v shr 4]).append(digits[v and 0x0f])
        }
        return sb.toString()
    }

    private fun hex4(value: Int): String {
        val digits = "0123456789abcdef"
        return StringBuilder(4)
            .append(digits[(value shr 12) and 0x0f])
            .append(digits[(value shr 8) and 0x0f])
            .append(digits[(value shr 4) and 0x0f])
            .append(digits[value and 0x0f])
            .toString()
    }

    companion object {
        private val LOWER_HEX = Regex("^[0-9a-f]*$")
        private val SIDE_10_HEX = Regex("^[0-9a-f]{10}$")
    }
}

/**
 * Minimal strict JSON reader (no external dependency).
 *
 * Accepts only standards-conformant JSON: no trailing commas, no comments,
 * no single quotes, no unescaped control characters, no duplicate keys,
 * no NaN/Infinity, and no trailing garbage. Nesting is capped at 64 levels.
 */
private object JsonReader {
    private const val MAX_DEPTH = 64

    /** Parse a complete frame and require it to be a JSON object. */
    fun parseObject(text: String): Map<String, Any?> {
        val parser = Parser(text)
        val value = parser.parseValue(0)
        parser.skipWhitespace()
        if (!parser.atEnd()) parser.fail("trailing characters after JSON value")
        if (value !is Map<*, *>) parser.fail("frame must be a JSON object")
        @Suppress("UNCHECKED_CAST")
        return value as Map<String, Any?>
    }

    private class Parser(private val text: String) {
        private var index = 0

        fun atEnd(): Boolean = index >= text.length

        fun skipWhitespace() {
            while (index < text.length) {
                when (text[index]) {
                    ' ', '\t', '\n', '\r' -> index++
                    else -> return
                }
            }
        }

        fun fail(detail: String): Nothing = throw MailboxError.MalformedResponse(detail = detail)

        fun parseValue(depth: Int): Any? {
            if (depth > MAX_DEPTH) fail("JSON nesting too deep")
            skipWhitespace()
            if (atEnd()) fail("unexpected end of JSON")
            return when (text[index]) {
                '{' -> parseObjectValue(depth + 1)
                '[' -> parseArrayValue(depth + 1)
                '"' -> parseString()
                't' -> { expectLiteral("true"); true }
                'f' -> { expectLiteral("false"); false }
                'n' -> { expectLiteral("null"); null }
                else -> if (text[index] == '-' || text[index] in '0'..'9') parseNumber()
                        else fail("unexpected character at offset $index")
            }
        }

        private fun expectLiteral(literal: String) {
            if (index + literal.length > text.length || text.substring(index, index + literal.length) != literal) {
                fail("invalid literal at offset $index")
            }
            index += literal.length
        }

        private fun parseObjectValue(depth: Int): Map<String, Any?> {
            index++ // '{'
            val result = LinkedHashMap<String, Any?>()
            skipWhitespace()
            if (!atEnd() && text[index] == '}') { index++; return result }
            while (true) {
                skipWhitespace()
                if (atEnd() || text[index] != '"') fail("expected object key at offset $index")
                val key = parseString()
                skipWhitespace()
                if (atEnd() || text[index] != ':') fail("expected ':' after object key")
                index++
                val value = parseValue(depth)
                if (result.containsKey(key)) fail("duplicate object key")
                result[key] = value
                skipWhitespace()
                if (atEnd()) fail("unterminated object")
                when (text[index++]) {
                    ',' -> continue
                    '}' -> return result
                    else -> fail("expected ',' or '}' at offset ${index - 1}")
                }
            }
        }

        private fun parseArrayValue(depth: Int): List<Any?> {
            index++ // '['
            val result = ArrayList<Any?>()
            skipWhitespace()
            if (!atEnd() && text[index] == ']') { index++; return result }
            while (true) {
                result.add(parseValue(depth))
                skipWhitespace()
                if (atEnd()) fail("unterminated array")
                when (text[index++]) {
                    ',' -> continue
                    ']' -> return result
                    else -> fail("expected ',' or ']' at offset ${index - 1}")
                }
            }
        }

        private fun parseString(): String {
            index++ // opening quote
            val sb = StringBuilder()
            while (true) {
                if (atEnd()) fail("unterminated string")
                val c = text[index++]
                when {
                    c == '"' -> return sb.toString()
                    c == '\\' -> parseEscape(sb)
                    c.code < 0x20 -> fail("unescaped control character in string")
                    else -> sb.append(c)
                }
            }
        }

        private fun parseEscape(sb: StringBuilder) {
            if (atEnd()) fail("unterminated escape sequence")
            when (val escape = text[index++]) {
                '"' -> sb.append('"')
                '\\' -> sb.append('\\')
                '/' -> sb.append('/')
                'b' -> sb.append('\b')
                'f' -> sb.append('\u000C')
                'n' -> sb.append('\n')
                'r' -> sb.append('\r')
                't' -> sb.append('\t')
                'u' -> {
                    val high = parseHex4()
                    when {
                        high in 0xD800..0xDBFF -> {
                            if (index + 1 < text.length && text[index] == '\\' && text[index + 1] == 'u') {
                                index += 2
                                val low = parseHex4()
                                if (low in 0xDC00..0xDFFF) {
                                    sb.appendCodePoint(0x10000 + ((high - 0xD800) shl 10) + (low - 0xDC00))
                                } else {
                                    fail("invalid surrogate pair")
                                }
                            } else {
                                fail("unpaired high surrogate")
                            }
                        }
                        high in 0xDC00..0xDFFF -> fail("unpaired low surrogate")
                        else -> sb.append(high.toChar())
                    }
                }
                else -> fail("invalid escape sequence")
            }
        }

        private fun parseHex4(): Int {
            if (index + 4 > text.length) fail("incomplete unicode escape")
            var value = 0
            repeat(4) {
                val digit = hexDigit(text[index++])
                if (digit < 0) fail("invalid unicode escape")
                value = value * 16 + digit
            }
            return value
        }

        private fun hexDigit(c: Char): Int = when (c) {
            in '0'..'9' -> c - '0'
            in 'a'..'f' -> c - 'a' + 10
            in 'A'..'F' -> c - 'A' + 10
            else -> -1
        }

        private fun parseNumber(): Any {
            val start = index
            if (text[index] == '-') index++
            if (atEnd()) fail("incomplete number")
            when (text[index]) {
                '0' -> index++
                in '1'..'9' -> while (!atEnd() && text[index] in '0'..'9') index++
                else -> fail("invalid number at offset $start")
            }
            var integral = true
            if (!atEnd() && text[index] == '.') {
                integral = false
                index++
                if (atEnd() || text[index] !in '0'..'9') fail("invalid fraction")
                while (!atEnd() && text[index] in '0'..'9') index++
            }
            if (!atEnd() && (text[index] == 'e' || text[index] == 'E')) {
                integral = false
                index++
                if (!atEnd() && (text[index] == '+' || text[index] == '-')) index++
                if (atEnd() || text[index] !in '0'..'9') fail("invalid exponent")
                while (!atEnd() && text[index] in '0'..'9') index++
            }
            val raw = text.substring(start, index)
            return if (integral) {
                raw.toLongOrNull() ?: fail("integer out of range")
            } else {
                val value = raw.toDoubleOrNull() ?: fail("invalid number")
                if (!value.isFinite()) fail("non-finite number")
                value
            }
        }
    }
}
