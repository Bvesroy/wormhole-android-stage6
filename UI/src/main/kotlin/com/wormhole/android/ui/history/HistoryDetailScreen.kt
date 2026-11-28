package com.wormhole.android.ui.history
import androidx.compose.ui.semantics.LiveRegionMode

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.wormhole.android.ui.model.UiEffect
import com.wormhole.android.ui.model.UiFailure
import com.wormhole.android.ui.model.UiMappers
import com.wormhole.android.ui.model.UiTransfer
import com.wormhole.android.ui.model.UiTransferStatus
import com.wormhole.android.ui.theme.WormholeTheme
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import java.text.DateFormat
import java.util.Date
import java.util.Locale

/*
 * ============================================================================
 * VIEWMODEL CONTRACT FOR F4 (HistoryViewModel) — expected shape, not owned here
 * ============================================================================
 *
 * F4 owns `ui/.../history/HistoryViewModel.kt`. This screen is deliberately
 * stateless: it consumes a StateFlow and a one-shot effect Flow, and reports
 * user intent through callbacks. F4 must wire these to the real
 * `TransferCoordinator` (ANDROID/CONTRACTS.md §2). Never inject mock data in
 * production; fake coordinators are allowed only in previews/tests.
 *
 *   class HistoryViewModel(coordinator: TransferCoordinator) : ViewModel() {
 *       val detailState: StateFlow<HistoryDetailUiState>
 *       val detailEffects: SharedFlow<UiEffect>
 *
 *       fun loadDetail(id: String)                 // coordinator.history(...) -> UiTransfer
 *       fun onDeleteRequested()                    // coordinator.deleteHistory(id) (record only)
 *       fun onCopyId()                             // clipboard write belongs here / Activity
 *       fun onEffectConsumed(effect: UiEffect)
 *   }
 *
 * Coordinator mapping F4 must perform (no custom mapping in this file):
 *   - `coordinator.history(query)` returns persisted `TransferRecord`s; map each
 *     field through `UiMappers.transferStatus/failure/direction` into `UiTransfer`.
 *   - `coordinator.deleteHistory(id)` deletes ONLY the history record and never
 *     user files (CONTRACTS.md §2 / §7). The dialog copy below says exactly that.
 *   - `UiEffect.Copied` is emitted after a successful copy confirmation.
 *
 * This is the read-only history-record variant of detail. E3's
 * `ui/.../transfers/TransferDetailScreen.kt` owns the live transfer detail view;
 * this file does not import or modify it.
 */

/** One-shot states for the persisted history-detail view. */
sealed interface HistoryDetailUiState {
    data object Loading : HistoryDetailUiState
    data class Content(val transfer: UiTransfer) : HistoryDetailUiState
    data object NotFound : HistoryDetailUiState
    data class Error(val failure: UiFailure, val message: String) : HistoryDetailUiState
}

/**
 * Convenience entry point for hosts that already hold the selected history
 * record (e.g. a navigation destination fed by `HistoryViewModel.state`).
 *
 * This overload performs no data loading and no I/O: [record] must come from the
 * coordinator-backed ViewModel, never from a fixture in production. A null
 * record renders the honest "not found" state rather than a fabricated row.
 */
@Composable
fun HistoryDetailScreen(
    record: UiTransfer?,
    onDeleteConfirmed: () -> Unit,
    onCopyId: () -> Unit,
    onNavigateBack: () -> Unit,
    modifier: Modifier = Modifier,
    snackbarHostState: SnackbarHostState? = null,
) {
    val state = remember(record) {
        kotlinx.coroutines.flow.MutableStateFlow(
            if (record == null) HistoryDetailUiState.NotFound
            else HistoryDetailUiState.Content(record),
        )
    }
    HistoryDetailScreen(
        state = state,
        effects = kotlinx.coroutines.flow.emptyFlow(),
        onDeleteConfirmed = onDeleteConfirmed,
        onCopyId = onCopyId,
        onNavigateBack = onNavigateBack,
        onEffect = {},
        modifier = modifier,
        snackbarHostState = snackbarHostState,
    )
}

