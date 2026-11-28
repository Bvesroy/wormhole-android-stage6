@file:Suppress("unused")

package com.wormhole.android.ui.motion

import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import com.wormhole.android.ui.theme.WormholeTheme

/*
 * H1 — Stage 7 screen transitions (UI/STAGE7_CONTRACT.md §2 motion, §3 transitions).
 *
 * Design rules (android-motion-design SKILL.md; UI/DESIGN_SYSTEM.md §8):
 *  1. Every transition is fade + a SMALL slide. Slide distance is a fraction of the
 *     container size (8%), never a hardcoded dp value and never a full-screen sweep.
 *  2. Durations and easings come ONLY from WormholeTheme.motion (Team A5). Screen
 *     transitions use the `slow` (400ms) duration and `standard` / `decelerate`
 *     easing tokens. No duration/easing literals appear in this file.
 *  3. Reduced motion is honored. When WormholeTheme.motion.reducedMotion is true all
 *     durations collapse to 0 and slide offsets to 0, leaving an instant crossfade —
 *     navigation remains instant and understandable (DESIGN_SYSTEM.md:448-450).
 *  4. Transforms only: fade (alpha) + horizontal/vertical translation. No scale,
 *     no blur, no color animation, no main-thread work, no heavy dependencies.
 *  5. No infinite animations and no repeat specs: each transition is a single
 *     finite tween created per navigation event.
 *
 * TOKEN SURFACE ADAPTER
 *  Team A5's Motion token (theme/Dims.kt:61-81) exposes `fast/medium/slow`,
 *  `standard/decelerate/emphasized` and `reducedMotion` (plus effectiveDuration).
 *  All reads are isolated in rememberScreenMotion() below, so if the final Theme
 *  object changes shape only that one function needs editing.
 *
 * INTEGRATION WITH B1's NavHost (ui/.../navigation/WormholeNavHost.kt:57-71)
 *  B1 currently wires its own equivalent adapters from
 *  ui/.../navigation/NavigationTransitions.kt. This file is the canonical H1
 *  implementation of the same four functions in the `motion` package. To switch
 *  the NavHost over (integration lead / B1, outside H1 ownership), replace the
 *  imports and calls in WormholeNavHost.kt as follows:
 *
 *      import com.wormhole.android.ui.motion.wormholeEnterTransition
 *      import com.wormhole.android.ui.motion.wormholeExitTransition
 *      import com.wormhole.android.ui.motion.wormholePopEnterTransition
 *      import com.wormhole.android.ui.motion.wormholePopExitTransition
 *
 *      NavHost(
 *          ...,
 *          enterTransition = { wormholeEnterTransition() },
 *          exitTransition = { wormholeExitTransition() },
 *          popEnterTransition = { wormholePopEnterTransition() },
 *          popExitTransition = { wormholePopExitTransition() },
 *      )
 *
 *  The zero-argument overloads are @Composable so they read WormholeTheme.motion
 *  directly inside the NavHost's AnimatedContentTransitionScope lambdas (which are
 *  themselves composable). The explicit [ScreenMotion] overloads are non-composable
 *  and are useful for unit tests and for callers that already captured tokens.
 */

/** Immutable snapshot of the motion tokens consumed by screen transitions. */
data class ScreenMotion(
    val durationMs: Int,
    val easing: Easing,
    val enterEasing: Easing,
    val reducedMotion: Boolean,
) {
    /** Effective duration: zero when the user asked for reduced motion. */
    val effectiveDurationMs: Int get() = if (reducedMotion) 0 else durationMs

    /** Slide fraction of the container size; zero when reduced motion is on. */
    val slideFraction: Float get() = if (reducedMotion) 0f else 0.08f
}

/**
 * Reads the design-system motion tokens once per navigation scope.
 *
 * Isolated on purpose: this is the only place that assumes the shape of
 * `WormholeTheme.motion`. A reduced-motion preference collapses both the duration
 * and the slide offset to zero.
 */
@Composable
fun rememberScreenMotion(): ScreenMotion {
    val m = WormholeTheme.motion
    return remember(m) {
        ScreenMotion(
            durationMs = m.slow,
            easing = m.standard,
            enterEasing = m.decelerate,
            reducedMotion = m.reducedMotion,
        )
    }
}

// ---------------------------------------------------------------------------
// Plain (non-composable) builders. They take an explicit [ScreenMotion] so the
// transition math can be tested without a Composition.
// ---------------------------------------------------------------------------

/** Slide distance in pixels: 8% of the container width, at least 1px, 0 when reduced. */
private fun ScreenMotion.horizontalOffset(fullWidth: Int): Int =
    (fullWidth * slideFraction).toInt().coerceAtLeast(if (reducedMotion) 0 else 1)

/** Slide distance in pixels: 8% of the container height, at least 1px, 0 when reduced. */
private fun ScreenMotion.verticalOffset(fullHeight: Int): Int =
    (fullHeight * slideFraction).toInt().coerceAtLeast(if (reducedMotion) 0 else 1)

