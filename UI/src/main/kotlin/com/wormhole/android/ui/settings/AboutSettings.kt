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
import androidx.compose.material3.TextButton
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
 * `SettingsMaintenance.kt`. This is a STATELESS composable: it observes real app
 * metadata and diagnostics state, and reports two intents via callbacks
 * ([onOpenDocumentation], [onExportDiagnostics]). It performs NO I/O and contains
 * no hardcoded version or protocol claim (UI/STAGE7_CONTRACT.md §0.4/§0.7;
 * API_SURFACE.md §0).
 *
 *   class SettingsViewModel(repo: SettingsRepository, maintenance: SettingsMaintenance?) {
 *       val uiState: StateFlow<SettingsUiState>       // carries `diagnostics`, `lastAction`
 *       fun exportDiagnostics()                       // -> SettingsMaintenance.exportDiagnostics()
 *   }
 *
 * Source of each rendered value (all safe / secret-free):
 *   - App version: [AboutInfo.versionName] supplied by the HOST from the real
 *     `PackageManager.getPackageInfo(...).versionName` at the ViewModel boundary.
 *     The UI never hardcodes a version string. `null` renders "Not available".
 *   - Protocol compatibility: [AboutInfo.protocolCompatibility] is a FIXED,
 *     truthful statement derived from the frozen contract
 *     (ANDROID/CONTRACTS.md §1-§2 / Magic Wormhole protocol), plus the honest
 *     engine-unavailable notice from `uiState.engineUnavailable`, which is derived
 *     from the real wired engine. Never claim a working session that has not happened.
 *   - Open-source licenses: [AboutInfo.licenseSummary] — a fixed, non-fabricated
 *     pointer provided by the host (e.g. from a licenses file / NOTICE).
 *   - Documentation link: [onOpenDocumentation] is a request callback; the host
 *     performs the `Intent.ACTION_VIEW` with a vetted URL. No URL is hardcoded in
 *     this composable and no browser/session data is read here.
 *   - Diagnostics export: [onExportDiagnostics] -> `viewModel.exportDiagnostics()`
 *     -> `SettingsMaintenance.exportDiagnostics()`. The payload is displayed from
 *     `uiState.diagnostics.entries` (label/value display strings only). The
 *     ViewModel/adapter guarantees NO keys, tokens, codes, paths, URIs or file
 *     contents are included; this UI renders entries as-is and never parses them.
 *     When the exporter is not wired, G5 sets `lastAction = UNAVAILABLE` and emits
 *     an honest snackbar — this screen never claims a file was exported.
 */

/**
 * App metadata for the About screen, supplied by the host from real sources
 * (PackageManager for version; fixed project values for protocol/licenses).
 * Every field is a display string only; no secret or path is represented.
 */
data class AboutInfo(
    val versionName: String? = null,
    val protocolCompatibility: String =
        "Compatible with the Magic Wormhole protocol (nameplate + code word exchange). " +
            "Transfers use the compatible transfer engine when it is available.",
    val licenseSummary: String =
        "Wormhole Android is open source. License and third-party notices are included " +
            "in the project documentation.",
)

/**
 * About settings section.
 *
 * Displays the real app version, an honest protocol-compatibility statement,
 * open-source license info, a documentation-link request, and a diagnostics export
 * action whose secret-free result is rendered from real state only.
 *
 * @param state the real settings state from `SettingsViewModel.uiState`.
 * @param info app metadata supplied by the host (never fabricated here).
 * @param onOpenDocumentation wired to the host's vetted documentation link handler.
 * @param onExportDiagnostics wired to `SettingsViewModel.exportDiagnostics()`.
 */
