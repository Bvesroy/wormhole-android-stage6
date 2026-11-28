package com.wormhole.android.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.wormhole.android.ui.model.UiAppState
import com.wormhole.android.ui.model.UiFailure
import com.wormhole.android.ui.model.UiMappers
import com.wormhole.android.ui.theme.WormholeIcons
import com.wormhole.android.ui.theme.WormholeTheme
import kotlinx.coroutines.flow.StateFlow

/*
 * =============================================================================
 * VIEWMODEL CONTRACT FOR G5 (SettingsViewModel) — expected shape, not owned here
 * =============================================================================
 *
 * G5 owns `ui/.../settings/SettingsViewModel.kt`. This composable is deliberately
 * stateless: it consumes ONE StateFlow and reports the one user intent (a request
 * to refresh diagnostics) through a callback. G5 wires these to the real injected
 * TransferCoordinator (ANDROID/CONTRACTS.md §2, API_SURFACE.md §2) and to the real
 * SettingsRepository. No mock data is used in production.
 *
 *   class SettingsViewModel(coordinator: TransferCoordinator, settings: SettingsRepository) : ViewModel() {
 *       val networkDiagnosticsState: StateFlow<NetworkDiagnosticsUiState>
 *       fun onRefreshDiagnosticsRequested()   // re-read coordinator state/events; no polling loop
 *   }
 *
 * DATA ORIGIN (hard rule — UI performs NO networking):
 *   - This file does NOT import ConnectivityManager, android.net.*, any sockets,
 *     crypto, the core, platform, or data packages, or Room. There is no polling, no
 *     timer, no delay loop, no network probe. All values arrive already computed.
 *   - G5 derives the state ONLY from real coordinator surfaces:
 *       * appState  <- PlatformEvent.StateChanged / observed AppState
 *                      (UiMappers.appState(...); API_SURFACE.md §1.5/§1.6)
 *       * mailbox   <- real mailbox/session connection state surfaced by the
 *                      coordinator (CONNECTING / AWAITING_ACCEPT / active session
 *                      vs no session). Never guessed from a timer.
 *       * transit   <- real transit/relay state surfaced by the coordinator
 *                      (per-transfer TransferStatus + transport label when the
 *                      coordinator actually publishes one).
 *       * transport <- the COARSE, secret-free transport label ONLY when the
 *                      coordinator/state carries one (Wi-Fi / Cellular /
 *                      Ethernet / Other). Null means "not available" — this UI
 *                      must never invent one. No SSID/BSSID/IP/DNS/MAC/network id.
 *       * engineAvailable <- false while Stage 4/5 engines are absent
 *                      (BLOCKED_ENGINE_UNAVAILABLE / ENGINE_UNAVAILABLE).
 *       * failure   <- UiFailure via UiMappers.failure(...) only.
 *   - DEGRADED (AppState.DEGRADED) is surfaced by the platform networking layer
 *     (ANDROID/NETWORK_MONITORING.md §1.4) via coordinator state/events; this UI
 *     simply renders it. Engine absence takes precedence over a "network looks
 *     fine" signal: regardless of transport, transfers stay blocked until the
 *     platform engines land.
 *
 * STAGE 6/7 HONESTY: with Stage 4 transit and Stage 5 transfer engines absent,
 * expect DEGRADED plus ENGINE_UNAVAILABLE. This screen never reports a connected
 * mailbox, active transit, bytes, speed or ETA that the coordinator did not
 * publish. Unknown values render as "Not available" / "Unknown", never as a
 * fabricated healthy state. Settings cannot enable the engine; troubleshooting
 * text is guidance only (API_SURFACE.md §4.12).
 */

/** Coarse, secret-free connection level for one subsystem. Never holds addresses. */
enum class DiagnosticConnectionLevel {
    /** The coordinator reports a live, working connection. */
    CONNECTED,
    /** The coordinator reports it is attempting to connect / re-attach. */
    CONNECTING,
    /** No connection right now, or the coordinator reported it lost/degraded. */
    DISCONNECTED,
    /** No real information is available. Never imply healthy here. */
    UNKNOWN,
}

