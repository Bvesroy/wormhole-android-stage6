package com.wormhole.android.ui.motion

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import com.wormhole.android.ui.components.progressDescription
import com.wormhole.android.ui.model.UiTransfer
import com.wormhole.android.ui.model.UiTransferStatus
import com.wormhole.android.ui.theme.WormholeTheme

/*
 * H2 — Stage 7 motion: animated, truthful progress and state transitions.
 *
 * Design rules (UI/STAGE7_CONTRACT.md §2 motion, §4 progress rule,
 * .agents/skills/android-motion-design/SKILL.md):
 *  1. Progress is driven ONLY by UiTransfer.progressFraction, which is clamped and
 *     derived from real bytes. No value is invented, no "indeterminate" masquerade
 *     on a static state.
 *  2. A progress bar renders only when UiTransfer.canShowProgress is true
 *     (bytesTotal > 0 AND status in {TRANSFERRING, COMPLETED}).
 *  3. The completion celebration is subtle and one-shot; it is keyed by transfer id
 *     so it fires once per transfer, never loops.
 *  4. The pulsing dot exists ONLY for genuinely active states (CONNECTING / WAITING)
 *     and uses rememberInfiniteTransition exclusively there; a static state renders
 *     a static dot with no ongoing animation.
 *  5. Every animation is gated on reduced motion via WormholeTheme.motion. When
 *     reduced motion is on, values jump to their target (zero-duration) and no
 *     infinite transition is created.
 *  6. Animation targets are derived from state keys (status / id), so a stable
 *     state does not trigger repeated recomposition from changing animation objects.
 *
 * ASSUMPTION ON THE MOTION TOKEN SURFACE (owned by Team A5, not yet on disk at the
 * time of writing): WormholeTheme.motion exposes
 *   - reducedMotion: Boolean
 *   - fastMs, mediumMs: Int
 *   - standard, decelerate, emphasized: Easing
 * All values below are read through the local [MotionValues] adapter so that only
 * this narrow surface is assumed. If A5's final shape differs, change only
 * [rememberMotionValues]; the animation logic is independent of it.
 */

/** Local, immutable snapshot of the motion tokens consumed by this file. */
private data class MotionValues(
    val reducedMotion: Boolean,
    val fastMs: Int,
    val mediumMs: Int,
    val standard: Easing,
    val decelerate: Easing,
    val emphasized: Easing,
)

@Composable
private fun rememberMotionValues(): MotionValues {
    val m = WormholeTheme.motion
    return remember(m) {
        MotionValues(
            reducedMotion = m.reducedMotion,
            fastMs = if (m.reducedMotion) 0 else m.fast,
            mediumMs = if (m.reducedMotion) 0 else m.medium,
            standard = if (m.reducedMotion) LinearEasing else m.standard,
            decelerate = if (m.reducedMotion) LinearEasing else m.decelerate,
            emphasized = if (m.reducedMotion) LinearEasing else m.emphasized,
        )
    }
}

/**
 * Truthful animated linear progress for one transfer.
 *
 * The target fraction is `transfer.progressFraction` (already clamped in [0,1]).
 * When reduced motion is enabled the fraction jumps to the real value with no
 * tween; otherwise it eases with the medium duration / standard easing token.
 * A stable fraction produces a stable target, so there is no perpetual animation.
 *
 * This function guards on [UiTransfer.canShowProgress], so no fabricated or
 * indeterminate bar is ever shown for a static / engine-absent state.
 */
@Composable
fun AnimatedTransferProgress(
    transfer: UiTransfer,
    modifier: Modifier = Modifier,
) {
    if (!transfer.canShowProgress) return

    val motion = rememberMotionValues()
    val target by animateFloatAsState(
        targetValue = transfer.progressFraction,
        animationSpec = tween(
            durationMillis = motion.mediumMs,
            easing = motion.standard,
        ),
        label = "transfer-progress-${transfer.id}",
    )
    LinearProgressIndicator(
        progress = { target },
        modifier = modifier
            .fillMaxWidth()
            .semantics(mergeDescendants = true) {
                val percent = (target * 100f).toInt()
                contentDescription = progressDescription(transfer, percent)
                stateDescription = "$percent%"
            },
    )
}

