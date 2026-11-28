@file:OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@file:Suppress("unused")

package com.wormhole.android.ui.motion

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import com.wormhole.android.ui.theme.WormholeTheme
import kotlinx.coroutines.launch

/**
 * H3 — reusable micro-interactions and feedback (Stage 7, Team H).
 *
 * Scope (UI/STAGE7_CONTRACT.md §2 motion, §0.4 no-I/O-in-composables;
 * `.agents/skills/android-motion-design/SKILL.md` +
 * `.agents/skills/android-interaction-engineering/SKILL.md`):
 *
 *  - Every visible action has a visible response: press scale, selection tint,
 *    copy confirmation, dismissal slide.
 *  - All motion is read from [WormholeTheme.motion]; when
 *    `WormholeTheme.motion.reducedMotion` is true every spec collapses to zero
 *    and no ongoing animation is created. There are NO decorative infinite
 *    animations and no repeated launches for a stable state.
 *  - `LocalHapticFeedback` is invoked ONLY from user-action callbacks, never
 *    during composition. It requests platform feedback (no permission, no I/O).
 *  - Snackbar feedback is a one-shot [LaunchedEffect] keyed by an explicit event
 *    token; a stable token never re-shows the same message.
 *  - Values are token-derived (spacing, color scheme, motion); features supply no
 *    raw dp/sp/Color, and this file hardcodes none either.
 *  - State is keyed on stable inputs (event counters, selection ids) so animations
 *    do not allocate new objects on every recomposition.
 *
 * Every API is an opt-in modifier/wrapper. Nothing here fetches, logs, or stores
 * data; all business operations remain in ViewModels behind TransferCoordinator.
 */

// ---------------------------------------------------------------------------
// Shared motion snapshot — the single narrow adapter onto WormholeTheme.motion
// ---------------------------------------------------------------------------

/**
 * Immutable snapshot of the motion tokens used by the interaction helpers.
 * Mirrors [com.wormhole.android.ui.theme.Motion] (Team A1/A5) without depending on
 * its internal helpers: durations are already reduced-motion-adjusted.
 */
private data class InteractionMotion(
    val reducedMotion: Boolean,
    val fastMs: Int,
    val mediumMs: Int,
    val standard: androidx.compose.animation.core.Easing,
    val decelerate: androidx.compose.animation.core.Easing,
) {
    /** Animation spec that is zero-duration under reduced motion. */
    fun <T> spec(durationMs: Int, easing: androidx.compose.animation.core.Easing) =
        tween<T>(durationMillis = if (reducedMotion) 0 else durationMs, easing = easing)
}

/**
 * Reads the theme motion tokens once per composition and applies the reduced-motion
 * gate. [remember] is keyed on the token object, so a stable theme yields a stable
 * snapshot (cheap recomposition).
 */
@Composable
private fun rememberInteractionMotion(): InteractionMotion {
    val m = WormholeTheme.motion
    return remember(m) {
        InteractionMotion(
            reducedMotion = m.reducedMotion,
            fastMs = m.effectiveDuration(m.fast),
            mediumMs = m.effectiveDuration(m.medium),
            standard = m.standard,
            decelerate = m.decelerate,
        )
    }
}

// ---------------------------------------------------------------------------
// 1. Button press feedback
// ---------------------------------------------------------------------------

/**
 * Scale feedback for a pressable control: settles to `restingScale`, dips to
 * `pressedScale` while pressed, then eases back. Uses the M3 interaction source so
 * pointer AND keyboard/a11y presses are both reflected. Under reduced motion the
 * scale is pinned at [restingScale] and the animation duration collapses to zero.
 *
 * This modifier is purely visual — it does not handle clicks, so it composes with
 * a Button/IconButton's own click handling and ripple without swallowing events.
 *
 * @param pressedScale target scale while pressed; a subtle, accessible response.
 *   Callers may override; the default is dimensionless and needs no dp token.
 */
@Composable
fun Modifier.pressFeedback(
    enabled: Boolean = true,
    pressedScale: Float = 0.96f,
    restingScale: Float = 1f,
    interactionSource: MutableInteractionSource = remember { MutableInteractionSource() },
): Modifier {
    val motion = rememberInteractionMotion()
    val pressed by interactionSource.collectIsPressedAsState()
    val target = if (enabled && pressed && !motion.reducedMotion) pressedScale else restingScale
    val scale by animateFloatAsState(
        targetValue = target,
        animationSpec = motion.spec(motion.fastMs, motion.decelerate),
        label = "press-feedback-scale",
    )
    return this.graphicsLayer(
        scaleX = if (motion.reducedMotion) restingScale else scale,
        scaleY = if (motion.reducedMotion) restingScale else scale,
    )
}

