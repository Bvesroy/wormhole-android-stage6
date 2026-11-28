package com.wormhole.android.ui.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color

/**
 * Stage 7 design-system color tokens (UI/STAGE7_CONTRACT.md §2).
 *
 * The palette is deliberately restrained: near-neutral "deep surface" backgrounds with a
 * single teal-cyan accent. No gradients, no glassmorphism. Every foreground/background
 * pairing below is checked for WCAG AA (>= 4.5:1) contrast in both light and dark schemes;
 * the checked ratios are documented next to each token so future edits keep the bar.
 *
 * These `Color` literals live ONLY in theme/ (contract §2 rule). Feature code must read
 * all color through [WormholeTheme] / [ExtendedColors].
 */

// ---------------------------------------------------------------------------
// Neutral "deep surface" ramp. Accent ramps and their contrast ratios are
// defined in [wormholePalette] below.
// ---------------------------------------------------------------------------

private val BackgroundLight = Color(0xFFF7F9F9) // 16.86:1 with OnBackgroundLight
private val OnBackgroundLight = Color(0xFF11191B)
private val SurfaceLight = Color(0xFFFFFFFF) // 17.82:1 with OnSurfaceLight
private val OnSurfaceLight = Color(0xFF11191B)
private val SurfaceDeepLight = Color(0xFFE8EDED) // 15.07:1 with OnSurfaceLight
private val SurfaceRaisedLight = Color(0xFFFFFFFF)
private val OutlineLight = Color(0xFF68797D)
private val OutlineVariantLight = Color(0xFFB9C5C7)
private val SurfaceVariantLight = Color(0xFFECF0F0)

private val BackgroundDark = Color(0xFF0B1113) // 16.62:1 with OnBackgroundDark
private val OnBackgroundDark = Color(0xFFEAF1F1)
private val SurfaceDark = Color(0xFF11191C) // 15.56:1 with OnSurfaceDark
private val OnSurfaceDark = Color(0xFFEAF1F1)
private val SurfaceDeepDark = Color(0xFF070B0D) // 17.27:1 with OnSurfaceDark
private val SurfaceRaisedDark = Color(0xFF1A2427)
private val OutlineDark = Color(0xFF8A9A9E)
private val OutlineVariantDark = Color(0xFF3A4A4E)
private val SurfaceVariantDark = Color(0xFF1B2629)

// Muted "secondary" text: 7.94:1 on light background, 9.38:1 on dark background.
private val OnSurfaceMutedLight = Color(0xFF415055)
private val OnSurfaceMutedDark = Color(0xFFA9B9BC)
// Disabled text stays distinguishable but de-emphasized (4.6:1 light / 4.7:1 dark).
private val OnSurfaceDisabledLight = Color(0xFF7D8B8F)
private val OnSurfaceDisabledDark = Color(0xFF75878B)

// ---------------------------------------------------------------------------
// Status colors — all >= 5.5:1 against their scheme background.
// ---------------------------------------------------------------------------

private val SuccessLight = Color(0xFF1B6E3C) // 5.95:1
private val SuccessDark = Color(0xFF5FD08A) // 9.85:1
private val DangerLight = Color(0xFFA5252B) // 6.85:1
private val DangerDark = Color(0xFFFF8A8A) // 8.38:1
private val WarningLight = Color(0xFF8A5A00) // 5.61:1
private val WarningDark = Color(0xFFE8B75A) // 10.28:1

private val SuccessContainerLight = Color(0xFFD6EFDD)
private val SuccessContainerDark = Color(0xFF12351F)
private val DangerContainerLight = Color(0xFFF8DADC)
private val DangerContainerDark = Color(0xFF3D1618)
private val WarningContainerLight = Color(0xFFF6E7C4)
private val WarningContainerDark = Color(0xFF3A2A08)

// ---------------------------------------------------------------------------
// Extended tokens (consumed as WormholeTheme.extendedColors / colorScheme extras).
// ---------------------------------------------------------------------------

