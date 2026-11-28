@file:Suppress("unused")

package com.wormhole.android.ui.motion

import android.content.Context
import android.provider.Settings
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.TweenSpec
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import com.wormhole.android.ui.theme.WormholeTheme

/*
 * H4 — Stage 7 reduced-motion utility.
 *
 * Contract: UI/STAGE7_CONTRACT.md §2 (motion tokens: fast=150 / medium=250 /
 * slow=400 ms, easing standard/decelerate/emphasized, "all gated on reduced
 * motion"); skill: .agents/skills/android-motion-design/SKILL.md ("respect
 * reduced-motion preference", procedures 2 and 5).
 *
 * Design rules honoured here:
 *  1. ONE source of truth. `LocalReducedMotion` is the composition-local flag
 *     every team reads. `rememberReducedMotion()` computes it from the platform
 *     once per context; `ReducedMotionProvider` publishes it to the tree.
 *  2. NO I/O beyond a defensive `Settings.Global` read. No ViewModel, no
 *     repository, no ContentResolver streams, no network, no file access.
 *     The read is wrapped in runCatching so restricted profiles / tests never
 *     crash: failure degrades to "motion allowed" (the platform default).
 *  3. NO numbers of our own. Durations and easings come exclusively from
 *     `WormholeTheme.motion` (Team A5, theme/Dims.kt). The only literal here is
 *     ZERO, used to collapse a duration when the user asked for reduced motion.
 *  4. Compatibility. `MotionSpec` is the plain, testable snapshot of the theme
 *     tokens. It exposes both the `fastMs/mediumMs/slowMs` naming used by H1/H2
 *     and B1's navigation adapter and the `durations`-style accessors used by
 *     C5/D4/E2. It never invents a duration when reduced motion is requested.
 *
 * NOTE ON THE OBJECTIVE'S "MediaQuery.of(LocalContext)": that is Flutter
 * vocabulary. The Compose equivalent is `LocalContext.current` plus a safe
 * `Settings.Global` read; there is no `prefers-reduced-motion` setting on
 * Android, so the canonical platform signals are ANIMATOR_DURATION_SCALE and
 * TRANSITION_ANIMATION_SCALE == 0. Both are checked here.
 *
 * INTEGRATION (integration lead, one line at the root composable):
 *     ReducedMotionProvider { WormholeTheme { WormholeApp(...) } }
 * Consumers then read `LocalReducedMotion.current` (bool) or call the
 * @Composable `rememberMotionSpec()` for collapsed durations + theme easings.
 */

/**
 * The single reduced-motion flag for the whole UI tree.
 *
 * Default is `false` so previews / unit tests without [ReducedMotionProvider]
 * keep the platform default (motion allowed). Production must wrap the app in
 * [ReducedMotionProvider]; otherwise the platform preference is ignored.
 */
val LocalReducedMotion = compositionLocalOf<Boolean> { false }

/**
 * Reads the platform reduced-motion preference defensively and remembers the
 * result for the lifetime of [context].
 *
 * The Compose counterpart of "MediaQuery.of(LocalContext)": it inspects
 * [Settings.Global.ANIMATOR_DURATION_SCALE] and
 * [Settings.Global.TRANSITION_ANIMATION_SCALE]. A scale of 0 means the user
 * disabled animations in system developer/accessibility options. Any failure
 * (SecurityException on restricted profiles, malformed value, test context)
 * degrades to `false` — motion allowed, never a crash and never a fabricated
 * user preference.
 */
@Composable
fun rememberReducedMotion(): Boolean {
    val context = LocalContext.current
    return remember(context) { readPlatformReducedMotion(context) }
}

/** Testable / non-composable core of [rememberReducedMotion]. */
internal fun readPlatformReducedMotion(context: Context): Boolean {
    fun scaleZero(key: String): Boolean = runCatching {
        Settings.Global.getFloat(context.contentResolver, key, 1f) == 0f
    }.getOrDefault(false)
    return scaleZero(Settings.Global.ANIMATOR_DURATION_SCALE) ||
        scaleZero(Settings.Global.TRANSITION_ANIMATION_SCALE)
}

/**
 * Publishes the platform reduced-motion flag to every descendant.
 *
 * The flag is composed with an explicit [override] when present (useful for
 * previews, tests and an in-app "reduce motion" toggle owned by Team G):
 * reduced motion is on if either the platform asks for it or [override] is
 * true. It can never be turned off here when the platform asks for it.
 */
@Composable
fun ReducedMotionProvider(
    override: Boolean = false,
    content: @Composable () -> Unit,
) {
    val reduced = rememberReducedMotion() || override
    CompositionLocalProvider(
        LocalReducedMotion provides reduced,
        content = content,
    )
}

