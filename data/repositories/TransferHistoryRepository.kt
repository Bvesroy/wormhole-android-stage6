@file:Suppress("unused")

package io.wormhole.android.data.repositories

import io.wormhole.android.core.api.FailureCategory
import io.wormhole.android.core.api.HistoryQuery
import io.wormhole.android.core.api.TransferDirection
import io.wormhole.android.core.api.TransferRecord
import io.wormhole.android.core.api.TransferStatus
import io.wormhole.android.data.database.TransferDao
import io.wormhole.android.data.database.TransferRecordEntity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

/**
 * Stage 6 swarm, agent G2 — exclusive ownership of this file.
 *
 * Persistence repository for transfer history (CONTRACTS.md §7). It wraps a
 * [TransferDao] and exposes record-level operations to the coordinator layer.
 *
 * ## Non-destructive delete guarantee
 *
 * Every delete path in this class resolves to a `DELETE ... FROM transfer_records`
 * statement on the metadata table only. There is no file, path, URI, stream,
 * `ContentResolver`, or `java.io.File` operation anywhere in this file. Deleting
 * a history row or clearing history can therefore never delete, rename, modify,
 * or even enumerate a user file (CONTRACTS §2 line 52, §7). The repository never
 * stores paths or secrets: it only handles the frozen twelve metadata columns.
 *
 * ## Seams
 *
 * - The expected DAO is [io.wormhole.android.data.database.TransferDao]. It is
 *   present in this workspace and supplies [TransferRecordEntity] plus all
 *   required queries (`insert`, `upsert`, `getById`, `query`, `deleteById`,
 *   `deleteAllHistory`, `count`, `updateStatus`). No local DAO interface is
 *   needed. If a JVM-only consumer lacks Room, it can supply a hand-written
 *   fake implementing the same [TransferDao] surface; this class depends only
 *   on that interface, not on Room runtime classes.
 * - The canonical model is [io.wormhole.android.core.api.TransferRecord]. The
 *   mapping functions [toEntity] / [toCore] are top-level, `internal`, and pure
 *   (no Android, Room, coroutine, clock, or I/O calls) so they are directly
 *   JVM-testable. Timestamp injection in [recordStart], [recordProgress], and
 *   [recordTerminal] keeps writes deterministic in tests.
 * - No secrets are logged: this class emits no log statements at all. Error
 *   paths use typed results/state, never message strings containing ids,
 *   paths, URIs, or metadata values.
 */

/** Number of milliseconds between two progress writes for the same transfer.
 * Progress is throttled to at most 5 Hz, matching CONTRACTS §5 notification
 * throttling and avoiding a database write on every byte arrival. */
const val PROGRESS_THROTTLE_MILLIS: Long = 200L

/** Pure entity -> core mapping. No side effects, no I/O, no logging. */
internal fun toCore(entity: TransferRecordEntity): TransferRecord = TransferRecord(
    id = entity.id,
    direction = entity.direction,
    displayName = entity.displayName,
    itemCount = entity.itemCount,
    bytesTotal = entity.bytesTotal,
    startedAtMillis = entity.startedAt,
    completedAtMillis = entity.completedAt,
    status = entity.status,
    failureCategory = entity.failureCategory,
    transport = entity.transport,
    destinationLabel = entity.destinationLabel,
    verification = entity.verification,
)

/** Pure core -> entity mapping. No side effects, no I/O, no logging. */
internal fun toEntity(record: TransferRecord): TransferRecordEntity = TransferRecordEntity(
    id = record.id,
    direction = record.direction,
    displayName = record.displayName,
    itemCount = record.itemCount,
    bytesTotal = record.bytesTotal,
    startedAt = record.startedAtMillis,
    completedAt = record.completedAtMillis,
    status = record.status,
    failureCategory = record.failureCategory,
    transport = record.transport,
    destinationLabel = record.destinationLabel,
    verification = record.verification,
)