@Composable
fun AboutSettings(
    state: StateFlow<SettingsUiState>,
    info: AboutInfo = AboutInfo(),
    onOpenDocumentation: () -> Unit,
    onExportDiagnostics: () -> Unit,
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
                    imageVector = WormholeIcons.Info,
                    contentDescription = null, // decorative; the heading carries meaning
                    tint = colors.onSurface,
                    modifier = Modifier.size(space.lg),
                )
                Text(text = "About", style = type.headlineMedium, color = colors.onSurface)
            }
            Text(
                text = "Wormhole Android — private, peer-to-peer file transfer.",
                style = type.bodyMedium,
                color = colors.onSurfaceVariant,
                modifier = Modifier.fillMaxWidth(),
            )

            // ---- App version ----------------------------------------------------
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
                    SectionHeading(text = "App version", icon = WormholeIcons.Info)
                    Text(
                        text = info.versionName ?: "Not available",
                        style = type.bodyLarge,
                        color = colors.onSurface,
                        modifier = Modifier
                            .fillMaxWidth()
                            .semantics {
                                contentDescription = "App version: ${info.versionName ?: "not available"}"
                            },
                    )
                }
            }

            // ---- Protocol compatibility (honest, engine-aware) -----------------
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
                    SectionHeading(text = "Protocol compatibility", icon = WormholeIcons.Link)
                    Text(
                        text = info.protocolCompatibility,
                        style = type.bodyMedium,
                        color = colors.onSurfaceVariant,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    if (uiState.showEngineBanner) {
                        Surface(
                            color = WormholeTheme.extendedColors.warningContainer,
                            contentColor = WormholeTheme.extendedColors.onWarning,
                            shape = shapes.small,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(
                                text = SettingsUiState.ENGINE_DETAIL,
                                style = type.bodySmall,
                                modifier = Modifier.padding(space.md).semantics {
                                    contentDescription = "Notice: ${SettingsUiState.ENGINE_DETAIL}"
                                    
                                },
                            )
                        }
                    }
                }
            }

            // ---- Open-source licenses + documentation -------------------------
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
                    SectionHeading(text = "Open source", icon = WormholeIcons.Share)
                    Text(
                        text = info.licenseSummary,
                        style = type.bodyMedium,
                        color = colors.onSurfaceVariant,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    TextButton(
                        onClick = onOpenDocumentation,
                        modifier = Modifier
                            .heightIn(min = space.xxl)
                            .semantics { role = Role.Button }
                            .semantics { contentDescription = "Open the Wormhole documentation" },
                    ) {
                        Icon(
                            imageVector = WormholeIcons.Open,
                            contentDescription = null, // decorative; the button label carries meaning
                            modifier = Modifier.size(space.md),
                        )
                        Text("Documentation", style = type.labelLarge)
                    }
                }
            }

            // ---- Diagnostics export (real ViewModel callback) ------------------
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
                    SectionHeading(text = "Diagnostics", icon = WormholeIcons.Save)
                    Text(
                        text = "Create a secret-free status report to help troubleshoot problems. " +
                            "It contains no keys, transfer codes, file contents or paths.",
                        style = type.bodyMedium,
                        color = colors.onSurfaceVariant,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Button(
                        onClick = onExportDiagnostics,
                        modifier = Modifier
                            .heightIn(min = space.xxl)
                            .semantics { role = Role.Button }
                            .semantics { contentDescription = "Export a secret-free diagnostics report" },
                        shape = shapes.pill,
                        colors = ButtonDefaults.filledTonalButtonColors(),
                    ) {
                        Icon(
                            imageVector = WormholeIcons.Save,
                            contentDescription = null, // decorative; the button label carries meaning
                            modifier = Modifier.size(space.md),
                        )
                        Text("Export diagnostics", style = type.labelLarge)
                    }

                    val diagnostics = uiState.diagnostics
                    if (uiState.hasRealDiagnostics && diagnostics != null) {
                        diagnostics.entries.forEach { entry ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .semantics(mergeDescendants = true) {
                                        contentDescription = "${entry.label}: ${entry.value}"
                                    },
                                horizontalArrangement = Arrangement.spacedBy(space.sm),
                            ) {
                                Text(
                                    text = entry.label,
                                    style = type.bodyMedium,
                                    color = colors.onSurfaceVariant,
                                    modifier = Modifier.weight(1f, fill = true),
                                )
                                Text(
                                    text = entry.value,
                                    style = type.bodyMedium,
                                    color = colors.onSurface,
                                )
                            }
                        }
                    } else if (uiState.lastAction == SettingsActionOutcome.UNAVAILABLE) {
                        Text(
                            text = "Diagnostics export is not available in this build (no real implementation wired).",
                            style = type.bodySmall,
                            color = colors.error,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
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
private fun AboutSettingsPreview() {
    val flow = MutableStateFlow(SettingsUiState())
    WormholeTheme(darkTheme = false) {
        Surface(color = WormholeTheme.colorScheme.background) {
            AboutSettings(
                state = flow,
                info = AboutInfo(versionName = "1.0.0-preview"),
                onOpenDocumentation = {},
                onExportDiagnostics = {},
            )
        }
    }
}

/** Preview-only dark variant. */
@Preview(showBackground = true)
@Composable
private fun AboutSettingsDarkPreview() {
    val flow = MutableStateFlow(SettingsUiState())
    WormholeTheme(darkTheme = true) {
        Surface(color = WormholeTheme.colorScheme.background) {
            AboutSettings(
                state = flow,
                onOpenDocumentation = {},
                onExportDiagnostics = {},
            )
        }
    }
}
