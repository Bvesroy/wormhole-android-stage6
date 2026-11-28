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
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.window.DialogProperties
import com.wormhole.android.ui.theme.WormholeIcons
import com.wormhole.android.ui.theme.WormholeTheme

/**
 * The two destructive operations are deliberately distinct. "Remove history record"
 * only hides a row in the local history; "delete file" destroys user data on disk.
 * They MUST NOT share a confirmation label or a scope description — the caller selects
 * the exact scope here and the dialog renders the matching warning.
 */
enum class DestructiveAction {
    /** Remove one record from local transfer history. The transferred file is untouched. */
    REMOVE_HISTORY_RECORD,

    /** Delete the actual file from storage. Irreversible. */
    DELETE_FILE,
}

private data class DestructiveCopy(val warning: String, val acknowledgement: String)

@Composable
private fun DestructiveAction.copy(): DestructiveCopy = when (this) {
    DestructiveAction.REMOVE_HISTORY_RECORD -> DestructiveCopy(
        warning = "This removes the record from history. The transferred file will not be deleted.",
        acknowledgement = "I understand the history record will be removed.",
    )
    DestructiveAction.DELETE_FILE -> DestructiveCopy(
        warning = "This permanently deletes the file from this device. This cannot be undone.",
        acknowledgement = "I understand the file will be permanently deleted.",
    )
}

/**
 * General-purpose confirmation surface.
 *
 * Destructive actions ([destructiveAction] != null) require an explicit, separate
 * acknowledgement before [onConfirm] becomes enabled. Back/Escape and outside taps
 * dismiss the dialog (no accidental data loss), and the confirm button is disabled
 * until the acknowledgement is checked. Non-destructive confirmations behave as a
 * normal two-button dialog.
 *
 * No I/O happens here: [onConfirm] is the caller's real operation, invoked at most
 * once per acknowledgement. No mock content is generated.
 *
 * @param title short, specific headline.
 * @param message factual body text; callers must not fabricate progress or success.
 * @param confirmLabel action verb; for destructive scopes use the exact action, e.g.
 *   "Remove history record" or "Delete file".
 * @param dismissLabel cancel label, defaults to "Cancel".
 */
@Composable
fun ConfirmationDialog(
    title: String,
    message: String,
    confirmLabel: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    dismissLabel: String = "Cancel",
    destructiveAction: DestructiveAction? = null,
) {
    val spacing = WormholeTheme.spacing
    val typography = WormholeTheme.typography
    val colors = WormholeTheme.colorScheme
    val extended = WormholeTheme.extendedColors
    var acknowledged by remember { mutableStateOf(false) }

    val requiresAcknowledgement = destructiveAction != null
    val confirmEnabled = !requiresAcknowledgement || acknowledged
    val dangerColor = if (destructiveAction != null) extended.danger else colors.primary

    AlertDialog(
        modifier = modifier.semantics(mergeDescendants = true) {
            contentDescription = listOf(title, message).joinToString(separator = ", ")
        },
        onDismissRequest = onDismiss,
        confirmButton = {
            TextButton(
                onClick = {
                    if (confirmEnabled) {
                        acknowledged = false
                        onConfirm()
                    }
                },
                enabled = confirmEnabled,
                modifier = Modifier.heightIn(min = spacing.xxl),
            ) {
                Text(
                    text = confirmLabel,
                    style = typography.labelLarge,
                    color = dangerColor,
                )
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.heightIn(min = spacing.xxl),
            ) {
                Text(text = dismissLabel, style = typography.labelLarge)
            }
        },
        title = {
            Text(
                text = title,
                style = typography.headlineSmall,
                color = if (destructiveAction != null) extended.danger else colors.onSurface,
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(spacing.md)) {
                Text(text = message, style = typography.bodyMedium, color = colors.onSurface)
                if (destructiveAction != null) {
                    val copy = destructiveAction.copy()
                    Text(
                        text = copy.warning,
                        style = typography.bodyMedium,
                        color = extended.danger,
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = spacing.xxl)
                            .clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                                role = Role.Checkbox,
                                onClick = { acknowledged = !acknowledged },
                            )
                            .semantics(mergeDescendants = true) {
                                contentDescription = copy.acknowledgement
                            },
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(spacing.sm),
                    ) {
                        // Static indicator: the parent row owns the single toggle so
                        // taps on the checkbox cannot fire twice and cancel out.
                        Checkbox(checked = acknowledged, onCheckedChange = null)
                        Text(
                            text = copy.acknowledgement,
                            style = typography.bodyMedium,
                            color = colors.onSurface,
                        )
                    }
                }
            }
        },
        shape = WormholeTheme.shapes.large,
        containerColor = extended.surfaceRaised,
        tonalElevation = WormholeTheme.elevation.high,
        iconContentColor = colors.onSurfaceVariant,
        titleContentColor = if (destructiveAction != null) extended.danger else colors.onSurface,
        textContentColor = colors.onSurfaceVariant,
        properties = DialogProperties(
            dismissOnBackPress = true,
            dismissOnClickOutside = !requiresAcknowledgement,
            usePlatformDefaultWidth = true,
        ),
    )
}

/**
 * Error surface for a failed operation. Purely informational: one dismiss action.
 * [failureLabel] is a human-readable failure category supplied by the ViewModel
 * (e.g. from UiFailure); this component never invents an error or a recovery.
 */
@Composable
fun ErrorDialog(
    title: String,
    message: String,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    failureLabel: String? = null,
    dismissLabel: String = "OK",
) {
    val spacing = WormholeTheme.spacing
    val typography = WormholeTheme.typography
    val colors = WormholeTheme.colorScheme
    val extended = WormholeTheme.extendedColors

    AlertDialog(
        modifier = modifier,
        onDismissRequest = onDismiss,
        confirmButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.heightIn(min = spacing.xxl),
            ) {
                Text(text = dismissLabel, style = typography.labelLarge, color = extended.danger)
            }
        },
        title = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = WormholeIcons.Error,
                    contentDescription = null, // title text carries the meaning
                    modifier = Modifier
                        .padding(end = spacing.sm)
                        .size(WormholeComponentTokens.iconSize),
                    tint = extended.danger,
                )
                Text(text = title, style = typography.headlineSmall, color = extended.danger)
            }
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(spacing.sm)) {
                if (!failureLabel.isNullOrBlank()) {
                    Text(
                        text = failureLabel,
                        style = typography.labelLarge,
                        color = extended.onDanger,
                    )
                }
                Text(text = message, style = typography.bodyMedium, color = colors.onSurface)
            }
        },
        shape = WormholeTheme.shapes.large,
        containerColor = extended.surfaceRaised,
        tonalElevation = WormholeTheme.elevation.high,
        properties = DialogProperties(
            dismissOnBackPress = true,
            dismissOnClickOutside = true,
            usePlatformDefaultWidth = true,
        ),
    )
}