/** True for statuses that finish a transfer (CONTRACTS §1). Pure and JVM-safe. */
internal fun isTerminal(status: TransferStatus): Boolean = when (status) {
    TransferStatus.COMPLETED,
    TransferStatus.FAILED,
    TransferStatus.CANCELLED,
    TransferStatus.INTERRUPTED,
    TransferStatus.BLOCKED_ENGINE_UNAVAILABLE,
    -> true

    TransferStatus.QUEUED,
    TransferStatus.CONNECTING,
    TransferStatus.NEGOTIATING,
    TransferStatus.WAITING_FOR_ACCEPT,
    TransferStatus.ACTIVE,
    -> false
}

/**
 * Result of a terminal write. No message strings are carried, so an error can
 * never leak ids, labels, or metadata into logs or UI text.
 */
enum class TerminalWriteResult {
    /** Row existed and the atomic status update was applied. */
    APPLIED,
    /** No row existed for the id; nothing was written. */
    NOT_FOUND,
}

/**
 * Concrete Room-backed repository. All mutations are suspend functions so they
 * can run inside Room's transaction/coroutine context.
 *
 * @param dao metadata-only DAO; may be a fake on the JVM.
 * @param clock injected epoch-millisecond clock for deterministic tests.
 * @param progressThrottleMillis minimum interval between progress writes per id.
 */