/**
 * Snapshot consumed by [NetworkDiagnosticsScreen]. Produced by G5 from real
 * coordinator state/events — no field is filled by this module.
 */
data class NetworkDiagnosticsUiState(
    val appState: UiAppState = UiAppState.IDLE,
    val mailbox: DiagnosticConnectionLevel = DiagnosticConnectionLevel.UNKNOWN,
    val transit: DiagnosticConnectionLevel = DiagnosticConnectionLevel.UNKNOWN,
    /**
     * Coarse transport label (e.g. "Wi-Fi", "Cellular", "Ethernet", "Other") ONLY
     * when the coordinator publishes one. Null -> render "Not available".
     * Must never contain SSID/BSSID/IP/DNS/MAC/network id or routing details.
     */
    val transportLabel: String? = null,
    val failure: UiFailure = UiFailure.NONE,
    val engineAvailable: Boolean = true,
)

/** Truthful, secret-free label for a subsystem's connection level. */
private fun DiagnosticConnectionLevel.label(): String = when (this) {
    DiagnosticConnectionLevel.CONNECTED -> "Connected"
    DiagnosticConnectionLevel.CONNECTING -> "Connecting…"
    DiagnosticConnectionLevel.DISCONNECTED -> "Disconnected"
    DiagnosticConnectionLevel.UNKNOWN -> "Not available"
}

/** Brief, honest status line for the global app state (API_SURFACE.md §1.5). */
private fun UiAppState.statusLabel(): String = when (this) {
    UiAppState.IDLE -> "Idle — no active transfer"
    UiAppState.CONNECTING -> "Connecting"
    UiAppState.AWAITING_ACCEPT -> "Waiting for the peer to accept"
    UiAppState.TRANSFERRING -> "Transfer in progress"
    UiAppState.RECOVERING -> "Reconnecting after an interruption"
    UiAppState.DEGRADED -> "Connection degraded"
}

/**
 * Network diagnostics settings section.
 *
 * Shows real mailbox / transit / transport information supplied by
 * [SettingsViewModel] (G5) plus honest, non-secret troubleshooting guidance.
 * Performs no I/O, no polling, no permission request and no engine toggling.
 * Fully token-driven, responsive, and screen-reader labelled.
 */
