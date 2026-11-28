package com.wormhole.android.ui.transfers

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import com.wormhole.android.ui.components.a11y.MinTouchTarget
import com.wormhole.android.ui.model.UiDirection
import com.wormhole.android.ui.model.UiFailure
import com.wormhole.android.ui.model.UiMappers
import com.wormhole.android.ui.model.UiTransfer
import com.wormhole.android.ui.model.UiTransferStatus
import com.wormhole.android.ui.theme.WormholeIcons
import com.wormhole.android.ui.theme.WormholeTheme

/**
 * One transfer row for the active dashboard / history (Stage 7 Team E2).
 *
 * TRUTH CONTRACT (UI/STAGE7_CONTRACT.md §0.3 and §4):
 *  - All displayed values come from the canonical [UiTransfer] snapshot. This file
 *    never invents bytes, speed, ETA or a "completed" appearance.
 *  - Progress and ETA are delegated to [TransferProgress], which gates them on
 *    `canShowProgress` / `canShowEta`. No bar for PREPARING/WAITING/BLOCKED rows.
 *  - Connection method ("transport") is printed only when the snapshot actually
 *    carries a non-blank value. Absence is rendered as nothing, never "Direct".
 *  - BLOCKED / ENGINE_UNAVAILABLE rows get honest failure guidance from the single
 *    mapping in [UiMappers] and NO retry/cancel affordance that would imply a
 *    nonexistent engine could act on it.
 *
 * STATUS PILL: label + icon, never colour alone (WCAG 1.4.1 / Team I1). The tint is
 * a redundant reinforcement; the text is always present.
 *
 * ACTIONS — callbacks only; the ViewModel (E4) owns all coordinator calls:
 *  - Details  : always available.
 *  - Cancel   : active states only, behind a confirmation dialog.
 *  - Open     : COMPLETED only, when a real result label is present.
 *  - Retry    : FAILED / CANCELLED (VM maps to a real create-or-begin coordinator call).
 *  - Resume   : INTERRUPTED (VM calls coordinator.begin(id) per API_SURFACE §4.8).
 *  Never offered for BLOCKED_ENGINE_UNAVAILABLE.
 *
 * MOTION: the status-pill container colour animates only when [reduceMotion] is false,
 * using WormholeTheme.motion duration/easing; otherwise the value snaps.
 *
 * @param transfer     canonical snapshot supplied by the ViewModel.
 * @param reduceMotion supplied by the caller (Team H owns the reduced-motion local).
 */
