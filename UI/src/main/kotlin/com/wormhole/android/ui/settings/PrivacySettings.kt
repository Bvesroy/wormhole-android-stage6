@file:Suppress("unused")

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
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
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
 * G5 owns `ui/.../settings/SettingsViewModel.kt` and `SettingsUiState.kt`. This is a
 * STATELESS composable: it observes real permission/history facts and reports the
 * single destructive intent via [onClearHistoryConfirmed]. No permission is
 * requested, no file is deleted, and no platform API is called here
 * (UI/STAGE7_CONTRACT.md §0.6/§0.4; API_SURFACE.md §0/§4.12).
 *
 *   class SettingsViewModel(repo: SettingsRepository, maintenance: SettingsMaintenance?) {
 *       val uiState: StateFlow<SettingsUiState>
 *       fun refreshStatus()                       // re-read POST_NOTIFICATIONS + allowed perms
 *       fun clearHistory()                        // -> SettingsMaintenance.clearHistory()
 *   }
 *
 * Source of each rendered value (all safe / secret-free):
 *   - Permission overview: `uiState.permissions` (Map<SettingsPermission, PermissionState>)
 *     and `uiState.notificationStatus`. The map is filtered by G5 to
 *     SettingsPermission.ALLOWED = {INTERNET, FOREGROUND_SERVICE,
 *     FOREGROUND_SERVICE_DATA_SYNC, POST_NOTIFICATIONS} (CONTRACTS.md §9). This
 *     composable ALSO renders only SettingsPermission.ALLOWED, defensively, so a
 *     faulty adapter can never surface a forbidden permission here. GRANTED /
 *     DENIED / UNKNOWN are rendered with text + icon semantics, never color alone.
 *     No "request permission" control exists — these are informational only.
 *   - Sensitive-info handling: STATIC, truthful explanation of what Wormhole does
 *     and does not collect. No analytics payload, key, code, path or URI is shown.
 *   - Clear history: an EXPLICIT confirmation dialog distinguishes removing the
 *     local history RECORDS from deleting user files. Confirmation calls
 *     `viewModel.clearHistory()` -> `SettingsMaintenance.clearHistory()` ->
 *     coordinator.deleteHistory(id) for each record (API_SURFACE.md §2.3). Result
 *     is observed via `uiState.lastAction` / one-shot `SettingsEffect.Message`.
 *     User files are NEVER deleted by this action.
 */

/** Truthful, non-interactive label for one tri-state permission result. */
private fun PermissionState.label(): String = when (this) {
    PermissionState.GRANTED -> "Granted"
    PermissionState.DENIED -> "Not granted"
    PermissionState.UNKNOWN -> "Unknown"
}

/** Secret-free explanation of one allowed permission's role. */
private fun SettingsPermission.purpose(): String = when (this) {
    SettingsPermission.INTERNET -> "Lets Wormhole reach the relay and the peer."
    SettingsPermission.FOREGROUND_SERVICE -> "Keeps an active transfer running while the app is in the background."
    SettingsPermission.FOREGROUND_SERVICE_DATA_SYNC -> "Allows that background service to move transfer data."
    SettingsPermission.POST_NOTIFICATIONS -> "Shows transfer progress, incoming offers and alerts."
}

/**
 * Privacy settings section.
 *
 * Shows an informational overview of ONLY the four permissions the app is allowed
 * to use, explains how sensitive information is handled, and offers a destructive
 * "clear history" action guarded by an explicit confirmation that makes the
 * history-vs-user-files distinction unmistakable. No permission control is
 * exposed or requested here.
 *
 * @param state the real settings state from `SettingsViewModel.uiState`.
 * @param onClearHistoryConfirmed wired to `SettingsViewModel.clearHistory()`.
 */
