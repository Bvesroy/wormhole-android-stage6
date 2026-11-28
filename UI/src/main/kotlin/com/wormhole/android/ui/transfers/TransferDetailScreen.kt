package com.wormhole.android.ui.transfers

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.wormhole.android.ui.model.UiDirection
import com.wormhole.android.ui.model.UiFailure
import com.wormhole.android.ui.model.UiMappers
import com.wormhole.android.ui.model.UiTransfer
import com.wormhole.android.ui.model.UiTransferStatus
import com.wormhole.android.ui.theme.WormholeIcons
import com.wormhole.android.ui.theme.WormholeTheme
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emptyFlow
import java.text.DateFormat
import java.util.Date
import java.util.Locale

/*
 * ============================================================================
 * Transfer detail screen — Team E3 (Stage 7)
 * ============================================================================
 *
 * Contract sources:
 *  - UI/STAGE7_CONTRACT.md §0/§2/§4/§5: coordinator boundary, tokens, canonical
 *    UiTransfer model, ViewModel StateFlow + one-shot effect contract.
 *  - ANDROID/API_SURFACE.md §4.8 (cancel), §4.9/§4.11 (history delete, SAF open),
 *    §4.7 (begin/recovery), §2.3 (history row fields), §1.3 (failure categories).
 *  - UI/HISTORY_INTERFACE.md §5.2/§6: shared `transfers/{id}` detail route, explicit
 *    "delete record ≠ delete files" confirmation, honest unknown-id empty state.
 *
 * This composable is deliberately stateless with respect to I/O: it observes a
 * StateFlow and reports every user intent through callbacks. There is no socket,
 * crypto, ContentResolver, Room, filesystem path or logging call here. The host
 * ViewModel (E4 for active transfers, F4 for history) owns the adapter from the
 * frozen TransferCoordinator and performs every coordinator call:
 *
 *   cancel(id)              -> onCancel(id)                 (active/queued only)
 *   begin(id)               -> onRetry(id)                  (INTERRUPTED / recovery)
 *   deleteHistory(id)       -> onDeleteHistory(id)          (after confirmation)
 *   SAF viewer intent       -> onOpenCompleted(label, verification) callback;
 *                              the Activity/SAF adapter resolves the opaque label.
 *   copy id to clipboard    -> onCopyId(id) callback (clipboard is an Activity concern)
 *
 * Boolean coordinator returns mean "command accepted", NOT completion: this screen
 * never claims success; it just re-renders whatever UiTransfer the state flow emits.
 * With the Stage 4/5 engines absent the expected state is BLOCKED + ENGINE_UNAVAILABLE,
 * which is surfaced truthfully through UiMappers.failureGuidance — never as success.
 */

/** One-shot effects the host emits and this screen consumes. */
sealed interface TransferDetailEffect {
    /** Non-fatal command feedback (e.g. copy confirmation). Shown in a snackbar when hosted. */
    data class Message(val text: String) : TransferDetailEffect

    /** The record disappeared (deleted elsewhere). Host should navigate back. */
    data object RecordRemoved : TransferDetailEffect
}

/**
 * Immutable detail state. The host ViewModel projects [UiTransfer] (and, for history,
 * the persisted `completedAt`/`transport` fields) into this shape via UiMappers only.
 * Every field is display-safe: id is opaque, destinationLabel is an opaque label, and
 * no field may ever carry a filesystem path, URI, secret, key or file content.
 *
 * `status` drives all action visibility; the screen never infers success from bytes.
 */
data class TransferDetailUiState(
    val phase: DetailPhase = DetailPhase.LOADING,
    val transfer: UiTransfer? = null,
    /** Persisted completion timestamp when available (history records). */
    val completedAt: Long? = null,
    /** Opaque transport label reported by the coordinator, when available. */
    val transport: String? = null,
) {
    /** True only when a truthful "Open" affordance is permitted (API_SURFACE §4.11). */
    val canOpen: Boolean
        get() = transfer?.let {
            it.status == UiTransferStatus.COMPLETED &&
                it.destinationLabel != null &&
                it.verification != null
        } == true

    /** An active/queued transfer can be cancelled (API_SURFACE §4.8). */
    val canCancel: Boolean
        get() = transfer?.let {
            it.status in setOf(
                UiTransferStatus.PREPARING, UiTransferStatus.WAITING,
                UiTransferStatus.CONNECTING, UiTransferStatus.TRANSFERRING,
            )
        } == true

    /** A recoverable/interrupted transfer may be re-attached via begin(id) (§4.7). */
    val canRetry: Boolean
        get() = transfer?.status == UiTransferStatus.INTERRUPTED

    /** Delete is a history-record operation; it is not offered for a live transfer. */
    val canDeleteHistory: Boolean
        get() = phase == DetailPhase.READY && transfer != null && transfer!!.isTerminal
}

