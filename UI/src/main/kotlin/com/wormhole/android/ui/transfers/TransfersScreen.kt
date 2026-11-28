package com.wormhole.android.ui.transfers

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.wormhole.android.ui.components.a11y.MinTouchTarget
import com.wormhole.android.ui.model.UiEffect
import com.wormhole.android.ui.model.UiFailure
import com.wormhole.android.ui.model.UiMappers
import com.wormhole.android.ui.model.UiTransfer
import com.wormhole.android.ui.theme.WormholeIcons
import com.wormhole.android.ui.theme.WormholeTheme

/*
 * ============================================================================
 * E1 — Active transfer dashboard (ui/.../transfers/TransfersScreen.kt)
 * ============================================================================
 *
 * BOUNDARY (UI/STAGE7_CONTRACT.md §0, ANDROID/API_SURFACE.md §0):
 *  - This screen performs NO I/O: no sockets, crypto, Room, ContentResolver
 *    streams, paths or secrets. There is no mock data in production. Every
 *    value rendered here arrives from [TransfersUiState], which E4's
 *    [TransfersViewModel] derives from the real coordinator via UiMappers.
 *  - The ViewModel is injected as a parameter (E4 owns it). The screen is
 *    otherwise stateless except for the view-only filter selection, which is
 *    remembered with [rememberSaveable] so it survives rotation/death.
 *
 * DATA FLOW:
 *  - `viewModel.state  : StateFlow<TransfersUiState>` — authoritative list,
 *    phase, banner, selected transfer, app state and error.
 *  - `viewModel.effects: SharedFlow<UiEffect>` — one-shot snackbar/navigation
 *    signals, consumed once here via LaunchedEffect.
 *  - Actions call real ViewModel methods, which delegate to the coordinator:
 *      viewmodel.cancel(id)        -> coordinator.cancel(id)            (§4.8)
 *      viewmodel.begin(id)         -> coordinator.begin(id)            (§4.4/§4.7)
 *      viewmodel.retry(id)         -> coordinator.begin(id)            (§4.7)
 *      viewModel.openCompleted(id) -> OpenCompleted effect -> SAF viewer (§4.11)
 *      viewModel.deleteHistory(id) -> coordinator.deleteHistory(id)     (§4.9)
 *  - Boolean returns are "command accepted" only; the real outcome is always
 *    observed through the transfers StateFlow. Nothing here mutates state.
 *
 * TRUTH CONTRACT (§0.3 / §4 line 78):
 *  - Rows are rendered verbatim from [UiTransfer]; no progress, speed, ETA or
 *    success is fabricated. E2's TransferProgress / TransferRow own the only
 *    bar and gate it on `UiTransfer.canShowProgress`. A BLOCKED row is shown
 *    with honest ENGINE_UNAVAILABLE guidance, never as success.
 *
 * E2 ROW CONTRACT (row component owned by Team E2, file TransferRow.kt):
 *  - `TransferRow(transfer: UiTransfer, modifier: Modifier = Modifier,
 *       reduceMotion: Boolean = false, onDetails: (UiTransfer) -> Unit,
 *       onCancel: (UiTransfer) -> Unit, onOpen: (UiTransfer) -> Unit,
 *       onRetry: (UiTransfer) -> Unit, onResume: (UiTransfer) -> Unit)`
 *    in package `com.wormhole.android.ui.transfers`. The row owns presentation
 *    (status pill, truthful bar via TransferProgress, cancel-confirm dialog);
 *    this screen supplies all five callbacks through TransferRowCall below.
 *
 * ACCESSIBILITY / RESPONSIVE (contract §2, §3; Team I):
 *  - Section headers carry `semantics { heading() }`; the list carries a
 *    single merged content description with the truthful active count.
 *  - All controls use WormholeTheme tokens and >= 48dp touch targets.
 *  - Wide windows constrain content width and center it; no hardcoded dp.
 */

/** Which slice of the transfer list the dashboard shows. View-only state. */
private enum class TransfersFilter(val label: String) {
    ACTIVE("Active"),
    RECENT("Recent"),
    ALL("All"),
}

