@file:Suppress("unused")

package com.wormhole.android.ui.history

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.wormhole.android.ui.components.EmptyState
import com.wormhole.android.ui.components.TransferStatusPill
import com.wormhole.android.ui.components.a11y.MinTouchTarget
import com.wormhole.android.ui.model.HistoryFilter
import com.wormhole.android.ui.model.UiDirection
import com.wormhole.android.ui.model.UiEffect
import com.wormhole.android.ui.model.UiTransfer
import com.wormhole.android.ui.model.UiTransferStatus
import com.wormhole.android.ui.theme.WormholeIcons
import com.wormhole.android.ui.theme.WormholeTheme
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf

/*
 * ============================================================================
 * F1 — History list / search / filter / sort / date-grouped screen
 * ============================================================================
 *
 * BOUNDARY (UI/STAGE7_CONTRACT.md §0/§2/§5; ANDROID/API_SURFACE.md §0, §4.9):
 *  - This Composable performs NO I/O. No Room/DAO, no sockets, no crypto, no
 *    ContentResolver, no file deletion, no clock reads that fabricate data.
 *    Every row rendered here is an already-real `UiTransfer` emitted by
 *    F4's `HistoryViewModel`, whose only source is
 *    `coordinator.history(HistoryQuery)`.
 *  - Deletion is "history record only, never user files". The row action only
 *    reports intent through `onDeleteRequested`; the ViewModel owns the
 *    confirmation and calls the real `coordinator.deleteHistory(id)`.
 *    `HistoryTransforms` / the ViewModel never remove rows optimistically:
 *    the authoritative result is the next reactive `history()` emission.
 *  - No mock data in production. All collections come from the injected
 *    ViewModel. Preview data is confined to the @Preview at the bottom.
 *
 * DATA FLOW:
 *  - `viewModel.state : StateFlow<HistoryUiState>` — Loading / Content /
 *    Empty / NoResults / Error. Collected with collectAsStateWithLifecycle.
 *  - `viewModel.effects : Flow<UiEffect>` — one-shot snackbar / confirmation
 *    messages, consumed once via LaunchedEffect.
 *  - Filters come from `HistoryFilterBar` (F2) as a complete next filter and
 *    are forwarded to `onFilterChange` -> `HistoryViewModel.set*`.
 *  - Detail navigation is reported through `onOpenDetail(id)`; the caller
 *    navigates to a detail destination.
 *
 * COMPILATION NOTE (integration seam):
 *  - The primary entry point takes an injected `HistoryViewModel`, matching
 *    the pattern used by every other Stage 7 screen (TransfersScreen etc.).
 *  - A second overload matches the fixed navigation-host signature exactly:
 *      HistoryScreen(direction, status, onNavigate, modifier)
 *    It obtains the ViewModel from `LocalHistoryViewModel` (provided at the
 *    WormholeApp/Activity boundary by the integration lead). If no ViewModel
 *    is wired, it renders an honest "unavailable" empty state instead of
 *    fabricating records — never a fake list.
 * ============================================================================
 */

/**
 * Composition-local bridge for the navigation-host overload below.
 *
 * The integration lead provides this once at the root (Activity / WormholeApp),
 * backed by a real `HistoryCoordinator` -> `TransferCoordinator.history(...)`.
 * A null default keeps this library compiling before wiring and guarantees an
 * honest, non-fabricated empty state rather than a crash.
 */
val LocalHistoryViewModel = staticCompositionLocalOf<HistoryViewModel?> { null }

/**
 * Navigation-host entry point (Routes.HISTORY / Routes.HISTORY_FILTERED).
 *
 * Seeds validated route filters into the ViewModel once, then delegates to the
 * stateless screen below. `onNavigate` is used to open a transfer's detail view;
 * the only registered detail destination in the fixed route graph is
 * `transfers/{id}` (see KNOWN DEVIATIONS in the file footer).
 */
@Composable
fun HistoryScreen(
    direction: String?,
    status: String?,
    onNavigate: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val viewModel = LocalHistoryViewModel.current
    if (viewModel == null) {
        HistoryUnavailable(modifier = modifier)
        return
    }
    val initialDirection = direction.toUiDirection()
    val initialStatus = status.toUiStatus()
    LaunchedEffect(viewModel, direction, status) {
        viewModel.setInitialFilters(initialDirection, initialStatus)
    }
    HistoryScreen(
        viewModel = viewModel,
        onOpenDetail = { id -> onNavigate("transfers/$id") },
        modifier = modifier,
    )
}