enum class DetailPhase { LOADING, READY, NOT_FOUND, ERROR }

/**
 * Transfer detail screen, bound to the shared `transfers/{id}` route.
 *
 * @param state host-owned StateFlow; collected lifecycle-aware.
 * @param effects one-shot signals; consumed once, never treated as durable state.
 * @param onBack navigate back to the originating dashboard/history screen.
 * @param onCopyId request clipboard copy of the *opaque* id (no I/O here).
 * @param onCancel request [TransferCoordinator.cancel] for an active transfer.
 * @param onRetry request [TransferCoordinator.begin] to re-attach an interrupted run.
 * @param onOpenCompleted request the Activity's SAF viewer for the opaque label.
 * @param onDeleteHistory request [TransferCoordinator.deleteHistory] after confirmation.
 * @param onEffect consume messages not handled by [snackbarHostState].
 */
@Composable
fun TransferDetailScreen(
    state: StateFlow<TransferDetailUiState>,
    effects: Flow<TransferDetailEffect> = emptyFlow(),
    onBack: () -> Unit,
    onCopyId: (String) -> Unit,
    onCancel: (String) -> Unit,
    onRetry: (String) -> Unit,
    onOpenCompleted: (destinationLabel: String, verification: String?) -> Unit,
    onDeleteHistory: (String) -> Unit,
    onEffect: (TransferDetailEffect) -> Unit = {},
    modifier: Modifier = Modifier,
    snackbarHostState: SnackbarHostState? = null,
) {
    val uiState by state.collectAsStateWithLifecycle()
    val colors = WormholeTheme.colorScheme
    val extended = WormholeTheme.extendedColors
    val type = WormholeTheme.typography
    val space = WormholeTheme.spacing
    val shapes = WormholeTheme.shapes
    val elevation = WormholeTheme.elevation

    LaunchedEffect(effects) {
        effects.collect { effect ->
            if (effect is TransferDetailEffect.Message && snackbarHostState != null) {
                snackbarHostState.showSnackbar(effect.text)
            }
            onEffect(effect)
        }
    }

    // Destructive action confirmation. State survives configuration change via saveable.
    var showDeleteConfirmation by rememberSaveable { mutableStateOf(false) }

    BoxWithConstraints(modifier = modifier.fillMaxWidth()) {
        // Token-derived breakpoint; no hardcoded dp in feature code.
        val isWide = maxWidth > space.xxl * 8
        val contentWidth = if (isWide) space.xxl * 12 else space.xxl * 8

        Column(
            modifier = Modifier
                .fillMaxWidth()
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

            when (uiState.phase) {
                DetailPhase.LOADING -> LoadingState(type, colors, space)
                DetailPhase.NOT_FOUND -> NotFoundState(type, colors, space, onBack)
                DetailPhase.ERROR -> NotFoundState(
                    type, colors, space, onBack,
                    message = "Details could not be loaded. Try again.",
                )
                DetailPhase.READY -> {
                    val transfer = uiState.transfer
                    if (transfer == null) {
                        NotFoundState(type, colors, space, onBack)
                    } else {
                        DetailContent(
                            transfer = transfer,
                            completedAt = uiState.completedAt,
                            transport = uiState.transport,
                            state = uiState,
                            contentWidth = contentWidth,
                            onCopyId = onCopyId,
                            onCancel = onCancel,
                            onRetry = onRetry,
                            onOpenCompleted = onOpenCompleted,
                            onDeleteRequested = { showDeleteConfirmation = true },
                            type = type,
                            colors = colors,
                            extended = extended,
                            space = space,
                            shapes = shapes,
                            elevation = elevation,
                        )
                    }
                }
            }
        }
    }

    if (showDeleteConfirmation && uiState.transfer != null) {
        DeleteHistoryConfirmationDialog(
            transferId = uiState.transfer!!.id,
            onConfirm = { id ->
                showDeleteConfirmation = false
                onDeleteHistory(id)
            },
            onDismiss = { showDeleteConfirmation = false },
            type = type,
            colors = colors,
            extended = extended,
            shapes = shapes,
            space = space,
        )
    }
}

