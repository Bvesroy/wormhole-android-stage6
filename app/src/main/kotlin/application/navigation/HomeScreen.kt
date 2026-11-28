@file:Suppress("unused")

package io.wormhole.android.application.navigation

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.wormhole.android.application.dependency.TransferProgress

/**
 * Home: connection status, quick navigation, and a preview of active transfers.
 * Reads only coordinator state passed in from the host; owns no transport.
 */
@Composable
fun HomeScreen(
    transfers: List<TransferProgress>,
    events: CoordinatorEventState,
    onNavigate: (NavigationRoute) -> Unit,
    onBegin: (String) -> Unit,
    onCancel: (String) -> Unit,
    onAcceptOffer: (String) -> Unit,
    onRejectOffer: (String) -> Unit,
    onAcknowledgeError: () -> Unit,
) {
    ScreenScaffold(
        title = "Wormhole",
        events = events,
        onAcceptOffer = onAcceptOffer,
        onRejectOffer = onRejectOffer,
        onAcknowledgeError = onAcknowledgeError,
    ) {
        Column(modifier = Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                text = "Share files privately. Transfers are currently blocked until the " +
                    "transfer engines are available.",
                style = MaterialTheme.typography.bodyMedium,
            )
            EngineUnavailableBanner()
            RowOfQuickActions(onNavigate = onNavigate)
            Text(text = "Active transfers", style = MaterialTheme.typography.titleSmall)
            ActiveTransferList(
                transfers = transfers,
                onBegin = onBegin,
                onCancel = onCancel,
                limit = 3,
            )
        }
    }
}

@Composable
private fun RowOfQuickActions(onNavigate: (NavigationRoute) -> Unit) {
    Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Button(onClick = { onNavigate(NavigationRoute.Send) }, modifier = Modifier.fillMaxWidth()) {
            Text("Send files")
        }
        OutlinedButton(onClick = { onNavigate(NavigationRoute.Receive) }, modifier = Modifier.fillMaxWidth()) {
            Text("Receive files")
        }
        OutlinedButton(onClick = { onNavigate(NavigationRoute.Transfers) }, modifier = Modifier.fillMaxWidth()) {
            Text("View transfers")
        }
    }
}