/**
 * Primary, stateless history screen. All data and all mutations belong to
 * [viewModel]; this function only renders state and forwards user intent.
 *
 * @param onOpenDetail called with the opaque id of a row the user tapped; the
 *   caller performs navigation (no navigation logic or route string here).
 * @param snackbarHostState optional host for one-shot messages. When null,
 *   messages are forwarded through [onEffect] instead.
 * @param onEffect sink for one-shot effects not handled locally.
 */
@Composable
fun HistoryScreen(
    viewModel: HistoryViewModel,
    onOpenDetail: (String) -> Unit,
    modifier: Modifier = Modifier,
    snackbarHostState: SnackbarHostState? = null,
    onEffect: (UiEffect) -> Unit = {},
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val effects: Flow<UiEffect> = viewModel.effects

    LaunchedEffect(effects) {
        effects.collect { effect ->
            when (effect) {
                is UiEffect.Message -> {
                    if (snackbarHostState != null) snackbarHostState.showSnackbar(effect.text)
                    else onEffect(effect)
                }
                is UiEffect.Navigate -> onEffect(effect)
                UiEffect.Copied -> onEffect(effect)
                UiEffect.Haptic -> onEffect(effect)
            }
        }
    }

    val colors = WormholeTheme.colorScheme
    val extended = WormholeTheme.extendedColors
    val spacing = WormholeTheme.spacing
    val shapes = WormholeTheme.shapes
    val typography = WormholeTheme.typography

    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
        // Responsive: constrain reading width on wide windows, full width on compact.
        val isWide = maxWidth > spacing.xxl * 10
        val contentWidth = if (isWide) spacing.xxl * 16 else spacing.xxl * 10

        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = spacing.md),
            verticalArrangement = Arrangement.spacedBy(spacing.sm),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .semantics { heading() },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(spacing.sm),
            ) {
                Icon(
                    imageVector = WormholeIcons.History,
                    contentDescription = null, // decorative; the "History" heading carries meaning
                    tint = extended.accent,
                    modifier = Modifier.size(spacing.lg),
                )
                Text(
                    text = "History",
                    style = typography.headlineMedium,
                    color = colors.onSurface,
                    modifier = Modifier.weight(1f),
                )
            }
            Text(
                text = "Saved transfers on this device. Your files are never removed from History.",
                style = typography.bodySmall,
                color = extended.onSurfaceMuted,
                modifier = Modifier.fillMaxWidth(),
            )

            when (val current = state) {
                HistoryUiState.Loading -> HistoryLoading(
                    modifier = Modifier
                        .fillMaxWidth()
                        .widthIn(max = contentWidth)
                        .weight(1f),
                )

                is HistoryUiState.Empty -> HistoryEmpty(
                    modifier = Modifier
                        .fillMaxWidth()
                        .widthIn(max = contentWidth)
                        .weight(1f),
                )

                is HistoryUiState.NoResults -> HistoryNoResults(
                    filter = current.filter,
                    onClearFilters = { viewModel.clearFilters() },
                    modifier = Modifier
                        .fillMaxWidth()
                        .widthIn(max = contentWidth)
                        .weight(1f),
                )

                is HistoryUiState.Error -> HistoryError(
                    message = current.message,
                    onRetry = { viewModel.retry() },
                    modifier = Modifier
                        .fillMaxWidth()
                        .widthIn(max = contentWidth)
                        .weight(1f),
                )

                is HistoryUiState.Content -> {
                    HistoryFilterBar(
                        filter = current.filter,
                        onFilterChange = { next -> applyFilter(viewModel, next) },
                        onClearFilters = { viewModel.clearFilters() },
                        modifier = Modifier
                            .fillMaxWidth()
                            .widthIn(max = contentWidth),
                    )

                    HistoryList(
                        groups = current.groups,
                        onOpenDetail = onOpenDetail,
                        onDeleteRequested = { id -> viewModel.requestDelete(id) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .widthIn(max = contentWidth)
                            .weight(1f),
                    )

                    current.pendingDelete?.let { pending ->
                        // Destructive confirmation with explicit history-only scope.
                        // The real delete is performed by HistoryViewModel.confirmDelete().
                        androidx.compose.material3.AlertDialog(
                            onDismissRequest = { viewModel.cancelDelete() },
                            title = {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(spacing.sm),
                                ) {
                                    Icon(
                                        imageVector = WormholeIcons.Delete,
                                        contentDescription = null, // decorative; the title carries meaning
                                        tint = extended.danger,
                                        modifier = Modifier.size(spacing.lg),
                                    )
                                    Text(text = "Delete history record?", style = typography.headlineSmall)
                                }
                            },
                            text = {
                                Column(verticalArrangement = Arrangement.spacedBy(spacing.sm)) {
                                    Text(
                                        text = "Remove \"${pending.displayName}\" from History?",
                                        style = typography.bodyMedium,
                                        color = colors.onSurface,
                                    )
                                    Text(
                                        text = "Only the history record is removed. Your files are not deleted or changed.",
                                        style = typography.bodyMedium,
                                        color = extended.danger,
                                    )
                                }
                            },
                            confirmButton = {
                                androidx.compose.material3.TextButton(
                                    onClick = { viewModel.confirmDelete() },
                                    modifier = Modifier.heightIn(min = spacing.xxl),
                                ) { Text(text = "Delete record", style = typography.labelLarge, color = extended.danger) }
                            },
                            dismissButton = {
                                androidx.compose.material3.TextButton(
                                    onClick = { viewModel.cancelDelete() },
                                    modifier = Modifier.heightIn(min = spacing.xxl),
                                ) { Text(text = "Cancel", style = typography.labelLarge) }
                            },
                            shape = shapes.large,
                        )
                    }
                }
            }
        }
    }
}

