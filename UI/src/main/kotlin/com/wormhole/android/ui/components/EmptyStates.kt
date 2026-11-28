package com.wormhole.android.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import com.wormhole.android.ui.model.UiFailure
import com.wormhole.android.ui.model.UiMappers
import com.wormhole.android.ui.theme.WormholeIcons
import com.wormhole.android.ui.theme.WormholeTheme

/*
 * A4 — empty / unavailable states (UI/STAGE7_CONTRACT.md §3, §4).
 *
 * Every screen has an empty state. This component provides a single, consistent
 * layout with four parts: illustration slot, title, message, and optional action.
 *
 * Truthfulness: the message is supplied by the owning screen/ViewModel from real
 * state (e.g. UiMappers.failureGuidance for ENGINE_UNAVAILABLE). This component
 * never fabricates a reason, a count, a code, or a success.
 *
 * Styling: WormholeTheme tokens only. The illustration is a slot, so no icon or
 * drawable is hardcoded here; the caller supplies it.
 */

/**
 * Generic empty state.
 *
 * @param title short heading; exposed with `heading` semantics.
 * @param message explanation of why there is nothing to show. Must be real copy
 *   from the caller, never generated here.
 * @param actionLabel optional single primary action label. When null, no button
 *   is composed (an empty state with no available action stays honest).
 * @param onAction invoked only when the action is present and clicked.
 * @param illustration optional decorative illustration slot; it is hidden from
 *   screen readers by default because the title/message carry the meaning.
 * @param leadingIcon optional canonical icon rendered above the title when no custom
 *   [illustration] is supplied. Defaults to null so all existing call sites render
 *   exactly as before — adding it is opt-in and cannot break a caller.
 */
@Composable
fun EmptyState(
    title: String,
    message: String,
    modifier: Modifier = Modifier,
    illustration: (@Composable () -> Unit)? = null,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
    leadingIcon: ImageVector? = null,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(WormholeTheme.spacing.xl),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        if (illustration != null) {
            androidx.compose.foundation.layout.Box(
                modifier = Modifier
                    .padding(bottom = WormholeTheme.spacing.lg)
                    .clearAndSetSemantics { },
            ) {
                illustration()
            }
        } else if (leadingIcon != null) {
            Icon(
                imageVector = leadingIcon,
                contentDescription = null, // decorative; title/message carry the meaning
                modifier = Modifier
                    .padding(bottom = WormholeTheme.spacing.lg)
                    .size(WormholeComponentTokens.indicatorSize)
                    .clearAndSetSemantics { },
                tint = WormholeTheme.extendedColors.onSurfaceMuted,
            )
        }

        Text(
            text = title,
            style = WormholeTheme.typography.titleLarge,
            color = WormholeTheme.colorScheme.onSurface,
            textAlign = TextAlign.Center,
            modifier = Modifier.semantics { heading() },
        )

        Text(
            text = message,
            style = WormholeTheme.typography.bodyMedium,
            color = WormholeTheme.extendedColors.onSurfaceMuted,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(top = WormholeTheme.spacing.sm),
        )

        if (actionLabel != null && onAction != null) {
            // Reuse the shared CTA so the empty-state action gets the same 48dp
            // target, pill shape, disabled handling and token colors as every other
            // primary action in the app.
            PrimaryButton(
                text = actionLabel,
                onClick = onAction,
                modifier = Modifier.padding(top = WormholeTheme.spacing.lg),
            )
        }
    }
}

/**
 * Honest engine-unavailable empty state for the current Stage 6/7 reality.
 *
 * Uses the canonical, secret-free guidance from UiMappers; never claims a transfer
 * can start, never shows a code, never shows a progress bar.
 */
@Composable
fun EngineUnavailableEmptyState(
    modifier: Modifier = Modifier,
    onOpenSettings: (() -> Unit)? = null,
) {
    EmptyState(
        title = "Transfers unavailable",
        message = UiMappers.failureGuidance(UiFailure.ENGINE_UNAVAILABLE),
        modifier = modifier,
        leadingIcon = WormholeIcons.Error,
        actionLabel = if (onOpenSettings != null) "Open Settings" else null,
        onAction = onOpenSettings,
    )
}