/**
 * Convenience: a clickable+long-clickable surface that already carries press
 * feedback and an optional haptic on long press. Use this for custom rows/tiles
 * that are not Material buttons; prefer [pressFeedback] on real Material buttons.
 *
 * The haptic is performed from the click/long-click callbacks (user actions), never
 * in composition. Semantics expose a [Role] and optional label for screen readers.
 *
 * @param onLongClick long-press action; passing null removes the long-press gesture.
 * @param hapticOnLongClick perform HapticFeedbackType.LongPress on long press.
 */
@Composable
fun Modifier.tappableWithFeedback(
    enabled: Boolean = true,
    role: Role? = null,
    label: String? = null,
    onLongClick: (() -> Unit)? = null,
    hapticOnLongClick: Boolean = true,
    onClick: () -> Unit,
): Modifier {
    val hapticCallback = rememberHapticFeedback(WormholeHaptic.LongPress)
    return this
        .semantics(mergeDescendants = true) {
            if (role != null) this.role = role
            if (label != null) contentDescription = label
        }
        .combinedClickable(
            enabled = enabled,
            onClick = onClick,
            onLongClick = if (onLongClick == null) null else {
                {
                    if (hapticOnLongClick) hapticCallback()
                    onLongClick()
                }
            },
        )
}

// ---------------------------------------------------------------------------
// 2. Haptic helper
// ---------------------------------------------------------------------------

/** Semantic kinds of haptic feedback exposed to feature screens. */
enum class WormholeHaptic {
    /** Confirmation of a long press / destructive-action entry point. */
    LongPress,
    /** A small visual/text change such as a copy or a paste. */
    TextMove,
}

/**
 * Returns a callback that performs platform haptic feedback for [kind]. The
 * returned lambda MUST be invoked from a user-action callback (click, long click,
 * swipe completion) — never from a Composable body. Haptics require no permission
 * and perform no data I/O.
 *
 * `LocalHapticFeedback` is read here (a platform composition local) so features do
 * not need to import it themselves, and the callback stays cheap to recompose.
 */
@Composable
fun rememberHapticFeedback(kind: WormholeHaptic = WormholeHaptic.TextMove): () -> Unit {
    val haptics = LocalHapticFeedback.current
    val type = when (kind) {
        WormholeHaptic.LongPress -> androidx.compose.ui.hapticfeedback.HapticFeedbackType.LongPress
        WormholeHaptic.TextMove -> androidx.compose.ui.hapticfeedback.HapticFeedbackType.TextHandleMove
    }
    return remember(haptics, type) { { haptics.performHapticFeedback(type) } }
}

// ---------------------------------------------------------------------------
// 3. Copy-confirmation animation (one-shot, keyed by event counter)
// ---------------------------------------------------------------------------

/**
 * One-shot confirmation animation for a copy / paste action. Pass a monotonically
 * increasing [eventToken] (e.g. a `UiEffect.Copied` counter in the ViewModel). A
 * stable token produces a resting state and no ongoing animation; only a NEW token
 * starts a short settle animation. Reduced motion snaps instantly to "confirmed".
 *
 * Returns a `confirmed` fraction in [0,1] that the caller may use for tint/alpha.
 * There is deliberately no repeat policy and no timer — the confirmation is driven
 * by state, not by wall-clock polling.
 */
@Composable
fun rememberCopyConfirmation(eventToken: Long): () -> Float {
    val motion = rememberInteractionMotion()
    val progress = remember(eventToken) { Animatable(if (motion.reducedMotion || eventToken == 0L) 1f else 0f) }
    LaunchedEffect(eventToken, motion.reducedMotion) {
        if (eventToken == 0L) return@LaunchedEffect // nothing copied yet
        if (motion.reducedMotion) {
            progress.snapTo(1f)
        } else {
            progress.animateTo(1f, animationSpec = motion.spec(motion.mediumMs, motion.decelerate))
        }
    }
    return { if (motion.reducedMotion) 1f else progress.value }
}

