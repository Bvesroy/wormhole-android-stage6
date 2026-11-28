package com.wormhole.android.ui.send

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import com.wormhole.android.ui.components.EmptyState
import com.wormhole.android.ui.components.PrimaryButton
import com.wormhole.android.ui.components.SecondaryButton
import com.wormhole.android.ui.components.TertiaryButton
import com.wormhole.android.ui.components.WormholeButtonState
import com.wormhole.android.ui.components.formatBytes
import com.wormhole.android.ui.model.ConnectionPhase
import com.wormhole.android.ui.model.UiFailure
import com.wormhole.android.ui.model.UiMappers
import com.wormhole.android.ui.model.UiSelectedItem
import com.wormhole.android.ui.theme.WormholeIcons
import com.wormhole.android.ui.theme.WormholeTheme

/*
 * ============================================================================
 * VIEWMODEL CONTRACT FOR C4 (SendViewModel) — expected state/callbacks
 * ============================================================================
 *
 * This screen is deliberately STATELESS: it renders values supplied by the owner
 * and reports intent through callbacks. It performs NO I/O — no coordinator calls,
 * sockets, crypto, clipboard, file streams, Room, logging or analytics. All of
 * that belongs to C4 behind the SendCoordinator seam (STAGE7_CONTRACT.md §0/§5).
 *
 * The on-disk `SendUiState.Confirming` (send/SendUiState.kt:98-102) already carries
 * the three values this screen needs:
 *
 *   SendUiState.Confirming(
 *       items: List<UiSelectedItem>,   // safe display names only; `key` is opaque
 *       displayName: String,           // safe aggregate label, never a path
 *       totalBytes: Long,              // adapter-supplied; -1 => "Size unknown"
 *   )
 *
 * C4 should expose, following STAGE7_CONTRACT.md §5:
 *
 *   val state: StateFlow<SendUiState>
 *   val effects: SharedFlow<UiEffect>
 *
 *   fun confirmAndStart(destinationLabel: String? = null) // createSend() + begin()
 *   fun backToSelection()                                 // Confirming -> Selecting
 *   fun resume(id: String)                                // begin(id) again
 *   fun cancel()                                          // coordinator.cancel(id)
 *
 * and the navigation/host layer adapts `state` into this screen's parameters:
 *
 *   ConfirmationScreen(
 *       items = confirming.items,
 *       displayName = confirming.displayName,
 *       totalBytes = confirming.totalBytes,
 *       destinationLabel = /* opaque label from settings/selection, never a path */,
 *       connectionState = connectionPhaseFrom(/* coordinator observation */),
 *       engineAvailable = /* false when coordinator reports ENGINE_UNAVAILABLE */,
 *       failure = UiFailure.ENGINE_UNAVAILABLE, // mapped via UiMappers.failure(...)
 *       detail = /* secret-free detail from coordinator, or null */,
 *       requireConfirmation = settings.confirmBeforeSend, // UiModels.kt:113, default true
 *       onStartTransfer = { viewModel.confirmAndStart(destinationLabel) },
 *       onBack = { viewModel.backToSelection() },
 *   )
 *
 * HONESTY RULES C4 MUST HONOUR (this screen enforces them on the UI side):
 *  - `engineAvailable == false` disables "Start transfer"; an informational banner
 *    shows the canonical engine-unavailable guidance. No fake success, no spinner
 *    implying a transfer will start, no invented code, no fabricated progress.
 *  - Boolean results from coordinator.createSend/begin mean "command accepted",
 *    NOT "completed" (SEND_WORKFLOW.md §5.1). Only coordinator status observations
 *    may move the UI forward; this composable never does.
 *  - `destinationLabel` is an OPAQUE label supplied by the coordinator/settings.
 *    Never pass a URI or filesystem path. `UiSelectedItem.key` is an opaque item
 *    reference and is deliberately NOT rendered anywhere in this file.
 *  - When connectionState is BLOCKED/ERROR, the CTA stays disabled and the reason
 *    is shown verbatim (already secret-free from UiMappers.failureGuidance).
 *
 * ACCESSIBILITY / INTERACTION: headings and item rows have semantics; the status
 * banner is a polite live region; the high-impact start action requires an explicit
 * confirmation dialog (SEND_WORKFLOW.md §3/§5.2); Back returns to selection with no
 * side effects. Every visible control is wired to a real callback — no dead buttons.
 */
