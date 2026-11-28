package io.wormhole.android.core.api

/**
 * Capability interface wrapping the Stage 4 transit and Stage 5 transfer engines.
 * Implemented by platform adapters and fakeable on the JVM; pure Kotlin with no
 * Android imports.
 *
 * Invariants:
 *  - All methods must throw [EngineUnavailableException] when the underlying
 *    engines are not available. No fake sessions, no simulated byte flow, and
 *    no success return values are permitted in that case. The coordinator then
 *    publishes [TransferStatus.BLOCKED_ENGINE_UNAVAILABLE] with
 *    [FailureCategory.ENGINE_UNAVAILABLE].
 *  - [StreamSource] / [StreamSink] are opaque abstractions: implementations must
 *    stream through them without converting provider URIs into paths and without
 *    exposing secrets, file contents, or private network details.
 *  - [onProgress] receives (bytesTransferred, bytesTotal); values are
 *    non-negative and bytesTransferred never exceeds bytesTotal when known.
 *  - [EngineOffer] and [EngineSession] carry no secrets in their display fields;
 *    labels are safe for UI and logs.
 */
interface TransferEngineGateway {
    /** Opens a session for [offer], or throws [EngineUnavailableException]. */
    suspend fun openSession(offer: EngineOffer): EngineSession

    /** Streams [items] over [session], reporting progress, or throws a typed error. */
    suspend fun sendFiles(
        session: EngineSession,
        items: List<StreamSource>,
        onProgress: (Long, Long) -> Unit
    )

    /** Streams incoming bytes from [session] into [sink], reporting progress. */
    suspend fun receiveFiles(
        session: EngineSession,
        sink: StreamSink,
        onProgress: (Long, Long) -> Unit
    )
}

/**
 * Secret-free description of a transfer offer handed to the engine gateway.
 *
 * [summary] and [senderLabel] are safe display strings; [itemCount] and
 * [bytesTotal] are advisory metadata (negative [bytesTotal] means unknown).
 */
data class EngineOffer(
    val id: String,
    val summary: String,
    val senderLabel: String?,
    val itemCount: Int,
    val bytesTotal: Long = -1L
)

/** An opaque engine session handle; it exposes no keys or transport secrets. */
interface EngineSession {
    val id: String
    val isOpen: Boolean
    fun close()
}

/**
 * A lazily opened, opaque input source.
 *
 * [displayName] is safe for display and never a filesystem path; [size] is -1
 * when unknown. Implementations own URI permissions and must not leak secrets.
 */
interface StreamSource {
    val displayName: String
    val size: Long
}

/**
 * An opaque output sink.
 *
 * [displayName] is safe for display and never a filesystem path. Implementations
 * own destination resolution and SAF permissions; no path or secret is exposed.
 */
interface StreamSink {
    val displayName: String
}

/**
 * Typed, fail-closed failure thrown by every [TransferEngineGateway] method when
 * the Stage 4 transit or Stage 5 transfer engine is not available.
 *
 * The message is secret-free. Callers map this to
 * [TransferStatus.BLOCKED_ENGINE_UNAVAILABLE] / [FailureCategory.ENGINE_UNAVAILABLE];
 * no fake success or simulated transfer is allowed.
 */
class EngineUnavailableException(
    message: String = "transfer engine unavailable"
) : IllegalStateException(message)