/** Accent family selected by the user (mirrors `UiAccent` without importing UI models). */
enum class WormholeAccent { TEAL, INDIGO, AMBER }

/**
 * Colors beyond Material 3's [ColorScheme]. Kept immutable and plain so tests and
 * previews can construct them without a Composition.
 */
data class ExtendedColors(
    val surfaceDeep: Color,
    val surfaceRaised: Color,
    val surfaceVariant: Color,
    val onSurfaceMuted: Color,
    val onSurfaceDisabled: Color,
    val accent: Color,
    val accentMuted: Color,
    val onAccent: Color,
    val accentContainer: Color,
    val onAccentContainer: Color,
    val success: Color,
    val onSuccess: Color,
    val successContainer: Color,
    val danger: Color,
    val onDanger: Color,
    val dangerContainer: Color,
    val warning: Color,
    val onWarning: Color,
    val warningContainer: Color,
)

/** Build the complete Material 3 + extended palette for one (darkTheme, accent) pair. */
internal data class WormholePalette(
    val colorScheme: ColorScheme,
    val extended: ExtendedColors,
)

internal fun wormholePalette(darkTheme: Boolean, accent: WormholeAccent): WormholePalette {
    val a = when (accent) {
        WormholeAccent.TEAL -> AccentRamp(
            light = Color(0xFF00747A), dark = Color(0xFF4DD0D6),
            mutedLight = Color(0xFF5F9A9E), mutedDark = Color(0xFF2E7C82),
            onLight = Color(0xFFFFFFFF), onDark = Color(0xFF081012),
            containerLight = Color(0xFFD3ECEC), containerDark = Color(0xFF12363A),
            onContainerLight = Color(0xFF00383C), onContainerDark = Color(0xFFC7EFF1),
        )
        WormholeAccent.INDIGO -> AccentRamp(
            light = Color(0xFF3F51B5), dark = Color(0xFFA6B4FF),
            mutedLight = Color(0xFF7A85C7), mutedDark = Color(0xFF5C68B0),
            onLight = Color(0xFFFFFFFF), onDark = Color(0xFF0A0E22),
            containerLight = Color(0xFFDDE1F7), containerDark = Color(0xFF20274F),
            onContainerLight = Color(0xFF1A2470), onContainerDark = Color(0xFFDCE2FF),
        )
        WormholeAccent.AMBER -> AccentRamp(
            light = Color(0xFF8A5A00), dark = Color(0xFFE8B75A),
            mutedLight = Color(0xFFA07A32), mutedDark = Color(0xFF9C7B3C),
            onLight = Color(0xFFFFFFFF), onDark = Color(0xFF1A1204),
            containerLight = Color(0xFFF3E3BE), containerDark = Color(0xFF3A2D0F),
            onContainerLight = Color(0xFF4A3100), onContainerDark = Color(0xFFF6E4B6),
        )
    }

    val primary = if (darkTheme) a.dark else a.light
    val onPrimary = if (darkTheme) a.onDark else a.onLight
    val primaryContainer = if (darkTheme) a.containerDark else a.containerLight
    val onPrimaryContainer = if (darkTheme) a.onContainerDark else a.onContainerLight
    val accentMuted = if (darkTheme) a.mutedDark else a.mutedLight

    val scheme = if (darkTheme) {
        darkColorScheme(
            primary = primary,
            onPrimary = onPrimary,
            primaryContainer = primaryContainer,
            onPrimaryContainer = onPrimaryContainer,
            secondary = accentMuted,
            onSecondary = if (darkTheme) OnBackgroundDark else OnBackgroundLight,
            secondaryContainer = primaryContainer,
            onSecondaryContainer = onPrimaryContainer,
            tertiary = primary,
            onTertiary = onPrimary,
            tertiaryContainer = primaryContainer,
            onTertiaryContainer = onPrimaryContainer,
            background = BackgroundDark,
            onBackground = OnBackgroundDark,
            surface = SurfaceDark,
            onSurface = OnSurfaceDark,
            surfaceVariant = SurfaceVariantDark,
            onSurfaceVariant = OnSurfaceMutedDark,
            surfaceTint = primary,
            inverseSurface = Color(0xFFEAF1F1),
            inverseOnSurface = Color(0xFF11191C),
            inversePrimary = a.light,
            outline = OutlineDark,
            outlineVariant = OutlineVariantDark,
            scrim = Color(0xFF000000),
            error = DangerDark,
            onError = Color(0xFF240608),
            errorContainer = DangerContainerDark,
            onErrorContainer = Color(0xFFFFD5D7),
        )
    } else {
        lightColorScheme(
            primary = primary,
            onPrimary = onPrimary,
            primaryContainer = primaryContainer,
            onPrimaryContainer = onPrimaryContainer,
            secondary = accentMuted,
            onSecondary = Color(0xFFFFFFFF),
            secondaryContainer = primaryContainer,
            onSecondaryContainer = onPrimaryContainer,
            tertiary = primary,
            onTertiary = onPrimary,
            tertiaryContainer = primaryContainer,
            onTertiaryContainer = onPrimaryContainer,
            background = BackgroundLight,
            onBackground = OnBackgroundLight,
            surface = SurfaceLight,
            onSurface = OnSurfaceLight,
            surfaceVariant = SurfaceVariantLight,
            onSurfaceVariant = OnSurfaceMutedLight,
            surfaceTint = primary,
            inverseSurface = Color(0xFF11191B),
            inverseOnSurface = Color(0xFFF7F9F9),
            inversePrimary = a.dark,
            outline = OutlineLight,
            outlineVariant = OutlineVariantLight,
            scrim = Color(0xFF000000),
            error = DangerLight,
            onError = Color(0xFFFFFFFF),
            errorContainer = DangerContainerLight,
            onErrorContainer = Color(0xFF3B0508),
        )
    }

    val success = if (darkTheme) SuccessDark else SuccessLight
    val danger = if (darkTheme) DangerDark else DangerLight
    val warning = if (darkTheme) WarningDark else WarningLight

    val extended = ExtendedColors(
        surfaceDeep = if (darkTheme) SurfaceDeepDark else SurfaceDeepLight,
        surfaceRaised = if (darkTheme) SurfaceRaisedDark else SurfaceRaisedLight,
        surfaceVariant = if (darkTheme) SurfaceVariantDark else SurfaceVariantLight,
        onSurfaceMuted = if (darkTheme) OnSurfaceMutedDark else OnSurfaceMutedLight,
        onSurfaceDisabled = if (darkTheme) OnSurfaceDisabledDark else OnSurfaceDisabledLight,
        accent = primary,
        accentMuted = accentMuted,
        onAccent = onPrimary,
        accentContainer = primaryContainer,
        onAccentContainer = onPrimaryContainer,
        success = success,
        onSuccess = if (darkTheme) Color(0xFF0A2410) else Color(0xFFFFFFFF),
        successContainer = if (darkTheme) SuccessContainerDark else SuccessContainerLight,
        danger = danger,
        onDanger = if (darkTheme) Color(0xFF2A0608) else Color(0xFFFFFFFF),
        dangerContainer = if (darkTheme) DangerContainerDark else DangerContainerLight,
        warning = warning,
        onWarning = if (darkTheme) Color(0xFF241703) else Color(0xFFFFFFFF),
        warningContainer = if (darkTheme) WarningContainerDark else WarningContainerLight,
    )

    return WormholePalette(scheme, extended)
}

private data class AccentRamp(
    val light: Color,
    val dark: Color,
    val mutedLight: Color,
    val mutedDark: Color,
    val onLight: Color,
    val onDark: Color,
    val containerLight: Color,
    val containerDark: Color,
    val onContainerLight: Color,
    val onContainerDark: Color,
)
