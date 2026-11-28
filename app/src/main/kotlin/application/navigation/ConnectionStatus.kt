@file:Suppress("unused")

package io.wormhole.android.application.navigation

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.wormhole.android.application.dependency.AppState

/**
 * Connection / engine status banner derived solely from [AppState]
 * (CONTRACTS §1). No network polling or ConnectivityManager here — connectivity
 * is owned by platform/networking and arrives as state (CONTRACTS §8).
 *
 * All labels are static, secret-free strings. Dynamic [AppState] values are
 * mapped to user-facing text without exposing engine internals.
 */
@Composable
fun ConnectionStatusBanner(
    state: AppState,
    modifier: Modifier = Modifier,
) {
    val (label, description) = when (state) {
        AppState.IDLE -> "Ready" to "No transfer in progress"
        AppState.CONNECTING -> "Connecting" to "Establishing a peer session"
        AppState.AWAITING_ACCEPT -> "Waiting for accept" to "Waiting for the peer to accept"
        AppState.TRANSFERRING -> "Transferring" to "A transfer is active"
        AppState.RECOVERING -> "Recovering" to "Reattaching after an interruption"
        AppState.DEGRADED -> "Limited" to "Transfers are blocked or connectivity is unavailable"
    }
    val containerColor = if (state == AppState.DEGRADED) {
        MaterialTheme.colorScheme.errorContainer
    } else {
        MaterialTheme.colorScheme.secondaryContainer
    }
    val contentColor = if (state == AppState.DEGRADED) {
        MaterialTheme.colorScheme.onErrorContainer
    } else {
        MaterialTheme.colorScheme.onSecondaryContainer
    }

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp)
            .semantics { contentDescription = description },
        color = containerColor,
        contentColor = contentColor,
        shape = MaterialTheme.shapes.medium,
        tonalElevation = 1.dp,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(text = "\u25CF", style = MaterialTheme.typography.titleMedium)
            Text(text = label, style = MaterialTheme.typography.labelLarge)
        }
    }
}

/** Static, secret-free engine banner required by CONTRACTS §2 line 61. */
@Composable
fun EngineUnavailableBanner(modifier: Modifier = Modifier) {
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 4.dp),
        color = MaterialTheme.colorScheme.errorContainer,
        contentColor = MaterialTheme.colorScheme.onErrorContainer,
        shape = MaterialTheme.shapes.medium,
    ) {
        Text(
            text = "Transfers are blocked: the transfer engines are not available. " +
                "No file has been moved. This is a platform limitation, not a UI setting.",
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.padding(16.dp),
        )
    }
}