/**
 * Forward navigation: new screen enters from the right while fading in.
 * Uses the `slow` duration and the `decelerate` easing for the settle.
 */
fun wormholeEnterTransition(spec: ScreenMotion): EnterTransition =
    fadeIn(
        animationSpec = tween(
            durationMillis = spec.effectiveDurationMs,
            easing = if (spec.reducedMotion) LinearEasing else spec.enterEasing,
        ),
    ) + slideInHorizontally(
        animationSpec = tween(
            durationMillis = spec.effectiveDurationMs,
            easing = if (spec.reducedMotion) LinearEasing else spec.easing,
        ),
        initialOffsetX = { fullWidth -> spec.horizontalOffset(fullWidth) },
    )

/** Current screen exits to the left while fading out on forward navigation. */
fun wormholeExitTransition(spec: ScreenMotion): ExitTransition =
    fadeOut(
        animationSpec = tween(
            durationMillis = spec.effectiveDurationMs,
            easing = if (spec.reducedMotion) LinearEasing else spec.easing,
        ),
    ) + slideOutHorizontally(
        animationSpec = tween(
            durationMillis = spec.effectiveDurationMs,
            easing = if (spec.reducedMotion) LinearEasing else spec.easing,
        ),
        targetOffsetX = { -spec.horizontalOffset(it) },
    )

/** Back navigation: the previous screen re-enters from the left while fading in. */
fun wormholePopEnterTransition(spec: ScreenMotion): EnterTransition =
    fadeIn(
        animationSpec = tween(
            durationMillis = spec.effectiveDurationMs,
            easing = if (spec.reducedMotion) LinearEasing else spec.enterEasing,
        ),
    ) + slideInHorizontally(
        animationSpec = tween(
            durationMillis = spec.effectiveDurationMs,
            easing = if (spec.reducedMotion) LinearEasing else spec.easing,
        ),
        initialOffsetX = { -spec.horizontalOffset(it) },
    )

/** Back navigation: the current screen exits to the right while fading out. */
fun wormholePopExitTransition(spec: ScreenMotion): ExitTransition =
    fadeOut(
        animationSpec = tween(
            durationMillis = spec.effectiveDurationMs,
            easing = if (spec.reducedMotion) LinearEasing else spec.easing,
        ),
    ) + slideOutHorizontally(
        animationSpec = tween(
            durationMillis = spec.effectiveDurationMs,
            easing = if (spec.reducedMotion) LinearEasing else spec.easing,
        ),
        targetOffsetX = { fullWidth -> spec.horizontalOffset(fullWidth) },
    )

// ---------------------------------------------------------------------------
// Composable zero-argument overloads — the primary API for NavHost wiring.
// ---------------------------------------------------------------------------

/** @see wormholeEnterTransition */
@Composable
fun wormholeEnterTransition(): EnterTransition = wormholeEnterTransition(rememberScreenMotion())

/** @see wormholeExitTransition */
@Composable
fun wormholeExitTransition(): ExitTransition = wormholeExitTransition(rememberScreenMotion())

/** @see wormholePopEnterTransition */
@Composable
fun wormholePopEnterTransition(): EnterTransition = wormholePopEnterTransition(rememberScreenMotion())

/** @see wormholePopExitTransition */
@Composable
fun wormholePopExitTransition(): ExitTransition = wormholePopExitTransition(rememberScreenMotion())

// ---------------------------------------------------------------------------
// Reduced-motion-aware wrapper / bundle.
// ---------------------------------------------------------------------------

/**
 * All four transition specs as one immutable bundle, resolved from the theme.
 *
 * Intended for a NavHost that prefers a single token read:
 * ```
 * val t = rememberScreenTransitions()
 * NavHost(
 *     ...,
 *     enterTransition = { t.enter },
 *     exitTransition = { t.exit },
 *     popEnterTransition = { t.popEnter },
 *     popExitTransition = { t.popExit },
 * )
 * ```
 *
 * Every member is already gated on reduced motion by [rememberScreenMotion], so
 * no additional branching is needed at the call site.
 */
data class ScreenTransitions(
    val enter: EnterTransition,
    val exit: ExitTransition,
    val popEnter: EnterTransition,
    val popExit: ExitTransition,
)

/** Reduced-motion-aware bundle of the four screen transition specs. */
@Composable
fun rememberScreenTransitions(): ScreenTransitions {
    val spec = rememberScreenMotion()
    return remember(spec) {
        ScreenTransitions(
            enter = wormholeEnterTransition(spec),
            exit = wormholeExitTransition(spec),
            popEnter = wormholePopEnterTransition(spec),
            popExit = wormholePopExitTransition(spec),
        )
    }
}

/**
 * Explicit reduced-motion override wrapper for tests and previews.
 *
 * When [reducedMotion] is true the supplied spec is rebuilt with zero duration and
 * zero slide distance, so callers can verify the reduced-motion path without
 * changing the device accessibility setting.
 */
fun ScreenMotion.withReducedMotion(reducedMotion: Boolean): ScreenMotion = copy(
    reducedMotion = reducedMotion || this.reducedMotion,
)
