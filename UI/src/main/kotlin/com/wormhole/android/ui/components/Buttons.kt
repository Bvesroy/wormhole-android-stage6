package com.wormhole.android.ui.components

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton as MaterialIconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.Dp
import com.wormhole.android.ui.theme.WormholeTheme

/**
 * Shared token bridge for the reusable component family (Buttons/Inputs/TopBars/Chips).
 *
 * Every value here is derived from [WormholeTheme] tokens — there are no raw colors,
 * dp or sp literals in these component files. Keeping the bridge in one internal object
 * means a token rename in theme/ is a single-file fix.
 *
 * EXTENDED-COLOR ASSUMPTION: A1's `Color.kt` declares `ExtendedColors` (success,
 * warning, danger, onSurfaceDisabled, ...) and documents that they are consumed as
 * `WormholeTheme.extendedColors`. Standard Material 3 roles are read from
 * `WormholeTheme.colorScheme`, which extends (never forks) MaterialTheme.
 */
internal object WormholeComponentTokens {
    /** Material 3 minimum touch target, expressed via the contract's 48dp `xxl` spacing token. */
    val minTouchTarget: Dp
        @Composable get() = WormholeTheme.spacing.xxl

    val iconSize: Dp
        @Composable get() = WormholeTheme.spacing.lg

    val indicatorSize: Dp
        @Composable get() = WormholeTheme.spacing.lg

    val gap: Dp
        @Composable get() = WormholeTheme.spacing.sm

    val buttonShape
        @Composable get() = WormholeTheme.shapes.pill

    val chipShape
        @Composable get() = WormholeTheme.shapes.small

    /** Restrained loading alpha applied to the label while the spinner is visible. */
    const val LoadingLabelAlpha = 0.7f
}

/**
 * Shared semantics for every button variant: a caller-supplied description, an
 * explicit disabled state, and an announced "Loading" state while the spinner is up.
 * Keeping this in one place prevents one variant from silently losing accessibility
 * semantics when its visuals are polished.
 */
private fun Modifier.buttonSemantics(
    contentDescription: String?,
    interactable: Boolean,
    state: WormholeButtonState,
): Modifier = this.semantics {
    // Role and enabled state are already published by the Material 3 primitive;
    // only add the caller's description and the extra loading/disabled hints.
    if (contentDescription != null) this.contentDescription = contentDescription
    if (!interactable) disabled()
    if (state == WormholeButtonState.Loading) stateDescription = "Loading"
}

/** State shared by every button variant. */
enum class WormholeButtonState {
    /** Interactive. */
    Enabled,
    /** Visible but not interactive; semantics marked disabled. */
    Disabled,
    /** Interactive suppressed, spinner shown, label dimmed. */
    Loading,
}

/**
 * Primary call-to-action. Filled accent container with high-contrast content color.
 * Ripple is supplied by the Material 3 [Button] primitive.
 */
@Composable
fun PrimaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    state: WormholeButtonState = WormholeButtonState.Enabled,
    enabled: Boolean = state == WormholeButtonState.Enabled,
    leadingIcon: ImageVector? = null,
    contentDescription: String? = null,
) {
    val colors = WormholeTheme.colorScheme
    val interactable = enabled && state != WormholeButtonState.Disabled && state != WormholeButtonState.Loading
    val labelAlpha by animateFloatAsState(
        targetValue = if (state == WormholeButtonState.Loading) WormholeComponentTokens.LoadingLabelAlpha else 1f,
        animationSpec = androidx.compose.animation.core.tween(
            durationMillis = WormholeTheme.motion.effectiveDuration(WormholeTheme.motion.fast),
            easing = WormholeTheme.motion.standard,
        ),
        label = "primaryButtonLabelAlpha",
    )

    Button(
        onClick = { if (interactable) onClick() },
        enabled = interactable,
        modifier = modifier
            .heightIn(min = WormholeComponentTokens.minTouchTarget)
            .buttonSemantics(contentDescription, interactable, state),
        shape = WormholeComponentTokens.buttonShape,
        colors = ButtonDefaults.buttonColors(
            containerColor = colors.primary,
            contentColor = colors.onPrimary,
            disabledContainerColor = colors.surfaceVariant,
            disabledContentColor = WormholeTheme.extendedColors.onSurfaceDisabled,
        ),
    ) {
        ButtonContent(text, leadingIcon, state, labelAlpha)
    }
}

