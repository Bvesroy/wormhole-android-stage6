package com.wormhole.android.ui.history

import com.wormhole.android.ui.model.UiTransfer

/**
 * F2 — pure date grouping for the persisted transfer history (UI/STAGE7_CONTRACT.md §4).
 *
 * HARD RULES HONOURED HERE:
 *  - **Pure functions only.** No I/O, no sockets, no Room, no crypto, no
 *    `System.currentTimeMillis()`, no Android framework calls, no `Locale.getDefault()`
 *    side effects. The caller supplies `nowMillis`, a fixed `zoneOffsetMinutes`, and a
 *    date-formatting lambda built from its own resources. This file is unit-testable on
 *    the JVM with no Android runtime and produces identical output for identical inputs.
 *  - **No mock data.** Every [UiTransfer] comes from the caller (the real injected
 *    coordinator via HistoryViewModel). Nothing is fabricated here.
 *  - **Honest unknown timestamps.** `startedAt <= 0L` is not a real date. Such rows go to
 *    an explicit "unknown time" bucket rather than being rendered as 1970 or Today.
 *  - **Stable keys for LazyColumn.** Group keys depend only on the day bucket, item keys
 *    on the bucket + transfer id, so scrolling/reordering never causes random
 *    re-composition or state loss.
 *
 * Time zone handling: the caller passes an explicit offset in minutes (e.g. from
 * `TimeZone.getDefault().getOffset(now)`), so `LocalDate`/clock reads stay outside this
 * file. Day bucketing is integer arithmetic on UTC epoch millis shifted by that offset;
 * it is deterministic and independent of the device default zone at call time.
 */

/** Milliseconds in one UTC day. Used only for integer day-bucket arithmetic. */
private const val MILLIS_PER_DAY: Long = 24L * 60L * 60L * 1_000L

/** Minimum milliseconds in one minute, for the injected zone offset. */
private const val MILLIS_PER_MINUTE: Long = 60L * 1_000L

/** Kind of date header, so callers can choose emphasis without re-deriving labels. */
enum class DateGroupKind { TODAY, YESTERDAY, DATE, UNKNOWN }

/**
 * Localized strings supplied by the caller (typically via `stringResource` inside the
 * composable). Keeping them as data keeps this file pure and translation-ready.
 *
 * @param today label for the current local day, e.g. "Today".
 * @param yesterday label for the previous local day, e.g. "Yesterday".
 * @param unknownTime label for rows with no trustworthy timestamp, e.g. "Unknown time".
 * @param formatDate turns an epoch-millis value into a localized date string for buckets
 *   that are neither today nor yesterday. It must be total and side-effect free.
 */
data class DateGroupLabels(
    val today: String,
    val yesterday: String,
    val unknownTime: String,
    val formatDate: (epochMillis: Long) -> String,
)

/** A single date section of history, ready to be emitted by a LazyColumn. */
data class DateGroup(
    /** Stable key unique across the whole list: `date:<dayOrdinal>` or `date:unknown`. */
    val key: String,
    val kind: DateGroupKind,
    /** Already localized display label; never fabricated by this file. */
    val label: String,
    /** Ordinal local day used for bucketing, or null for the unknown-time bucket. */
    val bucketDay: Long?,
    /** Transfers in this section, in the caller's requested chronology. */
    val transfers: List<UiTransfer>,
)

/**
 * Flattened entry for a single `LazyColumn` with heterogeneous row types.
 * Using one flat list (rather than nested `item`/`items` blocks) keeps header and row
 * keys in a single namespace and makes cross-group sticky headers straightforward.
 */
sealed interface HistoryEntry {
    val key: String

    data class Header(val group: DateGroup) : HistoryEntry {
        override val key: String get() = "header:${group.key}"
    }

    data class TransferRow(
        override val key: String,
        val groupKey: String,
        val transfer: UiTransfer,
    ) : HistoryEntry
}

/**
 * Group [transfers] into dated sections.
 *
 * @param transfers source rows from the real coordinator; never mutated.
 * @param nowMillis current time supplied by the caller (ViewModel/state holder), so this
 *   function stays pure and deterministic.
 * @param zoneOffsetMinutes offset from UTC for local-day bucketing, supplied by the caller.
 * @param sortNewestFirst true orders most recent timestamps first (default); false oldest
 *   first. Sorting is stable, so rows sharing a timestamp keep their input order.
 * @param labels localized labels and date formatter supplied by the caller.
 * @return dated sections in chronological order; the unknown-time bucket, if present, is
 *   always last regardless of sort direction. Empty input yields an empty list.
 */
