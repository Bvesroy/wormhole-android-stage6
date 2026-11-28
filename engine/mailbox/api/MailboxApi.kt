package wormhole.core.mailbox.api

import wormhole.core.crypto.api.AppId
import wormhole.core.crypto.api.SessionKey
import wormhole.core.crypto.api.Side
import wormhole.core.crypto.api.Verifier

/**
 * Frozen Stage 3 integration contract. Stage 4 (transit) consumes these APIs;
 * no Android UI, storage or network implementation details leak through.
 */

// ---- Errors ---------------------------------------------------------------

sealed class MailboxError(open val code: String, message: String, cause: Throwable? = null) : Exception(message, cause) {
    data class DnsFailure(val host: String, override val cause: Throwable? = null) : MailboxError("DNS_FAILURE", "DNS failure: $host", cause)
    data class TlsFailure(override val cause: Throwable? = null) : MailboxError("TLS_FAILURE", "TLS failure", cause)
    data class WebSocketHandshakeFailure(val status: Int?, override val cause: Throwable? = null) : MailboxError("WS_HANDSHAKE_FAILURE", "WebSocket handshake failure: $status", cause)
    // J2 F-6: messages are code-only. Raw server text lives only in the explicit
    // `error` field for opt-in display; never interpolate it into `message`.
    data class ServerRejection(override val code: String = "SERVER_REJECTION", val error: String) : MailboxError(code, "server rejection (code=$code)")
    data class ConnectionTimeout(override val cause: Throwable? = null) : MailboxError("CONNECTION_TIMEOUT", "connection timeout", cause)
    data class UnexpectedClose(override val code: String = "UNEXPECTED_CLOSE", val reason: String?) : MailboxError(code, "unexpected close: $reason")
    data class MalformedResponse(override val code: String = "MALFORMED_RESPONSE", val detail: String) : MailboxError(code, "malformed response: $detail")
    data class ProtocolViolation(override val code: String = "PROTOCOL_VIOLATION", val detail: String) : MailboxError(code, "protocol violation: $detail")
    data class WelcomeError(val error: String) : MailboxError("WELCOME_ERROR", "welcome error (code=WELCOME_ERROR)")
    data class Crowded(val mailbox: String) : MailboxError("CROWDED", "mailbox crowded: $mailbox")
    data class PeerTimeout(override val code: String = "PEER_TIMEOUT") : MailboxError(code, "peer timeout")
    data class AuthenticationFailed(override val code: String = "AUTHENTICATION_FAILED") : MailboxError(code, "authentication failed")
    data class AllocationFailed(val detail: String) : MailboxError("ALLOCATION_FAILED", "allocation failed: $detail")
    data class Cancelled(override val code: String = "CANCELLED") : MailboxError(code, "session cancelled")
    data class Internal(val detail: String) : MailboxError("INTERNAL", "internal: $detail")
}

// ---- Session states -------------------------------------------------------

enum class SessionState {
    INITIALIZED, CONNECTING, MAILBOX_CONNECTED, NAMEPLATE_ALLOCATED,
    WAITING_FOR_PEER, PEER_DISCOVERED, SESSION_ESTABLISHING, SESSION_READY,
    CLOSING, CLOSED, CONNECTION_FAILED, ALLOCATION_FAILED, PEER_TIMEOUT,
    AUTHENTICATION_FAILED, PROTOCOL_ERROR, CANCELLED
}

data class StateEvent(
    val state: SessionState,
    val reason: String? = null,
    val timestampMillis: Long = System.currentTimeMillis(),
)

// ---- Wire models ----------------------------------------------------------

data class MailboxConfig(
    val relayUrl: String = "wss://relay.magic-wormhole.io/v1",
    val appId: AppId = AppId("lothar.com/wormhole/text-or-file-xfer"),
    val clientVersion: List<String> = listOf("kotlin", "0.1.0"),
    val connectTimeoutMillis: Long = 30_000,
    val pingIntervalMillis: Long = 30_000,
    val pingTimeoutMillis: Long = 60_000,
    val maxQueueSize: Int = 1024,
)

data class AllocatedNameplate(val nameplate: String, val code: String)

