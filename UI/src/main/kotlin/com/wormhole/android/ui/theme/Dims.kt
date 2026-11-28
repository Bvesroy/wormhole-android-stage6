package com.wormhole.android.ui.theme

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Easing
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Stage 7 dimensional and motion tokens (UI/STAGE7_CONTRACT.md §2).
 *
 * These live only in theme/ (contract §2 rule): feature composables must read
 * `WormholeTheme.spacing.*`, `.shapes.*`, `.elevation.*`, `.motion.*`.
 */

/** Spacing scale. xs=4, sm=8, md=16, lg=24, xl=32, xxl=48 dp. */
data class Spacing(
    val xs: Dp = 4.dp,
    val sm: Dp = 8.dp,
    val md: Dp = 16.dp,
    val lg: Dp = 24.dp,
    val xl: Dp = 32.dp,
    val xxl: Dp = 48.dp,
)

/** Shape scale. small=8, medium=12, large=20, pill=50%. */
data class Shapes(
    val small: Shape = RoundedCornerShape(8.dp),
    val medium: Shape = RoundedCornerShape(12.dp),
    val large: Shape = RoundedCornerShape(20.dp),
    val pill: Shape = RoundedCornerShape(50),
)

/**
 * Tonal elevation: surfaces are differentiated by tint/outline rather than heavy
 * drop shadows. These Dp values are shadow radii kept deliberately tiny (contract §2:
 * none=0, low=1, medium=3, high=6 dp).
 */
data class Elevation(
    val none: Dp = 0.dp,
    val low: Dp = 1.dp,
    val medium: Dp = 3.dp,
    val high: Dp = 6.dp,
)

/**
 * Motion tokens. Durations are milliseconds so they can feed both
 * `animationSpec { tween(durationMillis = ...) }` and `Int` based APIs.
 *
 * Easing curves:
 *  - standard:   fast out, slow in — everyday UI transitions (Material 3 emphasis).
 *  - decelerate: enters/settles — elements arriving on screen.
 *  - emphasized: expressive, for prominent transitions only.
 *
 * `reducedMotion` is supplied by [WormholeTheme] from
 * `LocalAccessibilityManager.isReduceMotionEnabled` (or the Compose equivalent), and
 * consumers MUST gate animations on it via [Motion.effectiveDuration] / [Motion.spec].
 */
data class Motion(
    val fast: Int = 150,
    val medium: Int = 250,
    val slow: Int = 400,
    val standard: Easing = StandardEasing,
    val decelerate: Easing = DecelerateEasing,
    val emphasized: Easing = EmphasizedEasing,
    val reducedMotion: Boolean = false,
) {
    /** 0 when reduced motion is requested; otherwise the given duration. */
    fun effectiveDuration(durationMillis: Int): Int = if (reducedMotion) 0 else durationMillis

    /** Convenience: effective [fast] duration. */
    val effectiveFast: Int get() = effectiveDuration(fast)

    /** Convenience: effective [medium] duration. */
    val effectiveMedium: Int get() = effectiveDuration(medium)

    /** Convenience: effective [slow] duration. */
    val effectiveSlow: Int get() = effectiveDuration(slow)
}

// Material 3 easing equivalents, expressed explicitly so no internal API is required.
private val StandardEasing = CubicBezierEasing(0.2f, 0.0f, 0.0f, 1.0f)
private val DecelerateEasing = CubicBezierEasing(0.0f, 0.0f, 0.0f, 1.0f)
private val EmphasizedEasing = CubicBezierEasing(0.2f, 0.0f, 0.0f, 1.0f)

// Exported instances; the Theme object exposes these as WormholeTheme.* tokens.
internal val WormholeSpacing = Spacing()
internal val WormholeShapes = Shapes()
internal val WormholeElevation = Elevation()
