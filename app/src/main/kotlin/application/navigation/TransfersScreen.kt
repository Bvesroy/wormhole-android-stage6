@file:Suppress("unused")

package io.wormhole.android.application.navigation

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.wormhole.android.application.dependency.TransferProgress

/**
 * Transfers screen: the full active transfer list with progress, plus the
 * terminal rows already present in the coordinator snapshot. No transport logic.
 */
@Composable
fun TransfersScreen(
    transfers: List<TransferProgress>,
    events: CoordinatorEventState,
    onBegin: (String) -> Unit,
    onCancel: (String) -> Unit,
    onAcceptOffer: (String) -> Unit,
    onRejectOffer: (String) -> Unit,
    onAcknowledgeError: () -> Unit,
) {
    ScreenScaffold(
        title = "Transfers",
        events = events,
        onAcceptOffer = onAcceptOffer,
        onRejectOffer = onRejectOffer,
        onAcknowledgeError = onAcknowledgeError,
    ) {
        Column(modifier = Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            EngineUnavailableBanner()
            Text(text = "Active", style = MaterialTheme.typography.titleSmall)
            ActiveTransferList(transfers = transfers, onBegin = onBegin, onCancel = onCancel)

            val terminal = transfers.filterNot { it.status.name in NON_TERMINAL_STATUSES }
            if (terminal.isNotEmpty()) {
                Text(text = "Recent", style = MaterialTheme.typography.titleSmall)
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    terminal.forEach { snapshot ->
                        TerminalTransferRow(snapshot = snapshot)
                    }
                }
            }
        }
    }
}

private val NON_TERMINAL_STATUSES = setOf(
    "QUEUED", "CONNECTING", "NEGOTIATING", "WAITING_FOR_ACCEPT", "ACTIVE",
)

@Composable
private fun TerminalTransferRow(snapshot: TransferProgress) {
    androidx.compose.material3.Card(modifier = Modifier.fillMaxWidth()) {
        androidx.compose.foundation.layout.Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(text = snapshot.displayName, style = MaterialTheme.typography.titleSmall, maxLines = 1)
            Text(
                text = "${snapshot.status.name} · ${snapshot.failure.name}",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            snapshot.detail?.let { Text(text = it, style = MaterialTheme.typography.bodySmall) }
        }
    }
}
