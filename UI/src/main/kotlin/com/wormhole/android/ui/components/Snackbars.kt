package com.wormhole.android.ui.components

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarData
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import com.wormhole.android.ui.theme.WormholeIcons
import com.wormhole.android.ui.theme.WormholeTheme

/** Visual intent of a one-shot message. */
enum class WormholeSnackbarVariant { Neutral, Success, Error }

/** Remembered across configuration changes; host real ViewModel effects into it. */
@Composable
fun rememberWormholeSnackbarHostState(): SnackbarHostState = remember { SnackbarHostState() }

/**
 * Shows one-shot messages with optional real actions. Pure presentation: callers pass
 * text/actionLabel from a ViewModel [com.wormhole.android.ui.model.UiEffect.Message].
 * When no actionLabel exists, no button is rendered — there are no dead controls.
 */
@Composable
fun WormholeSnackbarHost(
    hostState: SnackbarHostState,
    modifier: Modifier = Modifier,
    variant: WormholeSnackbarVariant = WormholeSnackbarVariant.Neutral,
) {
    SnackbarHost(
        hostState = hostState,
        modifier = modifier,
        snackbar = { data -> WormholeSnackbar(data = data, variant = variant) },
    )
}

/** Single snackbar surface with Wormhole token styling and a >=48dp action target. */
@Composable
fun WormholeSnackbar(
    data: SnackbarData,
    modifier: Modifier = Modifier,
    variant: WormholeSnackbarVariant = WormholeSnackbarVariant.Neutral,
) {
    val spacing = WormholeTheme.spacing
    val shapes = WormholeTheme.shapes
    val typography = WormholeTheme.typography
    val colors = WormholeTheme.colorScheme
    val extended = WormholeTheme.extendedColors

    val containerColor: Color
    val contentColor: Color
    val actionColor: Color
    val leadingIcon: androidx.compose.ui.graphics.vector.ImageVector
    when (variant) {
        WormholeSnackbarVariant.Neutral -> {
            containerColor = colors.inverseSurface
            contentColor = colors.inverseOnSurface
            actionColor = extended.accent
            leadingIcon = WormholeIcons.Info
        }
        WormholeSnackbarVariant.Success -> {
            containerColor = extended.successContainer
            // `onSuccess` is the foreground for the solid success fill, not for this
            // wash; onSurface is the AA-safe pairing (same as StatusIndicators).
            contentColor = colors.onSurface
            actionColor = extended.success
            leadingIcon = WormholeIcons.Completed
        }
        WormholeSnackbarVariant.Error -> {
            containerColor = extended.dangerContainer
            contentColor = colors.onSurface
            actionColor = extended.danger
            leadingIcon = WormholeIcons.Error
        }
    }

    Snackbar(
        modifier = modifier.semantics(mergeDescendants = true) {
            contentDescription = buildList {
                add(data.visuals.message)
                if (data.visuals.actionLabel != null) add(data.visuals.actionLabel)
            }.joinToString(separator = ", ")
        },
        action = {
            val actionLabel = data.visuals.actionLabel
            if (actionLabel != null) {
                TextButton(
                    onClick = { data.performAction() },
                    modifier = Modifier.heightIn(min = spacing.xxl),
                ) {
                    Text(
                        text = actionLabel,
                        style = typography.labelLarge,
                        color = actionColor,
                    )
                }
            }
        },
        shape = shapes.medium,
        containerColor = containerColor,
        contentColor = contentColor,
        actionContentColor = actionColor,
    ) {
        Row(
            modifier = Modifier.padding(vertical = spacing.sm),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = leadingIcon,
                contentDescription = null, // the message carries the meaning
                modifier = Modifier
                    .padding(end = spacing.sm)
                    .size(WormholeComponentTokens.iconSize),
                tint = actionColor,
            )
            Text(
                text = data.visuals.message,
                style = typography.bodyMedium,
                color = contentColor,
            )
        }
    }
}

/** Convenience: a finite, honest duration for one-shot effects. */
val WormholeSnackbarDuration: SnackbarDuration = SnackbarDuration.Short
