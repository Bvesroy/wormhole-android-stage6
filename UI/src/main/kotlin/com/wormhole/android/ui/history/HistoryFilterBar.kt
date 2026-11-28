package com.wormhole.android.ui.history

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import com.wormhole.android.ui.components.SearchField
import com.wormhole.android.ui.components.a11y.MinTouchTarget
import com.wormhole.android.ui.model.HistoryFilter
import com.wormhole.android.ui.model.UiDirection
import com.wormhole.android.ui.model.UiTransferStatus
import com.wormhole.android.ui.theme.WormholeIcons
import com.wormhole.android.ui.theme.WormholeTheme

/*
 * NOTE ON LOCALIZATION:
 * This file deliberately uses literal English labels for the small control vocabulary
 * (Today-like chip labels are supplied by the caller through DateGroupLabels, not here).
 * The host app supplies strings through `labelProvider` if it wants translations; the
 * default provider keeps this composable self-contained and free of R references so the
 * :ui library can compile before app resources are wired. No secrets, file paths, codes,
 * or transfer contents are ever embedded.
 */

/** Labels for one filter bar. Defaults are plain English; callers may localize all of them. */
data class HistoryFilterLabels(
    val searchPlaceholder: String = "Search transfers",
    val searchDescription: String = "Search transfer history by name",
    val clearSearch: String = "Clear search",
    val directionLabel: String = "Direction",
    val directionAll: String = "All",
    val directionIncoming: String = "Incoming",
    val directionOutgoing: String = "Outgoing",
    val statusLabel: String = "Status",
    val statusAll: String = "All",
    val statusCompleted: String = "Completed",
    val statusFailed: String = "Failed",
    val statusCancelled: String = "Cancelled",
    val statusBlocked: String = "Blocked",
    val sortNewestFirst: String = "Newest first",
    val sortOldestFirst: String = "Oldest first",
    val sortToggleDescription: String = "Change sort order",
    val clearAllFilters: String = "Clear all filters",
)

