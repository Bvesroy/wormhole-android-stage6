package io.wormhole.android.core.api

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow

/**
 * Capability interface for driving transfers, implemented by platform adapters
 * and fakeable on the JVM. This interface is pure Kotlin (no Android imports).
 *
 * Invariants shared by all members:
 *  - No secrets cross this boundary: requests carry opaque item references and
 *    safe display labels, never keys, tokens, codes, or file contents.
 *  - User-visible names and labels are already sanitized; implementations must
 *    not interpret [SendRequest.displayName], [ReceiveRequest.displayName], or
 *    destination labels as paths.
 *  - [deleteHistory] removes only local history metadata. It must never delete,
 *    modify, or rename user files.
 *  - When the underlying engines are unavailable, implementations must fail
 *    closed: publish [TransferStatus.BLOCKED_ENGINE_UNAVAILABLE] with
 *    [FailureCategory.ENGINE_UNAVAILABLE]; no simulated success is permitted.
 */
interface TransferCoordinator {
    /** Current snapshots of all known transfers, keyed by transfer id. */
    val transfers: StateFlow<List<TransferProgress>>

    /** Secret-free observable events emitted by the platform layer. */
    val events: Flow<PlatformEvent>

    /** Creates an outgoing transfer and returns its opaque transfer id. */
    fun createSend(params: SendRequest): String

    /** Creates an incoming transfer slot and returns its opaque transfer id. */
    fun createReceive(params: ReceiveRequest): String

    /** Accepts a pending incoming offer; returns false if the id is not acceptable. */
    fun acceptIncoming(id: String): Boolean

    /** Rejects a pending incoming offer; returns false if the id is not rejectable. */
    fun rejectIncoming(id: String): Boolean

    /** Cancels an active or queued transfer; safe to call repeatedly. */
    fun cancel(id: String): Boolean

    /** Starts or attaches the foreground service for a transfer. */
    fun begin(id: String): Boolean

    /** Queries persisted history; [TransferRecord] values contain no secrets. */
    fun history(query: HistoryQuery): Flow<List<TransferRecord>>

    /** Deletes history metadata only; never deletes user files. */
    fun deleteHistory(id: String): Boolean
}

/**
 * Parameters for creating an outgoing transfer.
 *
 * Invariants:
 *  - [itemUris] are opaque provider URIs as strings (for example `content://`).
 *    They must never be converted to filesystem paths or logged verbatim.
 *  - [displayName] is a safe, already-sanitized display name, never a path.
 *  - [destinationLabel] is an opaque, user-recognizable destination label,
 *    never a filesystem path or credential.
 */
data class SendRequest(
    val displayName: String,
    val itemUris: List<String>,
    val destinationLabel: String? = null
)

/**
 * Parameters for creating an incoming transfer slot.
 *
 * Invariants:
 *  - [displayName] is a safe, already-sanitized display name, never a path.
 *  - [destinationLabel] is opaque and never a filesystem path. Implementations
 *    resolve actual destinations through SAF; this label is display-only.
 *  - [expectedBytes] is advisory; a negative value means unknown.
 */
data class ReceiveRequest(
    val displayName: String,
    val destinationLabel: String? = null,
    val expectedBytes: Long = -1L
)

/**
 * Filter for history queries. All bounds are optional; null means unrestricted.
 * [direction] null means both directions. [limit] <= 0 means no limit.
 */
data class HistoryQuery(
    val direction: TransferDirection? = null,
    val statuses: Set<TransferStatus>? = null,
    val sinceMillis: Long? = null,
    val untilMillis: Long? = null,
    val limit: Int = 0
)

/**
 * A persisted history entry (mirrors the Stage 6 Room entity).
 *
 * Invariants:
 *  - Contains no secrets, keys, plaintext, or file contents.
 *  - [displayName] is a safe display name and [destinationLabel] is opaque,
 *    never a filesystem path.
 *  - Timestamps are epoch milliseconds; [completedAtMillis] is null while the
 *    transfer is unfinished.
 *  - [transport] is a coarse label (for example "direct" or "relay"), not a
 *    private network address.
 *  - [verification] is a result label only, with no secret material.
 */
data class TransferRecord(
    val id: String,
    val direction: TransferDirection,
    val displayName: String,
    val itemCount: Int,
    val bytesTotal: Long,
    val startedAtMillis: Long,
    val completedAtMillis: Long?,
    val status: TransferStatus,
    val failureCategory: FailureCategory,
    val transport: String?,
    val destinationLabel: String?,
    val verification: String?
)
