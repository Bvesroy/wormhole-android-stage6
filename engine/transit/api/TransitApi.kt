package wormhole.core.transit.api

import wormhole.core.crypto.api.SessionKey
import wormhole.core.crypto.api.Side
import wormhole.core.crypto.api.TransitCrypto
import wormhole.core.mailbox.api.PhaseTransport

/**
 * Stage 4/5 transit networking contract consumed by the transfer engine.
 * Crypto primitives come from the verified Stage 2 core; this layer owns only
 * sockets, hint exchange, handshake, record framing I/O, and cancellation.
 */

data class TransitConfig(
    val relayHost: String = "transit.magic-wormhole.io",
    val relayPort: Int = 4001,
    val connectTimeoutMillis: Long = 10_000,
    val handshakeTimeoutMillis: Long = 30_000,
    val relayStaggerMillis: Long = 2_000,
    val totalTimeoutMillis: Long = 120_000,
    val useRelay: Boolean = true,
)

/** Application-level `transit` JSON keys, reconstructed verbatim from upstream. */
data class TransitHints(
    val abilitiesV1: List<String> = listOf("direct-tcp-v1", "relay-v1"),
    val hintsV1: List<Map<String, Any?>> = emptyList(),
) {
    fun toJsonMap(): Map<String, Any?> = mapOf(
        "abilities-v1" to abilitiesV1,
        "hints-v1" to hintsV1,
    )
}

/** A winning, authenticated transit connection with record-stream I/O. */
interface TransitConnection {
    val crypto: TransitCrypto
    /** Write one plaintext record, applying verified framing/encryption. */
    suspend fun writeRecord(plaintext: ByteArray)
    /** Read the next plaintext record; throws on auth/nonce/length failure. */
    suspend fun readRecord(): ByteArray
    /** Send the sender-only `go\n` / `nevermind\n` control bytes. */
    suspend fun sendGo()
    suspend fun sendNevermind()
    fun close()
    val isClosed: Boolean
}

sealed class TransitError(message: String, cause: Throwable? = null) : Exception(message, cause) {
    data class NoConnection(val detail: String) : TransitError("no transit connection: $detail")
    data class HandshakeFailed(val detail: String) : TransitError("transit handshake failed: $detail")
    data class RelayFailed(val detail: String) : TransitError("relay failed: $detail")
    data class Timeout(val detail: String) : TransitError("transit timeout: $detail")
    data class CorruptRecord(val detail: String) : TransitError("corrupt transit record: $detail")
    data class Cancelled(val detail: String = "cancelled") : TransitError(detail)
    data class Internal(val detail: String, override val cause: Throwable? = null) : TransitError("transit internal: $detail", cause)
}

/**
 * Orchestrates hint exchange via mailbox phases, races direct connections with
 * a staggered relay fallback, performs the role handshake, and yields one
 * authenticated [TransitConnection] (or fails definitively).
 */
interface TransitEngine {
    /** Sender side: publish hints, collect receiver hints, race connections, send `go`. */
    suspend fun openSender(
        phaseTransport: PhaseTransport,
        transitKey: SessionKey,
        mySide: Side,
        myHints: TransitHints,
        config: TransitConfig = TransitConfig(),
    ): TransitConnection

    /** Receiver side: publish hints, collect sender hints, race connections, await `go`. */
    suspend fun openReceiver(
        phaseTransport: PhaseTransport,
        transitKey: SessionKey,
        mySide: Side,
        myHints: TransitHints,
        config: TransitConfig = TransitConfig(),
    ): TransitConnection

    fun cancel(reason: String = "cancelled")
}
