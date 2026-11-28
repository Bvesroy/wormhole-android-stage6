package com.wormhole.android.application.dependency

import kotlinx.coroutines.flow.Flow

// ---------------------------------------------------------------------------
// CONTRACTS §1 — observable transfer model. These are the UI-facing types
// referenced by TransferCoordinator/TransferEngineGateway (CONTRACTS §2).
// ASSUMPTION: CONTRACTS §1/§2 define these names in code blocks but do not say
// which file owns them. Team A owns this package (ledger §3), so they live here
// until teams A3/A4 relocate/refine them. Do not add socket/crypto/DB details.
// ---------------------------------------------------------------------------

enum class TransferDirection { SEND, RECEIVE }

enum class TransferStatus {
    QUEUED, CONNECTING, NEGOTIATING, WAITING_FOR_ACCEPT, ACTIVE,
    COMPLETED, FAILED, CANCELLED, INTERRUPTED, BLOCKED_ENGINE_UNAVAILABLE
}

enum class FailureCategory {
    NONE, NETWORK, STORAGE, PERMISSION, PROTOCOL, PEER_REJECTED,
    INSUFFICIENT_SPACE, URI_REVOKED, ENGINE_UNAVAILABLE, INTERNAL
}

data class TransferProgress(
    val id: String,
    val direction: TransferDirection,
    val displayName: String,        // safe display name only, never a path/secret (CONTRACTS §1)
    val status: TransferStatus,
    val bytesTransferred: Long,
    val bytesTotal: Long,
    val speedBps: Double,
    val failure: FailureCategory,
    val detail: String?,            // secret-free, diagnostics only
    val destinationLabel: String?,  // opaque, never a filesystem path
    val verification: String?,      // result label, no secrets
    val code: String? = null        // sender-side wormhole code, display-only
)

sealed interface PlatformEvent {
    data class Progress(val snapshot: TransferProgress) : PlatformEvent
    data class IncomingOffer(val id: String, val summary: String, val senderLabel: String?) : PlatformEvent
    data class StateChanged(val state: AppState) : PlatformEvent
    data class Error(val category: FailureCategory, val message: String) : PlatformEvent
    data class CodeReady(val id: String, val code: String) : PlatformEvent
}

enum class AppState { IDLE, CONNECTING, AWAITING_ACCEPT, TRANSFERRING, RECOVERING, DEGRADED }

// ---------------------------------------------------------------------------
// Request/result payloads referenced by CONTRACTS §2 signatures. ASSUMPTION:
// field sets are minimal and derived from CONTRACTS §1/§4/§6/§7; other teams may
// extend them without changing the frozen interface method names.
// ---------------------------------------------------------------------------

/** CONTRACTS §2: createSend(SendRequest). Streams are opaque SAF/share URIs (§4/§6). */
data class SendRequest(
    val items: List<StreamSource>,
    val displayName: String? = null,
    val destinationLabel: String? = null
)

/** CONTRACTS §2: createReceive(ReceiveRequest). */
data class ReceiveRequest(
    val displayName: String? = null,
    val destinationLabel: String? = null
)

/** CONTRACTS §2: history(HistoryQuery). */
data class HistoryQuery(
    val limit: Int = 100,
    val statusFilter: TransferStatus? = null
)

/** CONTRACTS §7: Room entity TransferRecord columns; no secrets or file contents. */
data class TransferRecord(
    val id: String,
    val direction: TransferDirection,
    val displayName: String,
    val itemCount: Int,
    val bytesTotal: Long,
    val startedAt: Long,
    val completedAt: Long?,
    val status: TransferStatus,
    val failureCategory: FailureCategory,
    val transport: String,
    val destinationLabel: String?,
    val verification: String?
)

/** CONTRACTS §2: openSession(EngineOffer). Opaque summary, no payload contents. */
data class EngineOffer(
    val id: String,
    val summary: String,
    val senderLabel: String? = null
)

/** CONTRACTS §2: opaque engine session handle supplied by Stage 4/5 engines. */
interface EngineSession {
    val id: String
}

/** CONTRACTS §2/§4: one input item; URI is opaque, never converted to a path. */
interface StreamSource {
    val displayName: String
    val sizeBytes: Long
}

/** CONTRACTS §2/§4: one output sink; label is opaque, never a filesystem path. */
interface StreamSink {
    val destinationLabel: String
}

/** CONTRACTS §2: capability interfaces (fakeable on JVM). */
interface TransferCoordinator {
    val transfers: kotlinx.coroutines.flow.StateFlow<List<TransferProgress>>
    val events: Flow<PlatformEvent>
    fun createSend(params: SendRequest): String                 // returns transfer id
    fun createReceive(params: ReceiveRequest): String
    fun acceptIncoming(id: String): Boolean
    fun rejectIncoming(id: String): Boolean
    fun cancel(id: String): Boolean
    fun begin(id: String): Boolean                              // starts/attaches FGS
    fun history(query: HistoryQuery): Flow<List<TransferRecord>>
    fun deleteHistory(id: String): Boolean                      // never deletes user files
}

interface TransferEngineGateway {                               // wraps Stage 4/5 engines
    suspend fun openSession(offer: EngineOffer): EngineSession
    suspend fun sendFiles(session: EngineSession, items: List<StreamSource>, onProgress: (Long, Long) -> Unit)
    suspend fun receiveFiles(session: EngineSession, sink: StreamSink, onProgress: (Long, Long) -> Unit)
}
