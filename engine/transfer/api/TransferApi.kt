package wormhole.core.transfer.api

import wormhole.core.crypto.api.SessionKey
import wormhole.core.crypto.api.Side
import wormhole.core.mailbox.api.PhaseTransport
import java.io.InputStream
import java.io.OutputStream

/**
 * Stage 5 frozen integration contract for the file-transfer engine.
 * Nothing in this file may depend on Android/Jetpack classes: platform-specific
 * storage is injected through [TransferSource] / [TransferDestination].
 */

// ---------------------------------------------------------------------------
// Errors
// ---------------------------------------------------------------------------

/** Typed, secret-free transfer failures. */
sealed class TransferError(message: String, cause: Throwable? = null) : Exception(message, cause) {
    data class InvalidOffer(val detail: String) : TransferError("invalid offer: $detail")
    data class UnsupportedContent(val detail: String) : TransferError("unsupported content: $detail")
    data class SourceUnavailable(val detail: String) : TransferError("source unavailable: $detail")
    data class DestinationUnavailable(val detail: String) : TransferError("destination unavailable: $detail")
    data class DestinationConflict(val name: String) : TransferError("destination conflict: $name")
    data class UnsafePath(val detail: String) : TransferError("unsafe path: $detail")
    data class ResourceLimitExceeded(val detail: String) : TransferError("resource limit exceeded: $detail")
    data class ProtocolViolation(val detail: String) : TransferError("protocol violation: $detail")
    data class AuthenticationFailed(val detail: String) : TransferError("authentication failed: $detail")
    data class TruncatedTransfer(val expected: Long, val actual: Long) : TransferError("truncated transfer: expected $expected got $actual")
    data class VerificationFailed(val detail: String) : TransferError("verification failed: $detail")
    data class Cancelled(val detail: String = "cancelled") : TransferError(detail)
    data class Interrupted(val detail: String) : TransferError("interrupted: $detail")
    data class NetworkFailure(val detail: String, override val cause: Throwable? = null) : TransferError("network failure: $detail", cause)
    data class Internal(val detail: String, override val cause: Throwable? = null) : TransferError("internal error: $detail", cause)
}

// ---------------------------------------------------------------------------
// Platform-neutral source/destination abstraction
// ---------------------------------------------------------------------------

/** A transfer source opened lazily; [size] is -1 when unknown. */
interface TransferSource {
    val displayName: String
    val size: Long
    fun open(): InputStream
}

/** A single output target, created at open time. */
interface TransferDestination {
    val displayName: String
    /** Opens the final target for streaming writes. Implementations must handle temp+publish themselves. */
    fun open(): OutputStream
    /** Called by the engine after successful verification; default no-op. */
    fun publish() {}
    /** Called by the engine on failure/cancel; implementations should delete temp artifacts. */
    fun discard() {}
}

/** Factory used by the receiver to resolve (possibly conflicting) destination names. */
interface DestinationResolver {
    /** Return a destination for a peer-supplied relative path, or throw [TransferError]. */
    fun resolve(relativePath: String, expectedSize: Long): TransferDestination
    /** Called before any writes to validate the whole structure when available. */
    fun validateStructure(entries: List<TransferEntry>) {}
    /** Local filesystem root for directory extraction; null for SAF/content-URI destinations. */
    fun localRoot(): java.io.File? = null
}

data class TransferEntry(val path: String, val size: Long)

// ---------------------------------------------------------------------------
// Offers and answers (protocol-facing models; serialization lives in protocol/)
// ---------------------------------------------------------------------------

sealed class Offer {
    data class Text(val message: String) : Offer()
    data class Files(val files: List<FileSpec>) : Offer()
    data class Directory(
        val dirname: String,
        val mode: String = "zipfile/deflated",
        val zipsize: Long = -1,
        val numbytes: Long = -1,
        val numfiles: Int = -1,
    ) : Offer()

    /** A single-file offer is represented as Files with one entry, matching original semantics. */
    companion object {
        fun file(name: String, size: Long): Files = Files(listOf(FileSpec(name, size)))
    }
}

/** File metadata; extra protocol fields are parsed but not trusted for write decisions. */
data class FileSpec(
    val filename: String,
    val filesize: Long,
    val mtime: Long? = null,
)

sealed class Answer {
    object AcceptFile : Answer()
    object AcceptMessage : Answer()
    data class Reject(val reason: String? = null) : Answer()
    data class Error(val detail: String) : Answer()
}

// ---------------------------------------------------------------------------
// Lifecycle / progress
// ---------------------------------------------------------------------------

enum class TransferState {
    CREATED, OFFERING, WAITING_FOR_ACCEPTANCE, ACCEPTED, CONNECTING,
    TRANSFERRING, VERIFYING, COMPLETED, REJECTED, CANCELLED, FAILED,
    INTERRUPTED, VERIFICATION_FAILED,
}

/** A single legal transition; invalid transitions are rejected by the state machine. */
data class StateTransition(val from: TransferState, val to: TransferState, val reason: String? = null)

data class TransferProgress(
    val state: TransferState,
    val bytesTransferred: Long,
    val bytesTotal: Long,
    val perFile: List<FileProgress>,
    val bytesPerSecond: Double,
    val etaMillis: Long?,
    val startedAtMillis: Long?,
    val completedAtMillis: Long?,
    val currentError: TransferError? = null,
) {
    val fraction: Double get() = if (bytesTotal <= 0) 0.0 else (bytesTransferred.toDouble() / bytesTotal.toDouble()).coerceIn(0.0, 1.0)
}

data class FileProgress(
    val name: String,
    val bytesTransferred: Long,
    val bytesTotal: Long,
    val state: TransferState,
    val error: TransferError? = null,
)

// ---------------------------------------------------------------------------
// Session-level API used by later stages
// ---------------------------------------------------------------------------

/** Dependencies supplied by the verified prior stages; no construction logic here. */
data class TransferSessionContext(
    val phaseTransport: PhaseTransport,
    val sessionKey: SessionKey,
    val side: Side,
    val isSender: Boolean,
)

/** Result of a completed transfer; hash is local-only unless compared to a trusted value. */
data class TransferResult(
    val state: TransferState,
    val files: List<CompletedFile>,
    val localSha256: String? = null,
    val protocolHashVerified: Boolean = false,
    val error: TransferError? = null,
)

data class CompletedFile(val name: String, val size: Long, val sha256: String? = null)

/** High-level engine consumed by Stage 6 (Android app integration). */
interface TransferEngine {
    /** Sender: publish an offer and wait for acceptance; returns the accepted answer. */
    suspend fun offer(offer: Offer, transitHintsProvider: () -> Map<String, Any?>): Answer
    /** Receiver: read and validate the incoming offer. */
    suspend fun receiveOffer(): Offer
    /** Receiver: send accept/reject. */
    suspend fun answer(answer: Answer, transitHintsProvider: () -> Map<String, Any?>)
    /** Sender: stream source files over the transit pipe. */
    suspend fun send(sources: List<TransferSource>, onProgress: (TransferProgress) -> Unit): TransferResult
    /** Receiver: stream incoming files into resolved destinations. */
    suspend fun receive(resolver: DestinationResolver, onProgress: (TransferProgress) -> Unit): TransferResult
    /** Cancel this transfer; safe to call repeatedly. */
    fun cancel(reason: String = "cancelled")
    /** Current state flow. */
    fun state(): kotlinx.coroutines.flow.StateFlow<TransferState>
}