fun groupTransfersByDate(
    transfers: List<UiTransfer>,
    nowMillis: Long,
    zoneOffsetMinutes: Int,
    sortNewestFirst: Boolean = true,
    labels: DateGroupLabels,
): List<DateGroup> {
    if (transfers.isEmpty()) return emptyList()

    val offsetMillis = zoneOffsetMinutes.toLong() * MILLIS_PER_MINUTE
    val todayBucket = dayBucket(nowMillis, offsetMillis)
    val yesterdayBucket = todayBucket - 1L

    // Unknown timestamps are honest data, not errors to hide: keep them in a final section.
    val (known, unknown) = transfers.partition { it.startedAt > 0L }

    val ordered = known.sortedWith(
        compareBy<UiTransfer> { it.startedAt }.let { comparator ->
            if (sortNewestFirst) comparator.reversed() else comparator
        },
    )

    // LinkedHashMap preserves first-seen order, which is the sorted chronology above.
    val buckets = LinkedHashMap<Long, MutableList<UiTransfer>>()
    for (transfer in ordered) {
        val bucket = dayBucket(transfer.startedAt, offsetMillis)
        buckets.getOrPut(bucket) { ArrayList() }.add(transfer)
    }

    val groups = ArrayList<DateGroup>(buckets.size + if (unknown.isEmpty()) 0 else 1)
    for ((bucket, rows) in buckets) {
        val (kind, label) = when (bucket) {
            todayBucket -> DateGroupKind.TODAY to labels.today
            yesterdayBucket -> DateGroupKind.YESTERDAY to labels.yesterday
            else -> DateGroupKind.DATE to labels.formatDate(rows.first().startedAt)
        }
        groups += DateGroup(
            key = "date:$bucket",
            kind = kind,
            label = label,
            bucketDay = bucket,
            transfers = rows.toList(), // defensive copy; caller's list is never retained
        )
    }
    if (unknown.isNotEmpty()) {
        groups += DateGroup(
            key = UNKNOWN_GROUP_KEY,
            kind = DateGroupKind.UNKNOWN,
            label = labels.unknownTime,
            bucketDay = null,
            transfers = unknown.toList(),
        )
    }
    return groups
}

/** Convenience extension so call sites read naturally: `transfers.toDateGroups(...)`. */
fun List<UiTransfer>.toDateGroups(
    nowMillis: Long,
    zoneOffsetMinutes: Int,
    sortNewestFirst: Boolean = true,
    labels: DateGroupLabels,
): List<DateGroup> = groupTransfersByDate(
    transfers = this,
    nowMillis = nowMillis,
    zoneOffsetMinutes = zoneOffsetMinutes,
    sortNewestFirst = sortNewestFirst,
    labels = labels,
)

/**
 * Flatten groups into one keyed list for a single LazyColumn.
 * Header keys cannot collide with row keys because of their distinct prefixes.
 */
fun flattenDateGroups(groups: List<DateGroup>): List<HistoryEntry> =
    buildList(capacity = groups.size + groups.sumOf { it.transfers.size }) {
        for (group in groups) {
            add(HistoryEntry.Header(group))
            group.transfers.forEachIndexed { index, transfer ->
                add(
                    HistoryEntry.TransferRow(
                        key = historyRowKey(group.key, transfer.id, index),
                        groupKey = group.key,
                        transfer = transfer,
                    ),
                )
            }
        }
    }

/**
 * Stable item key for a transfer row. The index disambiguates duplicate ids inside one
 * bucket while remaining deterministic for a given sorted input, so LazyColumn state
 * survives recomposition and reordering.
 */
fun historyRowKey(groupKey: String, transferId: String, index: Int): String =
    "$groupKey:transfer:$transferId#$index"

/** Stable item key for a header. Exposed for callers that emit headers via `item(key = ...)`. */
fun historyHeaderKey(groupKey: String): String = "header:$groupKey"

/** Key reserved for rows whose `startedAt` is not a trustworthy timestamp. */
const val UNKNOWN_GROUP_KEY: String = "date:unknown"

/**
 * Local-day ordinal. `floorDiv` handles pre-epoch values correctly without pulling in
 * `java.time` or reading the device clock/zone; the offset is passed in explicitly.
 */
private fun dayBucket(epochMillis: Long, offsetMillis: Long): Long =
    Math.floorDiv(epochMillis + offsetMillis, MILLIS_PER_DAY)
