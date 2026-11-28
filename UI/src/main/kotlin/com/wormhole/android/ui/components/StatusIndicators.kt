package com.wormhole.android.ui.components

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.HourglassEmpty
import androidx.compose.material.icons.filled.PauseCircle
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import com.wormhole.android.ui.model.UiAppState
import com.wormhole.android.ui.model.UiFailure
import com.wormhole.android.ui.model.UiMappers
import com.wormhole.android.ui.model.UiTransferStatus
import com.wormhole.android.ui.theme.WormholeIcons
import com.wormhole.android.ui.theme.WormholeTheme

/*
 * A4 — status pills and badges (UI/STAGE7_CONTRACT.md §4).
 *
 * Every status has BOTH a distinct icon and a distinct text label. Colour is
 * never the sole differentiator (WCAG 1.4.1 Use of Color), and the combined
 * icon+label is exposed as one semantics node with a contentDescription so
 * screen readers announce the actual state.
 *
 * BLOCKED is rendered literally as "Engine unavailable" / "Blocked": it must
 * never be styled or labelled as a success or a completed transfer.
 */

/** Visual tone of a status — chosen from ExtendedColors, never invented here. */
internal enum class StatusTone {
    NEUTRAL, PROGRESS, SUCCESS, DANGER, WARNING,
}

/** Immutable presentation descriptor: distinct icon + label for every state. */
internal data class StatusPresentation(
    val label: String,
    val icon: ImageVector,
    val tone: StatusTone,
)

/**
 * Distinct presentation for every UiTransferStatus (contract §4 enum, all 9 values).
 *
 * Icons without a [WormholeIcons] equivalent stay on the canonical Material glyph; the
 * four that do have one (`Link`, `Completed`, `Error`, `Cancelled`) now come from the
 * central vocabulary so this file cannot drift from the rest of the UI.
 */
internal fun presentationOf(status: UiTransferStatus): StatusPresentation = when (status) {
    UiTransferStatus.PREPARING -> StatusPresentation(
        "Preparing", Icons.Filled.Schedule, StatusTone.NEUTRAL,
    )
    UiTransferStatus.WAITING -> StatusPresentation(
        "Waiting for peer", Icons.Filled.HourglassEmpty, StatusTone.NEUTRAL,
    )
    UiTransferStatus.CONNECTING -> StatusPresentation(
        "Connecting", WormholeIcons.Link, StatusTone.PROGRESS,
    )
    UiTransferStatus.TRANSFERRING -> StatusPresentation(
        "Transferring", Icons.Filled.Sync, StatusTone.PROGRESS,
    )
    UiTransferStatus.COMPLETED -> StatusPresentation(
        "Completed", WormholeIcons.Completed, StatusTone.SUCCESS,
    )
    UiTransferStatus.FAILED -> StatusPresentation(
        "Failed", WormholeIcons.Error, StatusTone.DANGER,
    )
    UiTransferStatus.CANCELLED -> StatusPresentation(
        "Cancelled", WormholeIcons.Cancelled, StatusTone.NEUTRAL,
    )
    UiTransferStatus.INTERRUPTED -> StatusPresentation(
        "Interrupted", Icons.Filled.PauseCircle, StatusTone.WARNING,
    )
    UiTransferStatus.BLOCKED -> StatusPresentation(
        "Blocked — engine unavailable", Icons.Filled.CloudOff, StatusTone.DANGER,
    )
}

/**
 * Distinct presentation for every UiAppState value defined in UiModels.kt.
 *
 * RECOVERING used to share the `Sync` glyph with TRANSFERRING; [WormholeIcons.Refresh]
 * gives it a distinct icon so the six states never rely on color or label alone.
 */
internal fun presentationOf(state: UiAppState): StatusPresentation = when (state) {
    UiAppState.IDLE -> StatusPresentation(
        "Idle", Icons.Filled.Schedule, StatusTone.NEUTRAL,
    )
    UiAppState.CONNECTING -> StatusPresentation(
        "Connecting", WormholeIcons.Link, StatusTone.PROGRESS,
    )
    UiAppState.AWAITING_ACCEPT -> StatusPresentation(
        "Awaiting acceptance", Icons.Filled.HourglassEmpty, StatusTone.NEUTRAL,
    )
    UiAppState.TRANSFERRING -> StatusPresentation(
        "Transferring", Icons.Filled.Sync, StatusTone.PROGRESS,
    )
    UiAppState.RECOVERING -> StatusPresentation(
        "Recovering", WormholeIcons.Refresh, StatusTone.WARNING,
    )
    UiAppState.DEGRADED -> StatusPresentation(
        "Degraded — engine unavailable", Icons.Filled.CloudOff, StatusTone.DANGER,
    )
}