private const val UNKNOWN_SIZE_TEXT = "Size unknown"

/** Connection context shown on the confirmation step; mirrors real coordinator state only. */
enum class ConfirmationConnectionState {
    /** No session context yet (default before begin). */
    NOT_STARTED,
    /** A real session is being established. */
    CONNECTING,
    /** A real session exists and is ready. */
    CONNECTED,
    /** Engine/coordinator reported a blocked state. */
    BLOCKED,
    /** Coordinator reported an error. */
    ERROR,
}

/** Map a real ConnectionPhase into the narrow confirmation-step context. */
fun confirmationStateOf(phase: ConnectionPhase): ConfirmationConnectionState = when (phase) {
    ConnectionPhase.IDLE -> ConfirmationConnectionState.NOT_STARTED
    ConnectionPhase.GENERATING_CODE,
    ConnectionPhase.CODE_READY,
    ConnectionPhase.WAITING_FOR_PEER,
    ConnectionPhase.CONNECTING,
    ConnectionPhase.NEGOTIATING,
    -> ConfirmationConnectionState.CONNECTING
    ConnectionPhase.CONNECTED -> ConfirmationConnectionState.CONNECTED
    // Send-side progress/success happen after the confirmation step; the
    // confirmation context treats both as "connected" (it is never rendered for
    // either phase by the host).
    ConnectionPhase.TRANSFERRING, ConnectionPhase.COMPLETED ->
        ConfirmationConnectionState.CONNECTED
    ConnectionPhase.BLOCKED -> ConfirmationConnectionState.BLOCKED
    ConnectionPhase.ERROR -> ConfirmationConnectionState.ERROR
}