@Composable
fun TransferRow(
    transfer: UiTransfer,
    modifier: Modifier = Modifier,
    reduceMotion: Boolean = false,
    onDetails: (UiTransfer) -> Unit = {},
    onCancel: (UiTransfer) -> Unit = {},
    onOpen: (UiTransfer) -> Unit = {},
    onRetry: (UiTransfer) -> Unit = {},
    onResume: (UiTransfer) -> Unit = {},
) {
    val colors = WormholeTheme.colorScheme
    val type = WormholeTheme.typography
    val space = WormholeTheme.spacing
    val shapes = WormholeTheme.shapes
    var showCancelConfirmation by remember { mutableStateOf(false) }

    val rowDescription = buildString {
        append(transfer.direction.label)
        append(" ")
        append(transfer.displayName)
        append(", ")
        append(transfer.itemCountLabel)
        append(", ")
        append(statusLabel(transfer.status))
        append(". ")
        append(transfer.byteCountsLabel())
        if (transfer.status == UiTransferStatus.TRANSFERRING) {
            if (transfer.speedBps > 0.0) {
                append(", ")
                append(transfer.speedLabel())
            }
            if (transfer.canShowEta) {
                append(", ")
                append("estimated ${transfer.etaLabel()} remaining")
            }
        }
    }

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .semantics(mergeDescendants = false) { contentDescription = rowDescription },
        shape = shapes.medium,
        color = colors.surface,
        tonalElevation = WormholeTheme.elevation.low,
    ) {
        Column(
            modifier = Modifier.padding(space.md),
            verticalArrangement = Arrangement.spacedBy(space.sm),
        ) {
            // Header: name + count/size, then the status pill.
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.Top,
                horizontalArrangement = Arrangement.spacedBy(space.sm),
            ) {
                Icon(
                    imageVector = if (transfer.direction == UiDirection.SEND) {
                        WormholeIcons.Send
                    } else {
                        WormholeIcons.Receive
                    },
                    // Decorative: the row's synthesized description already speaks direction.
                    contentDescription = null,
                    tint = colors.onSurfaceVariant,
                    modifier = Modifier.size(space.lg),
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = transfer.displayName,
                        style = type.titleMedium,
                        color = colors.onSurface,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    // Count + real total size. A missing/zero total is simply omitted
                    // rather than rendered as a fabricated "0 B".
                    val headerMeta = buildList {
                        add(transfer.itemCountLabel)
                        if (transfer.bytesTotal > 0L) add(formatTransferBytes(transfer.bytesTotal))
                    }
                    Text(
                        text = headerMeta.joinToString(" · "),
                        style = type.bodySmall,
                        color = colors.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                StatusPill(status = transfer.status, reduceMotion = reduceMotion)
            }

            // Direction + destination + connection method: only real values are printed.
            val contextLabels = buildList {
                add(transfer.direction.label)
                transfer.destinationLabel?.takeIf { it.isNotBlank() }?.let { add("to $it") }
                transfer.transport?.takeIf { it.isNotBlank() }?.let { add("via $it") }
            }
            if (contextLabels.isNotEmpty()) {
                Text(
                    text = contextLabels.joinToString(" · "),
                    style = type.labelSmall,
                    color = colors.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            // Honest progress / speed / ETA surface (self-gating).
            TransferProgress(transfer = transfer, reduceMotion = reduceMotion)

            // Secret-free detail/status guidance, only when the snapshot supplies one.
            val guidance = when {
                transfer.status == UiTransferStatus.BLOCKED ||
                    transfer.failure != UiFailure.NONE -> transfer.detail?.takeIf { it.isNotBlank() }
                    ?: UiMappers.failureGuidance(transfer.failure).takeIf { it.isNotBlank() }
                else -> null
            }
            if (guidance != null) {
                Text(
                    text = guidance,
                    style = type.bodySmall,
                    color = colors.error,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.semantics {
                        
                        contentDescription = "Transfer problem: $guidance"
                    },
                )
            }

            // Actions. Icons are always paired with visible text labels so meaning is
            // never carried by icon alone (Team I1).
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(space.sm),
            ) {
                TextButton(
                    onClick = { onDetails(transfer) },
                    modifier = Modifier.heightIn(min = MinTouchTarget),
                ) {
                    Icon(WormholeIcons.Info, contentDescription = null, modifier = Modifier.size(space.md))
                    Text("Details", modifier = Modifier.padding(start = space.xs))
                }
                when (transfer.status) {
                    UiTransferStatus.PREPARING,
                    UiTransferStatus.WAITING,
                    UiTransferStatus.CONNECTING,
                    UiTransferStatus.TRANSFERRING -> {
                        TextButton(
                            onClick = { showCancelConfirmation = true },
                            modifier = Modifier.heightIn(min = MinTouchTarget),
                        ) {
                            Icon(WormholeIcons.Cancelled, contentDescription = null, modifier = Modifier.size(space.md))
                            Text("Cancel", modifier = Modifier.padding(start = space.xs))
                        }
                    }
                    UiTransferStatus.INTERRUPTED -> {
                        TextButton(
                            onClick = { onResume(transfer) },
                            modifier = Modifier.heightIn(min = MinTouchTarget),
                        ) {
                            Icon(WormholeIcons.Refresh, contentDescription = null, modifier = Modifier.size(space.md))
                            Text("Resume", modifier = Modifier.padding(start = space.xs))
                        }
                    }
                    UiTransferStatus.COMPLETED -> {
                        // Open requires a real result label + destination (VM guard,
                        // API_SURFACE §4.11). Never offer it on a bare completion.
                        if (transfer.verification?.isNotBlank() == true &&
                            transfer.destinationLabel?.isNotBlank() == true
                        ) {
                            TextButton(
                                onClick = { onOpen(transfer) },
                                modifier = Modifier.heightIn(min = MinTouchTarget),
                            ) {
                                Icon(WormholeIcons.Open, contentDescription = null, modifier = Modifier.size(space.md))
                                Text("Open", modifier = Modifier.padding(start = space.xs))
                            }
                        }
                    }
                    UiTransferStatus.FAILED, UiTransferStatus.CANCELLED -> {
                        // Engine-unavailable failures cannot succeed on retry; suppress it.
                        if (transfer.failure != UiFailure.ENGINE_UNAVAILABLE) {
                            TextButton(
                                onClick = { onRetry(transfer) },
                                modifier = Modifier.heightIn(min = MinTouchTarget),
                            ) {
                                Icon(WormholeIcons.Refresh, contentDescription = null, modifier = Modifier.size(space.md))
                                Text("Retry", modifier = Modifier.padding(start = space.xs))
                            }
                        }
                    }
                    UiTransferStatus.BLOCKED -> Unit // Honest: no actionable affordance.
                }
            }
        }
    }

    if (showCancelConfirmation) {
        AlertDialog(
            onDismissRequest = { showCancelConfirmation = false },
            title = { Text("Cancel this transfer?") },
            text = { Text("Cancelling stops the transfer in progress. This cannot be undone.") },
            confirmButton = {
                TextButton(onClick = {
                    showCancelConfirmation = false
                    onCancel(transfer)
                }) { Text("Cancel transfer") }
            },
            dismissButton = {
                TextButton(onClick = { showCancelConfirmation = false }) { Text("Keep transferring") }
            },
        )
    }
}

/** Status pill: text + icon + redundant tint. Never colour-only. */
@Composable
private fun StatusPill(
    status: UiTransferStatus,
    modifier: Modifier = Modifier,
    reduceMotion: Boolean = false,
) {
    val colors = WormholeTheme.colorScheme
    val type = WormholeTheme.typography
    val shapes = WormholeTheme.shapes
    val space = WormholeTheme.spacing

    val (label, icon, container, content) = statusPresentation(status, colors)
    val motion = WormholeTheme.motion
    val animatedContainer by animateColorAsState(
        targetValue = container,
        animationSpec = tween(
            durationMillis = if (reduceMotion) 0 else motion.effectiveDuration(motion.fast),
            easing = motion.standard,
        ),
        label = "statusPillContainer",
    )

    Surface(
        modifier = modifier.semantics {
            contentDescription = "Status: $label"
        },
        shape = shapes.medium,
        color = animatedContainer,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = space.sm, vertical = space.xs),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(space.xs),
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = content,
                modifier = Modifier.size(space.md),
            )
            Text(text = label, style = type.labelMedium, color = content, maxLines = 1)
        }
    }
}

