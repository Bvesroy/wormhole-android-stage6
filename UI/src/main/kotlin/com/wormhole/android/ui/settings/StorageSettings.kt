@file:Suppress("unused")

package com.wormhole.android.ui.settings
import androidx.compose.ui.semantics.LiveRegionMode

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
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.tooling.preview.Preview
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.wormhole.android.ui.theme.WormholeIcons
import com.wormhole.android.ui.theme.WormholeTheme
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/*
 * =============================================================================
 * VIEWMODEL CONTRACT FOR G5 (SettingsViewModel) — consumed, not owned here
 * =============================================================================
 *
 * G5 owns `ui/.../settings/SettingsViewModel.kt`, `SettingsUiState.kt` and
 * `SettingsMaintenance.kt`. This file is a STATELESS composable: it observes real
 * state and reports the single maintenance intent via [onCleanupTemp]. It performs
 * NO file I/O: no File, ContentResolver, path, URI, Environment or StatFs access
 * exists here (UI/STAGE7_CONTRACT.md §0.1/§0.4; API_SURFACE.md §0).
 *
 *   class SettingsViewModel(repo: SettingsRepository, maintenance: SettingsMaintenance?) {
 *       val uiState: StateFlow<SettingsUiState>        // see SettingsUiState.kt
 *       fun cleanupTemp()                              // -> SettingsMaintenance.cleanupTemp()
 *   }
 *
 * Source of each rendered value (all safe / secret-free):
 *   - SAF access info: STATIC explanation only (no live URI/grant introspection in UI).
 *     Persisted URI grants are owned by platform/storage (SAF adapter); the UI never
 *     resolves, opens or displays a content:// URI or filesystem path.
 *   - Download destination: `uiState.settings.defaultDestinationLabel` — an OPAQUE
 *     display label validated by the repository (never a path/URI/credential). If
 *     null, render the honest "Not set" state; no fake default is invented.
 *   - Available storage: [StorageCapacity] supplied by the HOST from the real
 *     platform adapter, or `null` when permission/APIs do not allow a reading. The
 *     ViewModel derives it behind the boundary (e.g. a platform/storage capacity
 *     capability) and maps bytes to a formatted, secret-free label. When null, the
 *     UI says "Not available here" instead of guessing a number. This composable
 *     never calls StatFs or any storage API itself.
 *   - Temp cleanup: [onCleanupTemp] -> `viewModel.cleanupTemp()` ->
 *     `SettingsMaintenance.cleanupTemp()`, which removes ONLY app-owned temp/cache
 *     artifacts, never user files and never history rows. Honest result via
 *     `uiState.lastAction` / one-shot `SettingsEffect.Message`.
 *
 * The engine-unavailable banner is informational (API_SURFACE.md §4.12); nothing
 * on this screen can enable the absent Stage 4/5 engines.
 */

/** Opaque, secret-free storage capacity label supplied by the host ViewModel. */
data class StorageCapacity(
    /** e.g. "1.2 GB free of 64 GB" — a formatted display string, never a path. */
    val summary: String,
    /** Fraction in [0f,1f] used only for a truthful free-space bar; may be null. */
    val usedFraction: Float? = null,
)

/**
 * Storage settings section.
 *
 * Explains SAF access in plain language, shows the persisted download destination
 * as an opaque label, shows available storage only when the host actually measured
 * it, and exposes a real "remove temporary files" action. No permission controls
 * are exposed (CONTRACTS.md §9 / UI contract §0.6), no file I/O happens here, and
 * no number is fabricated.
 *
 * @param state the real settings state from `SettingsViewModel.uiState`.
 * @param capacity measured free-space info from the host, or `null` when unavailable.
 * @param onCleanupTemp wired to `SettingsViewModel.cleanupTemp()`.
 */
