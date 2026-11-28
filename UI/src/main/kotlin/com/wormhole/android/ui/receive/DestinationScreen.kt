package com.wormhole.android.ui.receive

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.wormhole.android.ui.model.UiFailure
import com.wormhole.android.ui.model.UiMappers
import com.wormhole.android.ui.model.UiSettings
import com.wormhole.android.ui.theme.WormholeIcons
import com.wormhole.android.ui.theme.WormholeTheme
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow

/*
 * ============================================================================
 * VIEWMODEL CONTRACT FOR D4 (ReceiveViewModel) — expected shape, not owned here
 * ============================================================================
 *
 * D4 owns `ui/.../receive/ReceiveViewModel.kt`. This screen is deliberately
 * stateless: it observes one StateFlow and a one-shot effect Flow and reports
 * intent through callbacks. All SAF result validation, persistable-grant
 * checking, writability probing and coordinator calls belong to D4 behind the
 * UI-local seam below. Never inject mock data into production; a fake
 * coordinator is allowed only in previews/tests.
 *
 *   class ReceiveViewModel(
 *       coordinator: ReceiveCoordinator,   // UI-local mirror of TransferCoordinator
 *       settings: SettingsRepository,      // UI/.../settings/SettingsUiState.kt:73
 *   ) : ViewModel() {
 *       val destinationState: StateFlow<DestinationUiState>
 *       val destinationEffects: SharedFlow<DestinationUiEffect>
 *
 *       fun onDestinationTreeSelected(uri: Uri?)      // from rememberOpenDocumentTreeLauncher
 *       fun onUseDefaultDestination()                 // UiSettings.defaultDestinationLabel
 *       fun onConfirmDestination()                    // validate -> createReceive(ReceiveRequest)
 *       fun onBackToCodeEntry()
 *       fun onEffectConsumed(effect: DestinationUiEffect)
 *   }
 *
 * Required D4 behavior (this file performs none of it):
 *   - SAF ACTION_OPEN_DOCUMENT_TREE result arrives as an opaque `content://` Uri.
 *     Call `safeDestinationLabel(uri)` below for the ONLY label shown to the user,
 *     then let the platform SAF adapter validate/persist the write grant. The UI
 *     never receives, parses, logs or displays a filesystem path.
 *   - Writability is verified by the ViewModel/platform adapter (a real
 *     `requireWritable` check before any stream is opened), then published as
 *     `DestinationUiState.Writable`. A failure is published as
 *     `DestinationUiState.Invalid` with a secret-free fixed message; URI strings
 *     and provider error text must never be interpolated.
 *   - `UiSettings.defaultDestinationLabel` (real, sanitized preference) seeds
 *     `DestinationUiState.Choosing.defaultLabel`; it is an opaque label only.
 *   - On confirm, call `coordinator.createReceive(ReceiveRequest(destinationLabel =
 *     safeDestinationLabel(...)))` and observe the resulting snapshot. When the
 *     coordinator reports `BLOCKED_ENGINE_UNAVAILABLE`, publish
 *     `DestinationUiState.Blocked(failure = ENGINE_UNAVAILABLE)`; no transfer is
 *     simulated and no success is fabricated.
 *   - Map all failures with `UiMappers.failure(...)` / `UiMappers.failureGuidance(...)`
 *     only (UiMappers.kt:28-68). No custom mapping, no raw exception messages.
 *
 * Activity Result rule: `@Composable rememberOpenDocumentTreeLauncher(...)` below
 * only *registers* the ACTION_OPEN_DOCUMENT_TREE contract. It launches it solely
 * from the "Choose folder" button click, i.e. on explicit user action. It never
 * requests any Android permission (SAF grants come from the picker itself).
 */

/** Truthful, secret-free destination-selection state emitted by D4. */
sealed interface DestinationUiState {
    /** Initial state; [defaultLabel] is the opaque preference label (or null). */
    data class Choosing(
        val defaultLabel: String? = null,
        val selectedLabel: String? = null,
        val isChecking: Boolean = false,
    ) : DestinationUiState

