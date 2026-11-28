@file:Suppress("unused")

package io.wormhole.android.application.navigation

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.wormhole.android.application.dependency.TransferProgress
import com.wormhole.android.application.dependency.TransferStatus
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/*
 * Active transfer list (CONTRACTS §1 fields only):
 *   displayName      - safe display name, never a path/secret
 *   status           - authoritative rendering driver
 *   bytesTransferred / bytesTotal - guarded before division
 *   speedBps         - formatted, never recomputed
 *   failure / detail / destinationLabel / verification - secret-free labels
 * The opaque `id` is used as a list key and for coordinator calls, never shown.
 */

/** True for statuses from which the user may still act or which need monitoring. */
private val TransferStatus.isNonTerminal: Boolean
    get() = when (this) {
        TransferStatus.COMPLETED,
        TransferStatus.FAILED,
        TransferStatus.CANCELLED,
        TransferStatus.INTERRUPTED,
        TransferStatus.BLOCKED_ENGINE_UNAVAILABLE,
        -> false
        else -> true
    }

/** Fraction in [0f, 1f]; guards bytesTotal <= 0 as required by API_SURFACE §1.4. */
private fun TransferProgress.fraction(): Float =
    if (bytesTotal > 0L) {
        (bytesTransferred.toDouble() / bytesTotal.toDouble()).coerceIn(0.0, 1.0).toFloat()
    } else {
        0f
    }

private fun formatBytes(value: Long): String = when {
    value >= 1_073_741_824L -> "${(value / 1_073_741_824.0).roundToInt()} GiB"
    value >= 1_048_576L -> "${(value / 1_048_576.0).roundToInt()} MiB"
    value >= 1_024L -> "${(value / 1_024.0).roundToInt()} KiB"
    else -> "$value B"
}

private fun formatSpeed(bytesPerSecond: Double): String =
    if (bytesPerSecond <= 0.0) "—" else "${formatBytes(bytesPerSecond.roundToLong())}/s"

/** Renders the active (non-terminal) transfers, or an honest empty state. */
@Composable
fun ActiveTransferList(
    transfers: List<TransferProgress>,
    onBegin: (String) -> Unit,
    onCancel: (String) -> Unit,
    modifier: Modifier = Modifier,
    limit: Int = Int.MAX_VALUE,
) {
    val active = transfers.filter { it.status.isNonTerminal }.take(limit)
    if (active.isEmpty()) {
        Text(
            text = "No active transfers. Start a send or receive to see progress here.",
            style = MaterialTheme.typography.bodyMedium,
            modifier = modifier.padding(16.dp),
        )
        return
    }
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        active.forEach { snapshot ->
            TransferProgressCard(
                snapshot = snapshot,
                onBegin = { onBegin(snapshot.id) },
                onCancel = { onCancel(snapshot.id) },
            )
        }
    }
}

/** One transfer row with progress, status label and safe actions. */
@Composable
fun TransferProgressCard(
    snapshot: TransferProgress,
    onBegin: () -> Unit,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Card(modifier = modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                text = snapshot.displayName,
                style = MaterialTheme.typography.titleMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = "${snapshot.direction.name} · ${snapshot.status.name}" +
                    (snapshot.destinationLabel?.let { " · $it" } ?: ""),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            LinearProgressIndicator(
                progress = { snapshot.fraction() },
                modifier = Modifier.fillMaxWidth(),
            )
            Text(
                text = "${formatBytes(snapshot.bytesTransferred)} of ${formatBytes(snapshot.bytesTotal)}" +
                    " · ${formatSpeed(snapshot.speedBps)}",
                style = MaterialTheme.typography.bodySmall,
            )
            snapshot.detail?.let { detail ->
                Text(text = detail, style = MaterialTheme.typography.bodySmall)
            }
            snapshot.verification?.let { verification ->
                Text(text = "Verification: $verification", style = MaterialTheme.typography.bodySmall)
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
            ) {
                if (snapshot.status == TransferStatus.QUEUED ||
                    snapshot.status == TransferStatus.INTERRUPTED
                ) {
                    Button(onClick = onBegin) { Text("Start") }
                }
                OutlinedButton(onClick = onCancel) { Text("Cancel") }
            }
        }
    }
}
