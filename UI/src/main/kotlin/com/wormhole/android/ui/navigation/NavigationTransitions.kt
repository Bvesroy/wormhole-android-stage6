@file:Suppress("unused")

package com.wormhole.android.ui.navigation

import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.runtime.Composable
import com.wormhole.android.ui.motion.ScreenMotion
import com.wormhole.android.ui.motion.ScreenTransitions
import com.wormhole.android.ui.motion.rememberScreenMotion
import com.wormhole.android.ui.motion.rememberScreenTransitions
import com.wormhole.android.ui.motion.wormholeEnterTransition
import com.wormhole.android.ui.motion.wormholeExitTransition
import com.wormhole.android.ui.motion.wormholePopEnterTransition
import com.wormhole.android.ui.motion.wormholePopExitTransition

/**
 * Team B1 — Navigation-facing transition facade (UI/STAGE7_CONTRACT.md §2/§3).
 *
 * The canonical implementation lives in Team H's `ui/.../motion/ScreenTransitions.kt`.
 * This file intentionally contains NO second copy of the animation math: it re-exports
 * the four transition builders and the reduced-motion-aware bundle so the NavHost can
 * consume one API. Durations/easings come exclusively from `WormholeTheme.motion`
 * (fast=150, medium=250, slow=400; standard/decelerate/emphasized) and are gated on
 * `WormholeTheme.motion.reducedMotion`.
 *
 * INTEGRATION DEPENDENCY (Team H / motion package): this facade cannot compile until
 * `com.wormhole.android.ui.motion` lands. At the time of authoring it HAS landed
 * (`ui/.../motion/ScreenTransitions.kt`), so these are real delegates, not stubs.
 */

/** Token snapshot used by callers that want to pass explicit motion into transitions. */
typealias NavigationMotion = ScreenMotion

/** Bundle of all four specs, already gated on reduced motion. */
typealias NavigationTransitions = ScreenTransitions

/** Read the current theme motion tokens (single source of truth: Team A/H). */
@Composable
fun rememberNavigationMotion(): NavigationMotion = rememberScreenMotion()

/** Read all four transition specs as one immutable bundle. */
@Composable
fun rememberNavigationTransitions(): NavigationTransitions = rememberScreenTransitions()

/** Forward: new screen enters from the right while fading in. */
fun navigationEnterTransition(spec: NavigationMotion): EnterTransition =
    wormholeEnterTransition(spec)

/** Forward: outgoing screen exits left while fading out. */
fun navigationExitTransition(spec: NavigationMotion): ExitTransition =
    wormholeExitTransition(spec)

/** Back: previous screen re-enters from the left. */
fun navigationPopEnterTransition(spec: NavigationMotion): EnterTransition =
    wormholePopEnterTransition(spec)

/** Back: current screen exits to the right. */
fun navigationPopExitTransition(spec: NavigationMotion): ExitTransition =
    wormholePopExitTransition(spec)