@Composable
private fun LoadingState(
    type: androidx.compose.material3.Typography,
    colors: androidx.compose.material3.ColorScheme,
    space: com.wormhole.android.ui.theme.Spacing,
) {
    Text(
        text = "Loading transfer details…",
        style = type.bodyMedium,
        color = colors.onSurfaceVariant,
        modifier = Modifier
            .fillMaxWidth()
            ,
    )
    Spacer(Modifier.heightIn(min = space.md))
    androidx.compose.material3.LinearProgressIndicator(Modifier.fillMaxWidth())
}

@Composable
private fun NotFoundState(
    type: androidx.compose.material3.Typography,
    colors: androidx.compose.material3.ColorScheme,
    space: com.wormhole.android.ui.theme.Spacing,
    onBack: () -> Unit,
    message: String = "Record not found. It may have been deleted.",
) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            ,
        shape = WormholeTheme.shapes.medium,
        colors = CardDefaults.cardColors(containerColor = WormholeTheme.colorScheme.surfaceVariant),
        elevation = CardDefaults.cardElevation(defaultElevation = WormholeTheme.elevation.low),
    ) {
        Column(
            modifier = Modifier.padding(space.lg),
            verticalArrangement = Arrangement.spacedBy(space.sm),
        ) {
            Text(text = message, style = type.bodyMedium, color = colors.onSurface)
            TextButton(
                onClick = onBack,
                modifier = Modifier.heightIn(min = WormholeTheme.spacing.xxl),
            ) {
                Icon(
                    imageVector = WormholeIcons.Back,
                    contentDescription = null,
                    modifier = Modifier.size(WormholeTheme.spacing.md),
                )
                Text("Back", modifier = Modifier.padding(start = WormholeTheme.spacing.xs))
            }
        }
    }
}