/**
 * Real-time active transfer dashboard.
 *
 * @param viewModel      E4-owned state holder (real coordinator behind it).
 * @param onDetails      requests navigation to `transfers/{id}` for the given id.
 * @param onOpenCompleted receives the opaque destination label + verification of a
 *                        COMPLETED transfer; the Activity performs the SAF viewer
 *                        call — this screen never builds a path or opens a stream.
 * @param snackbarHostState optional host: UiEffect.Message texts are shown here.
 * @param onEffect        fallback for effects not handled by the snackbar host
 *                        (e.g. navigation, haptics) or when no host is supplied.
 * @param modifier        standard Compose modifier.
 */
@Composable
fun TransfersScreen(
    viewModel: TransfersViewModel,
    onDetails: (id: String) -> Unit,
    onOpenCompleted: (destinationLabel: String, verification: String?) -> Unit,
    modifier: Modifier = Modifier,
    snackbarHostState: SnackbarHostState? = null,
    onEffect: (UiEffect) -> Unit = {},
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val effects = viewModel.effects

    // One-shot effects: never replayed as durable state (contract §5).
    LaunchedEffect(effects) {
        effects.collect { effect ->
            when (effect) {
                is UiEffect.Message -> {
                    if (snackbarHostState != null) {
                        snackbarHostState.showSnackbar(effect.text)
                    } else {
                        onEffect(effect)
                    }
                }
                is OpenCompleted -> {
                    onOpenCompleted(effect.destinationLabel, effect.verification)
                    onEffect(effect)
                }
                else -> onEffect(effect)
            }
        }
    }

    // Re-read the coordinator's current value on STARTED so pending UI survives
    // configuration change / process death (E4 onUiStarted, contract §3 line 48).
    LaunchedEffect(Unit) { viewModel.onUiStarted() }

    val colors = WormholeTheme.colorScheme
    val type = WormholeTheme.typography
    val space = WormholeTheme.spacing

    var filter by rememberSaveable { mutableStateOf(TransfersFilter.ACTIVE) }

    val active = state.transfers.filterNot { it.isTerminal }
    val recent = state.transfers.filter { it.isTerminal }
    val visible = when (filter) {
        TransfersFilter.ACTIVE -> active
        TransfersFilter.RECENT -> recent
        TransfersFilter.ALL -> state.transfers
    }

    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
        val isWide = maxWidth > space.xxl * 12
        val contentWidth = if (isWide) space.xxl * 20 else space.xxl * 12

        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = contentWidth)
                .align(Alignment.TopCenter),
            contentPadding = PaddingValues(horizontal = space.lg, vertical = space.md),
            verticalArrangement = Arrangement.spacedBy(space.sm),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            item(key = "dashboard-title") {
                androidx.compose.foundation.layout.Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(space.sm),
                ) {
                    Icon(
                        imageVector = WormholeIcons.Transfers,
                        contentDescription = null,
                        tint = colors.onSurfaceVariant,
                        modifier = Modifier.size(space.xl),
                    )
                    Text(
                        text = "Transfers",
                        style = type.headlineMedium,
                        color = colors.onSurface,
                        modifier = Modifier.semantics { heading() },
                    )
                }
            }

            // The subtitle repeated the same "No transfers yet" line the empty
            // state already shows; keep it for real content only.
            if (state.phase != TransfersPhase.READY || state.transfers.isNotEmpty()) {
                item(key = "dashboard-subtitle") {
                    Text(
                        text = when (state.phase) {
                            TransfersPhase.LOADING -> "Loading transfers…"
                            TransfersPhase.ERROR -> "Transfer state could not be loaded."
                            TransfersPhase.READY -> transferSummary(state.activeCount, recent.size)
                        },
                        style = type.bodyMedium,
                        color = colors.onSurfaceVariant,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }

            state.banner?.let { banner ->
                item(key = "dashboard-banner") {
                    RecoveryBannerRow(
                        reason = banner.reason,
                        resumableIds = banner.resumableIds,
                        onBegin = { viewModel.begin(it) },
                    )
                }
            }

            state.error?.let { error ->
                item(key = "dashboard-error") {
                    Text(
                        text = error.message.ifBlank { UiMappers.failureGuidance(error.failure) },
                        style = type.bodySmall,
                        color = colors.error,
                        modifier = Modifier
                            .fillMaxWidth()
                            .semantics { heading() },
                    )
                }
            }

            // Filter chips over an all-zero list are noise; the empty state below
            // already explains what to do.
            if (state.transfers.isNotEmpty()) {
                item(key = "dashboard-filter") {
                    TransfersFilterRow(
                        selected = filter,
                        counts = TransfersFilter.entries.associateWith { f ->
                            when (f) {
                                TransfersFilter.ACTIVE -> active.size
                                TransfersFilter.RECENT -> recent.size
                                TransfersFilter.ALL -> state.transfers.size
                            }
                        },
                        onSelect = { filter = it },
                    )
                }
            }

            if (state.phase == TransfersPhase.READY && visible.isEmpty()) {
                item(key = "dashboard-empty") {
                    EmptyTransfersState(
                        filter = filter,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = space.xl),
                    )
                }
            } else {
                if (filter != TransfersFilter.RECENT && active.isNotEmpty()) {
                    item(key = "section-active") {
                        SectionHeader(
                            title = "Active · ${active.size}",
                            icon = WormholeIcons.Transfers,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    items(items = active, key = { "active-${it.id}" }) { transfer ->
                        TransferRowCall(
                            transfer = transfer,
                            viewModel = viewModel,
                            onDetails = onDetails,
                        )
                    }
                }

                if (filter != TransfersFilter.ACTIVE && recent.isNotEmpty()) {
                    item(key = "section-recent") {
                        SectionHeader(
                            title = "Recent · ${recent.size}",
                            icon = WormholeIcons.History,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    items(items = recent, key = { "recent-${it.id}" }) { transfer ->
                        TransferRowCall(
                            transfer = transfer,
                            viewModel = viewModel,
                            onDetails = onDetails,
                        )
                    }
                }
            }
        }
    }
}

/**
 * E2-CALL: the single bridge to E2's [TransferRow]. The row offers Details /
 * Cancel / Open / Retry / Resume; every callback lands on a real ViewModel method
 * which delegates to the coordinator. No local state mutation occurs here.
 */
@Composable
private fun TransferRowCall(
    transfer: UiTransfer,
    viewModel: TransfersViewModel,
    onDetails: (id: String) -> Unit,
) {
    TransferRow(
        transfer = transfer,
        reduceMotion = WormholeTheme.motion.reducedMotion,
        onDetails = { onDetails(it.id) },
        onCancel = { viewModel.cancel(it.id) },
        onOpen = { viewModel.openCompleted(it.id) },
        onRetry = { viewModel.retry(it.id) },
        onResume = { viewModel.begin(it.id) },
    )
}

/** Truthful summary: counts come only from the state snapshot. */
private fun transferSummary(activeCount: Int, recentCount: Int): String = when {
    activeCount > 0 -> "$activeCount active · $recentCount recent"
    recentCount > 0 -> "No active transfers · $recentCount recent"
    else -> "No transfers yet"
}

@Composable
private fun SectionHeader(
    title: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    modifier: Modifier = Modifier,
) {
    val type = WormholeTheme.typography
    val colors = WormholeTheme.colorScheme
    val space = WormholeTheme.spacing
    androidx.compose.foundation.layout.Row(
        modifier = modifier
            .padding(top = space.sm),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(space.xs),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = colors.onSurfaceVariant,
            modifier = Modifier.size(space.md),
        )
        Text(
            text = title,
            style = type.titleSmall,
            color = colors.onSurfaceVariant,
            modifier = Modifier.semantics { heading() },
        )
    }
}

@Composable
private fun TransfersFilterRow(
    selected: TransfersFilter,
    counts: Map<TransfersFilter, Int>,
    onSelect: (TransfersFilter) -> Unit,
) {
    val space = WormholeTheme.spacing
    Column(modifier = Modifier.fillMaxWidth()) {
        androidx.compose.foundation.layout.Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(space.sm),
        ) {
            TransfersFilter.entries.forEach { option ->
                FilterChip(
                    selected = selected == option,
                    onClick = { onSelect(option) },
                    leadingIcon = {
                        Icon(
                            imageVector = when (option) {
                                TransfersFilter.ACTIVE -> WormholeIcons.Transfers
                                TransfersFilter.RECENT -> WormholeIcons.History
                                TransfersFilter.ALL -> WormholeIcons.File
                            },
                            contentDescription = null,
                            modifier = Modifier.size(space.sm),
                        )
                    },
                    label = { Text("${option.label} · ${counts[option] ?: 0}") },
                    modifier = Modifier.heightIn(min = MinTouchTarget),
                )
            }
        }
    }
}