/**
 * Single source of truth for status label + icon + tint. Text is never omitted, and
 * every status carries a *distinct* icon from [WormholeIcons] so meaning survives
 * without colour (WCAG 1.4.1). Wording matches the shared a11y status labels.
 *
 * NOTE: the shared StatusIndicators.kt uses a different icon set (Schedule,
 * Hourglass, Sync, Pause, CloudOff) that is not part of WormholeIcons. This row
 * deliberately uses only WormholeIcons so feature code never references Icons.Filled.*
 * directly; the visible text label remains the authoritative signal in both places.
 */
private fun statusPresentation(
    status: UiTransferStatus,
    colors: ColorScheme,
): StatusPresentation = when (status) {
    UiTransferStatus.PREPARING -> StatusPresentation(
        statusLabel(status), WormholeIcons.Info, colors.surfaceVariant, colors.onSurfaceVariant,
    )
    UiTransferStatus.WAITING -> StatusPresentation(
        statusLabel(status), WormholeIcons.View, colors.surfaceVariant, colors.onSurfaceVariant,
    )
    UiTransferStatus.CONNECTING -> StatusPresentation(
        statusLabel(status), WormholeIcons.Link, colors.primaryContainer, colors.onPrimaryContainer,
    )
    UiTransferStatus.TRANSFERRING -> StatusPresentation(
        statusLabel(status), WormholeIcons.Transfers, colors.primaryContainer, colors.onPrimaryContainer,
    )
    UiTransferStatus.COMPLETED -> StatusPresentation(
        statusLabel(status), WormholeIcons.Completed, colors.surfaceVariant, colors.onSurfaceVariant,
    )
    UiTransferStatus.FAILED -> StatusPresentation(
        statusLabel(status), WormholeIcons.Error, colors.errorContainer, colors.onErrorContainer,
    )
    UiTransferStatus.CANCELLED -> StatusPresentation(
        statusLabel(status), WormholeIcons.Cancelled, colors.surfaceVariant, colors.onSurfaceVariant,
    )
    UiTransferStatus.INTERRUPTED -> StatusPresentation(
        statusLabel(status), WormholeIcons.Refresh, colors.errorContainer, colors.onErrorContainer,
    )
    UiTransferStatus.BLOCKED -> StatusPresentation(
        statusLabel(status), WormholeIcons.Close, colors.errorContainer, colors.onErrorContainer,
    )
}

private data class StatusPresentation(
    val label: String,
    val icon: ImageVector,
    val container: Color,
    val content: Color,
)

/** Status label shared by the row's a11y description and the pill. */
internal fun statusLabel(status: UiTransferStatus): String = when (status) {
    UiTransferStatus.PREPARING -> "Preparing"
    UiTransferStatus.WAITING -> "Waiting for peer"
    UiTransferStatus.CONNECTING -> "Connecting"
    UiTransferStatus.TRANSFERRING -> "Transferring"
    UiTransferStatus.COMPLETED -> "Completed"
    UiTransferStatus.FAILED -> "Failed"
    UiTransferStatus.CANCELLED -> "Cancelled"
    UiTransferStatus.INTERRUPTED -> "Interrupted"
    UiTransferStatus.BLOCKED -> "Unavailable"
}

private val UiTransfer.itemCountLabel: String
    get() = if (itemCount <= 1) "1 item" else "$itemCount items"

private val UiDirection.label: String
    get() = if (this == UiDirection.SEND) "Sending" else "Receiving"
