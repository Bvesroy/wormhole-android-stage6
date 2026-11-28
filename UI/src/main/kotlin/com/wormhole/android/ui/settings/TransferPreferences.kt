@file:Suppress("unused")

package com.wormhole.android.ui.settings
import androidx.compose.ui.semantics.LiveRegionMode

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.tooling.preview.Preview
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.wormhole.android.ui.model.UiSettings
import com.wormhole.android.ui.theme.WormholeIcons
import com.wormhole.android.ui.theme.WormholeTheme
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/*
 * =============================================================================
 * VIEWMODEL CONTRACT FOR G5 (SettingsViewModel) — consumed, not owned, here
 * =============================================================================
 *
 * Owner: Stage 7 swarm, agent G2 — EXCLUSIVE file (AUDIT/STAGE7_EXECUTION_LEDGER.md §3,
 * Team G2). Boundaries: UI/STAGE7_CONTRACT.md §0/§1/§2/§4/§5; ANDROID/API_SURFACE.md §4.12.
 *
 * This composable is deliberately stateless. It observes ONE StateFlow and reports
 * every user intent through callbacks; it performs NO I/O, NO permission request and
 * NO path/URI handling. The integration lead wires the callbacks directly to the REAL
 * G5 SettingsViewModel (ui/.../settings/SettingsViewModel.kt), which persists each
 * change through the injected SettingsRepository. There are NO fake toggles: every
 * control below maps 1:1 to an existing ViewModel setter / persisted UiSettings field.
 *
 *   class SettingsViewModel(...) : ViewModel() {
 *       val uiState: StateFlow<SettingsUiState>       // G5 owns; includes .settings
 *       fun setDestinationLabel(label: String?)       // opaque label only — never a path/URI
 *       fun setIncomingAutoAccept(enabled: Boolean)   // default false
 *       fun setNotificationsEnabled(enabled: Boolean)
 *       fun setConfirmBeforeSend(enabled: Boolean)
 *       fun setConcurrentTransfers(count: Int)        // clamped 1..4 by G5
 *       fun refreshStatus()                           // re-read notification/permission status
 *   }
 *
 * CALLBACK -> VIEWMODEL MAPPING (wired by the host, e.g. SettingsScreen):
 *   state                         <- viewModel.uiState
 *   onDestinationLabelChange(l)   -> viewModel.setDestinationLabel(l)
 *   onIncomingAutoAcceptChange(b) -> viewModel.setIncomingAutoAccept(b)
 *   onNotificationsChange(b)      -> viewModel.setNotificationsEnabled(b)
 *   onConfirmBeforeSendChange(b)  -> viewModel.setConfirmBeforeSend(b)
 *   onConcurrentTransfersChange(n)-> viewModel.setConcurrentTransfers(n)
 *   onOpenNotificationSettings()  -> host launches OS app-details / notification settings
 *                                     (guidance only; this file NEVER requests a permission)
 *
 * DESTINATION (SAF CALLBACK, OPAQUE LABEL ONLY):
 *   The destination is chosen by the caller through the platform SAF adapter (Team C/D)
 *   using ACTION_OPEN_DOCUMENT_TREE / ACTION_CREATE_DOCUMENT. The SAF callback hands this
 *   screen ONLY an opaque display label (e.g. "Downloads / Wormhole"). This file never
 *   receives, decodes, resolves or displays a content:// URI or filesystem path — it
 *   calls [onDestinationLabelChange] with the opaque label. A null clears the preference.
 *   [onPickDestination] is an intent signal to the host to launch SAF; the returned label
 *   arrives via the host's remembered launcher, which calls back into this composable.
 *
 * NOTIFICATIONS / PERMISSIONS (API_SURFACE.md §4.10/§4.12):
 *   [SettingsUiState.notificationStatus] and [SettingsUiState.permissions] are observed
 *   facts supplied by G5 from the four ALLOWED permissions only. When POST_NOTIFICATIONS
 *   is DENIED or DISABLED_IN_SETTINGS this screen shows honest guidance and an optional
 *   [onOpenNotificationSettings] affordance. It MUST NOT call requestPermission(), must
 *   not request READ/WRITE/MANAGE_EXTERNAL_STORAGE, camera, contacts, location,
 *   microphone, accessibility or any other forbidden permission (contract §0.6).
 *
 * ENGINE HONESTY:
 *   With Stage 4/5 engines absent (AUDIT/STAGE7_EXECUTION_LEDGER.md §0), every preference
 *   here is a persisted USER PREFERENCE, not an engine capability. The engine-unavailable
 *   banner is rendered from [SettingsUiState.engineUnavailable] / .engineDetail and cannot
 *   be toggled away — settings cannot enable the engine.
 */

