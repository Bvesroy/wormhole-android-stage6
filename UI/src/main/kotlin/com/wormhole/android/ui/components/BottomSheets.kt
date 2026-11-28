package com.wormhole.android.ui.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import com.wormhole.android.ui.model.UiSelectedItem
import com.wormhole.android.ui.theme.WormholeIcons
import com.wormhole.android.ui.theme.WormholeTheme
import kotlinx.coroutines.launch

/** One option in a [SelectionBottomSheet]. Pure presentation data; no mock defaults. */
data class SelectionOption(
    val key: String,
    val label: String,
    val supportingText: String? = null,
    val icon: ImageVector? = null,
)

/**
 * Single-choice selection sheet.
 *
 * Dismissible by back/Escape, scrim tap, and drag. Selecting an option calls
 * [onSelected] then [onDismiss]; the caller owns the real state change. Every row is
 * at least 48dp tall, carries RadioButton semantics, and merges its label for
 * TalkBack. Nothing is written to storage here.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SelectionBottomSheet(
    title: String,
    options: List<SelectionOption>,
    selectedKey: String?,
    onSelected: (SelectionOption) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val spacing = WormholeTheme.spacing
    val shapes = WormholeTheme.shapes
    val typography = WormholeTheme.typography
    val colors = WormholeTheme.colorScheme
    val extended = WormholeTheme.extendedColors
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()

    fun dismiss() {
        scope.launch { sheetState.hide() }.invokeOnCompletion { onDismiss() }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        modifier = modifier,
        shape = shapes.large,
        containerColor = extended.surfaceRaised,
        contentColor = colors.onSurface,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = spacing.lg)
                .padding(bottom = spacing.lg),
            verticalArrangement = Arrangement.spacedBy(spacing.sm),
        ) {
            Text(
                text = title,
                style = typography.titleLarge,
                color = colors.onSurface,
                modifier = Modifier.padding(vertical = spacing.sm),
            )
            options.forEach { option ->
                val isSelected = option.key == selectedKey
                val description = buildList {
                    add(option.label)
                    if (!option.supportingText.isNullOrBlank()) add(option.supportingText)
                }.joinToString(separator = ", ")
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = spacing.xxl)
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            role = Role.RadioButton,
                            onClick = {
                                onSelected(option)
                                dismiss()
                            },
                        )
                        .semantics(mergeDescendants = true) {
                            this.selected = isSelected
                            contentDescription = description
                        }
                        .padding(vertical = spacing.sm),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(spacing.md),
                ) {
                    if (option.icon != null) {
                        Icon(
                            imageVector = option.icon,
                            contentDescription = null,
                            tint = extended.accent,
                        )
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = option.label,
                            style = typography.bodyLarge,
                            color = colors.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (!option.supportingText.isNullOrBlank()) {
                            Text(
                                text = option.supportingText,
                                style = typography.bodySmall,
                                color = extended.onSurfaceMuted,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    RadioButton(selected = isSelected, onClick = null)
                }
            }
        }
    }
}

/**
 * Read-only list of files offered for sending, shown during selection/feedback.
 * No file handles are opened here; [UiSelectedItem] carries only a safe display label
 * and an opaque key. Tapping a row reports it to the caller via [onItemClick].
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FileListBottomSheet(
    title: String,
    items: List<UiSelectedItem>,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    onItemClick: ((UiSelectedItem) -> Unit)? = null,
    emptyMessage: String = "No files selected",
) {
    val spacing = WormholeTheme.spacing
    val shapes = WormholeTheme.shapes
    val typography = WormholeTheme.typography
    val colors = WormholeTheme.colorScheme
    val extended = WormholeTheme.extendedColors
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = false)

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        modifier = modifier,
        shape = shapes.large,
        containerColor = extended.surfaceRaised,
        contentColor = colors.onSurface,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = spacing.lg)
                .padding(bottom = spacing.lg),
            verticalArrangement = Arrangement.spacedBy(spacing.sm),
        ) {
            Text(
                text = title,
                style = typography.titleLarge,
                color = colors.onSurface,
                modifier = Modifier.padding(vertical = spacing.sm),
            )
            if (items.isEmpty()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = spacing.xxl)
                        .padding(vertical = spacing.md),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(spacing.sm),
                ) {
                    Icon(
                        imageVector = WormholeIcons.File,
                        contentDescription = null, // the message carries the meaning
                        modifier = Modifier.size(WormholeComponentTokens.iconSize),
                        tint = extended.onSurfaceMuted,
                    )
                    Text(
                        text = emptyMessage,
                        style = typography.bodyMedium,
                        color = extended.onSurfaceMuted,
                    )
                }
            } else {
                items.forEach { item ->
                    val description = listOfNotNull(
                        item.displayName,
                        item.mimeType,
                        "${item.sizeBytes} bytes",
                    ).joinToString(separator = ", ")
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = spacing.xxl)
                            .then(
                                if (onItemClick != null) {
                                    Modifier.clickable(
                                        interactionSource = remember { MutableInteractionSource() },
                                        indication = null,
                                        role = Role.Button,
                                        onClick = { onItemClick(item) },
                                    )
                                } else Modifier,
                            )
                            .semantics(mergeDescendants = true) {
                                contentDescription = description
                            }
                            .padding(vertical = spacing.sm),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = item.displayName,
                            style = typography.bodyLarge,
                            color = colors.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        Text(
                            text = item.mimeType.orEmpty(),
                            style = typography.bodySmall,
                            color = extended.onSurfaceMuted,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}

/** Token-only drag handle. Uses colour/shape tokens; dimensions come from spacing scale. */