/**
 * Subtle, one-shot completion celebration.
 *
 * Rendered only for a COMPLETED transfer. The [Animatable]s are keyed by
 * [transferId]; a single `animateTo` runs once when the id first becomes a
 * completed id, then stays at its resting value. There is no repeat policy, so a
 * static completed state does not keep animating or recomposing. Reduced motion
 * jumps straight to the resting value.
 *
 * @param isCompleted true only when the coordinator reports COMPLETED — never
 *   derived from bytes alone, so a partial transfer can never be celebrated.
 */
@Composable
fun CompletionCelebration(
    transferId: String,
    isCompleted: Boolean,
    modifier: Modifier = Modifier,
    content: @Composable (celebrationAlpha: Float, celebrationScale: Float) -> Unit,
) {
    val motion = rememberMotionValues()
    val alpha = remember(transferId) { Animatable(if (motion.reducedMotion) 1f else 0f) }
    val scale = remember(transferId) { Animatable(if (motion.reducedMotion) 1f else 0.92f) }

    LaunchedEffect(transferId, isCompleted, motion.reducedMotion) {
        if (!isCompleted) return@LaunchedEffect
        if (motion.reducedMotion) {
            alpha.snapTo(1f)
            scale.snapTo(1f)
        } else {
            alpha.animateTo(1f, animationSpec = tween(motion.mediumMs, easing = motion.decelerate))
            scale.animateTo(1f, animationSpec = tween(motion.mediumMs, easing = motion.emphasized))
        }
    }

    if (!isCompleted) return

    val restingAlpha = if (motion.reducedMotion) 1f else alpha.value
    val restingScale = if (motion.reducedMotion) 1f else scale.value
    Box(
        modifier = modifier
            .alpha(restingAlpha)
            .scale(restingScale),
    ) {
        content(restingAlpha, restingScale)
    }
}

/**
 * One-shot animated success tick for a genuinely completed transfer.
 *
 * The check path is drawn from a [transferId]-keyed [Animatable], so it fires once
 * per completed transfer and never loops. Reduced motion snaps straight to the final
 * tick. The icon is decorative: the visible "Transfer complete" heading is the
 * accessibility cue, so TalkBack never reads a redundant icon label.
 */
@Composable
fun AnimatedSuccessTick(
    transferId: String,
    isCompleted: Boolean,
    modifier: Modifier = Modifier,
) {
    if (!isCompleted) return

    val motion = rememberMotionValues()
    val drawProgress = remember(transferId) { Animatable(if (motion.reducedMotion) 1f else 0f) }
    LaunchedEffect(transferId, isCompleted, motion.reducedMotion) {
        if (!isCompleted) return@LaunchedEffect
        if (motion.reducedMotion) {
            drawProgress.snapTo(1f)
        } else {
            drawProgress.animateTo(
                1f,
                animationSpec = tween(motion.mediumMs, easing = motion.decelerate),
            )
        }
    }
    val progress = drawProgress.value

    val celebrationColors = WormholeTheme.colorScheme
    CompletionCelebration(transferId, isCompleted, modifier) { alpha, scale ->
        Canvas(
            modifier = Modifier
                .size(72.dp)
                .alpha(alpha * progress)
                .scale(scale)
                .clearAndSetSemantics { },
        ) {
            val colors = celebrationColors
            val cap = StrokeCap.Round
            val strokeWidth = 4.dp.toPx()
            drawCircle(color = colors.primary, radius = size.minDimension * 0.45f)
            val start = Offset(size.width * 0.29f, size.height * 0.52f)
            val mid = Offset(size.width * 0.44f, size.height * 0.67f)
            val end = Offset(size.width * 0.71f, size.height * 0.36f)
            if (progress < 0.5f) {
                val t = (progress / 0.5f).coerceIn(0f, 1f)
                drawLine(
                    color = colors.onPrimary,
                    start = start,
                    end = Offset(lerp(start.x, mid.x, t), lerp(start.y, mid.y, t)),
                    strokeWidth = strokeWidth,
                    cap = cap,
                )
            } else {
                drawLine(colors.onPrimary, start, mid, strokeWidth, cap)
                val t = ((progress - 0.5f) / 0.5f).coerceIn(0f, 1f)
                drawLine(
                    color = colors.onPrimary,
                    start = mid,
                    end = Offset(lerp(mid.x, end.x, t), lerp(mid.y, end.y, t)),
                    strokeWidth = strokeWidth,
                    cap = cap,
                )
            }
        }
    }
}

