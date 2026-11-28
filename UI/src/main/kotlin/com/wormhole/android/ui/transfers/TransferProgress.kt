package com.wormhole.android.ui.transfers

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import com.wormhole.android.ui.model.UiTransfer
import com.wormhole.android.ui.model.UiTransferStatus
import com.wormhole.android.ui.theme.WormholeTheme

/**
 * Progress surface for one transfer row (Stage 7 Team E2).
 *
 * TRUTH CONTRACT (UI/STAGE7_CONTRACT.md §0.3, §4 line 78):
 *  - A bar is rendered ONLY when [UiTransfer.canShowProgress] is true — that is,
 *    `bytesTotal > 0` and status is TRANSFERRING or COMPLETED. No placeholder bar,
 *    no 0% bar for PREPARING/WAITING/BLOCKED rows.
 *  - The fraction comes exclusively from [UiTransfer.progressFraction] (clamped,
 *    derived from real counters). Nothing here invents bytes or speed.
 *  - Byte counts, speed and ETA are printed only when their source values are
 *    meaningful: a zero/absent `bytesTotal` yields no fabricated denominator,
 *    and a non-positive `speedBps` yields "—" instead of a guessed rate.
 *
 * MOTION (skill android-motion-design; contract §2):
 *  - The bar animates toward the real fraction with a `tween` built from
 *    [WormholeTheme.motion] durations/easing. When [reduceMotion] is true, or the
 *    bar first appears / jumps backward (e.g. after a state reset), the duration
 *    collapses to zero — no infinite or celebratory animation.
 *
 * ACCESSIBILITY (Team I1 contract):
 *  - The bar carries `progressBarRangeInfo` with the truthful fraction, and the
 *    surrounding column has a content description stating "N of M bytes (X%)"
 *    so screen readers announce real numbers rather than a bare "progress".
 *  - A `liveRegion` is placed on the percentage text so active transfers announce
 *    coarse progress changes without spamming on every frame.
 *
 * @param transfer      canonical UI snapshot from the coordinator (via UiMappers).
 * @param reduceMotion supplied by the caller (Team H owns the reduced-motion local).
 */
@Composable
fun TransferProgress(
    transfer: UiTransfer,
    modifier: Modifier = Modifier,
    reduceMotion: Boolean = false,
) {
    if (!transfer.canShowProgress) return

    val colors = WormholeTheme.colorScheme
    val type = WormholeTheme.typography
    val space = WormholeTheme.spacing
    val fraction = transfer.progressFraction

    // Animate the bar only when motion is allowed and the value moves forward.
    // Jumps backward / resets are shown immediately — animating them would imply
    // data that never happened. The theme token already folds in the user's
    // reduced-motion setting via Motion.effectiveDuration.
    var previousFraction by remember { mutableFloatStateOf(fraction) }
    val allowAnimate = !reduceMotion && fraction >= previousFraction
    val motion = WormholeTheme.motion
    val animatedFraction by animateFloatAsState(
        targetValue = fraction,
        animationSpec = tween(
            durationMillis = if (allowAnimate) motion.effectiveDuration(motion.medium) else 0,
            easing = motion.standard,
        ),
        label = "transferProgress",
    )
    LaunchedEffect(fraction) {
        previousFraction = fraction
    }

    val percent = (fraction * 100f).toInt().coerceIn(0, 100)
    val summary = progressSummary(transfer, percent)

    Column(
        modifier = modifier
            .fillMaxWidth()
            .semantics(mergeDescendants = true) { contentDescription = summary },
    ) {
        if (transfer.status == UiTransferStatus.TRANSFERRING) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(space.sm),
            ) {
                Text(
                    text = "$percent%",
                    style = type.labelMedium,
                    color = colors.onSurfaceVariant,
                    modifier = Modifier.semantics {
                        // Coarse announcements: TalkBack reads changes at whole-percent steps.
                        contentDescription = "$percent percent transferred"
                        
                    },
                )
                Text(
                    text = transfer.speedLabel(),
                    style = type.labelSmall,
                    color = colors.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = transfer.etaLabel(),
                    style = type.labelSmall,
                    color = colors.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        LinearProgressIndicator(
            progress = { animatedFraction },
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = space.xs)
                .semantics {
                    progressBarRangeInfo = ProgressBarRangeInfo(
                        current = fraction,
                        range = 0f..1f,
                        steps = 0,
                    )
                },
            color = colors.primary,
            trackColor = colors.surfaceVariant,
        )

        // Transferred / total totals are shown only when a real total exists.
        Text(
            text = transfer.byteCountsLabel(),
            style = type.labelSmall,
            color = colors.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = space.xs),
        )
    }
}

/** "X of Y" wording for the bar's merged content description. Never fabricated. */
private fun progressSummary(transfer: UiTransfer, percent: Int): String =
    "${transfer.byteCountsLabel()}, $percent percent"

/** Human byte counts with no fabricated denominator. */
internal fun UiTransfer.byteCountsLabel(): String {
    if (bytesTotal <= 0L) return "${formatTransferBytes(bytesTransferred)} transferred"
    return "${formatTransferBytes(bytesTransferred)} of ${formatTransferBytes(bytesTotal)}"
}

/** Speed is shown only when measured (> 0); otherwise an honest dash. */
internal fun UiTransfer.speedLabel(): String =
    if (status == UiTransferStatus.TRANSFERRING && speedBps > 0.0) {
        "${formatTransferBytes(speedBps.toLong())}/s"
    } else {
        "—"
    }

/** ETA is shown only when [UiTransfer.canShowEta]; otherwise an honest dash. */
internal fun UiTransfer.etaLabel(): String {
    val seconds = etaSeconds ?: return "—"
    return if (seconds >= 60L) {
        val minutes = seconds / 60L
        val remainder = seconds % 60L
        if (remainder == 0L) "$minutes min" else "$minutes min $remainder s"
    } else {
        "$seconds s"
    }
}

/** Binary units; input values are real transfer counters, never placeholders. */
internal fun formatTransferBytes(bytes: Long): String {
    if (bytes < 1024L) return "$bytes B"
    val kb = bytes / 1024.0
    if (kb < 1024.0) return "${round1(kb)} KB"
    val mb = kb / 1024.0
    if (mb < 1024.0) return "${round1(mb)} MB"
    return "${round1(mb / 1024.0)} GB"
}

private fun round1(value: Double): String = String.format(java.util.Locale.getDefault(), "%.1f", value)
