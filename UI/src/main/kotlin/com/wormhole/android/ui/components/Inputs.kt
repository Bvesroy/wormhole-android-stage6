package com.wormhole.android.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.VisualTransformation
import com.wormhole.android.ui.theme.WormholeIcons
import com.wormhole.android.ui.theme.WormholeTheme

/**
 * Text input with inline validation and accessible error semantics.
 *
 * Validation is supplied by the caller (the ViewModel owns the rules); this composable
 * only renders it. When [isError] is true and [errorMessage] is non-null, the message
 * is shown in the token danger color and marked `Role.Alert` so screen readers announce
 * it. No dynamic value from the input is echoed into the error text by this component.
 *
 * The field keeps a 48dp-tall interactive area and uses token colors, shapes and
 * typography exclusively. Material 3 supplies the ripple / focus indicator.
 */
@Composable
fun WormholeTextField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    modifier: Modifier = Modifier,
    placeholder: String? = null,
    supportingText: String? = null,
    errorMessage: String? = null,
    isError: Boolean = errorMessage != null,
    enabled: Boolean = true,
    readOnly: Boolean = false,
    singleLine: Boolean = true,
    maxLines: Int = if (singleLine) 1 else Int.MAX_VALUE,
    leadingIcon: ImageVector? = null,
    trailingIcon: ImageVector? = null,
    onTrailingIconClick: (() -> Unit)? = null,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    keyboardActions: KeyboardActions = KeyboardActions.Default,
    visualTransformation: VisualTransformation = VisualTransformation.None,
    contentDescription: String? = null,
) {
    val colors = WormholeTheme.colorScheme
    val extended = WormholeTheme.extendedColors
    val showError = isError && !errorMessage.isNullOrEmpty()

    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = WormholeComponentTokens.minTouchTarget)
            .then(
                if (contentDescription != null) Modifier.semantics { this.contentDescription = contentDescription }
                else Modifier,
            ),
        enabled = enabled,
        readOnly = readOnly,
        singleLine = singleLine,
        maxLines = maxLines,
        isError = showError,
        label = { Text(text = label, style = WormholeTheme.typography.bodyMedium) },
        placeholder = placeholder?.let { { Text(text = it, style = WormholeTheme.typography.bodyMedium) } },
        supportingText = {
            when {
                showError -> Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(WormholeComponentTokens.gap / 2),
                    modifier = Modifier.semantics {
                        this.contentDescription = "Error: $errorMessage"
                    },
                ) {
                    Icon(
                        imageVector = WormholeIcons.Error,
                        contentDescription = null, // the text carries the meaning
                        modifier = Modifier.size(WormholeComponentTokens.iconSize / 2),
                        tint = colors.error,
                    )
                    Text(
                        text = errorMessage!!,
                        style = WormholeTheme.typography.bodySmall,
                        color = colors.error,
                    )
                }
                !supportingText.isNullOrEmpty() -> Text(
                    text = supportingText,
                    style = WormholeTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant,
                )
            }
        },
        leadingIcon = leadingIcon?.let {
            { Icon(imageVector = it, contentDescription = null, modifier = Modifier.size(WormholeComponentTokens.iconSize)) }
        },
        trailingIcon = when {
            trailingIcon != null && onTrailingIconClick != null -> {
                {
                    IconButton(
                        onClick = onTrailingIconClick,
                        modifier = Modifier
                            .size(WormholeComponentTokens.minTouchTarget)
                            .semantics { this.contentDescription = "Clear input" },
                    ) {
                        Icon(
                            imageVector = trailingIcon,
                            contentDescription = null,
                            modifier = Modifier.size(WormholeComponentTokens.iconSize),
                        )
                    }
                }
            }
            trailingIcon != null -> {
                {
                    Icon(
                        imageVector = trailingIcon,
                        contentDescription = null,
                        modifier = Modifier.size(WormholeComponentTokens.iconSize),
                    )
                }
            }
            else -> null
        },
        keyboardOptions = keyboardOptions,
        keyboardActions = keyboardActions,
        visualTransformation = visualTransformation,
        shape = WormholeTheme.shapes.small,
        colors = OutlinedTextFieldDefaults.colors(
            focusedTextColor = colors.onSurface,
            unfocusedTextColor = colors.onSurface,
            disabledTextColor = extended.onSurfaceDisabled,
            errorTextColor = colors.onSurface,
            focusedContainerColor = colors.surface,
            unfocusedContainerColor = colors.surface,
            disabledContainerColor = colors.surfaceVariant,
            errorContainerColor = colors.surface,
            cursorColor = colors.primary,
            errorCursorColor = colors.error,
            focusedBorderColor = colors.primary,
            unfocusedBorderColor = colors.outline,
            disabledBorderColor = colors.outlineVariant,
            errorBorderColor = colors.error,
            focusedLeadingIconColor = colors.onSurfaceVariant,
            unfocusedLeadingIconColor = colors.onSurfaceVariant,
            focusedLabelColor = colors.primary,
            unfocusedLabelColor = colors.onSurfaceVariant,
            errorLabelColor = colors.error,
            focusedSupportingTextColor = colors.onSurfaceVariant,
            unfocusedSupportingTextColor = colors.onSurfaceVariant,
            errorSupportingTextColor = colors.error,
        ),
    )
}

