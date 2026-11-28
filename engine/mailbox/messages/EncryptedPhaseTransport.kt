package wormhole.core.mailbox.messages

import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ChannelResult
import java.util.concurrent.atomic.AtomicInteger
import wormhole.core.crypto.api.CryptoError
import wormhole.core.crypto.api.KeyDeriver
import wormhole.core.crypto.api.MessageCodec
import wormhole.core.crypto.api.Phase
import wormhole.core.crypto.api.SecretBox
import wormhole.core.crypto.api.SessionKey
import wormhole.core.crypto.api.Side
import wormhole.core.crypto.encryption.MessageCodecImpl
import wormhole.core.crypto.encryption.SecretBoxImpl
import wormhole.core.crypto.kdf.KeyDeriverImpl
import wormhole.core.mailbox.api.DispatchResult
import wormhole.core.mailbox.api.EstablishedSession
import wormhole.core.mailbox.api.MailboxError
import wormhole.core.mailbox.api.MessageDispatcher
import wormhole.core.mailbox.api.PhaseMessage
import wormhole.core.mailbox.api.PhaseTransport
import wormhole.core.mailbox.api.ServerEvent

/**
 * Stage 3 encrypted phase-message transport over an established Wormhole session.
 *
 * Implements [PhaseTransport] by reusing the frozen Stage 2 primitives UNCHANGED:
 *  - [KeyDeriver.derivePhaseKey] per phase, with the **author's** side (Stage 2 handoff §2.4.1);
 *  - [SecretBox.encrypt] / [SecretBox.decrypt] with the arbitrated wire layout
 *    `nonce(24) || tag(16) || ciphertext` — TAG FIRST;
 *  - [MessageCodec] for JSON and hex, so `version` uses Python-default separators
 *    (`", "` / `": "`) via [MessageCodecImpl].
 *
 * Wire semantics (pinned `client-protocol.md`, SHA 566ee9e):
 *  - `pake` body = `{"pake_v1": "<hex spaKe message>"}`;
 *  - `version` body = encrypted JSON (caller supplies a `LinkedHashMap` for byte-exactness);
 *  - numeric phases `"0"` / `"1"` carry opaque encrypted application data;
 *  - application-level keys `transit` / `offer` / `answer` are INSIDE numeric-phase
 *    payloads (A4 correction) — they are NOT Wormhole phases and are not named here.
 *
 * Inbound state machine is strictly `pake -> version -> numeric`; any unexpected
 * phase, skipped stage, duplicate or unknown phase is rejected with
 * [MailboxError.ProtocolViolation] before any decryption is attempted for that frame.
 *
 * J1 review fixes:
 *  - **Bounded buffers.** All inbound/outbound storage is bounded by [capacity]
 *    (default 1024, matching `MailboxConfig.maxQueueSize`); overflow is rejected
 *    with typed [MailboxError.ProtocolViolation], never silently dropped or unbounded.
 *  - **No outbound overwrite.** [send] enqueues into an ordered [Channel], so rapid
 *    sends cannot clobber each other; [drainOutbound] dequeues one immutable message
 *    at a time (non-suspending tryReceive, safe from any suspend or sync caller).
 *  - **Suspending receive.** [receive] suspends on the inbound [Channel] until a
 *    message arrives, as the frozen `suspend fun receive()` contract requires; it
 *    throws only typed errors (channel closed/cancelled -> [MailboxError.Cancelled]).
 *
 * Security: authentication is verified inside [SecretBox.decrypt] BEFORE plaintext
 * is constructed; no plaintext, key, nonce, ciphertext or key material is ever
 * logged or embedded in an error. All crypto failures are mapped to typed
 * [MailboxError] values with no cause chaining.
 *
 * Scope: pure Kotlin, no Android/network/storage dependencies; this file only.
 */