@Composable
fun NetworkDiagnosticsScreen(
    state: StateFlow<NetworkDiagnosticsUiState>,
    onRefresh: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val uiState by state.collectAsStateWithLifecycle()
    val colors = WormholeTheme.colorScheme
    val type = WormholeTheme.typography
    val space = WormholeTheme.spacing
    val shapes = WormholeTheme.shapes
    val elevation = WormholeTheme.elevation

    BoxWithConstraints(modifier = modifier.fillMaxWidth()) {
        // Token-derived threshold only (no hardcoded dp). Wider screens use a
        // two-column status grid; compact screens stack one row per subsystem.
        val isWide = maxWidth > space.xxl * 8
        val contentWidth = if (isWide) space.xxl * 12 else space.xxl * 8

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = space.lg, vertical = space.xl),
            verticalArrangement = Arrangement.spacedBy(space.md),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .semantics { heading() },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(space.sm),
            ) {
                Icon(
                    imageVector = WormholeIcons.Refresh,
                    contentDescription = null, // decorative; the heading carries meaning
                    tint = WormholeTheme.extendedColors.accent,
                    modifier = Modifier.size(space.lg),
                )
                Text(text = "Network diagnostics", style = type.headlineMedium, color = colors.onSurface)
            }
            Text(
                text = "Connection information reported by the app. No address or network details are shown.",
                style = type.bodyMedium,
                color = colors.onSurfaceVariant,
                modifier = Modifier.fillMaxWidth(),
            )

            // Honest app-state banner. DEGRADED is never rendered as healthy.
            val degraded = uiState.appState == UiAppState.DEGRADED
            val bannerColor = if (degraded) colors.errorContainer else colors.surfaceVariant
            val bannerTextColor = if (degraded) colors.onErrorContainer else colors.onSurfaceVariant
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = contentWidth)
                    .semantics(mergeDescendants = true) {
                        contentDescription = "Overall connection status: ${uiState.appState.statusLabel()}"
                    },
                shape = shapes.medium,
                colors = CardDefaults.cardColors(containerColor = bannerColor),
                elevation = CardDefaults.cardElevation(defaultElevation = elevation.low),
            ) {
                Column(
                    modifier = Modifier.padding(space.md),
                    verticalArrangement = Arrangement.spacedBy(space.xs),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(space.sm),
                    ) {
                        Icon(
                            imageVector = if (degraded) WormholeIcons.Error else WormholeIcons.Info,
                            contentDescription = null, // decorative; the status text carries meaning
                            tint = bannerTextColor,
                            modifier = Modifier.size(space.md),
                        )
                        Text(
                            text = uiState.appState.statusLabel(),
                            style = type.titleMedium,
                            color = bannerTextColor,
                        )
                    }
                    if (degraded) {
                        Text(
                            text = "Transfers may pause until the connection recovers. Existing sessions are kept; no new session is created automatically.",
                            style = type.bodySmall,
                            color = bannerTextColor,
                        )
                    }
                }
            }

            // Engine banner: settings cannot enable the engine. Always honest.
            if (!uiState.engineAvailable) {
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .widthIn(max = contentWidth)
                        .semantics(mergeDescendants = true) {
                            contentDescription = UiMappers.failureGuidance(UiFailure.ENGINE_UNAVAILABLE)
                        },
                    shape = shapes.medium,
                    colors = CardDefaults.cardColors(containerColor = colors.errorContainer),
                    elevation = CardDefaults.cardElevation(defaultElevation = elevation.low),
                ) {
                    Column(
                        modifier = Modifier.padding(space.md),
                        verticalArrangement = Arrangement.spacedBy(space.xs),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(space.sm),
                        ) {
                            Icon(
                                imageVector = WormholeIcons.Error,
                                contentDescription = null, // decorative; the banner text carries meaning
                                tint = colors.onErrorContainer,
                                modifier = Modifier.size(space.md),
                            )
                            Text(
                                text = "Transfers unavailable",
                                style = type.titleMedium,
                                color = colors.onErrorContainer,
                            )
                        }
                        Text(
                            text = UiMappers.failureGuidance(UiFailure.ENGINE_UNAVAILABLE),
                            style = type.bodySmall,
                            color = colors.onErrorContainer,
                        )
                    }
                }
            }

            val rows: @Composable () -> Unit = {
                DiagnosticRow(
                    label = "Mailbox connection",
                    value = uiState.mailbox.label(),
                    icon = WormholeIcons.Link,
                )
                DiagnosticRow(
                    label = "Transit connection",
                    value = uiState.transit.label(),
                    icon = WormholeIcons.Transfers,
                )
                DiagnosticRow(
                    label = "Current transport",
                    value = uiState.transportLabel ?: "Not available",
                    icon = WormholeIcons.Info,
                )
            }

            if (isWide) {
                Row(
                    modifier = Modifier.fillMaxWidth().widthIn(max = contentWidth),
                    horizontalArrangement = Arrangement.spacedBy(space.sm),
                    verticalAlignment = Alignment.Top,
                    content = { rows() },
                )
            } else {
                Column(
                    modifier = Modifier.fillMaxWidth().widthIn(max = contentWidth),
                    verticalArrangement = Arrangement.spacedBy(space.sm),
                    content = { rows() },
                )
            }

            if (uiState.failure != UiFailure.NONE) {
                val guidance = UiMappers.failureGuidance(uiState.failure)
                Text(
                    text = guidance,
                    style = type.bodyMedium,
                    color = colors.error,
                    modifier = Modifier
                        .fillMaxWidth()
                        .widthIn(max = contentWidth)
                        ,
                )
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = contentWidth)
                    .semantics { heading() },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(space.sm),
            ) {
                Icon(
                    imageVector = WormholeIcons.Info,
                    contentDescription = null, // decorative; the heading carries meaning
                    tint = WormholeTheme.extendedColors.accent,
                    modifier = Modifier.size(space.md),
                )
                Text(text = "Troubleshooting", style = type.titleMedium, color = colors.onSurface)
            }
            Text(
                text = troubleshootingText(uiState),
                style = type.bodyMedium,
                color = colors.onSurfaceVariant,
                modifier = Modifier.fillMaxWidth().widthIn(max = contentWidth),
            )

            // Manual re-read only: the ViewModel re-observes coordinator state;
            // this composable never starts a polling loop or network probe.
            TextButton(
                onClick = onRefresh,
                modifier = Modifier
                    .heightIn(min = space.xxl)
                    .semantics { contentDescription = "Refresh connection information" },
                shape = shapes.small,
            ) {
                Icon(
                    imageVector = WormholeIcons.Refresh,
                    contentDescription = null, // decorative; the button label carries meaning
                    modifier = Modifier.size(space.md),
                )
                Text("Refresh")
            }
        }
    }
}

