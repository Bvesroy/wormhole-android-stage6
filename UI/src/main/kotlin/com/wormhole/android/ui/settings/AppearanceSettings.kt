package com.wormhole.android.ui.settings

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
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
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
import com.wormhole.android.ui.model.UiAccent
import com.wormhole.android.ui.model.UiSettings
import com.wormhole.android.ui.model.UiThemeMode
import com.wormhole.android.ui.theme.WormholeAccent
import com.wormhole.android.ui.theme.WormholeIcons
import com.wormhole.android.ui.theme.WormholeTheme
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/*
 * ============================================================================
 * VIEWMODEL CONTRACT FOR G5 (SettingsViewModel) — expected shape, not owned here
 * ============================================================================
 *
 * G5 owns `ui/.../settings/SettingsViewModel.kt`. This screen is deliberately
 * stateless: it observes real persisted settings and reports user intent through
 * callbacks. NO value is fabricated here and NO I/O happens in this composable.
 * All reads/writes go through the real injected `SettingsRepository`
 * (contract §1 root seam: `WormholeApp(..., settings: SettingsRepository, ...)`).
 *
 *   class SettingsViewModel(
 *       private val settingsRepository: SettingsRepository, // real repo — never a fake in prod
 *   ) : ViewModel() {
 *       val uiState: StateFlow<SettingsUiState>     // wrapper; uiState.value.settings: UiSettings
 *       val effects: SharedFlow<SettingsEffect>    // one-shot snackbars, etc.
 *
 *       fun setTheme(mode: UiThemeMode)             // persist via settingsRepository; re-emit
 *       fun setAccent(accent: UiAccent)             // persist via settingsRepository; re-emit
 *   }
 *   (This is exactly the shape G5 landed in SettingsViewModel.kt / SettingsUiState.kt.)
 *
 * Required state field mapping (from `UiSettings`, model/UiModels.kt:107-115):
 *   - `SettingsUiState.settings.theme  : UiThemeMode` -> theme group (LIGHT / DARK / SYSTEM)
 *   - `SettingsUiState.settings.accent : UiAccent`    -> accent group (TEAL / INDIGO / AMBER)
 *   Both must be backed by the repository: a selection change calls the setter, the
 *   ViewModel writes through `SettingsRepository`, then re-emits the persisted snapshot.
 *   `UiSettings` defaults are SYSTEM + TEAL (UiModels.kt:108-109).
 *
 * Wiring (integration lead / AppShell): `AppearanceSettings` consumes the same
 * `StateFlow<SettingsUiState>` as G2–G4. The host resolves `UiThemeMode.SYSTEM` against
 * `isSystemInDarkTheme()` and feeds the resulting `darkTheme: Boolean` plus the
 * `UiAccent` to `WormholeTheme(darkTheme = ..., accent = ...)` at the app root so the
 * live preview and the whole app change together. This composable never decides the
 * effective dark mode itself — it only reports intent; that keeps ALL theme I/O at the
 * ViewModel/repository boundary and prevents a composable from reading system settings.
 *
 * Accent capability: all three accents are supported by the current design system
 * (`theme/Color.kt:114-171`, `WormholeAccent` TEAL/INDIGO/AMBER). If a future build
 * narrows accent support, hide/disable the unsupported options here via a state field
 * (e.g. `supportedAccents: Set<UiAccent>`); there are NO nonfunctional controls today.
 *
 * Effects: any snackbar confirmation uses `SettingsEffect.Message` (G5's
 * SettingsUiState.kt) collected with `collectAsStateWithLifecycle`; never a local fake.
 */
private data class ThemeOption(val mode: UiThemeMode, val label: String, val description: String)
private data class AccentOption(val accent: UiAccent, val label: String, val description: String)

private val themeOptions = listOf(
    ThemeOption(UiThemeMode.LIGHT, "Light", "Always use the light palette."),
    ThemeOption(UiThemeMode.DARK, "Dark", "Always use the dark palette."),
    ThemeOption(UiThemeMode.SYSTEM, "System", "Follow your device's appearance setting."),
)

private val accentOptions = listOf(
    AccentOption(UiAccent.TEAL, "Teal", "Restrained teal-cyan — the default."),
    AccentOption(UiAccent.INDIGO, "Indigo", "A cool indigo highlight."),
    AccentOption(UiAccent.AMBER, "Amber", "A warm amber highlight."),
)

