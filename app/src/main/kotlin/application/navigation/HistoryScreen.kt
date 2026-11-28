@file:Suppress("unused")

package io.wormhole.android.application.navigation

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.wormhole.android.application.dependency.HistoryQuery
import com.wormhole.android.application.dependency.TransferCoordinator
import com.wormhole.android.application.dependency.TransferRecord

/**
 * History screen: collects `coordinator.history(query)` with
 * [collectAsStateWithLifecycle] (lifecycle-runtime-compose; internally
 * repeatOnLifecycle(STARTED)). No Room/DAO import and no direct DB access.
 *
 * CONTRACTS §2 line 52 / §7: `deleteHistory(id)` removes only the history row and
 * never touches user files, so the confirmation copy says exactly that.
 */
@Composable
fun HistoryScreen(
    coordinator: TransferCoordinator,
    events: CoordinatorEventState,
    onAcceptOffer: (String) -> Unit,
    onRejectOffer: (String) -> Unit,
    onAcknowledgeError: () -> Unit,
) {
    // Memoize the query so recomposition does not create a new Flow each frame.
    val historyFlow = remember(coordinator) { coordinator.history(HistoryQuery(limit = 100)) }
    val records by historyFlow.collectAsStateWithLifecycle(initialValue = emptyList())
    var pendingDelete by remember { mutableStateOf<TransferRecord?>(null) }

    ScreenScaffold(
        title = "History",
        events = events,
        onAcceptOffer = onAcceptOffer,
        onRejectOffer = onRejectOffer,
        onAcknowledgeError = onAcknowledgeError,
    ) {
        Column(modifier = Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (records.isEmpty()) {
                Text(text = "No history yet.", style = MaterialTheme.typography.bodyMedium)
            } else {
                records.forEach { record ->
                    HistoryRow(record = record, onDelete = { pendingDelete = record })
                }
            }
        }
    }

    pendingDelete?.let { record ->
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            title = { Text("Delete history entry?") },
            text = {
                Text(
                    "Only the history record for \"${record.displayName}\" is removed. " +
                        "Your files are not touched.",
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    coordinator.deleteHistory(record.id)
                    pendingDelete = null
                }) { Text("Delete record") }
            },
            dismissButton = {
                TextButton(onClick = { pendingDelete = null }) { Text("Keep") }
            },
        )
    }
}

@Composable
private fun HistoryRow(record: TransferRecord, onDelete: () -> Unit) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                text = record.displayName,
                style = MaterialTheme.typography.titleSmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = "${record.direction.name} · ${record.status.name} · ${record.failureCategory.name}",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = "Started: ${record.startedAt} · Finished: ${record.completedAt ?: "—"}",
                style = MaterialTheme.typography.bodySmall,
            )
            record.verification?.let { Text(text = "Verification: $it", style = MaterialTheme.typography.bodySmall) }
            Row(modifier = Modifier.fillMaxWidth()) {
                OutlinedButton(onClick = onDelete) { Text("Delete record") }
            }
        }
    }
}