/** One labelled, screen-reader-friendly status row; no fabricated values. */
@Composable
private fun DiagnosticRow(
    label: String,
    value: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector = WormholeIcons.Info,
    modifier: Modifier = Modifier,
) {
    val colors = WormholeTheme.colorScheme
    val type = WormholeTheme.typography
    val space = WormholeTheme.spacing
    val shapes = WormholeTheme.shapes
    val elevation = WormholeTheme.elevation
    Card(
        modifier = modifier
            .heightIn(min = space.xxl)
            .semantics(mergeDescendants = true) { contentDescription = "$label: $value" },
        shape = shapes.small,
        colors = CardDefaults.cardColors(containerColor = colors.surfaceVariant),
        elevation = CardDefaults.cardElevation(defaultElevation = elevation.none),
    ) {
        Column(
            modifier = Modifier.padding(space.md),
            verticalArrangement = Arrangement.spacedBy(space.xs),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(space.xs),
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null, // decorative; the label carries meaning
                    tint = colors.onSurfaceVariant,
                    modifier = Modifier.size(space.md),
                )
                Text(text = label, style = type.labelMedium, color = colors.onSurfaceVariant)
            }
            Text(text = value, style = type.titleSmall, color = colors.onSurface)
        }
    }
}

/** Fixed, secret-free guidance derived only from the state — never from network internals. */
private fun troubleshootingText(state: NetworkDiagnosticsUiState): String = buildList {
    if (!state.engineAvailable) {
        add("Transfers are disabled in this build because the transfer engine is not available. Updating the app may restore this feature; settings cannot turn it on.")
    }
    when {
        state.appState == UiAppState.DEGRADED ->
            add("The app reports a degraded connection. Check that your device has internet access, then wait for the connection to recover. Active sessions are not replaced automatically.")
        state.failure == UiFailure.NETWORK ->
            add("A network problem was reported. Move to a stable connection and try the transfer again.")
        else -> Unit
    }
    if (state.transportLabel == null) {
        add("No transport information is available right now. This is normal when no transfer is active.")
    }
    if (isEmpty()) {
        add("No issues reported. Start a transfer to see live connection details here.")
    }
}.joinToString(separator = " ")

/** Preview-only fake state. Never used in production flows. */
@androidx.compose.ui.tooling.preview.Preview(showBackground = true)
@Composable
private fun NetworkDiagnosticsScreenPreview() {
    val flow = kotlinx.coroutines.flow.MutableStateFlow(
        NetworkDiagnosticsUiState(
            appState = UiAppState.DEGRADED,
            mailbox = DiagnosticConnectionLevel.UNKNOWN,
            transit = DiagnosticConnectionLevel.UNKNOWN,
            transportLabel = null,
            failure = UiFailure.ENGINE_UNAVAILABLE,
            engineAvailable = false,
        ),
    )
    WormholeTheme {
        NetworkDiagnosticsScreen(state = flow, onRefresh = {})
    }
}
