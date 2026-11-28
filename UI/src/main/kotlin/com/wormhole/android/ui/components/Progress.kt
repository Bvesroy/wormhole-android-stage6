package com.wormhole.android.ui.components

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import com.wormhole.android.ui.model.UiTransfer
import com.wormhole.android.ui.motion.AnimatedTransferProgress
import com.wormhole.android.ui.theme.WormholeTheme

/*
 * A4 — truthful progress UI (UI/STAGE7_CONTRACT.md §4).
 *
 * Hard rules enforced here:
 *  1. No progress indicator is composed unless `UiTransfer.canShowProgress` is
 *     true (bytesTotal > 0 AND status in {TRANSFERRING, COMPLETED}).
 *  2. No ETA text is composed unless `UiTransfer.canShowEta` is true
 *     (TRANSFERRING AND measured speed > 0 AND bytes remain).
 *  3. Every displayed number is read from UiTransfer; nothing is invented,
 *     interpolated, rounded up optimistically, or simulated.
 *  4. When progress/ETA are not truthful, NOTHING is rendered (no placeholder
 *     bar, no indeterminate spinner, no fake "—" pretending to be a measurement).
 *  5. Progress is announced to screen readers via semantics with an explicit
 *     percentage and byte counts; decorative child text is cleared so the bar
 *     is not announced twice.
 *
 * Only WormholeTheme tokens are used for styling; no hardcoded dp/sp/color.
 */

/**
 * Truthful determinate progress for one transfer.
 *
 * Compose nothing at all when progress cannot be shown. There is deliberately no
 * indeterminate variant: the engine state is BLOCKED_ENGINE_UNAVAILABLE and an
 * animated bar would imply work that is not happening.
 *
 * @param transfer the canonical UI model supplied by the ViewModel.
 */
@Composable
fun TransferProgressIndicator(
    transfer: UiTransfer,
    modifier: Modifier = Modifier,
) {
    if (!transfer.canShowProgress) return

    val fraction = transfer.progressFraction.coerceIn(0f, 1f)
    val percent = (fraction * 100f).toInt()
    val description = progressDescription(transfer, percent)

    LinearProgressIndicator(
        progress = { fraction },
        modifier = modifier
            .fillMaxWidth()
            .semantics(mergeDescendants = true) {
                contentDescription = description
                stateDescription = "$percent%"
            },
        // Explicit token colors: accent for measured progress, neutral surface for
        // the remaining track — same pair used by the button spinner.
        color = WormholeTheme.colorScheme.primary,
        trackColor = WormholeTheme.colorScheme.surfaceVariant,
    )
}

/**
 * Compact progress readout: transferred / total bytes, speed, and ETA.
 *
 * - Byte counts render only when [UiTransfer.canShowProgress] (a total exists).
 * - Speed renders only when it was actually measured (positive, finite).
 * - ETA renders only when [UiTransfer.canShowEta]; the value comes from
 *   [UiTransfer.etaSeconds] and is rounded by a pure formatter, never fabricated.
 */
@Composable
fun TransferProgressDetails(
    transfer: UiTransfer,
    modifier: Modifier = Modifier,
) {
    val showBytes = transfer.canShowProgress
    val showSpeed = isMeaningfulSpeed(transfer.speedBps)
    val showEta = transfer.canShowEta

    if (!showBytes && !showSpeed && !showEta) return

    Row(modifier = modifier.fillMaxWidth()) {
        if (showBytes) {
            Text(
                text = "${formatBytes(transfer.bytesTransferred)} / ${formatBytes(transfer.bytesTotal)}",
                style = WormholeTheme.typography.bodySmall,
                color = WormholeTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
        }
        if (showSpeed) {
            Text(
                text = formatSpeed(transfer.speedBps),
                style = WormholeTheme.typography.bodySmall,
                color = WormholeTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                modifier = Modifier.padding(horizontal = WormholeTheme.spacing.xs),
            )
        }
        if (showEta) {
            val eta = transfer.etaSeconds
            if (eta != null) {
                Text(
                    text = "ETA ${formatDuration(eta)}",
                    style = WormholeTheme.typography.bodySmall,
                    color = WormholeTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                )
            }
        }
    }
}

/**
 * Convenience: bar + truthful details in one column.
 *
 * Emits nothing when progress is not showable, so a BLOCKED / WAITING / FAILED
 * transfer never displays a bar or a made-up percentage.
 */
@Composable
fun TransferProgress(
    transfer: UiTransfer,
    modifier: Modifier = Modifier,
    /** True for a live receive/send screen; bars then ease toward real bytes. */
    animated: Boolean = false,
) {
    if (!transfer.canShowProgress) return
    Column(modifier = modifier) {
        if (animated) {
            AnimatedTransferProgress(transfer = transfer)
        } else {
            TransferProgressIndicator(transfer = transfer)
        }
        TransferProgressDetails(
            transfer = transfer,
            modifier = Modifier.padding(top = WormholeTheme.spacing.xs),
        )
    }
}

/** Accessible description for the determinate bar (percent + real byte counts). */
internal fun progressDescription(transfer: UiTransfer, percent: Int): String =
    "$percent% complete, ${formatBytes(transfer.bytesTransferred)} of ${formatBytes(transfer.bytesTotal)}"