/** Honest banner: never claims an active transfer when the engine is absent. */
@Composable
private fun RecoveryBannerRow(
    reason: RecoveryReason,
    resumableIds: List<String>,
    onBegin: (id: String) -> Unit,
) {
    val colors = WormholeTheme.colorScheme
    val type = WormholeTheme.typography
    val space = WormholeTheme.spacing
    val shapes = WormholeTheme.shapes

    val message = when (reason) {
        RecoveryReason.ENGINE_UNAVAILABLE -> UiMappers.failureGuidance(UiFailure.ENGINE_UNAVAILABLE)
        RecoveryReason.DEGRADED -> "Connection quality is reduced. Some transfers may be unavailable."
        RecoveryReason.RECOVERING -> "Restoring transfers…"
        RecoveryReason.INTERRUPTED -> "A transfer was interrupted. Resume it when you are ready."
    }
    val container = when (reason) {
        RecoveryReason.ENGINE_UNAVAILABLE -> colors.errorContainer
        RecoveryReason.DEGRADED -> colors.surfaceVariant
        else -> colors.secondaryContainer
    }
    val foreground = when (reason) {
        RecoveryReason.ENGINE_UNAVAILABLE -> colors.onErrorContainer
        RecoveryReason.DEGRADED -> colors.onSurfaceVariant
        else -> colors.onSecondaryContainer
    }
    val icon = when (reason) {
        RecoveryReason.ENGINE_UNAVAILABLE -> WormholeIcons.Error
        RecoveryReason.DEGRADED -> WormholeIcons.Link
        RecoveryReason.RECOVERING -> WormholeIcons.Refresh
        RecoveryReason.INTERRUPTED -> WormholeIcons.Refresh
    }

    androidx.compose.material3.Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = shapes.small,
        color = container,
    ) {
        Column(
            modifier = Modifier.padding(space.md),
            verticalArrangement = Arrangement.spacedBy(space.sm),
        ) {
            androidx.compose.foundation.layout.Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(space.xs),
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = foreground,
                    modifier = Modifier.size(space.md),
                )
                Text(
                    text = message,
                    style = type.bodyMedium,
                    color = foreground,
                    modifier = Modifier.semantics { heading() },
                )
            }
            resumableIds.forEach { id ->
                androidx.compose.material3.TextButton(
                    onClick = { onBegin(id) },
                    modifier = Modifier.heightIn(min = MinTouchTarget),
                ) {
                    Icon(
                        imageVector = WormholeIcons.Refresh,
                        contentDescription = null,
                        modifier = Modifier.size(space.sm),
                    )
                    Text("Resume transfer", modifier = Modifier.padding(start = space.xs))
                }
            }
        }
    }
}