    /** A folder was selected and the ViewModel verified it is writable. */
    data class Writable(val label: String) : DestinationUiState

    /**
     * A selection was rejected (not writable, revoked grant, malformed result).
     * [message] is a fixed, secret-free string; never a URI/path/provider message.
     */
    data class Invalid(val message: String, val failure: UiFailure = UiFailure.STORAGE) : DestinationUiState

    /**
     * Honest engine-absent state (Stage 6/7 reality). The selected label may be
     * shown, but no transfer is started and no success is rendered.
     */
    data class Blocked(
        val label: String? = null,
        val failure: UiFailure = UiFailure.ENGINE_UNAVAILABLE,
    ) : DestinationUiState
}

/** One-shot effects emitted by D4 (snackbar / navigation). */
sealed interface DestinationUiEffect {
    data class Message(val text: String) : DestinationUiEffect
    data object NavigateToCodeEntry : DestinationUiEffect
}

/** User intents reported by this screen to D4. */
interface DestinationActions {
    /**
     * Notification that the user tapped "Choose folder". The picker itself is
     * launched by `rememberOpenDocumentTreeLauncher` in this file; D4 must NOT
     * launch a second picker. Implement this as "user intent observed" (e.g. to
     * reset a prior error). The actual result arrives via `onTreeSelected`.
     */
    fun onChooseFolder()
    /** Reuse [UiSettings.defaultDestinationLabel] if one is set. */
    fun onUseDefaultDestination()
    /** Validate the selection and create the receive transfer. */
    fun onConfirmDestination()
    /** Leave the destination step. */
    fun onBack()
}

/**
 * Registers the SAF `ACTION_OPEN_DOCUMENT_TREE` Activity Result contract.
 *
 * Registration happens at composition time, but the picker is launched ONLY
 * through the returned callback, which this file wires to an explicit button
 * click. A cancelled picker delivers `null`; the owner must treat that as "no
 * change" and must not invent a selection. The returned `Uri` is handed straight
 * to D4 for validation — nothing here reads a path, opens a stream, or logs it.
 */
@Composable
fun rememberOpenDocumentTreeLauncher(
    onTreeSelected: (Uri?) -> Unit,
): () -> Unit {
    val launcher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree(),
        onResult = onTreeSelected,
    )
    return { launcher.launch(null) }
}

/**
 * Derives the ONLY user-visible label for a SAF tree result, without a
 * `ContentResolver` query, a filesystem path or any logging.
 *
 * The tree URI's last segment is treated as an untrusted *hint* (the same
 * approach as `DocumentManager`'s fallback at platform/storage/DocumentManager.kt:111-117):
 * the document-id portion after the last `:` is kept, separators/control chars
 * are stripped, path-like and URI-like strings are rejected, and the result is
 * capped. It is a display label, never a locator; the actual URI stays behind
 * the ViewModel/platform boundary. Callers must NOT log the input or result.
 */
fun safeDestinationLabel(uri: Uri?): String {
    val raw = uri?.lastPathSegment
        ?.replace("%2F", "", ignoreCase = true)
        ?.replace("%5C", "", ignoreCase = true)
        ?.substringAfterLast(':')
        ?.trim()
        .orEmpty()
    if (raw.isEmpty() || looksLikePathOrScheme(raw)) return "Selected folder"
    return raw
        .replace('/', ' ')
        .replace('\\', ' ')
        .replace('\n', ' ')
        .replace('\r', ' ')
        .filter { it.code >= 0x20 && it.code != 0x7f }
        .trim()
        .take(MAX_LABEL_LENGTH)
        .ifEmpty { "Selected folder" }
}

private const val MAX_LABEL_LENGTH = 120

private fun looksLikePathOrScheme(value: String): Boolean {
    if (value.contains('/') || value.contains('\\') || value.contains('@')) return true
    val colon = value.indexOf(':')
    return colon in 1..10 && value.substring(0, colon).all { it.isLetterOrDigit() }
}