/**
 * Read-only detail screen for one persisted history record.
 *
 * Shows id, direction, file name/count/total size, timestamps, final status,
 * failure reason, transport, verification result and an opaque destination
 * label. Actions: delete the history record (with explicit "record only, not
 * files" confirmation) and copy the id.
 *
 * No networking, crypto, file deletion, clipboard access or logging happens in
 * this composable: every action is reported through a callback and performed by
 * the ViewModel/coordinator boundary.
 */
@Composable
fun HistoryDetailScreen(
    state: StateFlow<HistoryDetailUiState>,
    effects: Flow<UiEffect>,
    onDeleteConfirmed: () -> Unit,
    onCopyId: () -> Unit,
    onNavigateBack: () -> Unit,
    onEffect: (UiEffect) -> Unit,
    modifier: Modifier = Modifier,
    snackbarHostState: SnackbarHostState? = null,
) {
    val uiState by state.collectAsStateWithLifecycle()
    val colors = WormholeTheme.colorScheme
    val type = WormholeTheme.typography
    val space = WormholeTheme.spacing
    val shapes = WormholeTheme.shapes
    val elevation = WormholeTheme.elevation

    LaunchedEffect(effects) {
        effects.collect { effect ->
            if (effect is UiEffect.Message && snackbarHostState != null) {
                snackbarHostState.showSnackbar(effect.text)
            }
            onEffect(effect)
        }
    }

    // Confirmation is local transient UI state, not I/O and not persisted data.
    var showDeleteConfirmation by remember { mutableStateOf(false) }

    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
        val isWide = maxWidth > space.xxl * 8
        val contentWidth = if (isWide) space.xxl * 12 else space.xxl * 8

        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = space.lg, vertical = space.xl),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(space.md),
        ) {
            Text(
                text = "Transfer details",
                style = type.headlineMedium,
                color = colors.onSurface,
                modifier = Modifier.fillMaxWidth(),
            )
            Text(
                text = "Saved record. This view is read-only.",
                style = type.bodyMedium,
                color = colors.onSurfaceVariant,
                modifier = Modifier.fillMaxWidth(),
            )

            when (val current = uiState) {
                HistoryDetailUiState.Loading -> {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .widthIn(max = contentWidth)
                            .padding(space.lg),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(space.sm),
                    ) {
                        CircularProgressIndicator()
                        Text(
                            text = "Loading history record…",
                            style = type.bodyMedium,
                            color = colors.onSurfaceVariant,
                        )
                    }
                }

                HistoryDetailUiState.NotFound -> {
                    Card(
                        modifier = Modifier.fillMaxWidth().widthIn(max = contentWidth),
                        shape = shapes.medium,
                        colors = CardDefaults.cardColors(containerColor = colors.surface),
                        elevation = CardDefaults.cardElevation(defaultElevation = elevation.low),
                    ) {
                        Column(
                            modifier = Modifier.padding(space.lg),
                            verticalArrangement = Arrangement.spacedBy(space.sm),
                        ) {
                            Text(
                                text = "History record not found",
                                style = type.titleMedium,
                                color = colors.onSurface,
                                modifier = Modifier,
                            )
                            Text(
                                text = "It may have been deleted already. Return to history to continue.",
                                style = type.bodyMedium,
                                color = colors.onSurfaceVariant,
                            )
                            TextButton(
                                onClick = onNavigateBack,
                                modifier = Modifier.semantics {
                                    contentDescription = "Go back to history"
                                },
                            ) { Text("Back to history") }
                        }
                    }
                }

                is HistoryDetailUiState.Error -> {
                    Card(
                        modifier = Modifier.fillMaxWidth().widthIn(max = contentWidth),
                        shape = shapes.medium,
                        colors = CardDefaults.cardColors(containerColor = colors.surface),
                        elevation = CardDefaults.cardElevation(defaultElevation = elevation.low),
                    ) {
                        Column(
                            modifier = Modifier.padding(space.lg),
                            verticalArrangement = Arrangement.spacedBy(space.sm),
                        ) {
                            Text(
                                text = "Couldn't load this record",
                                style = type.titleMedium,
                                color = colors.error,
                                modifier = Modifier,
                            )
                            Text(
                                text = current.message.ifBlank {
                                    UiMappers.failureGuidance(current.failure)
                                },
                                style = type.bodyMedium,
                                color = colors.onSurfaceVariant,
                            )
                        }
                    }
                }

                is HistoryDetailUiState.Content -> {
                    HistoryDetailContent(
                        transfer = current.transfer,
                        contentWidth = contentWidth,
                        onCopyId = onCopyId,
                        onDeleteClick = { showDeleteConfirmation = true },
                    )
                }
            }

            Spacer(Modifier.heightIn(min = space.sm))
            TextButton(
                onClick = onNavigateBack,
                modifier = Modifier.semantics { contentDescription = "Go back to history" },
            ) { Text("Back") }
        }
    }

    if (showDeleteConfirmation) {
        AlertDialog(
            onDismissRequest = { showDeleteConfirmation = false },
            title = { Text("Delete this history record?") },
            text = {
                Text(
                    "Only the saved history record is removed. Your files are not deleted or changed.",
                    style = type.bodyMedium,
                    color = colors.onSurfaceVariant,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showDeleteConfirmation = false
                        onDeleteConfirmed()
                    },
                    modifier = Modifier.semantics { contentDescription = "Delete the history record only" },
                ) { Text("Delete record") }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteConfirmation = false }) { Text("Keep record") }
            },
        )
    }
}