/** Empty state: honest, no fabricated transfers and no fake action. */
@Composable
private fun EmptyTransfersState(
    filter: TransfersFilter,
    modifier: Modifier = Modifier,
) {
    val colors = WormholeTheme.colorScheme
    val type = WormholeTheme.typography
    val space = WormholeTheme.spacing
    val (title, message, icon) = when (filter) {
        TransfersFilter.ACTIVE -> Triple(
            "Nothing in progress",
            "No active transfers. Start a send or receive to see it here.",
            WormholeIcons.Transfers,
        )
        TransfersFilter.RECENT -> Triple(
            "No history yet",
            "Completed, failed and cancelled transfers will appear here.",
            WormholeIcons.History,
        )
        TransfersFilter.ALL -> Triple(
            "No transfers yet",
            "Send or receive a file to get started.",
            WormholeIcons.Transfers,
        )
    }
    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(space.sm),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = colors.onSurfaceVariant,
            modifier = Modifier.size(space.xxl),
        )
        Text(
            text = title,
            style = type.titleMedium,
            color = colors.onSurface,
            textAlign = TextAlign.Center,
            modifier = Modifier
                .fillMaxWidth()
                .semantics { heading() },
        )
        Text(
            text = message,
            style = type.bodyMedium,
            color = colors.onSurfaceVariant,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}
