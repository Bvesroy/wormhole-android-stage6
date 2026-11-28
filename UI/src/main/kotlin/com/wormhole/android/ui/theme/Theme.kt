package com.wormhole.android.ui.theme

import android.provider.Settings
import androidx.compose.animation.core.tween
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle

/**
 * Stage 7 theme entry point (UI/STAGE7_CONTRACT.md §2).
 *
 * Two surfaces are exposed, matching the contract exactly:
 *  - [WormholeTheme] (this object): static token accessors for preview/test code and
 *    for non-composable helpers. Reads the CompositionLocals when inside a composition,
 *    falling back to the default TEAL / light palette otherwise.
 *  - [WormholeTheme] (the composable below): wraps MaterialTheme with the frozen M3
 *    scheme plus extended tokens, light/dark and accent selection, and reduced-motion.
 *
 * Feature code calls `WormholeTheme.spacing.md` etc. exclusively — no raw dp/sp/Color.
 */

/** Default values used when token locals are read outside a [WormholeTheme]. */
private val DefaultPalette = wormholePalette(darkTheme = false, accent = WormholeAccent.TEAL)

/**
 * Extended color tokens provided alongside [MaterialTheme.colorScheme].
 * `error`/`onError` remain in the standard scheme; status colors here are the
 * success / warning / danger family plus deep/raised surfaces.
 */
val LocalWormholeColors = staticCompositionLocalOf { DefaultPalette.extended }
val LocalWormholeSpacing = staticCompositionLocalOf { WormholeSpacing }
val LocalWormholeShapes = staticCompositionLocalOf { WormholeShapes }
val LocalWormholeElevation = staticCompositionLocalOf { WormholeElevation }
val LocalWormholeMotion = staticCompositionLocalOf { Motion() }

object WormholeTheme {
    /** The frozen Material 3 color scheme for the active (darkTheme, accent) pair. */
    val colorScheme: androidx.compose.material3.ColorScheme
        @Composable @ReadOnlyComposable get() = MaterialTheme.colorScheme

    /** Extended colors (surfaceDeep, surfaceRaised, accent, danger, success, warning, ...). */
    val extendedColors: ExtendedColors
        @Composable @ReadOnlyComposable get() = LocalWormholeColors.current

    /** Material 3 typography with tuned tracking. */
    val typography: androidx.compose.material3.Typography
        @Composable @ReadOnlyComposable get() = MaterialTheme.typography

    /** Alias retained for call sites that read typography through the extended API. */
    val typographyScale: androidx.compose.material3.Typography
        @Composable @ReadOnlyComposable get() = WormholeTypography

    /** Spacing: xs=4, sm=8, md=16, lg=24, xl=32, xxl=48 dp. */
    val spacing: Spacing
        @Composable @ReadOnlyComposable get() = LocalWormholeSpacing.current

    /** Shapes: small=8, medium=12, large=20, pill=50%. */
    val shapes: Shapes
        @Composable @ReadOnlyComposable get() = LocalWormholeShapes.current

    /** Tonal elevation: none=0, low=1, medium=3, high=6 dp. */
    val elevation: Elevation
        @Composable @ReadOnlyComposable get() = LocalWormholeElevation.current

    /** Motion durations/easing with reduced-motion gating. */
    val motion: Motion
        @Composable @ReadOnlyComposable get() = LocalWormholeMotion.current

    /**
     * Typography style accessor for uncommon needs (e.g. a monospace verification code).
     * Defaults from the standard scale; feature code should prefer `typography.*`.
     */
    val codeStyle: TextStyle
        @Composable @ReadOnlyComposable get() = typography.bodyMedium.copy(
            fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace,
        )

    /**
     * Build a tween animation spec honoring reduced motion. Feature code should call
     * `tween(durationMillis = WormholeTheme.motion.effectiveDuration(WormholeTheme.motion.fast), easing = WormholeTheme.motion.standard)`.
     * This helper avoids repeating that expression at every call site.
     */
    @Composable
    @ReadOnlyComposable
    fun <T> tweenSpec(durationMillis: Int, easing: androidx.compose.animation.core.Easing = LocalWormholeMotion.current.standard) =
        tween<T>(
            durationMillis = LocalWormholeMotion.current.effectiveDuration(durationMillis),
            easing = easing,
        )
}

/**
 * Wraps [MaterialTheme] with the Stage 7 token layer. Call once at the root of the
 * app (and in every previews), then consume tokens via the [WormholeTheme] object.
 *
 * @param darkTheme true for the dark scheme; callers pass
 *   `UiThemeMode == DARK || (SYSTEM && isSystemInDarkTheme())`.
 * @param accent user-selected accent family; mapped from `UiAccent` by the caller so
 *   this theme module stays free of UI-model dependencies.
 * @param reducedMotion override for tests/previews; null reads the platform
 *   animator duration scale (0f => reduced motion) from system settings.
 */
@Composable
fun WormholeTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    accent: WormholeAccent = WormholeAccent.TEAL,
    reducedMotion: Boolean? = null,
    content: @Composable () -> Unit,
) {
    val palette = wormholePalette(darkTheme = darkTheme, accent = accent)

    val context = LocalContext.current
    val systemReducedMotion = run {
        // System-wide "remove animations" developer setting. Read-only settings lookup —
        // no file/network I/O and no ContentResolver streams in this composable.
        val scale = Settings.Global.getFloat(
            context.contentResolver,
            Settings.Global.ANIMATOR_DURATION_SCALE,
            1f,
        )
        scale <= 0f
    }
    val motion = Motion(reducedMotion = reducedMotion ?: systemReducedMotion)

    CompositionLocalProvider(
        LocalWormholeColors provides palette.extended,
        LocalWormholeSpacing provides WormholeSpacing,
        LocalWormholeShapes provides WormholeShapes,
        LocalWormholeElevation provides WormholeElevation,
        LocalWormholeMotion provides motion,
    ) {
        MaterialTheme(
            colorScheme = palette.colorScheme,
            typography = WormholeTypography,
            content = content,
        )
    }
}