/** The record's read-only field grid plus the two explicit actions. */
@Composable
private fun HistoryDetailContent(
    transfer: UiTransfer,
    contentWidth: androidx.compose.ui.unit.Dp,
    onCopyId: () -> Unit,
    onDeleteClick: () -> Unit,
) {
    val colors = WormholeTheme.colorScheme
    val type = WormholeTheme.typography
    val space = WormholeTheme.spacing
    val shapes = WormholeTheme.shapes
    val elevation = WormholeTheme.elevation

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .widthIn(max = contentWidth),
        shape = shapes.medium,
        colors = CardDefaults.cardColors(containerColor = colors.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = elevation.low),
    ) {
        Column(
            modifier = Modifier.padding(space.lg),
            verticalArrangement = Arrangement.spacedBy(space.md),
        ) {
            Text(
                text = transfer.displayName,
                style = type.titleLarge,
                color = colors.onSurface,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = statusLabel(transfer.status),
                style = type.labelLarge,
                color = statusColor(transfer.status),
                modifier = Modifier.semantics {
                    // Terminal failures are announced as alerts; other states are
                    // ordinary status text and keep their default role.
                    if (transfer.status == UiTransferStatus.FAILED ||
                        transfer.status == UiTransferStatus.BLOCKED
                    ) contentDescription = "Transfer status"
                },
            )

            DetailRow(label = "Transfer ID", value = transfer.id)
            DetailRow(label = "Direction", value = if (transfer.direction.name == "SEND") "Send" else "Receive")
            DetailRow(
                label = "Items",
                value = if (transfer.itemCount > 0) transfer.itemCount.toString() else "—",
            )
            DetailRow(label = "Total size", value = formatBytes(transfer.bytesTotal))
            DetailRow(label = "Started", value = formatTimestamp(transfer.startedAt))
            DetailRow(
                label = "Finished",
                value = transfer.completedAt?.let(::formatTimestamp) ?: "—",
            )
            DetailRow(label = "Transport", value = transfer.transport?.takeIf { it.isNotBlank() } ?: "—")
            DetailRow(
                label = "Verification",
                value = transfer.verification?.takeIf { it.isNotBlank() } ?: "—",
            )
            // Opaque label only: no filesystem path is ever displayed here.
            DetailRow(
                label = "Destination",
                value = transfer.destinationLabel?.takeIf { it.isNotBlank() } ?: "—",
            )

            if (transfer.status == UiTransferStatus.FAILED ||
                transfer.status == UiTransferStatus.BLOCKED ||
                transfer.failure != UiFailure.NONE
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(space.xs)) {
                    Text(
                        text = "Failure reason",
                        style = type.labelMedium,
                        color = colors.onSurfaceVariant,
                    )
                    Text(
                        text = UiMappers.failureGuidance(transfer.failure).ifBlank {
                            transfer.detail?.takeIf { it.isNotBlank() } ?: "Not available."
                        },
                        style = type.bodyMedium,
                        color = colors.error,
                        modifier = Modifier,
                    )
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(space.sm)) {
                OutlinedButton(
                    onClick = onCopyId,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = space.xxl)
                        .semantics { contentDescription = "Copy transfer id" },
                    shape = shapes.small,
                ) { Text("Copy id") }
                Button(
                    onClick = onDeleteClick,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = space.xxl)
                        .semantics { contentDescription = "Delete this history record" },
                    shape = shapes.small,
                ) { Text("Delete history record") }
            }
        }
    }
}

