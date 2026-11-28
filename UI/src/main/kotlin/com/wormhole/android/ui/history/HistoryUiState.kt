package com.wormhole.android.ui.history

import com.wormhole.android.ui.model.HistoryFilter
import com.wormhole.android.ui.model.UiFailure
import com.wormhole.android.ui.model.UiTransfer
import kotlinx.coroutines.flow.Flow

/**
 * Minimal UI-owned history seam (UI/STAGE7_CONTRACT.md §0/§1/§5;
 * ANDROID/API_SURFACE.md §2/§4.9).
 *
 * The :ui module may not import app/core/platform internals or Room, so this is a
 * UI-local mirror of the frozen `TransferCoordinator.history(query)` /
 * `deleteHistory(id)` capability. The integration lead binds it to the real
 * coordinator by mapping [HistoryFilter] onto the frozen `HistoryQuery`
 * (direction/status/limit) and mapping persisted records onto [UiTransfer].
 *
 * Invariants:
 *  - [history] is the ONLY history data source. Active `transfers`, one-shot
 *    events, fixtures, and preview data must never be merged in production.
 *  - The returned Flow is reactive: it emits a fresh list whenever persisted
 *    records change. Every emitted value is already real, secret-free UI data.
 *  - [deleteHistory] deletes ONLY the history record (never user files).
 *    Its Boolean return is command acceptance, not proof of completion; the
 *    authoritative result is the next [history] emission.
 */
interface HistoryCoordinator {
    /** Observes persisted history records selected by [query]. */
    fun history(query: HistoryFilter): Flow<List<UiTransfer>>

    /** Removes one history record by opaque id. Never deletes user files. */
    fun deleteHistory(id: String): Boolean
}

/** Semantic bucket for a date-group header. Never used to invent a timestamp. */
enum class HistoryGroupKind { TODAY, YESTERDAY, OLDER, UNKNOWN }

/**
 * One derived date section over already-filtered/sorted records.
 *
 * [key] is a stable section key (e.g. "today", "yesterday", "2026-11-27" or
 * "unknown"); [label] is the human-facing header. Both are pure derivations from
 * `UiTransfer.startedAt`; no new timestamp is created.
 */
data class HistoryGroup(
    val key: String,
    val kind: HistoryGroupKind,
    val label: String,
    val rows: List<UiTransfer>,
)

/** The record awaiting an explicit delete confirmation. Held in the ViewModel so a rotation cannot lose it. */
data class PendingHistoryDelete(val id: String, val displayName: String)

/**
 * History screen state (UI/STAGE7_CONTRACT.md §5). The Composable is stateless
 * with respect to data; every state is produced by HistoryViewModel.
 */
sealed interface HistoryUiState {
    /** A history query was issued but no emission has arrived yet. No placeholder rows. */
    data object Loading : HistoryUiState

    /** Real coordinator records, filtered/sorted/grouped. [pendingDelete] drives the mandatory confirmation dialog. */
    data class Content(
        val records: List<UiTransfer>,
        val groups: List<HistoryGroup>,
        val groupKeys: List<String>,
        val filter: HistoryFilter,
        val pendingDelete: PendingHistoryDelete? = null,
    ) : HistoryUiState

    /** The coordinator emitted an empty list and no filter/search is active. */
    data class Empty(val filter: HistoryFilter) : HistoryUiState

    /** Records exist but the active filter/search removed all of them. */
    data class NoResults(val filter: HistoryFilter) : HistoryUiState

    /** The coordinator history flow failed. Retry re-issues the query. */
    data class Error(val message: String, val filter: HistoryFilter) : HistoryUiState
}

/**
 * Read-only detail state for one persisted history record, consumed by the
 * stateless `HistoryDetailScreen` (F3). The record comes only from the real
 * coordinator history flow; a missing id yields [NotFound] — never a fabricated
 * detail reconstructed from active transfers.
 */
/**
 * Pure, side-effect-free transforms for history (search / filter / sort / grouping).
 * Kept beside the state so both the ViewModel and JVM tests can assert them.
 * No I/O, no clock reads, no Room, no fabricated values.
 */
object HistoryTransforms {

    /** Case-insensitive name-only search. Never searches id/labels/paths/secrets. */
    fun matchesName(record: UiTransfer, query: String): Boolean {
        val needle = query.trim()
        return needle.isEmpty() || record.displayName.contains(needle, ignoreCase = true)
    }