/** A ready peer session, consumed by Stage 4 transit negotiation. */
data class EstablishedSession(
    val sessionKey: SessionKey,
    val verifier: Verifier,
    val side: Side,
    val appId: AppId,
    val mailboxId: String,
    val peerVersion: Map<String, Any?>,
)

// ---- Engine APIs ----------------------------------------------------------

/** WebSocket transport abstraction, independent of OkHttp (testable). */
interface MailboxTransport {
    suspend fun connect(config: MailboxConfig, onFrame: (String) -> Unit): MailboxConfig
    suspend fun send(frame: String)
    fun close(reason: String? = null)
    fun stateFlow(): kotlinx.coroutines.flow.StateFlow<TransportState>
}

enum class TransportState { DISCONNECTED, CONNECTING, CONNECTED, CLOSING, CLOSED }

/** Protocol dispatcher: parse/validate/route server frames. */
interface MessageDispatcher {
    fun onServerFrame(frame: String): DispatchResult
    fun nextOutbound(): String?
    fun enqueue(command: OutboundCommand)
    fun clear()
}

sealed class DispatchResult {
    data class Event(val event: ServerEvent) : DispatchResult()
    data class Error(val error: MailboxError) : DispatchResult()
    object Ignored : DispatchResult()
}

sealed class ServerEvent {
    data class Welcome(val motd: String?, val error: String?, val currentCliVersion: String?, val yourAddress: String?) : ServerEvent()
    data class Allocated(val nameplate: String) : ServerEvent()
    data class Claimed(val mailbox: String) : ServerEvent()
    data class Released(val nameplate: String) : ServerEvent()
    data class Nameplates(val entries: List<Map<String, Any?>>) : ServerEvent()
    data class MessageReceived(val side: String, val phase: String, val bodyHex: String, val id: String?, val serverRx: Long?) : ServerEvent()
    data class Ack(val id: String?) : ServerEvent()
    object Pong : ServerEvent()
    data class Closed(val mood: String?) : ServerEvent()
}

sealed class OutboundCommand {
    data class Bind(val appid: String, val side: String, val clientVersion: kotlin.collections.List<String>?) : OutboundCommand()
    object List : OutboundCommand()
    object Allocate : OutboundCommand()
    data class Claim(val nameplate: String) : OutboundCommand()
    data class Release(val nameplate: String) : OutboundCommand() // no mailbox field (A1 correction)
    data class Open(val mailbox: String) : OutboundCommand()
    data class Add(val phase: String, val bodyHex: String, val id: String) : OutboundCommand()
    data class Close(val mood: String?) : OutboundCommand() // completion frame is "closed", not ack (A1)
    // No client mailbox-level ping: WS autoPing 30s/60s is the keepalive (A1 correction).
}

/** High-level engine used by Stage 4. */
interface MailboxSession {
    val state: kotlinx.coroutines.flow.StateFlow<SessionState>
    val events: kotlinx.coroutines.flow.Flow<StateEvent>
    suspend fun connectAndAllocate(): AllocatedNameplate
    suspend fun inputCode(code: String)
    suspend fun awaitSession(): EstablishedSession
    suspend fun sendPhase(phase: String, plaintext: ByteArray)
    suspend fun receivePhase(): PhaseMessage
    /**
     * Stage 4 handoff (J1 architecture finding #5): returns the encrypted phase
     * transport bound to this session. Available only after [awaitSession];
     * throws [ProtocolViolation] before establishment or after close/cancel.
     * The returned instance is per-session and must not be shared across
     * sessions (each has its own phase-key and nonce state).
     */
    fun phaseTransport(): PhaseTransport
    suspend fun close(mood: String = "happy")
    fun cancel(reason: String? = null)
}

data class PhaseMessage(val side: String, val phase: String, val plaintext: ByteArray)

interface MailboxSessionFactory {
    fun create(config: MailboxConfig): MailboxSession
}

/** Stage 4 handoff: encrypted phase transport over an established session. */
interface PhaseTransport {
    suspend fun send(phase: String, plaintext: ByteArray)
    suspend fun receive(): PhaseMessage
    fun sessionKey(): SessionKey
}