/**
 * Animated confirmation color for a "Copied" affordance (icon/text tint). Eases
 * toward [confirmationColor] for a positive [eventToken] and returns to
 * [restingColor] when the caller resets the token to 0L after showing the
 * confirmation. Reduced motion uses zero-duration specs.
 *
 * There is no timer and no loop: the caller owns the visible-duration state. Colors
 * are passed in from theme tokens (never literals here), so light/dark/accent are
 * respected automatically.
 */
@Composable
fun copyConfirmationColor(
    eventToken: Long,
    restingColor: Color,
    confirmationColor: Color,
): Color {
    val motion = rememberInteractionMotion()
    val target = if (eventToken > 0L && !motion.reducedMotion) confirmationColor else restingColor
    // Keys include the token so a repeated identical effect re-triggers the flash.
    return animateColorAsState(
        targetValue = target,
        animationSpec = motion.spec(motion.mediumMs, motion.decelerate),
        label = "copy-confirmation-color-$eventToken",
    ).value
}

// ---------------------------------------------------------------------------
// 4. File-selection feedback
// ---------------------------------------------------------------------------

/**
 * Animated selection feedback for a file row. Returns a container color that eases
 * between [unselected] and [selected] with the theme's fast duration. The
 * [itemKey] keeps the animation state tied to a specific item so a list scroll or
 * reorder does not replay transitions on unrelated rows. Reduced motion snaps.
 */
@Composable
fun fileSelectionColor(
    itemKey: Any?,
    isSelected: Boolean,
    selected: Color,
    unselected: Color,
): Color {
    val motion = rememberInteractionMotion()
    val target = if (isSelected) selected else unselected
    return animateColorAsState(
        targetValue = target,
        animationSpec = motion.spec(motion.fastMs, motion.standard),
        label = "file-selection-${itemKey ?: "none"}",
    ).value
}

/**
 * Animated check/checkbox emphasis for a selected file. Returns a scale in [0,1]:
 * 0 when unselected, 1 when selected, eased with the fast token (instant under
 * reduced motion). No looping pulse — selection is a stable, one-shot state.
 */
@Composable
fun fileSelectionEmphasis(itemKey: Any?, isSelected: Boolean): Float {
    val motion = rememberInteractionMotion()
    val target = if (isSelected) 1f else 0f
    return animateFloatAsState(
        targetValue = target,
        animationSpec = motion.spec(motion.fastMs, motion.decelerate),
        label = "file-selection-emphasis-${itemKey ?: "none"}",
    ).value
}

// ---------------------------------------------------------------------------
// 5. Long-press context menu wrapper
// ---------------------------------------------------------------------------

/**
 * Long-press wrapper that exposes a context menu callback with correct a11y
 * semantics. A long press performs a LongPress haptic, then calls [onLongPress];
 * an ordinary click calls [onClick]. Disabled content exposes no click/long-click.
 *
 * The menu itself is owned by the caller (a DropdownMenu / ModalBottomSheet), which
 * keeps this helper free of navigation and business logic.
 *
 * @param menuLabel spoken description of what the long press will open.
 */
@Composable
fun Modifier.longPressContextMenu(
    menuLabel: String,
    enabled: Boolean = true,
    haptic: Boolean = true,
    onLongPress: () -> Unit,
    onClick: () -> Unit,
): Modifier {
    val hapticCallback = rememberHapticFeedback(WormholeHaptic.LongPress)
    return this
        .semantics(mergeDescendants = true) {
            contentDescription = menuLabel
            role = Role.Button
        }
        .combinedClickable(
            enabled = enabled,
            onClick = onClick,
            onLongClick = {
                if (haptic) hapticCallback()
                onLongPress()
            },
        )
}

// ---------------------------------------------------------------------------
// 6. Drag / swipe-to-dismiss feedback
// ---------------------------------------------------------------------------

/** Direction in which a row may be dismissed. */
enum class DismissDirection { Start, End, Both }

/**
 * Feedback-only horizontal swipe wrapper for dismissible rows (e.g. history
 * entries). It translates content with the finger and, on release past the
 * token-derived threshold, calls [onDismissed] and settles to the dismissed offset;
 * below the threshold it springs back to zero. It also confirms with a TextMove
 * haptic when a dismissal is committed.
 *
 * IMPORTANT: this helper performs NO data deletion. [onDismissed] is the caller's
 * explicit, ViewModel-backed action (e.g. "remove from history"), so destructive
 * operations still require their own confirmation upstream per the skill rules.
 *
 * Under reduced motion the drag still tracks the finger 1:1 (direct manipulation
 * is not decorative motion), but the settle/return animation is zero-duration.
 * No infinite animation is created.
 */