/**
 * Secondary action. Outlined, tonal-neutral container — used for alternatives to the
 * primary CTA. Ripple is supplied by the Material 3 [OutlinedButton] primitive.
 */
@Composable
fun SecondaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    state: WormholeButtonState = WormholeButtonState.Enabled,
    enabled: Boolean = state == WormholeButtonState.Enabled,
    leadingIcon: ImageVector? = null,
    contentDescription: String? = null,
) {
    val colors = WormholeTheme.colorScheme
    val interactable = enabled && state != WormholeButtonState.Disabled && state != WormholeButtonState.Loading
    val labelAlpha by animateFloatAsState(
        targetValue = if (state == WormholeButtonState.Loading) WormholeComponentTokens.LoadingLabelAlpha else 1f,
        animationSpec = androidx.compose.animation.core.tween(
            durationMillis = WormholeTheme.motion.effectiveDuration(WormholeTheme.motion.fast),
            easing = WormholeTheme.motion.standard,
        ),
        label = "secondaryButtonLabelAlpha",
    )

    OutlinedButton(
        onClick = { if (interactable) onClick() },
        enabled = interactable,
        modifier = modifier
            .heightIn(min = WormholeComponentTokens.minTouchTarget)
            .buttonSemantics(contentDescription, interactable, state),
        shape = WormholeComponentTokens.buttonShape,
        colors = ButtonDefaults.outlinedButtonColors(
            containerColor = colors.surface,
            contentColor = colors.onSurface,
            disabledContainerColor = colors.surfaceVariant,
            disabledContentColor = WormholeTheme.extendedColors.onSurfaceDisabled,
        ),
        border = androidx.compose.foundation.BorderStroke(
            width = WormholeTheme.elevation.low,
            color = colors.outline,
        ),
    ) {
        ButtonContent(text, leadingIcon, state, labelAlpha)
    }
}

/**
 * Tertiary / low-emphasis action. Text-only with token colors. Ripple is supplied by
 * the Material 3 [TextButton] primitive.
 */
@Composable
fun TertiaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    state: WormholeButtonState = WormholeButtonState.Enabled,
    enabled: Boolean = state == WormholeButtonState.Enabled,
    leadingIcon: ImageVector? = null,
    contentDescription: String? = null,
) {
    val colors = WormholeTheme.colorScheme
    val interactable = enabled && state != WormholeButtonState.Disabled && state != WormholeButtonState.Loading
    val labelAlpha by animateFloatAsState(
        targetValue = if (state == WormholeButtonState.Loading) WormholeComponentTokens.LoadingLabelAlpha else 1f,
        animationSpec = androidx.compose.animation.core.tween(
            durationMillis = WormholeTheme.motion.effectiveDuration(WormholeTheme.motion.fast),
            easing = WormholeTheme.motion.standard,
        ),
        label = "tertiaryButtonLabelAlpha",
    )

    TextButton(
        onClick = { if (interactable) onClick() },
        enabled = interactable,
        modifier = modifier
            .heightIn(min = WormholeComponentTokens.minTouchTarget)
            .buttonSemantics(contentDescription, interactable, state),
        shape = WormholeComponentTokens.buttonShape,
        colors = ButtonDefaults.textButtonColors(
            containerColor = colors.surface,
            contentColor = colors.primary,
            disabledContainerColor = colors.surfaceVariant,
            disabledContentColor = WormholeTheme.extendedColors.onSurfaceDisabled,
        ),
    ) {
        ButtonContent(text, leadingIcon, state, labelAlpha)
    }
}

/**
 * Destructive action (cancel / delete). Uses the token `danger` family so it is never
 * confused with the accent CTA. Ripple is supplied by Material 3 [Button].
 */