@Composable
private fun DetailContent(
    transfer: UiTransfer,
    completedAt: Long?,
    transport: String?,
    state: TransferDetailUiState,
    contentWidth: androidx.compose.ui.unit.Dp,
    onCopyId: (String) -> Unit,
    onCancel: (String) -> Unit,
    onRetry: (String) -> Unit,
    onOpenCompleted: (String, String?) -> Unit,
    onDeleteRequested: () -> Unit,
    type: androidx.compose.material3.Typography,
    colors: androidx.compose.material3.ColorScheme,
    extended: com.wormhole.android.ui.theme.ExtendedColors,
    space: com.wormhole.android.ui.theme.Spacing,
    shapes: com.wormhole.android.ui.theme.Shapes,
    elevation: com.wormhole.android.ui.theme.Elevation,
) {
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
            // Title + status are text-labelled (never colour-only) per a11y contract.
            Text(
                text = transfer.displayName,
                style = type.titleLarge,
                color = colors.onSurface,
                modifier = Modifier.fillMaxWidth(),
            )
            StatusRow(status = transfer.status, failure = transfer.failure, type = type, colors = colors, extended = extended, space = space)

            // Opaque id — copyable, never parsed or displayed as a path.
            DetailRow(
                label = "Transfer ID",
                value = transfer.id,
                type = type,
                colors = colors,
                space = space,
                valueColor = colors.onSurfaceVariant,
                maxLines = 2,
                valueDescription = "Transfer identifier ${transfer.id}. Copy button available below.",
            )
            TextButton(
                onClick = { onCopyId(transfer.id) },
                modifier = Modifier
                    .heightIn(min = space.xxl)
                    .semantics { contentDescription = "Copy transfer identifier" },
            ) {
                Icon(
                    imageVector = WormholeIcons.Copy,
                    contentDescription = null,
                    modifier = Modifier.size(space.md),
                )
                Text("Copy ID", modifier = Modifier.padding(start = space.xs))
            }

            DetailRow(label = "Direction", value = directionLabel(transfer.direction), type = type, colors = colors, space = space)
            DetailRow(label = "Items", value = itemCountLabel(transfer.itemCount), type = type, colors = colors, space = space)
            DetailRow(label = "Total size", value = formatBytes(transfer.bytesTotal), type = type, colors = colors, space = space)
            DetailRow(label = "Started", value = formatTimestamp(transfer.startedAt), type = type, colors = colors, space = space)
            DetailRow(label = "Completed", value = completedAt?.let(::formatTimestamp) ?: "—", type = type, colors = colors, space = space)

            // Opaque transport label: shown only when the snapshot actually carries one.
            transport?.takeIf { it.isNotBlank() }?.let {
                DetailRow(label = "Transport", value = it, type = type, colors = colors, space = space)
            }

            val verification = transfer.verification
            if (verification != null) {
                DetailRow(
                    label = "Verification",
                    value = verification,
                    type = type,
                    colors = colors,
                    space = space,
                    valueColor = extended.success,
                )
            } else if (transfer.status == UiTransferStatus.BLOCKED ||
                transfer.status == UiTransferStatus.FAILED
            ) {
                DetailRow(label = "Verification", value = "Not verified", type = type, colors = colors, space = space)
            }

            // Destination is an opaque label, and only shown when safe to do so:
            // COMPLETED + non-null verification (API_SURFACE §4.11 guard).
            if (state.canOpen) {
                DetailRow(
                    label = "Destination",
                    value = transfer.destinationLabel ?: "—",
                    type = type,
                    colors = colors,
                    space = space,
                    valueDescription = "Destination label. This is a label, not a file path.",
                )
            }

            if (transfer.status == UiTransferStatus.FAILED ||
                transfer.status == UiTransferStatus.BLOCKED
            ) {
                val guidance = if (transfer.failure != UiFailure.NONE) {
                    UiMappers.failureGuidance(transfer.failure)
                } else {
                    UiMappers.failureGuidance(UiFailure.ENGINE_UNAVAILABLE)
                }
                Text(
                    text = guidance,
                    style = type.bodyMedium,
                    color = if (transfer.status == UiTransferStatus.BLOCKED) extended.warning else colors.error,
                    modifier = Modifier
                        .fillMaxWidth()
                        ,
                )
                transfer.detail?.let { detail ->
                    Text(
                        text = detail,
                        style = type.bodySmall,
                        color = colors.onSurfaceVariant,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }
    }

    // Context-sensitive actions. Only controls backed by a real coordinator call
    // are rendered; no dead buttons.
    val actions: @Composable () -> Unit = {
        if (state.canCancel) {
            FilledTonalButton(
                onClick = { onCancel(transfer.id) },
                modifier = Modifier
                    .heightIn(min = space.xxl)
                    .semantics { contentDescription = "Cancel this transfer" },
                shape = shapes.pill,
            ) {
                Icon(WormholeIcons.Cancelled, contentDescription = null, modifier = Modifier.size(space.sm))
                Text("Cancel transfer", modifier = Modifier.padding(start = space.xs))
            }
        }
        if (state.canRetry) {
            Button(
                onClick = { onRetry(transfer.id) },
                modifier = Modifier
                    .heightIn(min = space.xxl)
                    .semantics { contentDescription = "Retry this interrupted transfer" },
                shape = shapes.pill,
            ) {
                Icon(WormholeIcons.Refresh, contentDescription = null, modifier = Modifier.size(space.sm))
                Text("Retry", modifier = Modifier.padding(start = space.xs))
            }
        }
        if (state.canOpen) {
            Button(
                onClick = { onOpenCompleted(transfer.destinationLabel!!, transfer.verification) },
                modifier = Modifier
                    .heightIn(min = space.xxl)
                    .semantics { contentDescription = "Open the completed file through the system file viewer" },
                shape = shapes.pill,
            ) {
                Icon(WormholeIcons.Open, contentDescription = null, modifier = Modifier.size(space.sm))
                Text("Open", modifier = Modifier.padding(start = space.xs))
            }
        }
        if (state.canDeleteHistory) {
            TextButton(
                onClick = onDeleteRequested,
                modifier = Modifier
                    .heightIn(min = space.xxl)
                    .semantics { contentDescription = "Delete history record for this transfer" },
            ) {
                Icon(WormholeIcons.Delete, contentDescription = null, modifier = Modifier.size(space.sm))
                Text("Delete history record", modifier = Modifier.padding(start = space.xs))
            }
        }
    }

    if (isWideActions(contentWidth, space)) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(space.sm),
            verticalAlignment = Alignment.CenterVertically,
            content = { actions() },
        )
    } else {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(space.sm),
            horizontalAlignment = Alignment.CenterHorizontally,
            content = { actions() },
        )
    }

    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(space.xs),
    ) {
        Icon(
            imageVector = WormholeIcons.Info,
            contentDescription = null,
            tint = colors.onSurfaceVariant,
            modifier = Modifier.size(space.sm),
        )
        Text(
            text = "Deleting a history record removes only this entry. It never deletes your files.",
            style = type.bodySmall,
            color = colors.onSurfaceVariant,
        )
    }
}