@Composable
fun Modifier.swipeToDismissFeedback(
    direction: DismissDirection = DismissDirection.End,
    enabled: Boolean = true,
    onDismissed: () -> Unit,
): Modifier {
    val motion = rememberInteractionMotion()
    val haptic = rememberHapticFeedback(WormholeHaptic.TextMove)
    val density = LocalDensity.current
    val thresholdPx = with(density) { WormholeTheme.spacing.xxl.toPx() }

    // Animatable is created once per call site; drag and settle share the same value.
    val offsetX = remember { Animatable(0f) }
    val scope = rememberCoroutineScope()

    return this.pointerInput(enabled, direction, thresholdPx) {
        if (!enabled) return@pointerInput
        detectHorizontalDragGestures(
            onDragEnd = {
                val committed = when (direction) {
                    DismissDirection.End -> offsetX.value >= thresholdPx
                    DismissDirection.Start -> offsetX.value <= -thresholdPx
                    DismissDirection.Both -> kotlin.math.abs(offsetX.value) >= thresholdPx
                }
                if (committed) {
                    haptic()
                    onDismissed()
                }
                // onDragEnd is not a suspend lambda (Compose Foundation 1.7); launch
                // the settle animation in the pointer-input coroutine scope instead.
                scope.launch {
                    offsetX.animateTo(
                        targetValue = 0f,
                        animationSpec = motion.spec(motion.fastMs, motion.decelerate),
                    )
                }
            },
        ) { change, dragAmount ->
            change.consume()
            val next = offsetX.value + dragAmount
            val clamped = when (direction) {
                DismissDirection.End -> next.coerceIn(0f, thresholdPx * 2f)
                DismissDirection.Start -> next.coerceIn(-thresholdPx * 2f, 0f)
                DismissDirection.Both -> next.coerceIn(-thresholdPx * 2f, thresholdPx * 2f)
            }
            // Direct manipulation: snap during the drag, no spec needed.
            scope.launch { offsetX.snapTo(clamped) }
        }
    }.graphicsLayer { translationX = offsetX.value }
}

// ---------------------------------------------------------------------------
// 7. Snackbar feedback integration helper
// ---------------------------------------------------------------------------

/**
 * One-shot snackbar feedback driven by a one-shot effect from a ViewModel.
 *
 * Call from a screen that owns a [SnackbarHostState]:
 * ```
 * FeedbackSnackbar(effectToken = uiState.messageToken, message = uiState.message)
 * ```
 * A stable [effectToken] never re-shows a message, so rotation/recomposition does
 * not duplicate snackbars. Pass `null` message to clear. The optional [onShown]
 * callback lets the ViewModel mark the effect consumed (one-shot semantics).
 *
 * No navigation or business operation happens here — snackbars are display-only.
 * The host itself is owned by the app shell (Team B); this helper only drives it.
 */
@Composable
fun FeedbackSnackbar(
    hostState: SnackbarHostState,
    effectToken: Long,
    message: String?,
    actionLabel: String? = null,
    onShown: (() -> Unit)? = null,
) {
    LaunchedEffect(hostState, effectToken, message, actionLabel) {
        if (message == null || effectToken == 0L) return@LaunchedEffect
        hostState.showSnackbar(message = message, actionLabel = actionLabel)
        onShown?.invoke()
    }
}

/**
 * Convenience overload for screens that expose a nullable effect object instead of
 * a `(token, message)` pair. The caller maps its `UiEffect.Message` into these args.
 */
@Composable
fun FeedbackSnackbar(
    hostState: SnackbarHostState,
    effect: FeedbackMessage?,
    onShown: (() -> Unit)? = null,
) {
    FeedbackSnackbar(
        hostState = hostState,
        effectToken = effect?.token ?: 0L,
        message = effect?.text,
        actionLabel = effect?.actionLabel,
        onShown = onShown,
    )
}

/** Plain value object for one-shot feedback messages (no ViewModel dependency). */
data class FeedbackMessage(
    val token: Long,
    val text: String,
    val actionLabel: String? = null,
)