@Composable
fun StorageSettings(
    state: StateFlow<SettingsUiState>,
    capacity: StorageCapacity? = null,
    onCleanupTemp: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val uiState by state.collectAsStateWithLifecycle()

    val colors = WormholeTheme.colorScheme
    val type = WormholeTheme.typography
    val space = WormholeTheme.spacing
    val shapes = WormholeTheme.shapes
    val elevation = WormholeTheme.elevation

    BoxWithConstraints(modifier = modifier.fillMaxWidth()) {
        val isWide = maxWidth > space.xxl * 8
        val contentWidth = if (isWide) space.xxl * 12 else space.xxl * 8

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = space.lg, vertical = space.xl),
            verticalArrangement = Arrangement.spacedBy(space.md),
            horizontalAlignment = Alignment.Start,
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .semantics { heading() },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(space.sm),
            ) {
                Icon(
                    imageVector = WormholeIcons.Folder,
                    contentDescription = null, // decorative; the heading carries meaning
                    tint = colors.onSurface,
                    modifier = Modifier.size(space.lg),
                )
                Text(text = "Storage", style = type.headlineMedium, color = colors.onSurface)
            }
            Text(
                text = "How Wormhole accesses files on this device.",
                style = type.bodyMedium,
                color = colors.onSurfaceVariant,
                modifier = Modifier.fillMaxWidth(),
            )

            // ---- SAF access info ------------------------------------------------
            Card(
                modifier = Modifier.fillMaxWidth().widthIn(max = contentWidth),
                shape = shapes.medium,
                colors = CardDefaults.cardColors(containerColor = colors.surface),
                elevation = CardDefaults.cardElevation(defaultElevation = elevation.low),
            ) {
                Column(
                    modifier = Modifier.padding(space.lg),
                    verticalArrangement = Arrangement.spacedBy(space.sm),
                ) {
                    SectionHeading(text = "File access", icon = WormholeIcons.Info)
                    Text(
                        text = "Wormhole uses the Android file picker (Storage Access Framework). " +
                            "You choose each file or folder yourself. The app only receives the " +
                            "items you pick — it does not scan your storage or request broad " +
                            "storage permission.",
                        style = type.bodyMedium,
                        color = colors.onSurfaceVariant,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }

            // ---- Download destination (opaque label) --------------------------
            Card(
                modifier = Modifier.fillMaxWidth().widthIn(max = contentWidth),
                shape = shapes.medium,
                colors = CardDefaults.cardColors(containerColor = colors.surface),
                elevation = CardDefaults.cardElevation(defaultElevation = elevation.low),
            ) {
                Column(
                    modifier = Modifier.padding(space.lg),
                    verticalArrangement = Arrangement.spacedBy(space.sm),
                ) {
                    SectionHeading(text = "Download destination", icon = WormholeIcons.Folder)
                    val label = uiState.settings.defaultDestinationLabel
                    Text(
                        text = label ?: "Not set — you choose a location when receiving.",
                        style = type.bodyLarge,
                        color = if (label == null) colors.onSurfaceVariant else colors.onSurface,
                        modifier = Modifier
                            .fillMaxWidth()
                            .semantics {
                                contentDescription = if (label == null) {
                                    "Download destination not set. You choose a location when receiving."
                                } else {
                                    "Download destination: $label"
                                }
                            },
                    )
                    Text(
                        text = "Destinations are shown as labels only; Wormhole never exposes a " +
                            "file path here. You can change the destination in the transfer settings.",
                        style = type.bodySmall,
                        color = colors.onSurfaceVariant,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }

            // ---- Available storage (only when measured by the host) -----------
            Card(
                modifier = Modifier.fillMaxWidth().widthIn(max = contentWidth),
                shape = shapes.medium,
                colors = CardDefaults.cardColors(containerColor = colors.surface),
                elevation = CardDefaults.cardElevation(defaultElevation = elevation.low),
            ) {
                Column(
                    modifier = Modifier.padding(space.lg),
                    verticalArrangement = Arrangement.spacedBy(space.sm),
                ) {
                    SectionHeading(text = "Available storage", icon = WormholeIcons.Save)
                    if (capacity == null) {
                        Text(
                            text = "Not available here — this device does not provide a free-space reading to the app.",
                            style = type.bodyMedium,
                            color = colors.onSurfaceVariant,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    } else {
                        Text(
                            text = capacity.summary,
                            style = type.bodyLarge,
                            color = colors.onSurface,
                            modifier = Modifier
                                .fillMaxWidth()
                                .semantics { contentDescription = "Available storage: ${capacity.summary}" },
                        )
                        val fraction = capacity.usedFraction
                        if (fraction != null) {
                            androidx.compose.material3.LinearProgressIndicator(
                                progress = { fraction.coerceIn(0f, 1f) },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .semantics { contentDescription = "Storage used: ${(fraction * 100).toInt()} percent" },
                            )
                        }
                    }
                }
            }

            // ---- Temporary-file cleanup (real ViewModel action) ---------------
            Card(
                modifier = Modifier.fillMaxWidth().widthIn(max = contentWidth),
                shape = shapes.medium,
                colors = CardDefaults.cardColors(containerColor = colors.surface),
                elevation = CardDefaults.cardElevation(defaultElevation = elevation.low),
            ) {
                Column(
                    modifier = Modifier.padding(space.lg),
                    verticalArrangement = Arrangement.spacedBy(space.sm),
                ) {
                    SectionHeading(text = "Temporary files", icon = WormholeIcons.Delete)
                    Text(
                        text = "Remove files Wormhole created only to do its work. Your received " +
                            "files and transfer history are not touched.",
                        style = type.bodyMedium,
                        color = colors.onSurfaceVariant,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Button(
                        onClick = onCleanupTemp,
                        modifier = Modifier
                            .heightIn(min = space.xxl)
                            .semantics { role = Role.Button }
                            .semantics { contentDescription = "Remove temporary files created by Wormhole" },
                        shape = shapes.pill,
                        colors = ButtonDefaults.filledTonalButtonColors(),
                    ) {
                        Icon(
                            imageVector = WormholeIcons.Delete,
                            contentDescription = null, // decorative; the button label carries meaning
                            modifier = Modifier.size(space.md),
                        )
                        Text("Remove temporary files", style = type.labelLarge)
                    }
                }
            }

            if (uiState.lastAction != null) {
                Text(
                    text = when (uiState.lastAction) {
                        SettingsActionOutcome.SUCCESS -> "Temporary files removed. Your files were not touched."
                        SettingsActionOutcome.FAILED -> "The cleanup could not be completed. Please try again."
                        SettingsActionOutcome.UNAVAILABLE ->
                            "Cleanup is not available in this build (no real implementation wired)."
                        null -> ""
                    },
                    style = type.bodySmall,
                    color = if (uiState.lastAction == SettingsActionOutcome.SUCCESS) colors.onSurfaceVariant else colors.error,
                    modifier = Modifier
                        .fillMaxWidth()
                        ,
                )
            }
        }
    }
}

/** Card section title with a decorative leading icon; the visible text carries meaning. */
@Composable
private fun SectionHeading(
    text: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    modifier: Modifier = Modifier,
) {
    val space = WormholeTheme.spacing
    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(space.sm),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null, // decorative; the heading text carries meaning
            tint = WormholeTheme.extendedColors.accent,
            modifier = Modifier.size(space.md),
        )
        Text(
            text = text,
            style = WormholeTheme.typography.titleMedium,
            color = WormholeTheme.colorScheme.onSurface,
            modifier = Modifier.semantics { heading() },
        )
    }
}

/** Preview-only fake state. Never used in production flows. */
@Preview(showBackground = true)
@Composable
private fun StorageSettingsPreview() {
    val flow = MutableStateFlow(SettingsUiState())
    WormholeTheme(darkTheme = false) {
        Surface(color = WormholeTheme.colorScheme.background) {
            StorageSettings(
                state = flow,
                capacity = StorageCapacity(summary = "12.4 GB free of 64 GB", usedFraction = 0.8f),
                onCleanupTemp = {},
            )
        }
    }
}

/** Preview-only dark variant with no capacity reading. */
@Preview(showBackground = true)
@Composable
private fun StorageSettingsDarkPreview() {
    val flow = MutableStateFlow(
        SettingsUiState(settings = com.wormhole.android.ui.model.UiSettings(defaultDestinationLabel = "Downloads / Wormhole")),
    )
    WormholeTheme(darkTheme = true) {
        Surface(color = WormholeTheme.colorScheme.background) {
            StorageSettings(state = flow, capacity = null, onCleanupTemp = {})
        }
    }
}