/**
 * Section title with a decorative leading icon. The icon is decorative because the
 * adjacent visible label carries the meaning; screen readers hear the heading text.
 */
@Composable
private fun SectionHeading(
    text: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    modifier: Modifier = Modifier,
) {
    val space = WormholeTheme.spacing
    val colors = WormholeTheme.colorScheme
    val type = WormholeTheme.typography
    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(space.sm),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null, // decorative; the visible heading carries meaning
            tint = WormholeTheme.extendedColors.accent,
            modifier = Modifier.size(space.md),
        )
        Text(
            text = text,
            style = type.titleMedium,
            color = colors.onSurface,
            modifier = Modifier.semantics { heading() },
        )
    }
}

/**
 * Appearance settings: theme mode (light / dark / system) and accent selection.
 *
 * Every control is functional: tapping a row calls [onThemeChange] / [onAccentChange],
 * which the host wires to `SettingsViewModel.setTheme` / `setAccent` and ultimately to
 * the real `SettingsRepository`. The "live preview" card is rendered entirely from the
 * active `WormholeTheme` tokens, so it reflects the persisted theme + accent exactly as
 * the rest of the app does — there is no separate, fake preview palette.
 *
 * Stateless and I/O-free: no repository, Context, DataStore, SharedPreferences, system
 * setting lookup, or file/network access occurs in this composable.
 */
