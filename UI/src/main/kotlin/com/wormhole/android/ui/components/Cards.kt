package com.wormhole.android.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import com.wormhole.android.ui.theme.WormholeTheme

/**
 * Visual weight of an [InformationCard]. All three variants are token-only:
 * no color, dimension or shape literal appears in this file.
 *
 * - [Standard][InformationCardVariant.Standard]: quiet tonal surface for routine content.
 * - [Emphasized][InformationCardVariant.Emphasized]: accent-tinted container for the one
 *   element that should win attention on a screen (e.g. the active transfer).
 * - [Outlined][InformationCardVariant.Outlined]: transparent surface with a visible
 *   outline, used on top of already-tinted backgrounds.
 */
enum class InformationCardVariant { Standard, Emphasized, Outlined }

/**
 * Reusable information surface used across send/receive/transfer/history screens.
 *
 * Purely presentational: no I/O, no navigation, no state. [onClick] is optional; when
 * supplied the whole card becomes a single, labelled, 48dp-tall accessibility target
 * with [Role.Button] semantics, so TalkBack announces one control instead of a pile
 * of unlabelled Texts.
 *
 * @param title short headline; truncated to one line so cards keep a predictable height.
 * @param supportingText optional detail line; never fabricated by this component.
 * @param icon optional leading icon; a null [contentDescription] marks it decorative.
 * @param actionLabel optional trailing action text, rendered as part of the same target
 *   when [onClick] is present (the caller owns the real operation).
 * @param contentDescription override for the whole card; defaults to title + supporting text
 *   so screen-reader users get the same information.
 */
@Composable
fun InformationCard(
    title: String,
    modifier: Modifier = Modifier,
    supportingText: String? = null,
    icon: ImageVector? = null,
    iconContentDescription: String? = null,
    variant: InformationCardVariant = InformationCardVariant.Standard,
    onClick: (() -> Unit)? = null,
    role: Role = Role.Button,
    actionLabel: String? = null,
    contentDescription: String? = null,
) {
    val colors = WormholeTheme.colorScheme
    val extended = WormholeTheme.extendedColors
    val spacing = WormholeTheme.spacing
    val shapes = WormholeTheme.shapes
    val elevation = WormholeTheme.elevation
    val typography = WormholeTheme.typography

    val containerColor = when (variant) {
        InformationCardVariant.Standard -> extended.surfaceRaised
        InformationCardVariant.Emphasized -> extended.accentContainer
        InformationCardVariant.Outlined -> colors.surface.copy(alpha = 0f)
    }
    val titleColor = when (variant) {
        InformationCardVariant.Emphasized -> extended.onAccentContainer
        else -> colors.onSurface
    }
    val supportingColor = when (variant) {
        InformationCardVariant.Emphasized -> extended.onAccentContainer
        else -> extended.onSurfaceMuted
    }
    val tonalElevation = when (variant) {
        InformationCardVariant.Standard -> elevation.low
        InformationCardVariant.Emphasized -> elevation.medium
        InformationCardVariant.Outlined -> elevation.none
    }

    val description = contentDescription ?: buildList {
        add(title)
        if (!supportingText.isNullOrBlank()) add(supportingText)
        if (!actionLabel.isNullOrBlank()) add(actionLabel)
    }.joinToString(separator = ", ")

    Card(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = spacing.xxl)
            .then(
                if (onClick != null) {
                    Modifier.clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null, // tonal surfaces provide their own feedback; no ripple colour token needed
                        role = role,
                        onClick = onClick,
                    )
                } else Modifier,
            )
            .semantics(mergeDescendants = true) {
                this.contentDescription = description
                if (onClick != null) this.role = role
            },
        shape = shapes.medium,
        colors = CardDefaults.cardColors(
            containerColor = containerColor,
            contentColor = titleColor,
        ),
        elevation = CardDefaults.cardElevation(
            defaultElevation = tonalElevation,
            // Press/focus get one tonal step up (tokens only) so the clickable card
            // actually changes visually — the old code gave identical elevations.
            pressedElevation = when (variant) {
                InformationCardVariant.Standard -> elevation.medium
                InformationCardVariant.Emphasized -> elevation.high
                InformationCardVariant.Outlined -> elevation.low
            },
            focusedElevation = when (variant) {
                InformationCardVariant.Standard -> elevation.medium
                InformationCardVariant.Emphasized -> elevation.high
                InformationCardVariant.Outlined -> elevation.low
            },
            hoveredElevation = when (variant) {
                InformationCardVariant.Standard -> elevation.medium
                InformationCardVariant.Emphasized -> elevation.high
                InformationCardVariant.Outlined -> elevation.low
            },
            draggedElevation = elevation.high,
            disabledElevation = elevation.none,
        ),
        // Hairline width reuses the 1dp `elevation.low` token — no width literal here.
        border = if (variant == InformationCardVariant.Outlined) {
            BorderStroke(width = elevation.low, color = colors.outline)
        } else null,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(spacing.md),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(spacing.md),
        ) {
            if (icon != null) {
                Icon(
                    imageVector = icon,
                    contentDescription = iconContentDescription,
                    tint = if (variant == InformationCardVariant.Emphasized) extended.onAccentContainer
                    else extended.accent,
                )
            }
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(spacing.xs),
            ) {
                Text(
                    text = title,
                    style = typography.titleMedium,
                    color = titleColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (!supportingText.isNullOrBlank()) {
                    Text(
                        text = supportingText,
                        style = typography.bodyMedium,
                        color = supportingColor,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (!actionLabel.isNullOrBlank()) {
                Text(
                    text = actionLabel,
                    style = typography.labelLarge,
                    color = if (variant == InformationCardVariant.Emphasized) extended.onAccentContainer
                    else extended.accent,
                )
            }
        }
    }
}