/** Translate one complete filter from the filter bar into discrete ViewModel intents. */
private fun applyFilter(viewModel: HistoryViewModel, next: HistoryFilter) {
    // A single batched method would be cleaner; ViewModel setters are idempotent and
    // each guards against no-op updates, so applying them in order is safe.
    viewModel.setDirection(next.direction)
    viewModel.setStatuses(next.statuses)
    viewModel.setSearch(next.query)
    viewModel.setSortNewestFirst(next.sortNewestFirst)
}

/** Loading state: no placeholder rows, no fabricated data. */
@Composable
private fun HistoryLoading(modifier: Modifier = Modifier) {
    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        CircularProgressIndicator()
        Text(
            text = "Loading history…",
            style = WormholeTheme.typography.bodyMedium,
            color = WormholeTheme.extendedColors.onSurfaceMuted,
            modifier = Modifier.padding(top = WormholeTheme.spacing.sm),
        )
    }
}

/** Honest empty state: the coordinator has no persisted history records. */
@Composable
private fun HistoryEmpty(modifier: Modifier = Modifier) {
    EmptyState(
        title = "No history yet",
        message = "Transfers you start or receive will appear here once they are recorded. " +
            "Start a transfer to see its record here.",
        modifier = modifier,
        illustration = {
            Icon(
                imageVector = WormholeIcons.History,
                contentDescription = null, // decorative; title/message carry meaning
                tint = WormholeTheme.extendedColors.onSurfaceMuted,
                modifier = Modifier.size(WormholeTheme.spacing.xxl),
            )
        },
    )
}

/** Records exist but the active filter/search hides all of them. */
@Composable
private fun HistoryNoResults(
    filter: HistoryFilter,
    onClearFilters: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val detail = buildList {
        if (filter.query.isNotBlank()) add("name containing \"${filter.query}\"")
        filter.direction?.let { add(if (it == UiDirection.RECEIVE) "incoming" else "outgoing") }
        if (filter.statuses.isNotEmpty()) {
            add(filter.statuses.joinToString(", ") { it.name.lowercase() })
        }
    }.joinToString(separator = ", ")

    EmptyState(
        title = "No matching transfers",
        message = if (detail.isEmpty()) {
            "No transfers match the current filters."
        } else {
            "No transfers match: $detail."
        },
        modifier = modifier,
        illustration = {
            Icon(
                imageVector = WormholeIcons.Search,
                contentDescription = null, // decorative; title/message carry meaning
                tint = WormholeTheme.extendedColors.onSurfaceMuted,
                modifier = Modifier.size(WormholeTheme.spacing.xxl),
            )
        },
        actionLabel = "Clear filters",
        onAction = onClearFilters,
    )
}

/** Error state with a retry that re-issues the real coordinator query. */
@Composable
private fun HistoryError(
    message: String,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
) {
    EmptyState(
        title = "Couldn't load history",
        message = message,
        modifier = modifier,
        illustration = {
            Icon(
                imageVector = WormholeIcons.Error,
                contentDescription = null, // decorative; title/message carry meaning
                tint = WormholeTheme.extendedColors.danger,
                modifier = Modifier.size(WormholeTheme.spacing.xxl),
            )
        },
        actionLabel = "Retry",
        onAction = onRetry,
    )
}

/**
 * Date-grouped, keyed LazyColumn for large histories.
 *
 * Uses F4's [HistoryGroup] sections (derived by HistoryTransforms from real
 * `UiTransfer.startedAt`, with an explicit "Unknown date" bucket) so no
 * timestamp is invented. Sticky headers and stable keys keep scroll position
 * and row state across config changes and reactive list updates.
 */