/** Values the concurrent-transfer selector can express; G5 clamps to 1..4. */
private val concurrentOptions = listOf(1, 2, 3, 4)

/**
 * Transfer preferences section of Settings.
 *
 * Controls (all backed by persisted [UiSettings] through the G5 ViewModel):
 *  1. Default destination — opaque label chosen via SAF callback, with a Clear action.
 *  2. Incoming transfer behavior — explicit auto-accept policy toggle, default OFF. When
 *     enabled, an inline warning explains that offers are accepted without confirmation.
 *  3. Notification preferences — in-app notification toggle plus POST_NOTIFICATIONS status
 *     guidance; no permission request is issued from this composable.
 *  4. Confirmation preferences — confirm-before-send toggle.
 *  5. Concurrent transfers — persisted 1..4 setting where supported, with an honest note
 *     that the absent engine blocks transfers regardless of this value.
 *
 * Responsive: compact screens stack one control per row; wider screens use a token-derived
 * two-column layout. Every row meets a token-derived minimum touch target and carries a
 * screen-reader content description. All styling comes from [WormholeTheme] tokens — no
 * raw dp/sp/Color values appear in this feature file.
 */
@Composable
fun TransferPreferences(
    state: StateFlow<SettingsUiState>,
    onPickDestination: () -> Unit,
    onDestinationLabelChange: (String?) -> Unit,
    onIncomingAutoAcceptChange: (Boolean) -> Unit,
    onNotificationsChange: (Boolean) -> Unit,
    onConfirmBeforeSendChange: (Boolean) -> Unit,
    onConcurrentTransfersChange: (Int) -> Unit,
    onOpenNotificationSettings: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val uiState by state.collectAsStateWithLifecycle()
    val settings = uiState.settings

    val colors = WormholeTheme.colorScheme
    val extended = WormholeTheme.extendedColors
    val type = WormholeTheme.typography
    val space = WormholeTheme.spacing
    val shapes = WormholeTheme.shapes
    val elevation = WormholeTheme.elevation

    BoxWithConstraints(modifier = modifier.fillMaxWidth()) {
        // Token-derived breakpoint only; no hardcoded dp in feature code.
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
                    imageVector = WormholeIcons.Transfers,
                    contentDescription = null, // decorative; the heading carries meaning
                    tint = extended.accent,
                    modifier = Modifier.size(space.lg),
                )
                Text(text = "Transfers", style = type.headlineMedium, color = colors.onSurface)
            }
            Text(
                text = "Saved on this device. These preferences describe how transfers behave; they do not change engine availability.",
                style = type.bodyMedium,
                color = extended.onSurfaceMuted,
                modifier = Modifier.fillMaxWidth(),
            )

            // ---- Honest engine banner (cannot be toggled away) -----------------
            if (uiState.showEngineBanner) {
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .widthIn(max = contentWidth)
                        .semantics(mergeDescendants = true) {
                            
                            contentDescription = uiState.engineDetail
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
                            text = uiState.engineDetail,
                            style = type.bodySmall,
                            color = colors.onErrorContainer,
                        )
                    }
                }
            }

            // ---- 1. Default destination ---------------------------------------
            PreferenceCard(
                title = "Default destination",
                description = "Where received files are saved. Chosen through the system file picker; only a display label is stored.",
                contentWidth = contentWidth,
                icon = WormholeIcons.Folder,
            ) {
                val label = settings.defaultDestinationLabel
                Text(
                    text = if (label.isNullOrBlank()) "No destination selected" else label,
                    style = if (label.isNullOrBlank()) type.bodyMedium else type.titleSmall,
                    color = if (label.isNullOrBlank()) extended.onSurfaceMuted else colors.onSurface,
                    modifier = Modifier
                        .fillMaxWidth()
                        .semantics { contentDescription = "Current default destination: ${label ?: "none selected"}" },
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(space.sm),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Button(
                        onClick = onPickDestination,
                        modifier = Modifier
                            .heightIn(min = space.xxl)
                            .semantics { contentDescription = "Choose default destination with the system file picker" },
                    ) {
                        Text(text = if (label.isNullOrBlank()) "Choose destination" else "Change destination")
                    }
                    TextButton(
                        onClick = { onDestinationLabelChange(null) },
                        enabled = !label.isNullOrBlank(),
                        modifier = Modifier
                            .heightIn(min = space.xxl)
                            .semantics { contentDescription = "Clear the saved default destination" },
                    ) {
                        Text(text = "Clear")
                    }
                }
            }

            // ---- 2. Incoming transfer behavior --------------------------------
            PreferenceCard(
                title = "Incoming transfers",
                description = "Choose whether incoming offers are accepted automatically. Off by default: every offer asks you first.",
                contentWidth = contentWidth,
                icon = WormholeIcons.Receive,
            ) {
                SwitchRow(
                    label = "Auto-accept incoming transfers",
                    description = "Off: you confirm each incoming offer. On: offers are accepted as soon as they arrive, without a confirmation prompt.",
                    checked = settings.incomingAutoAcceptPolicy,
                    onCheckedChange = onIncomingAutoAcceptChange,
                )
                if (settings.incomingAutoAcceptPolicy) {
                    Card(
                        modifier = Modifier
                            .fillMaxWidth()
                            .semantics(mergeDescendants = true) {
                                
                                contentDescription = AUTO_ACCEPT_WARNING
                            },
                        shape = shapes.small,
                        colors = CardDefaults.cardColors(containerColor = extended.warningContainer),
                        elevation = CardDefaults.cardElevation(defaultElevation = elevation.none),
                    ) {
                        Row(
                            modifier = Modifier.padding(space.md),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(space.sm),
                        ) {
                            Icon(
                                imageVector = WormholeIcons.Info,
                                contentDescription = null, // decorative; the warning text carries meaning
                                tint = extended.onWarning,
                                modifier = Modifier.size(space.md),
                            )
                            Text(
                                text = AUTO_ACCEPT_WARNING,
                                style = type.bodySmall,
                                color = extended.onWarning,
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                }
            }

            // ---- 3. Notification preferences ----------------------------------
            PreferenceCard(
                title = "Notifications",
                description = "Progress and incoming-offer alerts. This screen only reports system status; it never requests a permission.",
                contentWidth = contentWidth,
                icon = WormholeIcons.Info,
            ) {
                SwitchRow(
                    label = "Transfer notifications",
                    description = "Show progress and incoming-offer alerts while transfers are active.",
                    checked = settings.notificationsEnabled,
                    onCheckedChange = onNotificationsChange,
                )
                NotificationGuidance(
                    status = uiState.notificationStatus,
                    notificationsEnabled = settings.notificationsEnabled,
                    onOpenNotificationSettings = onOpenNotificationSettings,
                )
            }

            // ---- 4. Confirmation preferences ----------------------------------
            PreferenceCard(
                title = "Confirmation",
                description = "Extra checks before an outgoing transfer starts.",
                contentWidth = contentWidth,
                icon = WormholeIcons.Completed,
            ) {
                SwitchRow(
                    label = "Confirm before sending",
                    description = "Show a review step with the selected items before a send begins.",
                    checked = settings.confirmBeforeSend,
                    onCheckedChange = onConfirmBeforeSendChange,
                )
            }

            // ---- 5. Concurrent transfers --------------------------------------
            PreferenceCard(
                title = "Concurrent transfers",
                description = "Maximum number of transfers allowed to run at the same time. Applies only when the transfer engine supports parallel transfers.",
                contentWidth = contentWidth,
                icon = WormholeIcons.Transfers,
            ) {
                val current = settings.concurrentTransfers.coerceIn(concurrentOptions.first(), concurrentOptions.last())
                Column(modifier = Modifier.selectableGroup()) {
                    concurrentOptions.forEach { count ->
                        val selected = count == current
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = space.xxl)
                                .selectable(
                                    selected = selected,
                                    onClick = { onConcurrentTransfersChange(count) },
                                    role = Role.RadioButton,
                                )
                                .semantics {
                                    contentDescription = "$count concurrent transfer${if (count == 1) "" else "s"}${if (selected) ", selected" else ""}"
                                },
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(space.sm),
                        ) {
                            androidx.compose.material3.RadioButton(
                                selected = selected,
                                onClick = null, // the row is the touch target
                                modifier = Modifier.clearAndSetSemantics { role = Role.RadioButton },
                            )
                            Text(
                                text = if (count == 1) "One at a time" else "$count at a time",
                                style = type.bodyLarge,
                                color = colors.onSurface,
                            )
                        }
                    }
                }
                Text(
                    text = "This is a saved preference, not an engine capability. Transfers remain blocked in this build while the engines are unavailable.",
                    style = type.bodySmall,
                    color = extended.onSurfaceMuted,
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            Spacer(Modifier.heightIn(min = space.sm))
            Text(
                text = "Preferences are stored locally and never leave this device.",
                style = type.bodySmall,
                color = extended.onSurfaceMuted,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

/** A titled, token-styled card with one preference group inside. */
@Composable
private fun PreferenceCard(
    title: String,
    description: String,
    contentWidth: androidx.compose.ui.unit.Dp,
    icon: androidx.compose.ui.graphics.vector.ImageVector? = null,
    content: @Composable () -> Unit,
) {
    val colors = WormholeTheme.colorScheme
    val extended = WormholeTheme.extendedColors
    val type = WormholeTheme.typography
    val space = WormholeTheme.spacing
    val shapes = WormholeTheme.shapes
    val elevation = WormholeTheme.elevation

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
            Row(
                modifier = Modifier.semantics { heading() },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(space.sm),
            ) {
                if (icon != null) {
                    Icon(
                        imageVector = icon,
                        contentDescription = null, // decorative; the visible title carries meaning
                        tint = extended.accent,
                        modifier = Modifier.size(space.md),
                    )
                }
                Text(text = title, style = type.titleMedium, color = colors.onSurface)
            }
            Text(
                text = description,
                style = type.bodySmall,
                color = extended.onSurfaceMuted,
                modifier = Modifier.fillMaxWidth(),
            )
            content()
        }
    }
}

/** Labelled switch with a full-width, 48dp+ touch target and merged semantics. */
@Composable
private fun SwitchRow(
    label: String,
    description: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    val colors = WormholeTheme.colorScheme
    val extended = WormholeTheme.extendedColors
    val type = WormholeTheme.typography
    val space = WormholeTheme.spacing

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = space.xxl)
            .semantics(mergeDescendants = true) {
                role = Role.Switch
                contentDescription = "$label. ${if (checked) "On" else "Off"}. $description"
            },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(space.sm),
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(text = label, style = type.bodyLarge, color = colors.onSurface)
            Text(text = description, style = type.bodySmall, color = extended.onSurfaceMuted)
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            modifier = Modifier.clearAndSetSemantics { },
        )
    }
}

