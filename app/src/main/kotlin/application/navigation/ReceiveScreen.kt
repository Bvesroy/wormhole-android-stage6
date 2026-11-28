@file:Suppress("unused")

package io.wormhole.android.application.navigation

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.wormhole.android.application.dependency.ReceiveRequest
import com.wormhole.android.application.dependency.TransferCoordinator
import com.wormhole.android.application.dependency.TransferProgress

/**
 * Receive screen: prepares a receive request via the coordinator and shows the
 * active receive list plus incoming offers (rendered by [ScreenScaffold]).
 *
 * BOUNDARY: the destination label is opaque; this screen never constructs a
 * filesystem path or touches ContentResolver (CONTRACTS §4). Stage 4/5 engines are
 * absent, so the coordinator will report BLOCKED_ENGINE_UNAVAILABLE — no success
 * is simulated.
 */
@Composable
fun ReceiveScreen(
    coordinator: TransferCoordinator,
    transfers: List<TransferProgress>,
    events: CoordinatorEventState,
    onBegin: (String) -> Unit,
    onCancel: (String) -> Unit,
    onAcceptOffer: (String) -> Unit,
    onRejectOffer: (String) -> Unit,
    onAcknowledgeError: () -> Unit,
) {
    var destinationLabel by remember { mutableStateOf("") }
    ScreenScaffold(
        title = "Receive",
        events = events,
        onAcceptOffer = onAcceptOffer,
        onRejectOffer = onRejectOffer,
        onAcknowledgeError = onAcknowledgeError,
    ) {
        Column(modifier = Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            EngineUnavailableBanner()
            OutlinedTextField(
                value = destinationLabel,
                onValueChange = { destinationLabel = it.take(120) },
                label = { Text("Destination label (optional)") },
                supportingText = { Text("An opaque label only — no file paths or secrets.") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            Button(
                onClick = {
                    val id = coordinator.createReceive(
                        ReceiveRequest(
                            displayName = "Incoming transfer",
                            destinationLabel = destinationLabel.ifBlank { null },
                        ),
                    )
                    coordinator.begin(id)
                },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("Prepare receive")
            }
            Text(
                text = "Incoming offers appear above with Accept and Reject actions.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(text = "Active receives", style = MaterialTheme.typography.titleSmall)
            ActiveTransferList(
                transfers = transfers.filter { it.direction.name == "RECEIVE" },
                onBegin = onBegin,
                onCancel = onCancel,
            )
        }
    }
}