@Composable
private fun StatusRow(
    status: UiTransferStatus,
    failure: UiFailure,
    type: androidx.compose.material3.Typography,
    colors: androidx.compose.material3.ColorScheme,
    extended: com.wormhole.android.ui.theme.ExtendedColors,
    space: com.wormhole.android.ui.theme.Spacing,
) {
    val label = transferDetailStatusLabel(status)
    val tint = when (status) {
        UiTransferStatus.COMPLETED -> extended.success
        UiTransferStatus.FAILED -> extended.danger
        UiTransferStatus.BLOCKED -> extended.warning
        UiTransferStatus.TRANSFERRING -> extended.accent
        else -> colors.onSurfaceVariant
    }
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(space.xs),
    ) {
        Icon(
            imageVector = detailStatusIcon(status),
            contentDescription = null,
            tint = tint,
            modifier = Modifier.size(space.lg),
        )
        Text(
            text = label,
            style = type.titleSmall,
            color = tint,
            modifier = Modifier.semantics { contentDescription = "Transfer status: $label" },
        )
    }
    // Status is always accompanied by text; colour is never the only signal.
    if (status == UiTransferStatus.BLOCKED || status == UiTransferStatus.FAILED) {
        Text(
            text = if (status == UiTransferStatus.BLOCKED) "Reason: engine unavailable" else "Reason: ${failure.name.lowercase(Locale.getDefault())}",
            style = type.bodySmall,
            color = extended.onSurfaceMuted,
            modifier = Modifier.fillMaxWidth(),
        )
    }
    Spacer(Modifier.heightIn(min = space.xs))
}

@Composable
private fun DetailRow(
    label: String,
    value: String,
    type: androidx.compose.material3.Typography,
    colors: androidx.compose.material3.ColorScheme,
    space: com.wormhole.android.ui.theme.Spacing,
    valueColor: androidx.compose.ui.graphics.Color = colors.onSurface,
    maxLines: Int = Int.MAX_VALUE,
    valueDescription: String? = null,
) {
    Column(verticalArrangement = Arrangement.spacedBy(space.xs)) {
        Text(text = label, style = type.labelMedium, color = colors.onSurfaceVariant)
        val valueModifier = Modifier
            .fillMaxWidth()
            .then(
                if (valueDescription != null) Modifier.semantics { contentDescription = valueDescription }
                else Modifier,
            )
        Text(
            text = value,
            style = type.bodyMedium,
            color = valueColor,
            maxLines = maxLines,
            overflow = if (maxLines == 1) TextOverflow.Ellipsis else TextOverflow.Clip,
            modifier = valueModifier,
        )
    }
}

@Composable
private fun DeleteHistoryConfirmationDialog(
    transferId: String,
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit,
    type: androidx.compose.material3.Typography,
    colors: androidx.compose.material3.ColorScheme,
    extended: com.wormhole.android.ui.theme.ExtendedColors,
    shapes: com.wormhole.android.ui.theme.Shapes,
    space: com.wormhole.android.ui.theme.Spacing,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        shape = shapes.medium,
        containerColor = colors.surface,
        title = {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(space.xs),
            ) {
                Icon(
                    imageVector = WormholeIcons.Delete,
                    contentDescription = null,
                    tint = extended.danger,
                    modifier = Modifier.size(space.md),
                )
                Text("Delete history record?", style = type.titleMedium, color = colors.onSurface)
            }
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(space.sm)) {
                Text(
                    text = "This removes the record from history only. Your files are not deleted.",
                    style = type.bodyMedium,
                    color = colors.onSurface,
                    modifier = Modifier,
                )
                Text(
                    text = "Record: $transferId",
                    style = type.bodySmall,
                    color = extended.onSurfaceMuted,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onConfirm(transferId) },
                modifier = Modifier.semantics { contentDescription = "Confirm delete history record" },
            ) { Text("Delete record", color = extended.danger) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        },
    )
}

// ---------------------------------------------------------------------------
// Pure formatting helpers. No parsing of ids, no paths, no secret interpolation.
// ---------------------------------------------------------------------------