@Composable
private fun HistoryList(
    groups: List<HistoryGroup>,
    onOpenDetail: (String) -> Unit,
    onDeleteRequested: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val spacing = WormholeTheme.spacing
    val colors = WormholeTheme.colorScheme
    val extended = WormholeTheme.extendedColors
    val typography = WormholeTheme.typography

    val entries = groups.flatMap { group ->
        buildList {
            add(HistoryListEntry.Header(group))
            group.rows.forEach { row -> add(HistoryListEntry.Row(group.key, row)) }
        }
    }

    LazyColumn(
        modifier = modifier
            .fillMaxWidth()
            .semantics { contentDescription = "Transfer history, ${groups.sumOf { it.rows.size }} records" },
        contentPadding = PaddingValues(vertical = spacing.sm),
        verticalArrangement = Arrangement.spacedBy(spacing.xs),
    ) {
        items(
            items = entries,
            key = { entry ->
                when (entry) {
                    is HistoryListEntry.Header -> "header:${entry.group.key}"
                    is HistoryListEntry.Row -> "${entry.groupKey}:${entry.transfer.id}"
                }
            },
            contentType = { entry ->
                if (entry is HistoryListEntry.Header) "history_header" else "history_row"
            },
        ) { entry ->
            when (entry) {
                is HistoryListEntry.Header -> Text(
                    text = entry.group.label,
                    style = typography.titleSmall,
                    color = extended.accent,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = spacing.sm, vertical = spacing.sm)
                        .semantics { heading() },
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )

                is HistoryListEntry.Row -> HistoryRow(
                    transfer = entry.transfer,
                    onOpenDetail = { onOpenDetail(entry.transfer.id) },
                    onDeleteRequested = { onDeleteRequested(entry.transfer.id) },
                    modifier = Modifier.padding(horizontal = spacing.xs),
                )
            }
        }
    }
}

/** Flat, typed entries keep header and row keys in one LazyColumn namespace. */
private sealed interface HistoryListEntry {
    data class Header(val group: HistoryGroup) : HistoryListEntry
    data class Row(val groupKey: String, val transfer: UiTransfer) : HistoryListEntry
}

/**
 * One history record row.
 *
 * Rendering is intentionally minimal: name, direction, status pill, size, and
 * started time. No progress bar, speed or ETA is shown — those are truthful
 * only for live transfers, and history stores no progress snapshots.
 * The row is a single labelled accessibility target for "details", with a
 * separate labelled delete button so TalkBack users can distinguish actions.
 */
