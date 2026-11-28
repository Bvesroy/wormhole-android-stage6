@file:Suppress("unused")

package com.wormhole.android.ui.components.a11y

import android.content.res.Configuration
import androidx.compose.material3.windowsizeclass.ExperimentalMaterial3WindowSizeClassApi
import androidx.compose.material3.windowsizeclass.WindowHeightSizeClass
import androidx.compose.material3.windowsizeclass.WindowSizeClass
import androidx.compose.material3.windowsizeclass.WindowWidthSizeClass
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp

/**
 * Responsive window-size infrastructure for Stage 7 (android-responsive-design skill,
 * UI/STAGE7_CONTRACT.md §3 line 47).
 *
 * Design constraints honoured here:
 *  - `material3-window-size-class` IS on the :ui classpath (ui/build.gradle.kts), so the
 *    canonical [WindowSizeClass] is the source of truth. It is derived from the current
 *    configuration with the artifact's own `calculateFromSize`, which works in an Activity,
 *    in a preview and in a Compose test with a fixed viewport — no Activity lookup needed.
 *  - The local [WindowSize] enum is a thin, non-null wrapper so callers never need the
 *    artifact type (and so a future build without the artifact could fall back to the
 *    pure-Dp [WindowSize.fromWidth] computation).
 *  - Breakpoints mirror Material 3's published guidance: < 600dp COMPACT, 600–839dp MEDIUM,
 *    >= 840dp EXPANDED. They are stable reference values, not feature-layout values; feature
 *    composables must still read every spacing/typography value from `WormholeTheme.*`.
 *  - Landscape and foldables: [rememberWindowSizeClass] keys its `remember` on the current
 *    width/height, so a rotation or an unfold flips the class on recomposition. [isLandscape]
 *    and [heightClass] expose orientation for callers that need it.
 *  - No I/O, no state mutation and no production mock data. Every value is derived from
 *    [LocalConfiguration] or from explicit Dp arguments.
 */

/** Local, non-null width class. Mirrors `WindowWidthSizeClass` without leaking that type. */
enum class WindowSize {
    COMPACT, MEDIUM, EXPANDED;

    companion object {
        /** Material 3 width breakpoint between COMPACT and MEDIUM (600dp). */
        val MediumWidthBreakpoint: Dp = 600.dp
        /** Material 3 width breakpoint between MEDIUM and EXPANDED (840dp). */
        val ExpandedWidthBreakpoint: Dp = 840.dp

        /** Derive a width class from an explicit Dp width (pure; usable in tests/previews). */
        fun fromWidth(width: Dp): WindowSize = when {
            width >= ExpandedWidthBreakpoint -> EXPANDED
            width >= MediumWidthBreakpoint -> MEDIUM
            else -> COMPACT
        }

        /** Convert a Material 3 `WindowWidthSizeClass` into the local enum. */
        fun fromWidthSizeClass(widthSizeClass: WindowWidthSizeClass): WindowSize = when (widthSizeClass) {
            WindowWidthSizeClass.Expanded -> EXPANDED
            WindowWidthSizeClass.Medium -> MEDIUM
            else -> COMPACT
        }
    }
}

/** Height class for landscape/foldable-aware layouts. Same thresholds as width. */
enum class WindowHeightSize {
    COMPACT, MEDIUM, EXPANDED;

    companion object {
        fun fromHeight(height: Dp): WindowHeightSize = when {
            height >= WindowSize.ExpandedWidthBreakpoint -> EXPANDED
            height >= WindowSize.MediumWidthBreakpoint -> MEDIUM
            else -> COMPACT
        }

        fun fromHeightSizeClass(heightSizeClass: WindowHeightSizeClass): WindowHeightSize =
            when (heightSizeClass) {
                WindowHeightSizeClass.Expanded -> EXPANDED
                WindowHeightSizeClass.Medium -> MEDIUM
                else -> COMPACT
            }
    }
}

/** True when the window is wider than it is tall (landscape / unfolded). */
fun isLandscape(width: Dp, height: Dp): Boolean = width > height

/** Convert a real Material 3 [WindowSizeClass] to the local [WindowSize]. */
fun WindowSizeClass.toWindowSize(): WindowSize = WindowSize.fromWidthSizeClass(widthSizeClass)

/** Current height class of a real Material 3 [WindowSizeClass]. */
val WindowSizeClass.heightClass: WindowHeightSize
    get() = WindowHeightSize.fromHeightSizeClass(heightSizeClass)

/**
 * The canonical Material 3 [WindowSizeClass], derived from the composition configuration.
 *
 * Uses the artifact's own `calculateFromSize` rather than `calculateWindowSizeClass(activity)`
 * so this works in previews/tests (no Activity) and never performs I/O. Both calls are pure;
 * the artifact marks them `@ExperimentalMaterial3WindowSizeClassApi`, hence the OptIn.
 */
@OptIn(ExperimentalMaterial3WindowSizeClassApi::class)
@Composable
fun rememberMaterialWindowSizeClass(): WindowSizeClass {
    val configuration = LocalConfiguration.current
    val width = configuration.screenWidthDp.dp
    val height = configuration.screenHeightDp.dp
    return remember(width, height) { WindowSizeClass.calculateFromSize(DpSize(width, height)) }
}

/**
 * Primary responsive API: a non-null [WindowSize] backed by the artifact's class.
 *
 * Recomputes on configuration changes (rotation, fold/unfold, multi-window resize).
 */
@Composable
fun rememberWindowSizeClass(): WindowSize = rememberMaterialWindowSizeClass().toWindowSize()

/** Current width in Dp from configuration (pure read; useful for max-width decisions). */
@Composable
fun rememberWindowWidthDp(): Dp {
    val configuration = LocalConfiguration.current
    return remember(configuration.screenWidthDp) { configuration.screenWidthDp.dp }
}

/** Current height in Dp from configuration. */
@Composable
fun rememberWindowHeightDp(): Dp {
    val configuration = LocalConfiguration.current
    return remember(configuration.screenHeightDp) { configuration.screenHeightDp.dp }
}

/** Current orientation flag derived from configuration (handles square windows too). */
@Composable
fun rememberIsLandscape(): Boolean {
    val width = rememberWindowWidthDp()
    val height = rememberWindowHeightDp()
    val configuration = LocalConfiguration.current
    val byFlag = remember(configuration.orientation) {
        configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
    }
    return byFlag || isLandscape(width, height)
}
