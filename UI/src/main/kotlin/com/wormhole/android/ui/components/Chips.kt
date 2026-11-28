package com.wormhole.android.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import com.wormhole.android.ui.model.UiTransferStatus
import com.wormhole.android.ui.theme.WormholeTheme

/**
 * Visual treatment for a status chip. Colors are resolved from ExtendedColors tokens
 * at the call site — no Color literals are stored here.
 */
private data class StatusStyle(val label: String, val container: Color, val content: Color)

@Composable
private fun UiTransferStatus.style(): StatusStyle {
    val c = WormholeTheme.colorScheme
    val x = WormholeTheme.extendedColors
    return when (this) {
        UiTransferStatus.PREPARING -> StatusStyle("Preparing", c.surfaceVariant, c.onSurfaceVariant)
        UiTransferStatus.WAITING -> StatusStyle("Waiting", x.accentContainer, x.onAccentContainer)
        UiTransferStatus.CONNECTING -> StatusStyle("Connecting", x.accentContainer, x.onAccentContainer)
        UiTransferStatus.TRANSFERRING -> StatusStyle("Transferring", x.accentContainer, x.onAccentContainer)
        UiTransferStatus.COMPLETED -> StatusStyle("Completed", x.successContainer, c.onSurface)
        UiTransferStatus.FAILED -> StatusStyle("Failed", x.dangerContainer, x.danger)
        UiTransferStatus.CANCELLED -> StatusStyle("Cancelled", c.surfaceVariant, c.onSurfaceVariant)
        UiTransferStatus.INTERRUPTED -> StatusStyle("Interrupted", x.warningContainer, x.warning)
        // Honest, specific copy — never a generic "success-adjacent" label.
        UiTransferStatus.BLOCKED -> StatusStyle("Blocked — engine unavailable", x.dangerContainer, x.danger)
    }
}

/**
 * Read-only status chip. Renders the canonical [UiTransferStatus] as a truthful label
 * and token-derived tonal colors. The BLOCKED state reads "Blocked — engine unavailable"
 * — never a completed/success state, matching the engine-unavailable reality in the contract.
 */
@Composable
fun StatusChip(
    status: UiTransferStatus,
    modifier: Modifier = Modifier,
    compact: Boolean = false,
) {
    val style = status.style()
    val space = WormholeTheme.spacing
    Surface(
        modifier = modifier
            .heightIn(min = WormholeComponentTokens.minTouchTarget)
            .semantics(mergeDescendants = true) {
                contentDescription = "Status: ${style.label}"
            },
        shape = WormholeComponentTokens.chipShape,
        color = style.container,
        contentColor = style.content,
        tonalElevation = WormholeTheme.elevation.none,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = space.sm, vertical = space.xs),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(space.xs),
        ) {
            if (!compact) {
                // The canonical status icon (from StatusIndicators) replaces the old
                // colour-only dot, so every chip state is distinguishable by shape too.
                Icon(
                    imageVector = presentationOf(status).icon,
                    contentDescription = null, // the chip label carries the meaning
                    modifier = Modifier.size(WormholeComponentTokens.iconSize / 2),
                    tint = style.content,
                )
            }
            Text(text = style.label, style = WormholeTheme.typography.labelMedium)
        }
    }
}

/**
 * Selectable category/filter chip. Selection state is owned by the caller; the ripple
 * comes from the Foundation `clickable` modifier, 48dp target is enforced, and the
 * selected state is announced via contentDescription + Role.Checkbox semantics.
 */
@Composable
fun CategoryChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    enabled: Boolean = true,
) {
    val colors = WormholeTheme.colorScheme
    val extended = WormholeTheme.extendedColors
    val space = WormholeTheme.spacing
    val container = if (selected) extended.accentContainer else colors.surfaceVariant
    val content = if (selected) extended.onAccentContainer else colors.onSurface
    val description = if (selected) "$label, selected" else label

    Row(
        modifier = modifier
            .heightIn(min = WormholeComponentTokens.minTouchTarget)
            .background(color = container, shape = WormholeComponentTokens.chipShape)
            .clickable(enabled = enabled, onClick = onClick)
            .semantics(mergeDescendants = true) {
                this.contentDescription = description
                role = Role.Checkbox
            }
            .padding(horizontal = space.md, vertical = space.xs),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(space.xs),
    ) {
        if (icon != null) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                modifier = Modifier.size(WormholeComponentTokens.iconSize),
                tint = content,
            )
        }
        Text(text = label, style = WormholeTheme.typography.labelMedium, color = content)
    }
}