@Composable
fun AppearanceSettings(
    state: StateFlow<SettingsUiState>,
    onThemeChange: (UiThemeMode) -> Unit,
    onAccentChange: (UiAccent) -> Unit,
    modifier: Modifier = Modifier,
) {
    val uiState by state.collectAsStateWithLifecycle()
    val settings = uiState.settings

    // All styling comes from the design system; no hardcoded dp/sp/color values.
    val colors = WormholeTheme.colorScheme
    val type = WormholeTheme.typography
    val space = WormholeTheme.spacing
    val shapes = WormholeTheme.shapes
    val elevation = WormholeTheme.elevation

    BoxWithConstraints(modifier = modifier.fillMaxWidth()) {
        // Token-derived width threshold, matching the receive/history screens.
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
                    imageVector = WormholeIcons.Settings,
                    contentDescription = null, // decorative; the heading carries meaning
                    tint = WormholeTheme.extendedColors.accent,
                    modifier = Modifier.size(space.lg),
                )
                Text(
                    text = "Appearance",
                    style = type.headlineMedium,
                    color = colors.onSurface,
                )
            }
            Text(
                text = "Choose how Wormhole looks. Changes are saved automatically.",
                style = type.bodyMedium,
                color = colors.onSurfaceVariant,
                modifier = Modifier.fillMaxWidth(),
            )

            // ---- Live preview -------------------------------------------------
            // Uses only active theme tokens: the accent fill, its on-color, and the
            // primary container wash. It does not invent a second palette.
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = contentWidth),
                shape = shapes.medium,
                colors = CardDefaults.cardColors(containerColor = colors.surface),
                elevation = CardDefaults.cardElevation(defaultElevation = elevation.low),
            ) {
                Column(
                    modifier = Modifier.padding(space.lg),
                    verticalArrangement = Arrangement.spacedBy(space.sm),
                ) {
                    SectionHeading(text = "Live preview", icon = WormholeIcons.View)
                    Surface(
                        color = colors.primary,
                        contentColor = colors.onPrimary,
                        shape = shapes.small,
                        tonalElevation = elevation.low,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = space.xxl),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = space.md, vertical = space.sm),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(space.sm),
                        ) {
                            Text(
                                text = "Continue",
                                style = type.labelLarge,
                                modifier = Modifier.clearAndSetSemantics { },
                            )
                        }
                    }
                    Surface(
                        color = colors.primaryContainer,
                        contentColor = colors.onPrimaryContainer,
                        shape = shapes.small,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            text = "Selected highlight",
                            style = type.bodyMedium,
                            modifier = Modifier.padding(space.md),
                        )
                    }
                }
            }

            // ---- Theme mode ---------------------------------------------------
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = contentWidth),
                shape = shapes.medium,
                colors = CardDefaults.cardColors(containerColor = colors.surface),
                elevation = CardDefaults.cardElevation(defaultElevation = elevation.low),
            ) {
                Column(
                    modifier = Modifier.padding(space.lg),
                    verticalArrangement = Arrangement.spacedBy(space.sm),
                ) {
                    SectionHeading(text = "Theme", icon = WormholeIcons.View)
                    Column(modifier = Modifier.selectableGroup()) {
                        themeOptions.forEach { option ->
                            val selected = settings.theme == option.mode
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = space.xxl)
                                    .selectable(
                                        selected = selected,
                                        onClick = { onThemeChange(option.mode) },
                                        role = Role.RadioButton,
                                    )
                                    .semantics {
                                        contentDescription = "${option.label} theme. ${option.description}"
                                    },
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(space.sm),
                            ) {
                                RadioButton(
                                    selected = selected,
                                    onClick = null, // row handles clicks for a 48dp+ target
                                    modifier = Modifier.clearAndSetSemantics { role = Role.RadioButton },
                                )
                                Column {
                                    Text(text = option.label, style = type.bodyLarge, color = colors.onSurface)
                                    Text(
                                        text = option.description,
                                        style = type.bodySmall,
                                        color = colors.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // ---- Accent -------------------------------------------------------
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = contentWidth),
                shape = shapes.medium,
                colors = CardDefaults.cardColors(containerColor = colors.surface),
                elevation = CardDefaults.cardElevation(defaultElevation = elevation.low),
            ) {
                Column(
                    modifier = Modifier.padding(space.lg),
                    verticalArrangement = Arrangement.spacedBy(space.sm),
                ) {
                    SectionHeading(text = "Accent color", icon = WormholeIcons.Info)
                    Column(modifier = Modifier.selectableGroup()) {
                        accentOptions.forEach { option ->
                            val selected = settings.accent == option.accent
                            val selectedColor = if (selected) colors.primary else colors.surfaceVariant
                            val selectedOnColor = if (selected) colors.onPrimary else colors.onSurfaceVariant
                            Card(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = space.xxl)
                                    .selectable(
                                        selected = selected,
                                        onClick = { onAccentChange(option.accent) },
                                        role = Role.RadioButton,
                                    )
                                    .semantics {
                                        contentDescription = "${option.label} accent. ${option.description}"
                                    },
                                shape = shapes.small,
                                colors = CardDefaults.cardColors(containerColor = selectedColor),
                                border = BorderStroke(
                                    width = space.xs / 4, // hairline; token-derived, not a raw literal
                                    color = if (selected) colors.primary else colors.outlineVariant,
                                ),
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = space.md, vertical = space.sm),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(space.sm),
                                ) {
                                    RadioButton(
                                        selected = selected,
                                        onClick = null,
                                        modifier = Modifier.clearAndSetSemantics { role = Role.RadioButton },
                                    )
                                    Column {
                                        Text(
                                            text = option.label,
                                            style = type.bodyLarge,
                                            color = selectedOnColor,
                                        )
                                        Text(
                                            text = option.description,
                                            style = type.bodySmall,
                                            color = selectedOnColor,
                                        )
                                    }
                                }
                            }
                        }
                    }
                    Text(
                        text = "Accent changes the highlight color throughout the app. Text contrast stays readable in both themes.",
                        style = type.bodySmall,
                        color = colors.onSurfaceVariant,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }

            Spacer(Modifier.heightIn(min = space.sm))
            Text(
                text = "Appearance is saved on this device.",
                style = type.bodySmall,
                color = colors.onSurfaceVariant,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

/** Preview-only fake state. Never used in production flows. */
@Preview(showBackground = true)
@Composable
private fun AppearanceSettingsPreview() {
    val flow = MutableStateFlow(
        SettingsUiState(settings = UiSettings(theme = UiThemeMode.SYSTEM, accent = UiAccent.TEAL)),
    )
    WormholeTheme(darkTheme = false, accent = WormholeAccent.TEAL) {
        Surface(color = WormholeTheme.colorScheme.background) {
            AppearanceSettings(
                state = flow,
                onThemeChange = {},
                onAccentChange = {},
            )
        }
    }
}

/** Preview-only dark variant. */
@Preview(showBackground = true)
@Composable
private fun AppearanceSettingsDarkPreview() {
    val flow = MutableStateFlow(
        SettingsUiState(settings = UiSettings(theme = UiThemeMode.DARK, accent = UiAccent.INDIGO)),
    )
    WormholeTheme(darkTheme = true, accent = WormholeAccent.INDIGO) {
        Surface(color = WormholeTheme.colorScheme.background) {
            AppearanceSettings(
                state = flow,
                onThemeChange = {},
                onAccentChange = {},
            )
        }
    }
}