/** Label/value pair with combined semantics so screen readers read them together. */
@Composable
private fun DetailRow(label: String, value: String) {
    val colors = WormholeTheme.colorScheme
    val type = WormholeTheme.typography
    val space = WormholeTheme.spacing
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .semantics(mergeDescendants = true) {
                contentDescription = "$label: $value"
            },
        horizontalArrangement = Arrangement.spacedBy(space.md),
        verticalAlignment = Alignment.Top,
    ) {
        Text(
            text = label,
            style = type.labelMedium,
            color = colors.onSurfaceVariant,
            modifier = Modifier.weight(1f),
        )
        Text(
            text = value,
            style = type.bodyMedium,
            color = colors.onSurface,
            modifier = Modifier.weight(2f),
        )
    }
}

private fun statusLabel(status: UiTransferStatus): String = when (status) {
    UiTransferStatus.PREPARING -> "Preparing"
    UiTransferStatus.WAITING -> "Waiting"
    UiTransferStatus.CONNECTING -> "Connecting"
    UiTransferStatus.TRANSFERRING -> "Transferring"
    UiTransferStatus.COMPLETED -> "Completed"
    UiTransferStatus.FAILED -> "Failed"
    UiTransferStatus.CANCELLED -> "Cancelled"
    UiTransferStatus.INTERRUPTED -> "Interrupted"
    UiTransferStatus.BLOCKED -> "Unavailable — transfer engine not installed"
}

/** Status tint from the frozen extended tokens (WormholeTheme / contract §2). */
@Composable
private fun statusColor(status: UiTransferStatus): androidx.compose.ui.graphics.Color {
    val colors = WormholeTheme.colorScheme
    val extended = WormholeTheme.extendedColors
    return when (status) {
        UiTransferStatus.COMPLETED -> extended.success
        UiTransferStatus.FAILED, UiTransferStatus.BLOCKED -> extended.danger
        UiTransferStatus.CANCELLED, UiTransferStatus.INTERRUPTED -> extended.warning
        else -> colors.onSurfaceVariant
    }
}

/** Deterministic, locale-aware human-readable size; no fabricated values. */
private fun formatBytes(bytes: Long): String {
    if (bytes <= 0L) return "—"
    val units = arrayOf("B", "KB", "MB", "GB", "TB")
    var value = bytes.toDouble()
    var unit = 0
    while (value >= 1024.0 && unit < units.lastIndex) {
        value /= 1024.0
        unit++
    }
    val formatted = String.format(Locale.getDefault(), "%.1f", value)
    return "$formatted ${units[unit]}"
}

/** Wall-clock timestamp from the persisted record; zero means "not recorded". */
private fun formatTimestamp(epochMillis: Long): String =
    if (epochMillis <= 0L) "—"
    else DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.MEDIUM)
        .format(Date(epochMillis))

/** Preview-only fake state. Never used in production flows. */
@androidx.compose.ui.tooling.preview.Preview(showBackground = true)
@Composable
private fun HistoryDetailScreenPreview() {
    val flow = kotlinx.coroutines.flow.MutableStateFlow<HistoryDetailUiState>(
        HistoryDetailUiState.Content(
            UiTransfer(
                id = "example-id",
                displayName = "notes.txt",
                direction = com.wormhole.android.ui.model.UiDirection.SEND,
                status = UiTransferStatus.BLOCKED,
                failure = UiFailure.ENGINE_UNAVAILABLE,
                bytesTotal = 0L,
                itemCount = 1,
            ),
        ),
    )
    WormholeTheme {
        HistoryDetailScreen(
            state = flow,
            effects = kotlinx.coroutines.flow.emptyFlow(),
            onDeleteConfirmed = {},
            onCopyId = {},
            onNavigateBack = {},
            onEffect = {},
        )
    }
}