/** Distinct WormholeIcons glyph per status; text label remains authoritative. */
private fun detailStatusIcon(status: UiTransferStatus): androidx.compose.ui.graphics.vector.ImageVector =
    when (status) {
        UiTransferStatus.PREPARING -> WormholeIcons.Info
        UiTransferStatus.WAITING -> WormholeIcons.View
        UiTransferStatus.CONNECTING -> WormholeIcons.Link
        UiTransferStatus.TRANSFERRING -> WormholeIcons.Transfers
        UiTransferStatus.COMPLETED -> WormholeIcons.Completed
        UiTransferStatus.FAILED -> WormholeIcons.Error
        UiTransferStatus.CANCELLED -> WormholeIcons.Cancelled
        UiTransferStatus.INTERRUPTED -> WormholeIcons.Refresh
        UiTransferStatus.BLOCKED -> WormholeIcons.Close
    }

private fun transferDetailStatusLabel(status: UiTransferStatus): String = when (status) {
    UiTransferStatus.PREPARING -> "Preparing"
    UiTransferStatus.WAITING -> "Waiting for peer"
    UiTransferStatus.CONNECTING -> "Connecting"
    UiTransferStatus.TRANSFERRING -> "Transferring"
    UiTransferStatus.COMPLETED -> "Completed"
    UiTransferStatus.FAILED -> "Failed"
    UiTransferStatus.CANCELLED -> "Cancelled"
    UiTransferStatus.INTERRUPTED -> "Interrupted"
    UiTransferStatus.BLOCKED -> "Unavailable — engine not installed"
}

private fun directionLabel(direction: UiDirection): String = when (direction) {
    UiDirection.SEND -> "Sending"
    UiDirection.RECEIVE -> "Receiving"
}

private fun itemCountLabel(count: Int): String = when (count) {
    1 -> "1 item"
    else -> "$count items"
}

/** Best-effort human-readable size; never used to fabricate progress. */
private fun formatBytes(bytes: Long): String {
    if (bytes <= 0L) return "—"
    val units = arrayOf("B", "KiB", "MiB", "GiB", "TiB")
    var value = bytes.toDouble()
    var unit = 0
    while (value >= 1024.0 && unit < units.lastIndex) {
        value /= 1024.0
        unit++
    }
    val formatted = if (unit == 0) value.toLong().toString() else String.format(Locale.getDefault(), "%.1f", value)
    return "$formatted ${units[unit]}"
}

/** Local timestamp formatting; 0 means "unknown" and is rendered honestly as "—". */
private fun formatTimestamp(epochMillis: Long): String {
    if (epochMillis <= 0L) return "—"
    return DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT, Locale.getDefault())
        .format(Date(epochMillis))
}

/** Width threshold derived only from design tokens (no raw dp constants). */
private fun isWideActions(contentWidth: androidx.compose.ui.unit.Dp, space: com.wormhole.android.ui.theme.Spacing): Boolean =
    contentWidth > space.xxl * 8

/** Preview-only fake state. Never used in production flows. */
@androidx.compose.ui.tooling.preview.Preview(showBackground = true)
@Composable
private fun TransferDetailScreenPreview() {
    val fake = MutableStateFlow(
        TransferDetailUiState(
            phase = DetailPhase.READY,
            transfer = UiTransfer(
                id = "7-opaque-transfer-id",
                displayName = "example.txt",
                direction = UiDirection.RECEIVE,
                status = UiTransferStatus.BLOCKED,
                failure = UiFailure.ENGINE_UNAVAILABLE,
                detail = null,
                bytesTotal = 2048L,
                startedAt = 0L,
            ),
        ),
    )
    WormholeTheme {
        TransferDetailScreen(
            state = fake,
            effects = emptyFlow(),
            onBack = {},
            onCopyId = {},
            onCancel = {},
            onRetry = {},
            onOpenCompleted = { _, _ -> },
            onDeleteHistory = {},
        )
    }
}

/** Fake NOT_FOUND state preview — honest unknown-id empty state, never a crash. */
@androidx.compose.ui.tooling.preview.Preview(showBackground = true)
@Composable
private fun TransferDetailNotFoundPreview() {
    val fake = MutableStateFlow(TransferDetailUiState(phase = DetailPhase.NOT_FOUND))
    WormholeTheme {
        TransferDetailScreen(
            state = fake,
            onBack = {},
            onCopyId = {},
            onCancel = {},
            onRetry = {},
            onOpenCompleted = { _, _ -> },
            onDeleteHistory = {},
        )
    }
}