/**
 * Plain, immutable snapshot of the motion tokens with reduced motion applied.
 *
 * Durations are milliseconds. Every duration accessor returns ZERO when
 * [reducedMotion] is true, so callers never need their own `if (reduced) 0`
 * branches. Easings still come from [WormholeTheme.motion]; with a zero
 * duration they have no observable effect, and reusing the theme curves avoids
 * introducing design-system values outside theme/.
 */
data class MotionSpec(
    val fastMs: Int,
    val mediumMs: Int,
    val slowMs: Int,
    val standard: Easing,
    val decelerate: Easing,
    val emphasized: Easing,
    val reducedMotion: Boolean,
) {
    /** The requested duration, collapsed to 0 when reduced motion is on. */
    fun effectiveDuration(durationMillis: Int): Int =
        if (reducedMotion) 0 else durationMillis

    val effectiveFast: Int get() = effectiveDuration(fastMs)
    val effectiveMedium: Int get() = effectiveDuration(mediumMs)
    val effectiveSlow: Int get() = effectiveDuration(slowMs)

    /** Compatibility view for callers that read `motion.durations.medium`. */
    val durations: Durations get() = Durations(
        fast = effectiveFast,
        medium = effectiveMedium,
        slow = effectiveSlow,
    )

    /** Build a finite tween that is instantaneous under reduced motion. */
    fun <T> tweenSpec(
        durationMillis: Int,
        easing: Easing = standard,
    ): TweenSpec<T> = tween(
        durationMillis = effectiveDuration(durationMillis),
        easing = easing,
    )

    /** Convenience: tween at the effective `fast` duration. */
    fun <T> fastTween(easing: Easing = standard): TweenSpec<T> = tweenSpec(effectiveFast, easing)

    /** Convenience: tween at the effective `medium` duration. */
    fun <T> mediumTween(easing: Easing = standard): TweenSpec<T> = tweenSpec(effectiveMedium, easing)

    /** Convenience: tween at the effective `slow` duration. */
    fun <T> slowTween(easing: Easing = standard): TweenSpec<T> = tweenSpec(effectiveSlow, easing)

    /** Reduced-motion view of the same theme tokens (all durations -> 0). */
    fun reduced(): MotionSpec = copy(
        fastMs = effectiveFast,
        mediumMs = effectiveMedium,
        slowMs = effectiveSlow,
        reducedMotion = true,
    )

    /** Compatibility durations holder; values are always already effective. */
    data class Durations(
        val fast: Int,
        val medium: Int,
        val slow: Int,
    )

    companion object {
        /**
         * Build a spec from Team A5's [com.wormhole.android.ui.theme.Motion]
         * tokens. Durations are collapsed here, at the boundary — consumers
         * receive only effective values.
         */
        fun from(
            motion: com.wormhole.android.ui.theme.Motion,
            reducedMotion: Boolean,
        ): MotionSpec = MotionSpec(
            fastMs = if (reducedMotion) 0 else motion.fast,
            mediumMs = if (reducedMotion) 0 else motion.medium,
            slowMs = if (reducedMotion) 0 else motion.slow,
            standard = motion.standard,
            decelerate = motion.decelerate,
            emphasized = motion.emphasized,
            reducedMotion = reducedMotion,
        )
    }
}

/**
 * Reads the canonical theme tokens once and combines them with
 * [LocalReducedMotion]. This is the recommended entry point for every H-file:
 *
 *     val spec = rememberMotionSpec()
 *     animateFloatAsState(target, animationSpec = spec.mediumTween(spec.decelerate))
 *
 * When reduced motion is on, durations are 0 and animations are effectively
 * instantaneous; no file needs a second platform-settings read.
 */
@Composable
fun rememberMotionSpec(): MotionSpec {
    val motion = WormholeTheme.motion
    // Compose BOTH signals: the tree-wide local published by ReducedMotionProvider
    // and Team A5's theme token (which may be provided directly by WormholeTheme
    // without the H4 provider). Reduced motion is monotonic — either source wins.
    val reduced = LocalReducedMotion.current || motion.reducedMotion
    return remember(motion, reduced) { MotionSpec.from(motion, reduced) }
}

/**
 * Gate helper for the handful of call sites that already hold a raw duration
 * (e.g. a debounce window outside an animation spec). Returns 0 when reduced
 * motion is on and leaves the caller's value untouched otherwise.
 */
@Composable
fun rememberEffectiveDuration(durationMillis: Int): Int {
    val reduced = LocalReducedMotion.current || WormholeTheme.motion.reducedMotion
    return if (reduced) 0 else durationMillis
}