@Composable
fun PrivacySettings(
    state: StateFlow<SettingsUiState>,
    onClearHistoryConfirmed: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val uiState by state.collectAsStateWithLifecycle()
    var showClearHistoryConfirmation by remember { mutableStateOf(false) }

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
                    imageVector = WormholeIcons.View,
                    contentDescription = null, // decorative; the heading carries meaning
                    tint = colors.onSurface,
                    modifier = Modifier.size(space.lg),
                )
                Text(text = "Privacy", style = type.headlineMedium, color = colors.onSurface)
            }
            Text(
                text = "What Wormhole can access, and what stays on this device.",
                style = type.bodyMedium,
                color = colors.onSurfaceVariant,
                modifier = Modifier.fillMaxWidth(),
            )

            // ---- Permission overview (ALLOWED only, informational) -------------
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
                    SectionHeading(text = "Permissions", icon = WormholeIcons.Info)
                    Text(
                        text = "Wormhole uses only these permissions. This screen is informational; " +
                            "permission changes are made in Android system settings.",
                        style = type.bodySmall,
                        color = colors.onSurfaceVariant,
                        modifier = Modifier.fillMaxWidth(),
                    )

                    // Defensive allow-list: render exactly the four contract-permitted
                    // permissions in a stable order, even if the state map has extra keys.
                    SettingsPermission.ALLOWED.forEach { permission ->
                        val value = uiState.permissions[permission] ?: PermissionState.UNKNOWN
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = space.xxl)
                                .semantics(mergeDescendants = true) {
                                    contentDescription = "${permission.name.replace('_', ' ').lowercase()}: ${value.label()}. ${permission.purpose()}"
                                },
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(space.sm),
                        ) {
                            Icon(
                                imageVector = value.icon(),
                                contentDescription = null, // decorative; text label + status carry meaning
                                tint = when (value) {
                                    PermissionState.GRANTED -> WormholeTheme.extendedColors.success
                                    PermissionState.DENIED -> colors.error
                                    PermissionState.UNKNOWN -> colors.onSurfaceVariant
                                },
                                modifier = Modifier.size(space.md),
                            )
                            Text(
                                text = permission.name.replace('_', ' ').lowercase()
                                    .replaceFirstChar { it.uppercase() },
                                style = type.bodyLarge,
                                color = colors.onSurface,
                                modifier = Modifier.weight(1f, fill = true),
                            )
                            Text(
                                text = value.label(),
                                style = type.labelMedium,
                                color = when (value) {
                                    PermissionState.GRANTED -> WormholeTheme.extendedColors.success
                                    PermissionState.DENIED -> colors.error
                                    PermissionState.UNKNOWN -> colors.onSurfaceVariant
                                },
                            )
                        }
                        Text(
                            text = permission.purpose(),
                            style = type.bodySmall,
                            color = colors.onSurfaceVariant,
                            modifier = Modifier.fillMaxWidth().padding(bottom = space.xs),
                        )
                    }

                    Text(
                        text = "Notifications: " + when (uiState.notificationStatus) {
                            NotificationStatus.GRANTED -> "on"
                            NotificationStatus.DENIED -> "off — allow in system settings to see transfer alerts"
                            NotificationStatus.DISABLED_IN_SETTINGS -> "disabled in system settings"
                            NotificationStatus.UNKNOWN -> "unknown"
                        },
                        style = type.bodySmall,
                        color = colors.onSurfaceVariant,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }

            // ---- Sensitive information handling -------------------------------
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
                    SectionHeading(text = "Sensitive information", icon = WormholeIcons.View)
                    Text(
                        text = "Transfer codes and file contents are not collected, stored in the " +
                            "history database, or shown in notifications. History records keep only " +
                            "safe labels (names, sizes, status and timestamps) — never file contents, " +
                            "keys or codes.",
                        style = type.bodyMedium,
                        color = colors.onSurfaceVariant,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Text(
                        text = "Wormhole does not request contacts, location, microphone, camera at " +
                            "startup, or broad storage access. QR scanning asks for the camera only " +
                            "after you tap Scan.",
                        style = type.bodySmall,
                        color = colors.onSurfaceVariant,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }

            // ---- Local data management: clear history -------------------------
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
                    SectionHeading(text = "Local data", icon = WormholeIcons.Delete)
                    Text(
                        text = "Clear the saved transfer history from this device. This removes the " +
                            "records only — your received and sent files are not deleted or changed.",
                        style = type.bodyMedium,
                        color = colors.onSurfaceVariant,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    TextButton(
                        onClick = { showClearHistoryConfirmation = true },
                        modifier = Modifier
                            .heightIn(min = space.xxl)
                            .semantics { role = Role.Button }
                            .semantics { contentDescription = "Clear saved transfer history (files are not deleted)" },
                    ) {
                        Icon(
                            imageVector = WormholeIcons.Delete,
                            contentDescription = null, // decorative; the button label carries meaning
                            modifier = Modifier.size(space.md),
                        )
                        Text("Clear history", style = type.labelLarge, color = colors.error)
                    }
                }
            }
        }
    }

    if (showClearHistoryConfirmation) {
        AlertDialog(
            onDismissRequest = { showClearHistoryConfirmation = false },
            title = {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(space.sm),
                ) {
                    Icon(
                        imageVector = WormholeIcons.Delete,
                        contentDescription = null, // decorative; the title carries meaning
                        tint = colors.error,
                        modifier = Modifier.size(space.md),
                    )
                    Text("Clear transfer history?")
                }
            },
            text = {
                Text(
                    "Only the saved history records on this device are removed. " +
                        "Your files are NOT deleted or changed. This cannot be undone.",
                    style = type.bodyMedium,
                    color = colors.onSurfaceVariant,
                    modifier = Modifier.semantics { contentDescription = "Warning: only history records are removed. Your files are not deleted." },
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showClearHistoryConfirmation = false
                        onClearHistoryConfirmed()
                    },
                    modifier = Modifier.semantics { contentDescription = "Confirm: clear history records only" },
                ) {
                    Text("Clear history", style = type.labelLarge, color = colors.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { showClearHistoryConfirmation = false }) {
                    Text("Keep history", style = type.labelLarge)
                }
            },
        )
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

/** Decorative icon for a permission result; the adjacent text label carries the meaning. */
private fun PermissionState.icon() = when (this) {
    PermissionState.GRANTED -> WormholeIcons.Completed
    PermissionState.DENIED -> WormholeIcons.Error
    PermissionState.UNKNOWN -> WormholeIcons.Info
}

/** Preview-only fake state. Never used in production flows. */
@Preview(showBackground = true)
@Composable
private fun PrivacySettingsPreview() {
    val flow = MutableStateFlow(
        SettingsUiState(
            permissions = SettingsPermission.ALLOWED.associateWith { PermissionState.GRANTED },
            notificationStatus = NotificationStatus.GRANTED,
        ),
    )
    WormholeTheme(darkTheme = false) {
        androidx.compose.material3.Surface(color = WormholeTheme.colorScheme.background) {
            PrivacySettings(state = flow, onClearHistoryConfirmed = {})
        }
    }
}

/** Preview-only dark variant with denied permissions. */
@Preview(showBackground = true)
@Composable
private fun PrivacySettingsDarkPreview() {
    val flow = MutableStateFlow(
        SettingsUiState(
            permissions = SettingsPermission.ALLOWED.associateWith { PermissionState.DENIED },
            notificationStatus = NotificationStatus.DENIED,
        ),
    )
    WormholeTheme(darkTheme = true) {
        androidx.compose.material3.Surface(color = WormholeTheme.colorScheme.background) {
            PrivacySettings(state = flow, onClearHistoryConfirmed = {})
        }
    }
}