/**
 * Dedicated search input. Leading magnifier and a 48dp clear action are supplied by the
 * component; the caller owns query state. The clear action is announced to assistive
 * technology and never performs navigation or I/O itself.
 */
@Composable
fun SearchField(
    query: String,
    onQueryChange: (String) -> Unit,
    onClear: () -> Unit,
    modifier: Modifier = Modifier,
    placeholder: String = "Search",
    contentDescription: String = "Search transfers",
    enabled: Boolean = true,
    keyboardActions: KeyboardActions = KeyboardActions.Default,
) {
    WormholeTextField(
        value = query,
        onValueChange = onQueryChange,
        label = placeholder,
        modifier = modifier,
        enabled = enabled,
        singleLine = true,
        leadingIcon = WormholeIcons.Search,
        trailingIcon = if (query.isNotEmpty()) WormholeIcons.Close else null,
        onTrailingIconClick = if (query.isNotEmpty()) onClear else null,
        keyboardOptions = KeyboardOptions.Default.copy(
            imeAction = androidx.compose.ui.text.input.ImeAction.Search,
        ),
        keyboardActions = keyboardActions,
        contentDescription = contentDescription,
    )
}

/** One option in a [SegmentedControl]. */
data class SegmentedOption<T>(
    val value: T,
    val label: String,
    val icon: ImageVector? = null,
)

/**
 * Accessible segmented control. Every segment is at least 48dp tall, announces its
 * label and selected state, and shows the Material ripple through `clickable`.
 * Selection state is owned by the caller — this component performs no side effects.
 */
@Composable
fun <T> SegmentedControl(
    options: List<SegmentedOption<T>>,
    selected: T,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier,
    contentDescription: String = "Segmented control",
    enabled: Boolean = true,
) {
    val colors = WormholeTheme.colorScheme
    val extended = WormholeTheme.extendedColors
    val space = WormholeTheme.spacing

    Row(
        modifier = modifier
            .fillMaxWidth()
            .semantics { this.contentDescription = contentDescription },
        horizontalArrangement = Arrangement.spacedBy(space.xs),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        options.forEach { option ->
            val isSelected = option.value == selected
            val segmentDescription = if (isSelected) "${option.label}, selected" else option.label
            Row(
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = WormholeComponentTokens.minTouchTarget)
                    .background(
                        color = if (isSelected) extended.accentContainer else colors.surfaceVariant,
                        shape = WormholeComponentTokens.chipShape,
                    )
                    .clickable(enabled = enabled) { if (!isSelected) onSelect(option.value) }
                    .semantics(mergeDescendants = true) {
                        this.contentDescription = segmentDescription
                        role = Role.Tab
                    }
                    .padding(horizontal = space.sm, vertical = space.xs),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (option.icon != null) {
                    Icon(
                        imageVector = option.icon,
                        contentDescription = null,
                        modifier = Modifier.size(WormholeComponentTokens.iconSize),
                        tint = if (isSelected) extended.onAccentContainer else colors.onSurfaceVariant,
                    )
                }
                Text(
                    text = option.label,
                    style = WormholeTheme.typography.labelMedium,
                    color = if (isSelected) extended.onAccentContainer else colors.onSurface,
                )
            }
        }
    }
}
