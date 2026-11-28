package io.wormhole.android.application.lifecycle

/**
 * App-start recovery for transfers interrupted by process death (Stage 6, Team F / F3).
 *
 * ## Ground truth — active sockets cannot survive process death
 *
 * When the Android process is killed (user swipe, OOM killer, crash, or OS restart),
 * every in-memory socket/handshake state, foreground-service session, and live stream
 * is destroyed with the process. There is no mechanism to reattach to a TCP/TLS socket
 * or a Wormhole transit/mailbox session owned by a dead process. Consequently:
 *
 * - **No resume is advertised, attempted, or simulated.** A half-finished transfer is
 *   *never* restarted, reconnected, or marked COMPLETED. It is marked INTERRUPTED so
 *   the user can explicitly start a new transfer.
 * - This component only reconciles **persisted** records (CONTRACTS §7) with the
 *   fact that the previous process is gone. It is pure with respect to networking:
 *   it neither opens sockets nor touches the transfer engine (CONTRACTS §2).
 * - Because the Stage 4/5 engines are not on disk (STAGE6_EXECUTION_LEDGER §0),
 *   no real transfer could have survived anyway; this code does not fabricate one.
 *
 * ## Behavior on restart (exact)
 *
 * 1. [recover] reads all persisted records via [TransferRecordRepository].
 * 2. Each record whose status is **non-terminal** (QUEUED, CONNECTING, NEGOTIATING,
 *    WAITING_FOR_ACCEPT, ACTIVE — i.e. not COMPLETED/FAILED/CANCELLED/INTERRUPTED/
 *    BLOCKED_ENGINE_UNAVAILABLE) is classified by the pure [recoverStatus] with
 *    `wasProcessAlive = false`, yielding INTERRUPTED.
 * 3. Only those records are handed to [TransferRecordRepository::markInterrupted].
 *    Terminal records are untouched. Completed transfers are never downgraded;
 *    failed/cancelled records stay as-is.
 * 4. [RecoveryReport] with **counts only** is emitted via [onReport] (total records
 *    examined, number interrupted, number left terminal). No ids, display names,
 *    failure details, paths, URIs, or secrets appear in the report or in logs.
 * 5. [cleanupAbandonedTempFiles] is invoked exactly once with the number of
 *    interrupted records, so the owner can delete orphaned temporary files. The
 *    callback owns the actual file deletion; this class never touches the filesystem
 *    or user files (CONTRACTS §7: history deletion never touches user files).
 *
 * Concurrency/idempotence: calling [recover] again after a completed recovery reads
 * the now-INTERRUPTED records, classifies zero as non-terminal, and emits a report
 * with zero interruptions. It is safe to call at every app start.
 */
class ProcessDeathRecovery(
    private val repository: TransferRecordRepository,
    private val cleanupAbandonedTempFiles: (interruptedCount: Int) -> Unit,
    private val onReport: (RecoveryReport) -> Unit,
) {
    /**
     * Reconcile persisted records with the fact that this is a fresh process.
     * Must be called from app startup (on the main/application scope, off the UI thread
     * if the repository is backed by Room). See class kdoc for exact behavior.
     */
    suspend fun recover() {
        val records = repository.readAll()
        val interruptedIds = records.filter { recoverStatus(it.status, wasProcessAlive = false) == TransferStatus.INTERRUPTED }
            .map { it.id }

        if (interruptedIds.isNotEmpty()) {
            repository.markInterrupted(interruptedIds)
        }

        // Counts only: no ids, paths, names, or secrets leave this boundary.
        onReport(
            RecoveryReport(
                totalRecords = records.size,
                interruptedCount = interruptedIds.size,
                untouchedTerminalCount = records.size - interruptedIds.size,
            ),
        )

        // Exactly once per recovery pass, even when zero were interrupted (no-op
        // callback semantics are left to the owner). No filesystem access here.
        cleanupAbandonedTempFiles(interruptedIds.size)
    }

    /** Counter-only recovery summary. Deliberately contains no identifiers or secrets. */
    data class RecoveryReport(
        val totalRecords: Int,
        val interruptedCount: Int,
        val untouchedTerminalCount: Int,
    )

    /** Minimal persisted transfer view required for recovery (CONTRACTS §7 entity). */
    data class PersistedTransfer(
        val id: String,
        val status: TransferStatus,
    )

    /**
     * Seam to `data directory` (Team G). The Room DAO / repository implementation lives in
     * `data/` and implements this interface; this lifecycle class depends only on the
     * interface, never on Room or any Android framework type. JVM tests can supply a
     * fake. [markInterrupted] must atomically write `INTERRUPTED` for the given ids.
     */
    interface TransferRecordRepository {
        suspend fun readAll(): List<PersistedTransfer>
        suspend fun markInterrupted(ids: List<String>)
    }

    /** Local mirror of the frozen status enum (CONTRACTS §1) for JVM isolation. */
    enum class TransferStatus {
        QUEUED, CONNECTING, NEGOTIATING, WAITING_FOR_ACCEPT, ACTIVE,
        COMPLETED, FAILED, CANCELLED, INTERRUPTED, BLOCKED_ENGINE_UNAVAILABLE,
    }

    companion object {
        /**
         * Pure classifier for JVM tests — no Android, no I/O, no state.
         *
         * A non-terminal status observed after a dead process becomes INTERRUPTED.
         * Terminal statuses are preserved verbatim. When [wasProcessAlive] is true
         * (the status belongs to the current, live process) nothing is changed —
         * this prevents the classifier from interrupting in-flight transfers when
         * used for purposes other than cold-start recovery.
         *
         * Active sockets cannot survive process death, so `wasProcessAlive = false`
         * always yields INTERRUPTED for ACTIVE (and all other non-terminal states);
         * there is no "resume" outcome by design.
         */
        fun recoverStatus(lastStatus: TransferStatus, wasProcessAlive: Boolean): TransferStatus =
            if (wasProcessAlive || lastStatus.isTerminal) lastStatus else TransferStatus.INTERRUPTED

        private val TransferStatus.isTerminal: Boolean
            get() = when (this) {
                TransferStatus.COMPLETED,
                TransferStatus.FAILED,
                TransferStatus.CANCELLED,
                TransferStatus.INTERRUPTED,
                TransferStatus.BLOCKED_ENGINE_UNAVAILABLE,
                -> true
                else -> false
            }
    }
}