/**
 * Honest POST_NOTIFICATIONS guidance derived only from G5-observed status. No permission
 * request is issued here; when the OS permission is denied or notifications are disabled
 * system-wide, the optional callback lets the host open the appropriate system settings.
 */
@Composable
private fun NotificationGuidance(
    status: NotificationStatus,
    notificationsEnabled: Boolean,
    onOpenNotificationSettings: (() -> Unit)?,
) {
    val colors = WormholeTheme.colorScheme
    val extended = WormholeTheme.extendedColors
    val type = WormholeTheme.typography
    val space = WormholeTheme.spacing
    val shapes = WormholeTheme.shapes
    val elevation = WormholeTheme.elevation

    val needsAttention = status == NotificationStatus.DENIED ||
        status == NotificationStatus.DISABLED_IN_SETTINGS
    val body = when {
        status == NotificationStatus.DENIED ->
            "Notifications are turned off for this app. Progress and incoming offers will not appear as alerts; you can still see them in the app."
        status == NotificationStatus.DISABLED_IN_SETTINGS ->
            "Notifications are disabled in system settings. Re-enable them there to receive transfer alerts."
        status == NotificationStatus.UNKNOWN ->
            "Notification permission status is not available in this build. No permission is requested from Settings."
        !notificationsEnabled ->
            "Transfer notifications are off in this app. Incoming offers and progress stay visible inside Wormhole."
        else -> "Transfer alerts are on."
    }

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .semantics(mergeDescendants = true) {
                if (needsAttention) 
                contentDescription = body
            },
        shape = shapes.small,
        colors = CardDefaults.cardColors(
            containerColor = if (needsAttention) extended.warningContainer else colors.surfaceVariant,
        ),
        elevation = CardDefaults.cardElevation(defaultElevation = elevation.none),
    ) {
        Column(
            modifier = Modifier.padding(space.md),
            verticalArrangement = Arrangement.spacedBy(space.xs),
        ) {
            val textColor = if (needsAttention) extended.onWarning else colors.onSurfaceVariant
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(space.sm),
            ) {
                Icon(
                    imageVector = WormholeIcons.Info,
                    contentDescription = null, // decorative; the guidance text carries meaning
                    tint = textColor,
                    modifier = Modifier.size(space.md),
                )
                Text(text = body, style = type.bodySmall, color = textColor, modifier = Modifier.weight(1f))
            }
            if (needsAttention && onOpenNotificationSettings != null) {
                TextButton(
                    onClick = onOpenNotificationSettings,
                    modifier = Modifier
                        .heightIn(min = space.xxl)
                        .semantics { contentDescription = "Open system notification settings" },
                ) {
                    Text(text = "Notification settings")
                }
            }
        }
    }
}