/**
 * Receive destination step.
 *
 * Shows the default destination preference as an OPAQUE label, the current
 * validated selection, honest writability/blocked states, and an explicit
 * "Choose folder" action. No filesystem path, URI text, stream, permission
 * request, network or crypto operation occurs in this composable.
 *
 * @param state current durable state from D4's ReceiveViewModel.
 * @param settings current persisted settings; only `defaultDestinationLabel` is consumed.
 * @param actions user intents forwarded to D4.
 * @param onTreeSelected receives the raw SAF tree `Uri` for D4 validation; this
 *   composable never displays or logs it.
 */
@Composable
fun DestinationScreen(
    state: StateFlow<DestinationUiState>,
    settings: StateFlow<UiSettings>,
    actions: DestinationActions,
    onTreeSelected: (Uri?) -> Unit,
    modifier: Modifier = Modifier,
    effects: Flow<DestinationUiEffect>? = null,
    onEffect: (DestinationUiEffect) -> Unit = {},
    onSnackbar: ((String) -> Unit)? = null,
) {
    val uiState by state.collectAsStateWithLifecycle()
    val current = uiState // local copy enables smart casts in `when` branches
    val currentSettings by settings.collectAsStateWithLifecycle()

    val launchTreePicker = rememberOpenDocumentTreeLauncher(onTreeSelected)

    if (effects != null) {
        androidx.compose.runtime.LaunchedEffect(effects) {
            effects.collect { effect ->
                if (effect is DestinationUiEffect.Message && onSnackbar != null) {
                    onSnackbar(effect.text)
                }
                onEffect(effect)
            }
        }
    }

    val colors = WormholeTheme.colorScheme
    val type = WormholeTheme.typography
    val space = WormholeTheme.spacing
    val shapes = WormholeTheme.shapes
    val elevation = WormholeTheme.elevation
    val extended = WormholeTheme.extendedColors

    val defaultLabel = (uiState as? DestinationUiState.Choosing)?.defaultLabel
        ?: currentSettings.defaultDestinationLabel

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = space.lg, vertical = space.xl),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(space.md),
    ) {
        Text(
            text = "Choose where to save",
            style = type.headlineMedium,
            color = colors.onSurface,
            modifier = Modifier.fillMaxWidth(),
        )
        Text(
            text = "Pick a folder. Only its name is shown — the location itself stays private.",
            style = type.bodyMedium,
            color = colors.onSurfaceVariant,
            modifier = Modifier.fillMaxWidth(),
        )

        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = shapes.medium,
            colors = CardDefaults.cardColors(containerColor = colors.surface),
            elevation = CardDefaults.cardElevation(defaultElevation = elevation.low),
        ) {
            Column(
                modifier = Modifier.padding(space.lg),
                verticalArrangement = Arrangement.spacedBy(space.sm),
            ) {
                Text(
                    text = "Default destination",
                    style = type.labelLarge,
                    color = colors.onSurfaceVariant,
                )
                Text(
                    text = defaultLabel?.takeIf { it.isNotBlank() } ?: "Ask every time",
                    style = type.bodyLarge,
                    color = colors.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )

                val selectedLabel = when (uiState) {
                    is DestinationUiState.Writable -> (uiState as DestinationUiState.Writable).label
                    is DestinationUiState.Blocked -> (uiState as DestinationUiState.Blocked).label
                    else -> null
                }
                if (selectedLabel != null) {
                    Text(
                        text = "Selected folder",
                        style = type.labelLarge,
                        color = colors.onSurfaceVariant,
                    )
                    Text(
                        text = selectedLabel,
                        style = type.bodyLarge,
                        color = colors.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.semantics {
                            contentDescription = "Selected folder: $selectedLabel"
                        },
                    )
                }

                val current = uiState
                when (current) {
                    is DestinationUiState.Choosing -> if (current.isChecking) {
                        StatusRow(
                            icon = WormholeIcons.Info,
                            text = "Checking that the folder can be written to…",
                            tint = colors.onSurfaceVariant,
                            textStyle = type.bodySmall,
                            space = space,
                        )
                    } else {
                        StatusRow(
                            icon = WormholeIcons.Info,
                            text = "Pick a folder below, or use the saved default. You can change this before confirming.",
                            tint = colors.onSurfaceVariant,
                            textStyle = type.bodySmall,
                            space = space,
                        )
                    }
                    is DestinationUiState.Writable -> StatusRow(
                        icon = WormholeIcons.Completed,
                        text = "This folder is ready to receive files.",
                        tint = extended.success,
                        textStyle = type.bodySmall,
                        space = space,
                    )
                    is DestinationUiState.Invalid -> StatusRow(
                        icon = WormholeIcons.Error,
                        text = current.message,
                        tint = colors.error,
                        textStyle = type.bodySmall,
                        space = space,
                    )
                    is DestinationUiState.Blocked -> StatusRow(
                        icon = WormholeIcons.Error,
                        text = UiMappers.failureGuidance(current.failure),
                        tint = colors.error,
                        textStyle = type.bodyMedium,
                        space = space,
                    )
                }
            }
        }

        FilledTonalButton(
            onClick = {
                launchTreePicker()
                actions.onChooseFolder()
            },
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = space.xxl)
                .semantics { contentDescription = "Choose a folder using the system picker" },
            shape = shapes.pill,
        ) {
            // Decorative: the "Choose folder" label names the action.
            Icon(
                imageVector = WormholeIcons.Folder,
                contentDescription = null,
                modifier = Modifier.size(space.lg),
            )
            Spacer(Modifier.size(space.sm))
            Text("Choose folder")
        }

        if (defaultLabel != null) {
            TextButton(
                onClick = actions::onUseDefaultDestination,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = space.xxl)
                    .semantics { contentDescription = "Use the saved default destination" },
            ) {
                Icon(
                    imageVector = WormholeIcons.Folder,
                    contentDescription = null,
                    modifier = Modifier.size(space.lg),
                )
                Spacer(Modifier.size(space.sm))
                Text("Use default destination")
            }
        }

        val canConfirm = uiState is DestinationUiState.Writable
        Button(
            onClick = actions::onConfirmDestination,
            enabled = canConfirm,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = space.xxl)
                .semantics { contentDescription = "Receive into the selected folder" },
            shape = shapes.pill,
        ) {
            Icon(
                imageVector = WormholeIcons.Link,
                contentDescription = null,
                modifier = Modifier.size(space.lg),
            )
            Spacer(Modifier.size(space.sm))
            Text("Receive here")
        }
        TextButton(
            onClick = actions::onBack,
            modifier = Modifier
                .heightIn(min = space.xxl)
                .semantics { contentDescription = "Go back to code entry" },
        ) {
            Icon(
                imageVector = WormholeIcons.Back,
                contentDescription = null,
                modifier = Modifier.size(space.lg),
            )
            Spacer(Modifier.size(space.sm))
            Text("Back")
        }

        Spacer(Modifier.heightIn(min = space.sm))
        Text(
            text = "Transfers require a working transfer engine. If it is unavailable in this build, receiving is blocked rather than simulated.",
            style = type.bodySmall,
            color = colors.onSurfaceVariant,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

/**
 * Token-only status line: a decorative semantic icon followed by the real status
 * text. The icon never carries information on its own, so it is hidden from screen
 * readers while the merged row announces the visible [text].
 */
@Composable
internal fun StatusRow(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    text: String,
    tint: androidx.compose.ui.graphics.Color,
    textStyle: androidx.compose.ui.text.TextStyle,
    space: com.wormhole.android.ui.theme.Spacing,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .semantics(mergeDescendants = true) { },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(space.sm),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null, // decorative; the status text is authoritative
            modifier = Modifier.size(space.lg),
            tint = tint,
        )
        Text(
            text = text,
            style = textStyle,
            color = tint,
        )
    }
}