/**
 * Final review step of the send workflow.
 *
 * Shows exactly what will be sent (safe names, item count, total size), the opaque
 * recipient/session context, the real connection state, and one explicit
 * "Start transfer" action. Cancellation returns to selection. Engine unavailability
 * is surfaced honestly before any click. No I/O in this composable.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ConfirmationScreen(
    items: List<UiSelectedItem>,
    displayName: String,
    totalBytes: Long,
    modifier: Modifier = Modifier,
    destinationLabel: String? = null,
    connectionState: ConfirmationConnectionState = ConfirmationConnectionState.NOT_STARTED,
    engineAvailable: Boolean = true,
    failure: UiFailure = UiFailure.NONE,
    detail: String? = null,
    requireConfirmation: Boolean = true,
    onStartTransfer: () -> Unit,
    onBack: () -> Unit,
) {
    val colors = WormholeTheme.colorScheme
    val extended = WormholeTheme.extendedColors
    val spacing = WormholeTheme.spacing
    val shapes = WormholeTheme.shapes
    val typography = WormholeTheme.typography

    var showConfirmDialog by rememberSaveable { mutableStateOf(false) }

    val engineBlocked = !engineAvailable ||
        connectionState == ConfirmationConnectionState.BLOCKED ||
        connectionState == ConfirmationConnectionState.ERROR
    val canStart = items.isNotEmpty() && !engineBlocked
    val effectiveFailure = if (!engineAvailable) UiFailure.ENGINE_UNAVAILABLE else failure
    val notice = detail?.takeIf { it.isNotBlank() }
        ?: UiMappers.failureGuidance(effectiveFailure).takeIf { it.isNotBlank() }

    Scaffold(
        modifier = modifier.fillMaxWidth(),
        containerColor = extended.surfaceDeep,
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = "Confirm transfer",
                        style = typography.titleLarge,
                        color = colors.onSurface,
                        modifier = Modifier.semantics { heading() },
                    )
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = extended.surfaceDeep,
                    titleContentColor = colors.onSurface,
                ),
            )
        },
    ) { contentPadding ->
        if (items.isEmpty()) {
            EmptyState(
                title = "Nothing to send",
                message = "Choose at least one file before confirming.",
                modifier = Modifier.padding(contentPadding),
                actionLabel = "Back to files",
                onAction = onBack,
            )
            return@Scaffold
        }

        BoxWithConstraints(
            modifier = Modifier
                .fillMaxWidth()
                .padding(contentPadding)
                .verticalScroll(rememberScrollState()),
        ) {
            // Wide windows: one centred review card, matching the medium/expanded
            // wizard guidance in SCREEN_SPECIFICATIONS.md:43. No hardcoded dp.
            val isWide = maxWidth > spacing.xxl * 8
            val contentWidth = if (isWide) spacing.xxl * 12 else spacing.xxl * 8

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = spacing.lg, vertical = spacing.xl)
                    .widthIn(max = contentWidth),
                verticalArrangement = Arrangement.spacedBy(spacing.md),
            ) {
                Text(
                    text = "Review before sending",
                    style = typography.headlineSmall,
                    color = colors.onSurface,
                    modifier = Modifier
                        .fillMaxWidth()
                        .semantics { heading() },
                )
                Text(
                    text = "Check the files and recipient below. Nothing is sent until you start the transfer.",
                    style = typography.bodyMedium,
                    color = extended.onSurfaceMuted,
                    modifier = Modifier.fillMaxWidth(),
                )

                SummaryCard(
                    items = items,
                    displayName = displayName,
                    totalBytes = totalBytes,
                    destinationLabel = destinationLabel,
                    connectionState = connectionState,
                )

                if (engineBlocked && notice != null) {
                    EngineNotice(
                        text = notice,
                        modifier = Modifier
                            .fillMaxWidth()
                            .semantics {
                                liveRegion = LiveRegionMode.Assertive
                                contentDescription = "Transfer blocked: $notice"
                            },
                    )
                }

                Spacer(Modifier.heightIn(min = spacing.sm))

                if (isWide) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(spacing.sm),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        PrimaryButton(
                            text = "Start transfer",
                            onClick = { if (requireConfirmation) showConfirmDialog = true else onStartTransfer() },
                            modifier = Modifier.weight(1f),
                            state = if (canStart) WormholeButtonState.Enabled else WormholeButtonState.Disabled,
                            leadingIcon = WormholeIcons.Send,
                            contentDescription = if (canStart) {
                                "Start transfer of ${items.size} item${if (items.size == 1) "" else "s"}"
                            } else {
                                "Start transfer unavailable: $notice"
                            },
                        )
                        TertiaryButton(
                            text = "Back to files",
                            onClick = onBack,
                            modifier = Modifier.weight(1f),
                            leadingIcon = WormholeIcons.Back,
                            contentDescription = "Return to file selection without starting a transfer",
                        )
                    }
                } else {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(spacing.sm),
                    ) {
                        PrimaryButton(
                            text = "Start transfer",
                            onClick = { if (requireConfirmation) showConfirmDialog = true else onStartTransfer() },
                            modifier = Modifier.fillMaxWidth(),
                            state = if (canStart) WormholeButtonState.Enabled else WormholeButtonState.Disabled,
                            leadingIcon = WormholeIcons.Send,
                            contentDescription = if (canStart) {
                                "Start transfer of ${items.size} item${if (items.size == 1) "" else "s"}"
                            } else {
                                "Start transfer unavailable: $notice"
                            },
                        )
                        TertiaryButton(
                            text = "Back to files",
                            onClick = onBack,
                            modifier = Modifier.fillMaxWidth(),
                            leadingIcon = WormholeIcons.Back,
                            contentDescription = "Return to file selection without starting a transfer",
                        )
                    }
                }

                if (notice != null && !engineBlocked) {
                    Text(
                        text = notice,
                        style = typography.bodySmall,
                        color = extended.onSurfaceMuted,
                        modifier = Modifier
                            .fillMaxWidth()
                            ,
                    )
                }
            }
        }
    }

    if (showConfirmDialog) {
        AlertDialog(
            onDismissRequest = { showConfirmDialog = false },
            confirmButton = {
                PrimaryButton(
                    text = "Start transfer",
                    onClick = {
                        showConfirmDialog = false
                        onStartTransfer()
                    },
                    leadingIcon = WormholeIcons.Send,
                    contentDescription = "Confirm and start the transfer now",
                )
            },
            dismissButton = {
                SecondaryButton(
                    text = "Keep reviewing",
                    onClick = { showConfirmDialog = false },
                    leadingIcon = WormholeIcons.Back,
                    contentDescription = "Close confirmation without starting a transfer",
                )
            },
            title = {
                Text(
                    text = "Start this transfer?",
                    style = typography.titleLarge,
                    color = colors.onSurface,
                    modifier = Modifier.semantics { heading() },
                )
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(spacing.sm)) {
                    Text(
                        text = "You are about to send ${items.size} item${if (items.size == 1) "" else "s"}" +
                            if (totalBytes >= 0L) " (${formatBytes(totalBytes)})." else ".",
                        style = typography.bodyMedium,
                        color = colors.onSurface,
                    )
                    if (!destinationLabel.isNullOrBlank()) {
                        Text(
                            text = "Recipient: $destinationLabel",
                            style = typography.bodyMedium,
                            color = extended.onSurfaceMuted,
                        )
                    }
                }
            },
            shape = shapes.medium,
            containerColor = colors.surface,
        )
    }
}

/** Item-name + size summary card. Only safe labels are rendered; `key` is never shown. */
@Composable
private fun SummaryCard(
    items: List<UiSelectedItem>,
    displayName: String,
    totalBytes: Long,
    destinationLabel: String?,
    connectionState: ConfirmationConnectionState,
) {
    val colors = WormholeTheme.colorScheme
    val extended = WormholeTheme.extendedColors
    val spacing = WormholeTheme.spacing
    val shapes = WormholeTheme.shapes
    val typography = WormholeTheme.typography

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = shapes.medium,
        color = extended.surfaceRaised,
        tonalElevation = WormholeTheme.elevation.low,
    ) {
        Column(
            modifier = Modifier.padding(spacing.lg),
            verticalArrangement = Arrangement.spacedBy(spacing.sm),
        ) {
            Text(
                text = displayName.ifBlank { "Selected files" },
                style = typography.titleMedium,
                color = colors.onSurface,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .fillMaxWidth()
                    .semantics { heading() },
            )

            SummaryLine(
                label = "Items",
                value = items.size.toString(),
            )
            SummaryLine(
                label = "Total size",
                value = if (totalBytes >= 0L) formatBytes(totalBytes) else UNKNOWN_SIZE_TEXT,
            )
            if (!destinationLabel.isNullOrBlank()) {
                SummaryLine(
                    label = "Recipient",
                    value = destinationLabel, // opaque label supplied by caller; never a path
                )
            }
            SummaryLine(
                label = "Connection",
                value = connectionState.label(),
            )

            items.forEach { item ->
                ItemRow(item = item)
            }
        }
    }
}

