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
import com.wormhole.android.application.dependency.SendRequest
import com.wormhole.android.application.dependency.TransferCoordinator
import com.wormhole.android.application.dependency.TransferProgress

/**
 * Send screen: a safe display-name field, a start action that goes through the
 * coordinator, and the active send list.
 *
 * BOUNDARY: file selection (SAF / share sheet) is owned by Teams C/E. This screen
 * never resolves a URI, opens a stream, or reads a file. It submits an empty
 * selection plus a user-entered safe label; the real coordinator will fail closed
 * with BLOCKED_ENGINE_UNAVAILABLE while Stage 4/5 engines are absent, so no fake
 * success or simulated bytes are ever shown (CONTRACTS §2 line 61).
 */
@Composable
fun SendScreen(
    coordinator: TransferCoordinator,
    transfers: List<TransferProgress>,
    events: CoordinatorEventState,
    onBegin: (String) -> Unit,
    onCancel: (String) -> Unit,
    onAcceptOffer: (String) -> Unit,
    onRejectOffer: (String) -> Unit,
    onAcknowledgeError: () -> Unit,
) {
    var displayName by remember { mutableStateOf("") }
    ScreenScaffold(
        title = "Send",
        events = events,
        onAcceptOffer = onAcceptOffer,
        onRejectOffer = onRejectOffer,
        onAcknowledgeError = onAcknowledgeError,
    ) {
        Column(modifier = Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            EngineUnavailableBanner()
            OutlinedTextField(
                value = displayName,
                onValueChange = { displayName = it.take(120) },
                label = { Text("Safe display label") },
                supportingText = { Text("A label only — no file paths or secrets.") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            Button(
                onClick = {
                    val id = coordinator.createSend(
                        SendRequest(items = emptyList(), displayName = displayName.ifBlank { "Outgoing transfer" }),
                    )
                    coordinator.begin(id)
                },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("Start send")
            }
            Text(
                text = "File selection is handled by the system file picker and share sheet.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(text = "Active sends", style = MaterialTheme.typography.titleSmall)
            ActiveTransferList(
                transfers = transfers.filter { it.direction.name == "SEND" },
                onBegin = onBegin,
                onCancel = onCancel,
            )
        }
    }
}