@Composable
fun DangerButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    state: WormholeButtonState = WormholeButtonState.Enabled,
    enabled: Boolean = state == WormholeButtonState.Enabled,
    leadingIcon: ImageVector? = null,
    contentDescription: String? = null,
) {
    val colors = WormholeTheme.colorScheme
    val extended = WormholeTheme.extendedColors
    val interactable = enabled && state != WormholeButtonState.Disabled && state != WormholeButtonState.Loading
    val labelAlpha by animateFloatAsState(
        targetValue = if (state == WormholeButtonState.Loading) WormholeComponentTokens.LoadingLabelAlpha else 1f,
        animationSpec = androidx.compose.animation.core.tween(
            durationMillis = WormholeTheme.motion.effectiveDuration(WormholeTheme.motion.fast),
            easing = WormholeTheme.motion.standard,
        ),
        label = "dangerButtonLabelAlpha",
    )

    Button(
        onClick = { if (interactable) onClick() },
        enabled = interactable,
        modifier = modifier
            .heightIn(min = WormholeComponentTokens.minTouchTarget)
            .buttonSemantics(contentDescription, interactable, state),
        shape = WormholeComponentTokens.buttonShape,
        colors = ButtonDefaults.buttonColors(
            containerColor = extended.danger,
            contentColor = extended.onDanger,
            disabledContainerColor = colors.surfaceVariant,
            disabledContentColor = extended.onSurfaceDisabled,
        ),
    ) {
        ButtonContent(text, leadingIcon, state, labelAlpha)
    }
}

/**
 * Icon-only action. Enforces a 48dp touch target and requires a contentDescription
 * for screen-reader users. Ripple is supplied by Material 3 [IconButton].
 */
@Composable
fun IconButton(
    imageVector: ImageVector,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    state: WormholeButtonState = WormholeButtonState.Enabled,
    enabled: Boolean = state == WormholeButtonState.Enabled,
    tint: androidx.compose.ui.graphics.Color = WormholeTheme.colorScheme.onSurfaceVariant,
) {
    val interactable = enabled && state != WormholeButtonState.Disabled && state != WormholeButtonState.Loading
    val colors = WormholeTheme.colorScheme

    MaterialIconButton(
        onClick = { if (interactable) onClick() },
        enabled = interactable,
        modifier = modifier
            .size(WormholeComponentTokens.minTouchTarget)
            .semantics(mergeDescendants = true) {
                this.contentDescription = contentDescription
                role = Role.Button
                if (!interactable) disabled()
                if (state == WormholeButtonState.Loading) stateDescription = "Loading"
            },
        colors = IconButtonDefaults.iconButtonColors(
            containerColor = colors.surface,
            contentColor = tint,
            disabledContainerColor = colors.surfaceVariant,
            disabledContentColor = WormholeTheme.extendedColors.onSurfaceDisabled,
        ),
    ) {
        if (state == WormholeButtonState.Loading) {
            WormholeProgressIndicator()
        } else {
            Icon(
                imageVector = imageVector,
                contentDescription = null, // description lives on the button
                modifier = Modifier.size(WormholeComponentTokens.iconSize),
                tint = if (interactable) tint else WormholeTheme.extendedColors.onSurfaceDisabled,
            )
        }
    }
}

/** Label + optional leading icon + loading spinner, shared by all text button variants. */
@Composable
private fun ButtonContent(
    text: String,
    leadingIcon: ImageVector?,
    state: WormholeButtonState,
    labelAlpha: Float,
) {
    if (state == WormholeButtonState.Loading) {
        WormholeProgressIndicator()
    }
    if (leadingIcon != null && state != WormholeButtonState.Loading) {
        Icon(
            imageVector = leadingIcon,
            contentDescription = null,
            modifier = Modifier.size(WormholeComponentTokens.iconSize),
        )
        Spacer(Modifier.width(WormholeComponentTokens.gap))
    }
    Text(
        text = text,
        style = WormholeTheme.typography.labelLarge,
        modifier = Modifier.alpha(labelAlpha),
    )
}

/** Indeterminate spinner sized from tokens, with an accessible label. */
@Composable
internal fun WormholeProgressIndicator() {
    CircularProgressIndicator(
        modifier = Modifier
            .size(WormholeComponentTokens.indicatorSize)
            .semantics {
                contentDescription = "Loading"
            },
        color = WormholeTheme.colorScheme.primary,
        trackColor = WormholeTheme.colorScheme.surfaceVariant,
    )
}