@Composable
private fun HistoryRow(
    transfer: UiTransfer,
    onOpenDetail: () -> Unit,
    onDeleteRequested: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val spacing = WormholeTheme.spacing
    val shapes = WormholeTheme.shapes
    val colors = WormholeTheme.colorScheme
    val extended = WormholeTheme.extendedColors
    val typography = WormholeTheme.typography

    val directionLabel = if (transfer.direction == UiDirection.SEND) "Sent" else "Received"
    val sizeLabel = if (transfer.bytesTotal > 0L) {
        com.wormhole.android.ui.components.formatBytes(transfer.bytesTotal)
    } else {
        com.wormhole.android.ui.components.UNKNOWN_VALUE
    }
    val timeLabel = com.wormhole.android.ui.components.formatTimestamp(transfer.startedAt)
    val detailDescription = "$directionLabel transfer: ${transfer.displayName}, " +
        "status ${transfer.status.name.lowercase()}, $sizeLabel, started $timeLabel"

    androidx.compose.material3.Card(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = spacing.xxl)
            .semantics(mergeDescendants = true) { contentDescription = detailDescription },
        shape = shapes.medium,
        colors = androidx.compose.material3.CardDefaults.cardColors(
            containerColor = extended.surfaceRaised,
            contentColor = colors.onSurface,
        ),
        elevation = androidx.compose.material3.CardDefaults.cardElevation(
            defaultElevation = WormholeTheme.elevation.low,
        ),
        onClick = onOpenDetail,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(spacing.md),
            verticalArrangement = Arrangement.spacedBy(spacing.xs),
        ) {
            Text(
                text = transfer.displayName,
                style = typography.titleSmall,
                color = colors.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(spacing.sm),
            ) {
                TransferStatusPill(status = transfer.status)
                Icon(
                    imageVector = if (transfer.direction == UiDirection.SEND) {
                        WormholeIcons.Send
                    } else {
                        WormholeIcons.Receive
                    },
                    contentDescription = null, // decorative; directionLabel carries the meaning
                    tint = extended.onSurfaceMuted,
                    modifier = Modifier.size(spacing.md),
                )
                Text(
                    text = directionLabel,
                    style = typography.labelMedium,
                    color = extended.onSurfaceMuted,
                )
                Text(
                    text = "$sizeLabel · $timeLabel",
                    style = typography.bodySmall,
                    color = extended.onSurfaceMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                IconButton(
                    onClick = onDeleteRequested,
                    modifier = Modifier
                        .heightIn(min = MinTouchTarget)
                        .semantics {
                            contentDescription = "Delete history record for ${transfer.displayName}. Files are not affected."
                        },
                ) {
                    Icon(
                        imageVector = WormholeIcons.Delete,
                        contentDescription = null, // button semantics carry the label
                        tint = extended.danger,
                    )
                }
                Icon(
                    imageVector = WormholeIcons.Open,
                    contentDescription = null, // decorative; the whole card is the detail target
                    tint = extended.onSurfaceMuted,
                    modifier = Modifier.size(spacing.md),
                )
            }
            // A failed/blocked record surfaces honest guidance; never a fake success.
            if (transfer.status == UiTransferStatus.FAILED || transfer.status == UiTransferStatus.BLOCKED) {
                Text(
                    text = com.wormhole.android.ui.model.UiMappers.failureGuidance(transfer.failure),
                    style = typography.bodySmall,
                    color = colors.error,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/** Honest unavailability when no ViewModel/coordinator is wired at the host boundary. */
@Composable
private fun HistoryUnavailable(modifier: Modifier = Modifier) {
    EmptyState(
        title = "History unavailable",
        message = "History is not wired to a transfer coordinator in this build. No records are shown.",
        modifier = modifier.fillMaxSize(),
        illustration = {
            Icon(
                imageVector = WormholeIcons.Error,
                contentDescription = null, // decorative; title/message carry meaning
                tint = WormholeTheme.extendedColors.onSurfaceMuted,
                modifier = Modifier.size(WormholeTheme.spacing.xxl),
            )
        },
    )
}

/** Null-safe parsing of route arguments without importing Team B's validators. */
private fun String?.toUiDirection(): UiDirection? = when (this?.uppercase()) {
    "SEND" -> UiDirection.SEND
    "RECEIVE" -> UiDirection.RECEIVE
    else -> null
}

private fun String?.toUiStatus(): UiTransferStatus? =
    this?.uppercase()?.let { name -> UiTransferStatus.entries.firstOrNull { it.name == name } }

/*
 * KNOWN DEVIATIONS / INTEGRATION NOTES (reported to the integration lead):
 *  1. The fixed nav host calls HistoryScreen(direction, status, onNavigate, ...)
 *     with no ViewModel. This file adds that overload and reads LocalHistoryViewModel;
 *     the lead must provide it at the root from a real HistoryCoordinator.
 *  2. There is no dedicated `history/{id}` route in Routes.kt. Detail navigation
 *     uses the registered `transfers/{id}` destination. F5/lead may add a
 *     history-specific detail route and update the single onOpenDetail call.
 *  3. Filter changes are applied through four idempotent ViewModel setters because
 *     HistoryViewModel exposes no batched `setFilter(HistoryFilter)`; each setter
 *     short-circuits no-op updates, and the debounced collector collapses bursts.
 */

/*
 * PREVIEW — a fake HistoryCoordinator is confined to previews/tests; production
 * never injects fake records. The ViewModel maps these stand-in rows exactly as
 * it does real persisted records, so the preview exercises the same code path.
 */
@androidx.compose.ui.tooling.preview.Preview(showBackground = true)
@Composable
private fun HistoryScreenPreview() {
    val sample = UiTransfer(
        id = "preview-id",
        displayName = "report.pdf",
        direction = UiDirection.SEND,
        status = UiTransferStatus.COMPLETED,
        bytesTotal = 2_048L,
        startedAt = 0L, // unknown-time bucket; never fabricated
    )
    val fakeCoordinator = object : HistoryCoordinator {
        override fun history(query: HistoryFilter): Flow<List<UiTransfer>> = flowOf(listOf(sample))
        override fun deleteHistory(id: String): Boolean = true
    }
    val fakeViewModel = androidx.lifecycle.viewmodel.compose.viewModel<HistoryViewModel>(
        factory = object : androidx.lifecycle.ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : androidx.lifecycle.ViewModel> create(modelClass: Class<T>): T =
                HistoryViewModel(coordinator = fakeCoordinator) as T
        },
    )
    com.wormhole.android.ui.theme.WormholeTheme {
        HistoryScreen(
            viewModel = fakeViewModel,
            onOpenDetail = {},
        )
    }
}