    /**
     * Applies [HistoryFilter] to real records: direction, status set, name search,
     * then sort by `startedAt`. Equal timestamps keep the coordinator's emitted
     * order (stable sort). No value is invented or upgraded.
     */
    fun applyFilter(records: List<UiTransfer>, filter: HistoryFilter): List<UiTransfer> {
        val filtered = records.filter { record ->
            (filter.direction == null || record.direction == filter.direction) &&
                (filter.statuses.isEmpty() || record.status in filter.statuses) &&
                matchesName(record, filter.query)
        }
        // descending keeps original order for equal keys; reverse() on a stable
        // sort would flip ties, so sort descending directly using a stable comparator.
        return if (filter.sortNewestFirst) {
            filtered.sortedWith(compareByDescending { it.startedAt })
        } else {
            filtered.sortedWith(compareBy { it.startedAt })
        }
    }

    /**
     * Derives date sections from [records] using the supplied [nowMillis] as the
     * reference instant (injected for deterministic tests). Rows with a
     * non-positive `startedAt` go to a trailing "Unknown date" bucket; they are
     * never dropped or assigned a fabricated timestamp.
     */
    fun groupByDate(
        records: List<UiTransfer>,
        sortNewestFirst: Boolean,
        nowMillis: Long,
    ): List<HistoryGroup> {
        val calendar = java.util.Calendar.getInstance()
        calendar.timeInMillis = nowMillis
        val today = dayKey(calendar)
        calendar.add(java.util.Calendar.DAY_OF_YEAR, -1)
        val yesterday = dayKey(calendar)

        val buckets = LinkedHashMap<String, MutableList<UiTransfer>>()
        for (record in records) {
            val started = record.startedAt
            val key = if (started <= 0L) {
                "unknown"
            } else {
                calendar.timeInMillis = started
                dayKey(calendar)
            }
            buckets.getOrPut(key) { ArrayList() }.add(record)
        }

        // Unknown always last; otherwise follow the active sort direction.
        val orderedKeys = buckets.keys.toMutableList()
        orderedKeys.sortWith { a, b ->
            when {
                a == "unknown" && b != "unknown" -> 1
                b == "unknown" && a != "unknown" -> -1
                else -> {
                    val c = compareKeys(a, b, today, yesterday)
                    if (sortNewestFirst) c else -c
                }
            }
        }

        return orderedKeys.mapNotNull { key ->
            val rows = buckets[key] ?: return@mapNotNull null
            HistoryGroup(
                key = key,
                kind = kindOf(key, today, yesterday),
                label = labelOf(key, today, yesterday),
                rows = rows,
            )
        }
    }

    /** Stable rank bucket: today, yesterday, absolute dates, unknown. */
    private fun rank(key: String, today: String, yesterday: String): Int = when (key) {
        today -> 0
        yesterday -> 1
        "unknown" -> 3
        else -> 2
    }

    /** Within the "absolute date" rank, newer day keys come first. */
    private fun compareKeys(a: String, b: String, today: String, yesterday: String): Int {
        val rankCompare = rank(a, today, yesterday).compareTo(rank(b, today, yesterday))
        if (rankCompare != 0) return rankCompare
        if (rank(a, today, yesterday) == 2) {
            val dateCompare = safeDateKey(b).compareTo(safeDateKey(a))
            if (dateCompare != 0) return dateCompare
        }
        return a.compareTo(b)
    }

    private fun safeDateKey(key: String): Long = try {
        java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.ROOT).parse(key)?.time ?: 0L
    } catch (_: RuntimeException) {
        0L
    }

    private fun kindOf(key: String, today: String, yesterday: String): HistoryGroupKind = when (key) {
        today -> HistoryGroupKind.TODAY
        yesterday -> HistoryGroupKind.YESTERDAY
        "unknown" -> HistoryGroupKind.UNKNOWN
        else -> HistoryGroupKind.OLDER
    }

    private fun labelOf(key: String, today: String, yesterday: String): String = when (key) {
        today -> "Today"
        yesterday -> "Yesterday"
        "unknown" -> "Unknown date"
        else -> key
    }

    /** Local-calendar day key; formatting is presentation only, never a stored value. */
    private fun dayKey(calendar: java.util.Calendar): String =
        java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.ROOT).format(calendar.time)
}