/**
 * Resolve tone colours strictly through the design-system tokens.
 *
 * Semantic *containers* are paired with tokens that actually clear AA against them:
 * `onSuccess`/`onDanger`/`onWarning` are the foregrounds for the solid fills, not for
 * these light washes (they are white in light theme and would fail on a wash). The
 * same pairings are used by [StatusChip], so pills, badges and chips agree.
 */
@Composable
private fun StatusTone.colors(): Pair<Color, Color> = when (this) {
    StatusTone.NEUTRAL ->
        WormholeTheme.colorScheme.surfaceVariant to WormholeTheme.colorScheme.onSurfaceVariant
    StatusTone.PROGRESS ->
        WormholeTheme.colorScheme.primaryContainer to WormholeTheme.colorScheme.onPrimaryContainer
    StatusTone.SUCCESS ->
        WormholeTheme.extendedColors.successContainer to WormholeTheme.colorScheme.onSurface
    StatusTone.DANGER ->
        WormholeTheme.extendedColors.dangerContainer to WormholeTheme.extendedColors.danger
    StatusTone.WARNING ->
        WormholeTheme.extendedColors.warningContainer to WormholeTheme.extendedColors.warning
}

/**
 * Compact, token-styled status pill for a transfer status.
 *
 * The icon and the label are always both present; the icon is decorative within
 * the pill because the merged semantics node carries the full label.
 */
@Composable
fun TransferStatusPill(
    status: UiTransferStatus,
    modifier: Modifier = Modifier,
) {
    val presentation = presentationOf(status)
    StatusPill(presentation = presentation, modifier = modifier)
}

/** Status pill for the global application state. */
@Composable
fun AppStatusPill(
    state: UiAppState,
    modifier: Modifier = Modifier,
) {
    val presentation = presentationOf(state)
    StatusPill(presentation = presentation, modifier = modifier)
}

/** Larger badge variant for transfer detail / list headers. */
@Composable
fun TransferStatusBadge(
    status: UiTransferStatus,
    modifier: Modifier = Modifier,
) {
    val presentation = presentationOf(status)
    StatusBadge(presentation = presentation, modifier = modifier)
}

/** Larger badge variant for the global application state. */
@Composable
fun AppStatusBadge(
    state: UiAppState,
    modifier: Modifier = Modifier,
) {
    val presentation = presentationOf(state)
    StatusBadge(presentation = presentation, modifier = modifier)
}

/**
 * Optional, truthful failure guidance line. Only rendered when a real failure is
 * present; the text is the canonical secret-free guidance from UiMappers.
 */
@Composable
fun FailureGuidance(
    failure: UiFailure,
    modifier: Modifier = Modifier,
) {
    if (failure == UiFailure.NONE) return
    val guidance = UiMappers.failureGuidance(failure)
    if (guidance.isEmpty()) return
    Text(
        text = guidance,
        style = WormholeTheme.typography.bodySmall,
        color = WormholeTheme.colorScheme.error,
        modifier = modifier,
    )
}

@Composable
private fun StatusPill(
    presentation: StatusPresentation,
    modifier: Modifier = Modifier,
) {
    val (container, content) = presentation.tone.colors()
    Surface(
        shape = WormholeTheme.shapes.pill,
        color = container,
        contentColor = content,
        modifier = modifier.semantics(mergeDescendants = true) {
            contentDescription = "Status: ${presentation.label}"
        },
    ) {
        Row(
            modifier = Modifier.padding(
                horizontal = WormholeTheme.spacing.sm,
                vertical = WormholeTheme.spacing.xs,
            ),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = presentation.icon,
                contentDescription = null, // label carries the meaning inside merged node
                modifier = Modifier.size(WormholeTheme.spacing.md),
            )
            Text(
                text = presentation.label,
                style = WormholeTheme.typography.labelMedium,
                modifier = Modifier.padding(start = WormholeTheme.spacing.xs),
            )
        }
    }
}

@Composable
private fun StatusBadge(
    presentation: StatusPresentation,
    modifier: Modifier = Modifier,
) {
    val (container, content) = presentation.tone.colors()
    Surface(
        shape = WormholeTheme.shapes.medium,
        color = container,
        contentColor = content,
        modifier = modifier.semantics(mergeDescendants = true) {
            contentDescription = "Status: ${presentation.label}"
        },
    ) {
        Row(
            modifier = Modifier.padding(WormholeTheme.spacing.md),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = presentation.icon,
                contentDescription = null,
                modifier = Modifier.size(WormholeTheme.spacing.lg),
            )
            Text(
                text = presentation.label,
                style = WormholeTheme.typography.titleSmall,
                modifier = Modifier.padding(start = WormholeTheme.spacing.sm),
            )
        }
    }
}