private const val AUTO_ACCEPT_WARNING =
    "Auto-accept is ON: incoming offers will be accepted without asking you first. " +
        "Only leave this on when you trust senders. Transfers are still blocked in this " +
        "build while the engines are unavailable."

/** Preview-only fake state. Never used in production flows. */
@Preview(showBackground = true)
@Composable
private fun TransferPreferencesPreview() {
    val flow = MutableStateFlow(
        SettingsUiState(
            settings = UiSettings(
                defaultDestinationLabel = "Downloads / Wormhole",
                incomingAutoAcceptPolicy = false,
                notificationsEnabled = true,
                confirmBeforeSend = true,
                concurrentTransfers = 2,
            ),
            engineUnavailable = true,
        ),
    )
    WormholeTheme(darkTheme = false) {
        Surface(color = WormholeTheme.colorScheme.background) {
            TransferPreferences(
                state = flow,
                onPickDestination = {},
                onDestinationLabelChange = {},
                onIncomingAutoAcceptChange = {},
                onNotificationsChange = {},
                onConfirmBeforeSendChange = {},
                onConcurrentTransfersChange = {},
            )
        }
    }
}

/** Preview with auto-accept ON to exercise the inline warning. */
@Preview(showBackground = true)
@Composable
private fun TransferPreferencesAutoAcceptPreview() {
    val flow = MutableStateFlow(
        SettingsUiState(
            settings = UiSettings(incomingAutoAcceptPolicy = true, concurrentTransfers = 1),
            engineUnavailable = true,
        ),
    )
    WormholeTheme(darkTheme = true) {
        Surface(color = WormholeTheme.colorScheme.background) {
            TransferPreferences(
                state = flow,
                onPickDestination = {},
                onDestinationLabelChange = {},
                onIncomingAutoAcceptChange = {},
                onNotificationsChange = {},
                onConfirmBeforeSendChange = {},
                onConcurrentTransfersChange = {},
            )
        }
    }
}