/**
 * True only for states where a connection is genuinely in progress. Use this to
 * feed [ConnectionStatePulse.active] — never from BLOCKED / IDLE / COMPLETED.
 */
fun isGenuineConnectingState(status: UiTransferStatus): Boolean =
    status == UiTransferStatus.CONNECTING || status == UiTransferStatus.WAITING

/**
 * Truthful connection-state pulse.
 *
 * The infinite transition lives in a dedicated child composable that is only
 * composed while [active] is true AND reduced motion is off. A static state
 * renders a fully static content slot with no ongoing animation. This also keeps
 * the `rememberInfiniteTransition` call site structurally stable: it never moves
 * between compositions as [active] toggles.
 */
@Composable
fun ConnectionStatePulse(
    active: Boolean,
    modifier: Modifier = Modifier,
    content: @Composable (pulseAlpha: Float) -> Unit,
) {
    val motion = rememberMotionValues()
    if (active && !motion.reducedMotion) {
        PulsingContent(durationMs = motion.fastMs * 4, content = content, modifier = modifier)
    } else {
        Box(modifier = modifier.alpha(1f)) { content(1f) }
    }
}

@Composable
private fun PulsingContent(
    durationMs: Int,
    modifier: Modifier,
    content: @Composable (pulseAlpha: Float) -> Unit,
) {
    val infinite = rememberInfiniteTransition(label = "connection-pulse")
    val pulseAlpha by infinite.animateFloat(
        initialValue = 0.45f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMs, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "connection-pulse-alpha",
    )
    Box(modifier = modifier.alpha(pulseAlpha)) { content(pulseAlpha) }
}

/**
 * State-transition container for status copy / badges.
 *
 * Content is keyed by [statusKey], so a stable state produces a stable content key
 * and no recomposition churn. Transitions use the fast motion token; with reduced
 * motion the specs collapse to zero-duration fades (effectively instant).
 */
@Composable
fun AnimatedStatusContent(
    statusKey: Any?,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val motion = rememberMotionValues()
    AnimatedContent(
        targetState = statusKey,
        transitionSpec = {
            fadeIn(animationSpec = tween(motion.fastMs, easing = motion.standard)) togetherWith
                fadeOut(animationSpec = tween(motion.fastMs, easing = motion.standard))
        },
        label = "status-content-${statusKey ?: "none"}",
        modifier = modifier,
    ) {
        content()
    }
}

/**
 * Convenience wrapper: animated truthful progress plus a one-shot completion
 * celebration wired only to a real COMPLETED status. The celebration's visible
 * badge is supplied by the host through [completionContent].
 */
@Composable
fun AnimatedTransferProgressWithCompletion(
    transfer: UiTransfer,
    modifier: Modifier = Modifier,
    completionContent: @Composable (alpha: Float, scale: Float) -> Unit = { _, _ -> },
) {
    AnimatedTransferProgress(transfer = transfer, modifier = modifier)
    CompletionCelebration(
        transferId = transfer.id,
        isCompleted = transfer.status == UiTransferStatus.COMPLETED,
        content = completionContent,
    )
}