/**
 * F2 — stateless history filter/sort bar.
 *
 * CONTRACT (UI/STAGE7_CONTRACT.md §0, §2, §4):
 *  - Reads only [HistoryFilter] from the canonical UI model; emits the complete next
 *    [HistoryFilter] through [onFilterChange]. No ViewModel, coordinator, or I/O here —
 *    HistoryViewModel (F4) owns state persistence and the real coordinator boundary.
 *  - Every colour, shape, elevation, size and typography value comes from
 *    `WormholeTheme.*` tokens; the only non-theme size is [MinTouchTarget], itself a
 *    centralized a11y token owned by Team I.
 *  - Controls wrap on narrow screens via [FlowRow]; no horizontal scrolling to reach a
 *    chip, and every chip meets the 48dp touch-target minimum.
 *  - TalkBack receives explicit content descriptions including selected state, so a
 *    screen-reader user can tell which filters are active without guessing chip colour.
 *
 * MOTION: chip selection animates with Material's own selection state; no bespoke
 * animation is started here, so reduced-motion settings are honoured automatically.
 *
 * @param filter current filter state supplied by the ViewModel.
 * @param onFilterChange called with the entire next filter after any user action.
 * @param onClearFilters optional hook for an explicit "clear all" affordance; when null,
 *   clearing emits a fresh default [HistoryFilter].
 * @param labels localizable label set; defaults to English.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun HistoryFilterBar(
    filter: HistoryFilter,
    onFilterChange: (HistoryFilter) -> Unit,
    modifier: Modifier = Modifier,
    onClearFilters: (() -> Unit)? = null,
    labels: HistoryFilterLabels = HistoryFilterLabels(),
) {
    val spacing = WormholeTheme.spacing
    val typography = WormholeTheme.typography
    val extended = WormholeTheme.extendedColors
    val focusManager = LocalFocusManager.current

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(spacing.md),
        verticalArrangement = Arrangement.spacedBy(spacing.sm),
    ) {
        // Shared design-system search input (components/SearchField.kt): magnifier +
        // 48dp clear action, ImeAction.Search, accessible announcements. This file only
        // owns query state, which lives in HistoryFilter and is emitted via onFilterChange.
        SearchField(
            query = filter.query,
            onQueryChange = { query -> onFilterChange(filter.copy(query = query)) },
            onClear = {
                focusManager.clearFocus()
                onFilterChange(filter.copy(query = ""))
            },
            modifier = Modifier.fillMaxWidth(),
            placeholder = labels.searchPlaceholder,
            contentDescription = labels.searchDescription,
        )

        // Direction: single choice. null = all, RECEIVE = incoming, SEND = outgoing.
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(spacing.xs),
            verticalArrangement = Arrangement.spacedBy(spacing.xs),
        ) {
            SectionLabel(text = labels.directionLabel)
            FilterChoiceChip(
                label = labels.directionAll,
                selected = filter.direction == null,
                onClick = { onFilterChange(filter.copy(direction = null)) },
                contentDescription = "${labels.directionLabel}: ${labels.directionAll}",
                icon = WormholeIcons.Transfers,
            )
            FilterChoiceChip(
                label = labels.directionIncoming,
                selected = filter.direction == UiDirection.RECEIVE,
                onClick = { onFilterChange(filter.copy(direction = UiDirection.RECEIVE)) },
                contentDescription = "${labels.directionLabel}: ${labels.directionIncoming}",
                icon = WormholeIcons.Receive,
            )
            FilterChoiceChip(
                label = labels.directionOutgoing,
                selected = filter.direction == UiDirection.SEND,
                onClick = { onFilterChange(filter.copy(direction = UiDirection.SEND)) },
                contentDescription = "${labels.directionLabel}: ${labels.directionOutgoing}",
                icon = WormholeIcons.Send,
            )
        }

        // Status: multi-select. Empty set means "all"; "All" clears the selection.
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(spacing.xs),
            verticalArrangement = Arrangement.spacedBy(spacing.xs),
        ) {
            SectionLabel(text = labels.statusLabel)
            FilterChoiceChip(
                label = labels.statusAll,
                selected = filter.statuses.isEmpty(),
                onClick = { onFilterChange(filter.copy(statuses = emptySet())) },
                contentDescription = "${labels.statusLabel}: ${labels.statusAll}",
                icon = WormholeIcons.History,
            )
            StatusChip(
                status = UiTransferStatus.COMPLETED,
                filter = filter,
                label = labels.statusCompleted,
                onFilterChange = onFilterChange,
                icon = WormholeIcons.Completed,
            )
            StatusChip(
                status = UiTransferStatus.FAILED,
                filter = filter,
                label = labels.statusFailed,
                onFilterChange = onFilterChange,
                icon = WormholeIcons.Error,
            )
            StatusChip(
                status = UiTransferStatus.CANCELLED,
                filter = filter,
                label = labels.statusCancelled,
                onFilterChange = onFilterChange,
                icon = WormholeIcons.Cancelled,
            )
            StatusChip(
                status = UiTransferStatus.BLOCKED,
                filter = filter,
                label = labels.statusBlocked,
                onFilterChange = onFilterChange,
                icon = WormholeIcons.Info,
            )
        }

        // Sort toggle + optional clear-all, kept on one wrapping row.
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(spacing.xs),
            verticalArrangement = Arrangement.spacedBy(spacing.xs),
        ) {
            val sortLabel = if (filter.sortNewestFirst) labels.sortNewestFirst else labels.sortOldestFirst
            val sortIcon: ImageVector = WormholeIcons.Refresh
            FilterChip(
                selected = true, // the chip reflects an active, always-on sort choice
                onClick = { onFilterChange(filter.copy(sortNewestFirst = !filter.sortNewestFirst)) },
                label = {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(spacing.xs),
                    ) {
                        Icon(
                            imageVector = sortIcon,
                            contentDescription = null, // decorative; label carries meaning
                            tint = extended.accent,
                            modifier = Modifier.size(spacing.md),
                        )
                        Text(text = sortLabel, style = typography.labelMedium)
                    }
                },
                modifier = Modifier
                    .heightIn(min = MinTouchTarget)
                    .semantics {
                        contentDescription = "${labels.sortToggleDescription}. Current: $sortLabel. " +
                            "Activate to switch to ${if (filter.sortNewestFirst) labels.sortOldestFirst else labels.sortNewestFirst}."
                    },
            )
            if (onClearFilters != null) {
                FilterChip(
                    selected = false,
                    onClick = onClearFilters,
                    label = {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(spacing.xs),
                        ) {
                            Icon(
                                imageVector = WormholeIcons.Close,
                                contentDescription = null, // decorative; label carries meaning
                                tint = extended.onSurfaceMuted,
                                modifier = Modifier.size(spacing.md),
                            )
                            Text(text = labels.clearAllFilters, style = typography.labelMedium)
                        }
                    },
                    modifier = Modifier
                        .heightIn(min = MinTouchTarget)
                        .semantics { contentDescription = labels.clearAllFilters },
                )
            }
        }
    }
}

/** One status chip; toggling preserves other selected statuses. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun StatusChip(
    status: UiTransferStatus,
    filter: HistoryFilter,
    label: String,
    onFilterChange: (HistoryFilter) -> Unit,
    icon: ImageVector,
) {
    val selected = status in filter.statuses
    FilterChoiceChip(
        label = label,
        selected = selected,
        onClick = {
            val next = if (selected) filter.statuses - status else filter.statuses + status
            onFilterChange(filter.copy(statuses = next))
        },
        contentDescription = label,
        icon = icon,
    )
}

/** A single labelled chip with a 48dp touch target and selected-state semantics. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun FilterChoiceChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    contentDescription: String,
    icon: ImageVector? = null,
) {
    val space = WormholeTheme.spacing
    FilterChip(
        selected = selected,
        onClick = onClick,
        label = {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(space.xs),
            ) {
                if (icon != null) {
                    Icon(
                        imageVector = icon,
                        contentDescription = null, // decorative; chip label carries meaning
                        modifier = Modifier.size(space.md),
                    )
                }
                Text(text = label, style = WormholeTheme.typography.labelMedium)
            }
        },
        modifier = Modifier
            .heightIn(min = MinTouchTarget)
            .semantics {
                this.contentDescription = if (selected) "$contentDescription, selected" else contentDescription
            },
    )
}

/** Small overline above a chip group. Purely decorative for screen readers (chips are labelled). */
@Composable
private fun SectionLabel(text: String) {
    Text(
        text = text,
        style = WormholeTheme.typography.labelMedium,
        color = WormholeTheme.extendedColors.onSurfaceMuted,
        modifier = Modifier
            .heightIn(min = MinTouchTarget)
            .clearAndSetSemantics { }, // chip descriptions already carry the group name
    )
}