@Composable
private fun SummaryLine(label: String, value: String) {
    val colors = WormholeTheme.colorScheme
    val extended = WormholeTheme.extendedColors
    val spacing = WormholeTheme.spacing
    val typography = WormholeTheme.typography
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .semantics(mergeDescendants = true) {
                contentDescription = "$label: $value"
            },
        horizontalArrangement = Arrangement.spacedBy(spacing.sm),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            style = typography.labelLarge,
            color = extended.onSurfaceMuted,
            modifier = Modifier.weight(1f),
        )
        Text(
            text = value,
            style = typography.bodyMedium,
            color = colors.onSurface,
            modifier = Modifier.weight(2f),
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun ItemRow(item: UiSelectedItem) {
    val colors = WormholeTheme.colorScheme
    val extended = WormholeTheme.extendedColors
    val spacing = WormholeTheme.spacing
    val typography = WormholeTheme.typography
    val icon: ImageVector = if (item.isDirectory) WormholeIcons.Folder else WormholeIcons.File
    val size = if (item.sizeBytes >= 0L) formatBytes(item.sizeBytes) else UNKNOWN_SIZE_TEXT
    val description = buildString {
        append(if (item.isDirectory) "Folder" else "File")
        append(": ")
        append(item.displayName)
        append(", ")
        append(size)
        if (!item.mimeType.isNullOrBlank()) append(", type ${item.mimeType}")
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = spacing.xs)
            .semantics(mergeDescendants = true) { contentDescription = description },
        horizontalArrangement = Arrangement.spacedBy(spacing.sm),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null, // merged into the row description
            tint = extended.accentMuted,
        )
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = item.displayName,
                style = typography.bodyMedium,
                color = colors.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = buildString {
                    if (item.isDirectory) append("Folder")
                    if (!item.mimeType.isNullOrBlank()) {
                        if (isNotEmpty()) append(" · ")
                        append(item.mimeType)
                    }
                }.ifBlank { if (item.isDirectory) "Folder" else "File" },
                style = typography.bodySmall,
                color = extended.onSurfaceMuted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Text(
            text = size,
            style = typography.labelMedium,
            color = extended.onSurfaceMuted,
        )
    }
}

