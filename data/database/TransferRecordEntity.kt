package io.wormhole.android.data.database

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import io.wormhole.android.core.api.FailureCategory
import io.wormhole.android.core.api.TransferDirection
import io.wormhole.android.core.api.TransferStatus

/**
 * Room row for one transfer history entry (CONTRACTS.md §7, lines 97-101).
 *
 * Metadata only. The twelve columns are exactly the frozen set:
 * `id, direction, displayName, itemCount, bytesTotal, startedAt, completedAt,
 * status, failureCategory, transport, destinationLabel, verification`.
 *
 * Secret-safety invariants:
 *  - No column stores a secret, key passphrase, mailbox code, protocol byte,
 *    filesystem path, `content://` URI, or file content.
 *  - [displayName] is a safe display name only (never a path).
 *  - [destinationLabel] is an opaque, user-recognizable label (e.g. a SAF
 *    display name), never a filesystem path or URI path component.
 *  - [verification] is a result label (e.g. "verified"), never secret material.
 *  - [transport] is a coarse transport label, not a network address.
 *
 * Deleting a row is history-only: it never deletes or modifies a user file.
 *
 * The three indexes are on [status], [startedAt], and [direction] as required by
 * CONTRACTS §7 / ANDROID_ARCHITECTURE.md ADR-003. Enums are stored as strings via
 * the converters declared in [TransferDatabase] (no separate converter file).
 */
@Entity(
    tableName = "transfer_records",
    indices = [
        Index(value = ["status"]),
        Index(value = ["startedAt"]),
        Index(value = ["direction"]),
    ],
)
data class TransferRecordEntity(
    /** Stable transfer id; primary key, never a filesystem path. */
    @PrimaryKey
    @ColumnInfo(name = "id")
    val id: String,

    /** Outgoing or incoming; stored as the enum name. */
    @ColumnInfo(name = "direction")
    val direction: TransferDirection,

    /** Safe display name only — never a path or secret. */
    @ColumnInfo(name = "displayName")
    val displayName: String,

    /** Number of items in the transfer (bounded by the share-sheet contract). */
    @ColumnInfo(name = "itemCount")
    val itemCount: Int,

    /** Total bytes; non-negative, metadata only. */
    @ColumnInfo(name = "bytesTotal")
    val bytesTotal: Long,

    /** Start time as epoch milliseconds (UTC), used for history ordering. */
    @ColumnInfo(name = "startedAt")
    val startedAt: Long,

    /** Completion time as epoch milliseconds (UTC), null while unfinished. */
    @ColumnInfo(name = "completedAt")
    val completedAt: Long? = null,

    /** Observable lifecycle state; stored as the enum name. */
    @ColumnInfo(name = "status")
    val status: TransferStatus,

    /** Coarse, secret-free failure classification; stored as the enum name. */
    @ColumnInfo(name = "failureCategory")
    val failureCategory: FailureCategory,

    /** Coarse transport label (e.g. "wifi-direct"), never an address or secret. */
    @ColumnInfo(name = "transport")
    val transport: String? = null,

    /** Opaque destination label, never a filesystem path or URI. */
    @ColumnInfo(name = "destinationLabel")
    val destinationLabel: String? = null,

    /** Secret-free verification result label, never secret material. */
    @ColumnInfo(name = "verification")
    val verification: String? = null,
)
