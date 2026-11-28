@file:Suppress("unused")

package io.wormhole.android.data.history

/**
 * Stage 6 swarm, agent G5 — exclusive ownership.
 *
 * CONTRACTS §7 (persistence): history stores metadata only, deleting a history
 * row never touches user files. This file is deliberately pure Kotlin (no
 * Android, Room, WorkManager, or coroutine imports) so retention policy is
 * JVM-testable in isolation. It produces a *plan* of ids; applying the plan
 * (deleting rows) and scheduling it are separate concerns owned by the
 * persistence repository and a deferred WorkManager maintenance worker.
 *
 * CONTRACTS §3 / android-background-execution skill: WorkManager is used only
 * for deferred maintenance. This class is NOT transport: it never opens a
 * socket, touches a stream, resolves a URI, or deletes a file.
 */

/** Coarse lifecycle state of a history row, mirroring the frozen TransferStatus. */
enum class PrunableStatus {
    QUEUED,
    CONNECTING,
    NEGOTIATING,
    WAITING_FOR_ACCEPT,
    ACTIVE,
    COMPLETED,
    FAILED,
    CANCELLED,
    INTERRUPTED,
    BLOCKED_ENGINE_UNAVAILABLE,
}

/**
 * Minimal, self-contained view of a history row required by the retention
 * policy. The Room entity / frozen TransferRecord (CONTRACTS §7) carries more
 * fields; callers map only these five into [PrunableRecord]. In particular no
 * display name, destination label, or other field is ever read here — the
 * pruner needs only an opaque id, a timestamp, and a status.
 *
 * Invariants:
 *  - [id] is opaque and safe to log (never a path or secret).
 *  - [startedAtMillis] / [completedAtMillis] are epoch milliseconds;
 *    [completedAtMillis] is null while the row is unfinished.
 */
data class PrunableRecord(
    val id: String,
    val startedAtMillis: Long,
    val completedAtMillis: Long?,
    val status: PrunableStatus,
)

/** Bounds for one pruning pass. Both limits are optional. */
data class RetentionPolicy(
    /** Delete terminal rows completed strictly before (now - [retentionDays]). */
    val retentionDays: Int? = null,
    /** After age pruning, keep at most this many remaining *terminal* rows. */
    val maxCount: Int? = null,
) {
    init {
        require(retentionDays == null || retentionDays >= 0) {
            "retentionDays must be non-negative"
        }
        require(maxCount == null || maxCount >= 0) {
            "maxCount must be non-negative"
        }
    }
}

/**
 * Result of a pruning decision: ids of history rows exclusively.
 *
 * [protectedIds] lists rows that were over the count limit but were kept
 * because they completed within the retention window (or are non-terminal).
 * It is diagnostic only — no file paths, no secrets, and no side effects.
 */
data class PrunePlan(
    val idsToDelete: List<String>,
    val protectedIds: List<String> = emptyList(),
) {
    val isEmpty: Boolean get() = idsToDelete.isEmpty()
}

/** Terminal statuses are the only rows eligible for pruning (CONTRACTS §1). */
private val TERMINAL_STATUSES = setOf(
    PrunableStatus.COMPLETED,
    PrunableStatus.FAILED,
    PrunableStatus.CANCELLED,
    PrunableStatus.INTERRUPTED,
    PrunableStatus.BLOCKED_ENGINE_UNAVAILABLE,
)

/** A row is terminal by status alone; an incomplete terminal row uses its start time. */
private fun PrunableRecord.isTerminal(): Boolean = status in TERMINAL_STATUSES

/** Timestamp used for age comparison: completion time when present, else start. */
private fun PrunableRecord.effectiveTimeMillis(): Long = completedAtMillis ?: startedAtMillis