class TransferHistoryRepository(
    private val dao: TransferDao,
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val progressThrottleMillis: Long = PROGRESS_THROTTLE_MILLIS,
) {
    init {
        require(progressThrottleMillis >= 0L) { "progressThrottleMillis must be non-negative" }
    }

    /** Per-id timestamp of the last accepted progress write. */
    private val lastProgressWrite = HashMap<String, Long>()

    /**
     * Records the start of a transfer as a fresh row. Conflict aborts rather
     * than replacing an existing row, so replaying a start cannot silently
     * clobber history. The started timestamp is injected (defaults to now).
     *
     * @return the stored record, or null when a row with this id already exists
     *   (duplicate start). No error text is produced, so nothing is logged.
     */
    suspend fun recordStart(record: TransferRecord): TransferRecord? {
        if (dao.getById(record.id) != null) return null
        val now = clock()
        val withStart = if (record.startedAtMillis <= 0L) {
            record.copy(startedAtMillis = now)
        } else {
            record
        }
        // Reset any prior throttle state for a reused id (defensive; ids are opaque).
        lastProgressWrite.remove(record.id)
        dao.insert(toEntity(withStart))
        return withStart
    }

    /**
     * Throttled, idempotent progress update. Uses an upsert (atomic by primary
     * key) so repeated or out-of-order progress events cannot create duplicates
     * or lose a row. Writes for the same id are accepted at most once per
     * [progressThrottleMillis]; the first write for an id is always accepted.
     *
     * The existing start time is preserved: a progress event never rewrites
     * `startedAt` or `completedAt`. Also, terminal rows are never regressed to a
     * non-terminal state by a late progress event.
     *
     * @return the entity written, or null when throttled / row missing / the
     *   row is already terminal. Returns only opaque metadata, never log text.
     */
    suspend fun recordProgress(record: TransferRecord): TransferRecord? {
        val existing = dao.getById(record.id) ?: return null
        if (isTerminal(existing.status)) return null

        val now = clock()
        val previous = lastProgressWrite[record.id]
        if (previous != null && now - previous < progressThrottleMillis) return null

        val merged = toCore(existing).copy(
            bytesTotal = record.bytesTotal,
            status = record.status,
            displayName = record.displayName,
            itemCount = record.itemCount,
            transport = record.transport,
            destinationLabel = record.destinationLabel,
            verification = record.verification,
            failureCategory = record.failureCategory,
            // Preserve immutable start/completion metadata from the stored row.
            startedAtMillis = existing.startedAt,
            completedAtMillis = existing.completedAt,
        )
        dao.upsert(toEntity(merged))
        lastProgressWrite[record.id] = now
        return merged
    }

    /**
     * Applies a terminal state (status + failure category + verification +
     * completion time) in one atomic DAO call. The DAO's `upsert` replaces the
     * metadata row by primary key in a single transaction, so a terminal status
     * can never be observed without its timestamp and failure reason. (The
     * DAO's `updateStatus` is the alternative when verification is unchanged;
     * upsert is used here because verification is part of the frozen row.)
     * This is the fail-closed path for missing engines: pass
     * [TransferStatus.BLOCKED_ENGINE_UNAVAILABLE] with
     * [FailureCategory.ENGINE_UNAVAILABLE].
     *
     * @return [TerminalWriteResult.APPLIED] when the row existed, otherwise
     *   [TerminalWriteResult.NOT_FOUND]. No failure message is produced.
     */
    suspend fun recordTerminal(
        id: String,
        status: TransferStatus,
        failure: FailureCategory,
        verification: String? = null,
    ): TerminalWriteResult {
        require(isTerminal(status)) { "recordTerminal requires a terminal status" }
        val existing = dao.getById(id) ?: return TerminalWriteResult.NOT_FOUND
        val completedAt = clock()
        val updated = toCore(existing).copy(
            status = status,
            failureCategory = failure,
            verification = verification,
            completedAtMillis = completedAt,
        )
        dao.upsert(toEntity(updated))
        lastProgressWrite.remove(id)
        return TerminalWriteResult.APPLIED
    }

    /**
     * Observable history with optional filters, newest first.
     *
     * Seam note: the canonical [HistoryQuery] carries a set of statuses, a time
     * window, and a limit, while the frozen [TransferDao.query] supports a
     * search string, one status, and one direction. When a single status is
     * requested it is pushed into SQL; for a set of statuses (or no status) the
     * DAO returns all rows and the status set is applied in memory. Time bounds
     * and limits are likewise applied here after the DAO's SQL filter. The
     * per-row mapping is the pure [toCore], and every filtering decision is
     * metadata-only and testable on the JVM.
     *
     * Performance seam for the integration lead: a future DAO overload
     * accepting `List<TransferStatus>` plus time bounds could push these filters
     * into SQL; this repository would then delegate to it without changing its
     * public surface.
     */
    fun history(query: HistoryQuery): Flow<List<TransferRecord>> {
        val statuses = query.statuses
        val daoStatus = if (statuses?.size == 1) statuses.first() else null
        return dao.query(status = daoStatus, direction = query.direction)
            .map { rows -> applyFilters(rows.map(::toCore), query) }
    }

    /** Post-filter applied after the DAO query; no I/O, no logging. */
    private fun applyFilters(rows: List<TransferRecord>, query: HistoryQuery): List<TransferRecord> {
        var result = rows
        query.statuses?.let { statuses ->
            if (statuses.isNotEmpty()) result = result.filter { it.status in statuses }
        }
        query.sinceMillis?.let { since -> result = result.filter { it.startedAtMillis >= since } }
        query.untilMillis?.let { until -> result = result.filter { it.startedAtMillis <= until } }
        if (query.limit > 0 && result.size > query.limit) result = result.take(query.limit)
        return result
    }

    /**
     * Deletes ONE history row by id. Row-only: this resolves exclusively to the
     * DAO's `DELETE FROM transfer_records WHERE id = :id`. No user file is
     * touched, renamed, opened, or enumerated.
     *
     * @return true when a row was removed; false otherwise.
     */
    suspend fun deleteHistory(id: String): Boolean {
        lastProgressWrite.remove(id)
        return dao.deleteById(id) > 0
    }

    /**
     * Deletes ALL history rows. Row-only: this resolves exclusively to the
     * DAO's `DELETE FROM transfer_records`. File contents, SAF URIs, and user
     * files are never enumerated or deleted.
     *
     * @return the number of removed metadata rows (may be 0).
     */
    suspend fun clearHistory(): Int {
        lastProgressWrite.clear()
        return dao.deleteAllHistory()
    }

    /** Count of history rows, for integrity checks and tests. Never logged. */
    suspend fun countByStatus(status: TransferStatus): Int {
        // Room's Flow emits the current snapshot as its first value; take that
        // one-shot value and count matching rows. Never logged with values.
        val snapshot = dao.query(status = status).first()
        return snapshot.count { record -> record.status == status }
    }
}