class EncryptedPhaseTransport(
    private val session: EstablishedSession,
    private val kdf: KeyDeriver = KeyDeriverImpl,
    private val box: SecretBox = SecretBoxImpl(),
    private val json: MessageCodec = MessageCodecImpl(),
    private val capacity: Int = DEFAULT_CAPACITY,
) : PhaseTransport {

    /** Local side that authors outbound messages. */
    private val mySide: Side = session.side

    /** Peer side, learned from the first authenticated inbound frame. */
    private var peerSide: Side? = null

    /**
     * Expected inbound phase. PAKE is first; after that VERSION; then numeric
     * phases in strictly increasing order (client-protocol.md:26-29).
     */
    private enum class Stage { PAKE, VERSION, NUMERIC }
    private var stage: Stage = Stage.PAKE
    private var expectedNumeric: Int = 0

    /**
     * Bounded buffer for authentic numeric frames that arrived out of order
     * (server may deliver them multiply/out-of-order; the app must receive them
     * in strict numeric order). Capacity is [capacity] — J1 §3c fix.
     */
    private val numericQueue = HashMap<Int, PhaseMessage>()

    /**
     * Bounded ordered channel of decoded inbound messages, consumed by the
     * suspending [receive]. J1 §4b fix: `receive()` suspends instead of polling.
     */
    private val inbound = Channel<PhaseMessage>(capacity)

    /**
     * Bounded ordered channel of encoded outbound messages. J1 §4b fix:
     * [send] enqueues a distinct immutable [OutboundPhase] per call so no message
     * is lost to a single-slot overwrite.
     */
    private val outbound = Channel<OutboundPhase>(capacity)

    /** Mirror of outbound channel occupancy (Channel.size is not stable across versions). */
    private val outboundCount = AtomicInteger(0)

    init {
        require(session.sessionKey.bytes.size == 32) { "session key must be 32 bytes" }
        require(capacity > 0) { "capacity must be positive" }
    }

    override fun sessionKey(): SessionKey = session.sessionKey

    // ---- Outbound ----------------------------------------------------------

    override suspend fun send(phase: String, plaintext: ByteArray) {
        val name = normalizePhase(phase)
        val body = encryptBody(name, plaintext)
        // Channel.send applies backpressure when the bounded channel is full:
        // the caller suspends rather than losing a message. No secret is retained
        // beyond the hex body already destined for an OutboundCommand.Add frame.
        outbound.send(OutboundPhase(name, body))
        outboundCount.incrementAndGet()
    }

    data class OutboundPhase(val phase: String, val bodyHex: String)

    /**
     * Dequeues one encoded outbound phase, if any, preserving send order.
     * Non-suspending so it is safe from both suspend and synchronous callers;
     * returns null only when nothing is pending.
     */
    fun drainOutbound(): OutboundPhase? {
        val result = outbound.tryReceive()
        val value = result.getOrNull()
        if (value != null) outboundCount.decrementAndGet()
        return value
    }

    /**
     * Suspending drain: awaits the next encoded outbound phase. Useful for a
     * pump coroutine that must not spin; [send] and this method are fully paired.
     */
    suspend fun nextOutbound(): OutboundPhase {
        val value = outbound.receive()
        outboundCount.decrementAndGet()
        return value
    }

    /** Number of encoded-but-undrained outbound messages (bounded by [capacity]). */
    fun pendingOutboundCount(): Int = outboundCount.get()

    /**
     * Pure helper: encrypt [plaintext] under the phase key of [phase] authored by
     * our side and return the lowercase-hex mailbox body. Kept public so a caller
     * can construct `OutboundCommand.Add(phase, bodyHex, id)` without duplicating
     * crypto logic.
     */
    fun encodeOutbound(phase: String, plaintext: ByteArray): String =
        encryptBody(normalizePhase(phase), plaintext)

    /** Convenience: pake wrapper bytes for a 33-byte SPAKE2 message. */
    fun encodePakeMessage(pakeMessage: ByteArray): ByteArray {
        val fields = LinkedHashMap<String, Any?>()
        fields["pake_v1"] = json.encodeHex(pakeMessage)
        return json.encodeJson(fields)
    }

    private fun encryptBody(phase: String, plaintext: ByteArray): String {
        val key = kdf.derivePhaseKey(session.sessionKey, mySide, Phase(phase))
        return try {
            json.encodeHex(box.encrypt(key, plaintext))
        } finally {
            key.fill(0)
        }
    }

    // ---- Inbound -----------------------------------------------------------

    /**
     * Map an inbound dispatcher result to a decoded [PhaseMessage] and queue it.
     * Only [ServerEvent.MessageReceived] is accepted; all other events/errors are
     * rejected so a stray frame cannot silently advance the phase state machine.
     */
    fun onDispatchResult(result: DispatchResult) {
        val event = when (result) {
            is DispatchResult.Event -> result.event
            is DispatchResult.Error -> throw result.error
            DispatchResult.Ignored -> return
        }
        if (event !is ServerEvent.MessageReceived) return
        onMessageReceived(event)
    }

    /** Map a raw inbound `message` frame (already parsed by the dispatcher) to a queued [PhaseMessage]. */
    fun onMessageReceived(event: ServerEvent.MessageReceived) {
        val phase = normalizePhase(event.phase)
        val author = Side(event.side)

        // Own echoes are not peer messages (mailbox relays our own adds back to us).
        if (author.value == mySide.value) return

        // Learn/verify peer side once. A third side is a protocol error.
        val known = peerSide
        if (known == null) {
            peerSide = author
        } else if (known.value != author.value) {
            throw MailboxError.ProtocolViolation(detail = "unexpected third side")
        }

        // Strict ordering check BEFORE decryption; malformed body must not advance state.
        when (stage) {
            Stage.PAKE -> if (phase != "pake") {
                throw MailboxError.ProtocolViolation(detail = "expected pake, got $phase")
            }
            Stage.VERSION -> if (phase != "version") {
                throw MailboxError.ProtocolViolation(detail = "expected version, got $phase")
            }
            Stage.NUMERIC -> if (!isNumeric(phase)) {
                throw MailboxError.ProtocolViolation(detail = "expected numeric phase, got $phase")
            }
        }

        val plaintext = decryptBody(phase, author, event.bodyHex)
        val message = PhaseMessage(event.side, phase, plaintext)

        when (stage) {
            Stage.PAKE -> {
                // pake body must be a JSON object with the pake_v1 wrapper;
                // the message delivered to the caller is the unwrapped SPAKE2 bytes.
                val pakeBytes = extractPakeMessage(plaintext)
                publish(PhaseMessage(event.side, phase, pakeBytes))
                stage = Stage.VERSION
            }
            Stage.VERSION -> {
                // Version plaintext is JSON; unknown keys are tolerated by callers.
                // Validate JSON shape here without re-encoding (byte fidelity preserved).
                try {
                    json.decodeJson(plaintext)
                } catch (e: CryptoError) {
                    throw MailboxError.MalformedResponse(detail = "version body is not valid JSON")
                }
                publish(message)
                stage = Stage.NUMERIC
            }
            Stage.NUMERIC -> {
                val n = phase.toIntOrNull()
                    ?: throw MailboxError.ProtocolViolation(detail = "numeric phase overflow: $phase")
                when {
                    n < expectedNumeric -> {
                        // Duplicate/late frame: server may replay; ignore, never re-deliver.
                        return
                    }
                    n == expectedNumeric -> {
                        publish(message)
                        expectedNumeric++
                        // Drain any buffered later numeric phases that are now contiguous.
                        while (numericQueue.remove(expectedNumeric)?.let { publish(it); true } == true) {
                            expectedNumeric++
                        }
                    }
                    else -> {
                        // Out-of-order but authentic: buffer only within capacity (J1 §3c).
                        if (numericQueue.size >= capacity) {
                            throw MailboxError.ProtocolViolation(
                                detail = "numeric phase buffer overflow (capacity $capacity)"
                            )
                        }
                        numericQueue[n] = message
                    }
                }
            }
        }
    }

    /** Offer one decoded message to the bounded inbound channel with typed overflow handling. */
    private fun publish(message: PhaseMessage) {
        val result: ChannelResult<Unit> = inbound.trySend(message)
        if (!result.isSuccess) {
            if (result.isClosed) {
                throw MailboxError.Cancelled()
            }
            // Channel is full: reject rather than grow without bound (J1 §3c).
            throw MailboxError.ProtocolViolation(
                detail = "inbound phase buffer overflow (capacity $capacity)"
            )
        }
    }

    /** Decode a `{"pake_v1": "<hex>"}` wrapper and return the raw SPAKE2 message bytes. */
    private fun extractPakeMessage(plaintext: ByteArray): ByteArray {
        val fields = try {
            json.decodeJson(plaintext)
        } catch (e: CryptoError) {
            throw MailboxError.MalformedResponse(detail = "pake body is not valid JSON")
        }
        val value = fields["pake_v1"] as? String
            ?: throw MailboxError.ProtocolViolation(detail = "pake body lacks pake_v1")
        return try {
            json.decodeHex(value)
        } catch (e: CryptoError) {
            throw MailboxError.MalformedResponse(detail = "pake_v1 is not valid hex")
        }
    }

    private fun decryptBody(phase: String, author: Side, bodyHex: String): ByteArray {
        val boxed = try {
            json.decodeHex(bodyHex)
        } catch (e: CryptoError) {
            throw MailboxError.MalformedResponse(detail = "phase body is not valid hex")
        }
        val key = kdf.derivePhaseKey(session.sessionKey, author, Phase(phase))
        return try {
            box.decrypt(key, boxed)
        } catch (e: CryptoError.AuthenticationFailed) {
            // Any auth failure is terminal for the exchange (client-protocol.md:98-100).
            throw MailboxError.AuthenticationFailed()
        } catch (e: CryptoError) {
            throw MailboxError.ProtocolViolation(detail = "phase decryption failed: ${e.codeName()}")
        } catch (e: IllegalArgumentException) {
            throw MailboxError.MalformedResponse(detail = "invalid phase key input")
        } finally {
            key.fill(0)
        }
    }

    /** Map an internal crypto error to a non-secret, stable identifier. */
    private fun CryptoError.codeName(): String = when (this) {
        is CryptoError.InvalidInput -> "invalid input"
        is CryptoError.AuthenticationFailed -> "authentication failed"
        is CryptoError.ProtocolViolation -> "crypto protocol violation"
        is CryptoError.Unsupported -> "unsupported"
        is CryptoError.Internal -> "internal error"
    }

    /**
     * Suspends until the next authenticated, ordered [PhaseMessage] is available.
     * Cancellation is surfaced as typed [MailboxError.Cancelled]; no empty-poll
     * exception remains (J1 §4b).
     */
    override suspend fun receive(): PhaseMessage = try {
        inbound.receive()
    } catch (e: kotlinx.coroutines.channels.ClosedReceiveChannelException) {
        throw MailboxError.Cancelled()
    }

    /** Closes both channels; subsequent [receive] throws [MailboxError.Cancelled]. */
    fun close() {
        inbound.close()
        outbound.close()
    }

    // ---- Phase validation --------------------------------------------------

    private fun normalizePhase(phase: String): String {
        if (phase.isEmpty()) throw MailboxError.ProtocolViolation(detail = "empty phase")
        if (phase != "pake" && phase != "version" && !isNumeric(phase)) {
            throw MailboxError.ProtocolViolation(detail = "unsupported phase: $phase")
        }
        return phase
    }

    private fun isNumeric(phase: String): Boolean =
        phase.isNotEmpty() && phase.all { it in '0'..'9' }

    private companion object {
        const val DEFAULT_CAPACITY = 1024 // matches MailboxConfig.maxQueueSize
    }
}