/**
 * Computes which history records to prune. Pure: no I/O, no clock reads beyond
 * the injected [nowMillis], no mutation of [records], no file access.
 *
 * Decision order and invariants:
 *  1. Non-terminal rows are NEVER pruned (they may still be active work).
 *  2. Terminal rows strictly older than the retention window are pruned first.
 *     A row with unknown/invalid timestamp is kept (fail-safe: never prune what
 *     cannot be proven old).
 *  3. "Newer than retention" means age < retentionDays. These rows are ALWAYS
 *     preserved, even when maxCount is exceeded — recency wins over count.
 *  4. Only after age pruning does maxCount apply, to the remaining *terminal*
 *     rows, pruning the oldest by effective timestamp until the cap is met.
 *     Protected (recent) rows are excluded from this count-based pruning.
 *  5. Ids are unique in the output; input duplicates are ignored. The plan is
 *     deterministic: age-pruned ids sorted oldest-first, then count-pruned ids
 *     oldest-first.
 *  6. This plan affects history metadata only. Applying it must never delete,
 *     rename, or modify any user file (CONTRACTS §7).
 *
 * @param records snapshot of history rows to evaluate.
 * @param policy retention bounds; both null means prune nothing.
 * @param nowMillis injected clock for deterministic JVM tests.
 */
fun planPrune(
    records: Collection<PrunableRecord>,
    policy: RetentionPolicy,
    nowMillis: Long = System.currentTimeMillis(),
): PrunePlan {
    if (policy.retentionDays == null && policy.maxCount == null) return PrunePlan(emptyList())

    // De-duplicate by id; first occurrence wins, keeping the decision stable.
    val byId = LinkedHashMap<String, PrunableRecord>()
    for (record in records) {
        if (record.id.isEmpty()) continue
        byId.putIfAbsent(record.id, record)
    }

    val cutoffMillis = policy.retentionDays?.let { days ->
        // Long arithmetic; days is validated non-negative. Guard against overflow.
        val window = days.toLong() * MILLIS_PER_DAY
        if (window <= 0L || nowMillis <= Long.MIN_VALUE + window) Long.MIN_VALUE else nowMillis - window
    }

    val terminal = byId.values.filter { it.isTerminal() }

    // A row is "recent" unless its timestamp is strictly older than the cutoff.
    // Unknown/invalid timestamps (<= 0) are treated as recent: fail-safe, so we
    // never prune a row we cannot prove is old. Recent rows are protected from
    // BOTH age pruning and count pruning — recency always wins.
    fun isRecent(record: PrunableRecord): Boolean {
        if (cutoffMillis == null) return false
        val time = record.effectiveTimeMillis()
        return time <= 0L || time >= cutoffMillis
    }

    val protectedIds = terminal.filter(::isRecent).map { it.id }.sorted()
    val countEligible = terminal.filterNot(::isRecent)

    // Step 2: age-based pruning of provably old terminal rows.
    val prunedIds = LinkedHashSet<String>()
    val agePruned = if (cutoffMillis == null) {
        emptyList()
    } else {
        countEligible.filter { it.effectiveTimeMillis() < cutoffMillis }
    }
    agePruned.forEach { prunedIds.add(it.id) }

    // Steps 3-4: after age pruning, apply maxCount to the remaining cap-eligible
    // terminal rows. Protected recent rows are excluded entirely (steps 3).
    val cap = policy.maxCount
    if (cap != null) {
        val remainingEligible = countEligible.filterNot { it.id in prunedIds }
        val overflow = remainingEligible.size - cap
        if (overflow > 0) {
            remainingEligible
                .sortedWith(compareBy<PrunableRecord> { it.effectiveTimeMillis() }.thenBy { it.id })
                .take(overflow)
                .forEach { prunedIds.add(it.id) }
        }
    }

    // Age-pruned first (oldest first), then count-pruned (already oldest-first).
    val ordered = agePruned
        .sortedWith(compareBy<PrunableRecord> { it.effectiveTimeMillis() }.thenBy { it.id })
        .map { it.id }
        .toMutableList()
    prunedIds.filterNot { it in ordered }.sorted().let(ordered::addAll)

    return PrunePlan(idsToDelete = ordered, protectedIds = protectedIds)
}

private const val MILLIS_PER_DAY = 24L * 60L * 60L * 1_000L