/** Truthful, non-fabricated connection copy for the review step. */
private fun ConfirmationConnectionState.label(): String = when (this) {
    ConfirmationConnectionState.NOT_STARTED -> "Not started"
    ConfirmationConnectionState.CONNECTING -> "Connecting"
    ConfirmationConnectionState.CONNECTED -> "Connected"
    ConfirmationConnectionState.BLOCKED -> "Blocked — engine unavailable"
    ConfirmationConnectionState.ERROR -> "Error"
}

/** Honest engine-unavailable / blocked banner. Uses canonical token colours. */
@Composable
private fun EngineNotice(text: String, modifier: Modifier = Modifier) {
    val extended = WormholeTheme.extendedColors
    val spacing = WormholeTheme.spacing
    val shapes = WormholeTheme.shapes
    val typography = WormholeTheme.typography
    Surface(
        modifier = modifier,
        shape = shapes.small,
        color = extended.warningContainer,
        contentColor = extended.onWarning,
    ) {
        Row(
            modifier = Modifier.padding(spacing.md),
            horizontalArrangement = Arrangement.spacedBy(spacing.sm),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = WormholeIcons.Error,
                contentDescription = null, // the message carries the meaning
                tint = extended.warning,
            )
            Text(
                text = text,
                style = typography.bodyMedium,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@androidx.compose.ui.tooling.preview.Preview(showBackground = true)
@Composable
private fun ConfirmationScreenPreview() {
    val items = listOf(
        UiSelectedItem(key = "opaque-ref-1", displayName = "report.pdf", mimeType = "application/pdf", sizeBytes = 2_400_000L),
        UiSelectedItem(key = "opaque-ref-2", displayName = "photos", mimeType = null, sizeBytes = -1L, isDirectory = true),
    )
    WormholeTheme {
        ConfirmationScreen(
            items = items,
            displayName = "report.pdf +1 more",
            totalBytes = 2_400_000L,
            destinationLabel = "Downloads",
            engineAvailable = false,
            failure = UiFailure.ENGINE_UNAVAILABLE,
            onStartTransfer = {},
            onBack = {},
        )
    }
}
