@file:Suppress("unused")

package io.wormhole.android.application.navigation

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/**
 * Settings screen (API_SURFACE §4.12).
 *
 * Toggles are **local UI preferences only** (`rememberSaveable`): they never
 * control transport, permissions, or engine internals. The engine banner is
 * informational and cannot enable the missing engines — that is platform work.
 * No forbidden permission is requested or exposed.
 */
@Composable
fun SettingsScreen(
    events: CoordinatorEventState,
    onAcceptOffer: (String) -> Unit,
    onRejectOffer: (String) -> Unit,
    onAcknowledgeError: () -> Unit,
) {
    var compactRows by rememberSaveable { mutableStateOf(false) }
    var showDiagnostics by rememberSaveable { mutableStateOf(false) }

    ScreenScaffold(
        title = "Settings",
        events = events,
        onAcceptOffer = onAcceptOffer,
        onRejectOffer = onRejectOffer,
        onAcknowledgeError = onAcknowledgeError,
    ) {
        Column(modifier = Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            EngineUnavailableBanner()
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(text = "Display preferences", style = MaterialTheme.typography.titleSmall)
                    PreferenceToggle(
                        label = "Compact transfer rows",
                        description = "Use denser rows in the transfer list.",
                        checked = compactRows,
                        onCheckedChange = { compactRows = it },
                    )
                    PreferenceToggle(
                        label = "Show diagnostics",
                        description = "Show secret-free status details when available.",
                        checked = showDiagnostics,
                        onCheckedChange = { showDiagnostics = it },
                    )
                }
            }
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(text = "Connection status", style = MaterialTheme.typography.titleSmall)
                    Text(text = events.appState.name, style = MaterialTheme.typography.bodyMedium)
                    Text(
                        text = "Allowed permissions: Internet, foreground service, data-sync " +
                            "foreground service, and notifications. No other permission is used.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

@Composable
private fun PreferenceToggle(
    label: String,
    description: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(text = label, style = MaterialTheme.typography.bodyMedium)
            Text(text = description, style = MaterialTheme.typography.bodySmall)
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}
