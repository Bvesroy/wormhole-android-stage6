package com.wormhole.android.ui.receive

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.wormhole.android.ui.model.ConnectionPhase
import com.wormhole.android.ui.model.UiFailure
import com.wormhole.android.ui.model.UiMappers
import com.wormhole.android.ui.theme.WormholeIcons
import com.wormhole.android.ui.theme.WormholeTheme
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collect

/*
 * ============================================================================
 * VIEWMODEL CONTRACT FOR D4 (ReceiveViewModel) — expected shape, not owned here
 * ============================================================================
 *
 * D4 owns `ui/.../receive/ReceiveViewModel.kt`. This screen is deliberately
 * stateless: it consumes a StateFlow and a one-shot effect Flow, and reports
 * user intent through callbacks. D4 must wire these to the real
 * `TransferCoordinator` (ANDROID/CONTRACTS.md §2). Never inject mock data into
 * production; fake coordinators are allowed only in previews/tests.
 *
 *   class ReceiveViewModel(coordinator: TransferCoordinator) : ViewModel() {
 *       val codeEntryState: StateFlow<CodeEntryUiState>
 *       val codeEntryEffects: SharedFlow<CodeEntryUiEffect>
 *
 *       fun onCodeChanged(raw: String)        // store trimmed input; never log it
 *       fun onSubmitCode()                    // validate -> coordinator.createReceive(...)
 *       fun onPasteRequested()                // clipboard read belongs to ViewModel/Activity
 *       fun onScanRequested()                 // emit OpenQrScanner effect; request CAMERA only here
 *       fun onScanDenied()                    // set scanDenied=true; manual entry stays available
 *       fun onScanResult(scanned: String)     // scanned code is an alternate representation
 *       fun onCancel()                        // cancel pending connection, return to receive home
 *       fun onEffectConsumed(effect: CodeEntryUiEffect)
 *   }
 *
 * Coordinator mapping D4 must perform (no custom mapping in this file):
 *   - coordinator.createReceive(ReceiveRequest(code = validated.raw)) returns transfer id.
 *   - coordinator.events / transfers -> ConnectionPhase:
 *       CONNECTING/NEGOTIATING -> phase CONNECTING/NEGOTIATING
 *       WAITING_FOR_ACCEPT     -> WAITING_FOR_PEER
 *       connected + offer      -> CONNECTED (then navigate D2 incoming offer UI)
 *   - FailureCategory -> UiFailure via UiMappers.failure(...); message text via
 *     UiMappers.failureGuidance(...) only. Never echo codes, keys, paths or URIs.
 *   - BLOCKED_ENGINE_UNAVAILABLE -> CodeEntryUiState.Blocked(failure = ENGINE_UNAVAILABLE).
 *
 * Camera rule (UI/STAGE7_CONTRACT.md §12): no camera permission is requested by
 * this composable. The scan button only reports intent. D4/D5 own the
 * `RememberRequestPermission`/ActivityResult scanner and report denial through
 * `scanDenied` state; manual entry remains fully usable at all times.
 *
 * QR rule: a scanned code is just another way to type the same
 * `nameplate-rest` string. No new protocol, no fabricated code when the engine
 * is absent (engine absence is rendered as Blocked, not as a generated code).
 */

/** Result of the offline, secret-free grammar check for a Wormhole code. */
sealed interface CodeValidation {
    data object Valid : CodeValidation
    data class Invalid(val reason: String) : CodeValidation
}

/**
 * Receive-side error taxonomy. Messages are fixed strings; no dynamic data from
 * the code, peer or filesystem is ever interpolated, logged or sent to analytics.
 */
sealed interface CodeEntryError {
    data object InvalidCode : CodeEntryError
    data object ExpiredSession : CodeEntryError
    data object PeerRejected : CodeEntryError
    data class ConnectionFailed(val failure: UiFailure) : CodeEntryError
}

/** Single source of truth for the code-entry portion of the receive flow. */
sealed interface CodeEntryUiState {
    val input: String
    val engineAvailable: Boolean
    val scanDenied: Boolean

    data class Editing(
        override val input: String,
        override val engineAvailable: Boolean = true,
        override val scanDenied: Boolean = false,
    ) : CodeEntryUiState

    data class Connecting(
        override val input: String,
        val phase: ConnectionPhase,
        override val engineAvailable: Boolean = true,
        override val scanDenied: Boolean = false,
    ) : CodeEntryUiState

    data class Failed(
        override val input: String,
        val error: CodeEntryError,
        override val engineAvailable: Boolean = true,
        override val scanDenied: Boolean = false,
    ) : CodeEntryUiState

    /**
     * Honest engine-absent state (Stage 6/7 reality). Never renders a code,
     * fake progress or a completed transfer.
     */
    data class Blocked(
        override val input: String,
        val failure: UiFailure = UiFailure.ENGINE_UNAVAILABLE,
        override val scanDenied: Boolean = false,
    ) : CodeEntryUiState {
        override val engineAvailable: Boolean = false
    }
}

/** One-shot effects; D4 emits them, this screen displays messages and reports consumption. */
sealed interface CodeEntryUiEffect {
    data class Message(val text: String) : CodeEntryUiEffect
    data object OpenQrScanner : CodeEntryUiEffect
    data object NavigateToOffer : CodeEntryUiEffect
}

/**
 * Offline grammar check for a Magic Wormhole code: `<nameplate>-<word>-<word>[-...]`.
 * The nameplate is 1–5 digits; words are lowercase alphanumerics (2–4 words).
 * This validates shape only — it never claims wordlist membership or contacts
 * a network, and its messages never include the submitted text.
 */
fun validateWormholeCode(raw: String): CodeValidation =
    WormholeCodeParser.parseInput(raw).asCodeValidation()

/** Secret-free guidance for a receive-side error. */
private fun CodeEntryError.userMessage(): String = when (this) {
    CodeEntryError.InvalidCode -> "That code isn't valid. Check it with the sender and try again."
    CodeEntryError.ExpiredSession -> "That code has expired. Ask the sender to share a new one."
    CodeEntryError.PeerRejected -> "The sender declined this connection. Ask them to try again."
    is CodeEntryError.ConnectionFailed -> UiMappers.failureGuidance(failure)
}

/** Truthful, non-fabricated status copy for a connection phase. */
private fun ConnectionPhase.userMessage(): String = when (this) {
    ConnectionPhase.IDLE -> "Enter the code to start connecting."
    ConnectionPhase.GENERATING_CODE, ConnectionPhase.CODE_READY -> "Preparing the connection…"
    ConnectionPhase.WAITING_FOR_PEER -> "Waiting for the sender to respond…"
    ConnectionPhase.CONNECTING -> "Connecting to the sender…"
    ConnectionPhase.NEGOTIATING -> "Agreeing on a transfer…"
    ConnectionPhase.CONNECTED -> "Connected. Preparing the offer…"
    // Receive has no send-side progress/success phase; if one is ever projected
    // here it is still an established connection, not an error.
    ConnectionPhase.TRANSFERRING -> "Receiving data…"
    ConnectionPhase.COMPLETED -> "Transfer complete."
    ConnectionPhase.BLOCKED -> UiMappers.failureGuidance(UiFailure.ENGINE_UNAVAILABLE)
    ConnectionPhase.ERROR -> "The connection could not be established. Try again."
}

/**
 * Receive code-entry screen.
 *
 * Responsibilities: manual entry (always available), inline grammar validation,
 * paste *request* (clipboard read is delegated), an optional QR-scan trigger
 * that asks for nothing until the user presses it, truthful connection progress,
 * and understandable errors. No networking, crypto, file I/O, clipboard access,
 * permission request or logging happens in this composable.
 */
@Composable
fun CodeEntryScreen(
    state: StateFlow<CodeEntryUiState>,
    effects: Flow<CodeEntryUiEffect>,
    onCodeChange: (String) -> Unit,
    onSubmit: () -> Unit,
    onPasteClick: () -> Unit,
    onScanClick: () -> Unit,
    onCancel: () -> Unit,
    onEffect: (CodeEntryUiEffect) -> Unit,
    modifier: Modifier = Modifier,
    snackbarHostState: SnackbarHostState? = null,
) {
    val uiState by state.collectAsStateWithLifecycle()
    // Local snapshot: delegated properties cannot be smart-cast by Kotlin.
    val snapshot = uiState
    val colors = WormholeTheme.colorScheme
    val type = WormholeTheme.typography
    val space = WormholeTheme.spacing
    val shapes = WormholeTheme.shapes
    val elevation = WormholeTheme.elevation

    LaunchedEffect(effects) {
        effects.collect { effect ->
            if (effect is CodeEntryUiEffect.Message && snackbarHostState != null) {
                snackbarHostState.showSnackbar(effect.text)
            } else {
                // No host supplied: the parent/ViewModel owns presentation.
                onEffect(effect)
            }
        }
    }

    val validation = validateWormholeCode(snapshot.input)
    val canSubmit = validation is CodeValidation.Valid &&
        snapshot.engineAvailable &&
        snapshot is CodeEntryUiState.Editing

    // Token-derived width threshold; no hardcoded dp. Compact and wide layouts
    // differ only in horizontal centering and button arrangement.
    BoxWithConstraints(modifier = modifier.fillMaxWidth()) {
        val isWide = maxWidth > space.xxl * 8
        val contentWidth = if (isWide) space.xxl * 12 else space.xxl * 8

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = space.lg, vertical = space.xl),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(space.md),
        ) {
            Text(
                text = "Receive a file",
                style = type.headlineMedium,
                color = colors.onSurface,
                modifier = Modifier.fillMaxWidth(),
            )
            Text(
                text = "Type the code the sender shared with you.",
                style = type.bodyMedium,
                color = colors.onSurfaceVariant,
                modifier = Modifier.fillMaxWidth(),
            )

            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = contentWidth),
                shape = shapes.medium,
                colors = CardDefaults.cardColors(containerColor = colors.surface),
                elevation = CardDefaults.cardElevation(defaultElevation = elevation.low),
            ) {
                Column(
                    modifier = Modifier.padding(space.lg),
                    verticalArrangement = Arrangement.spacedBy(space.sm),
                ) {
                    OutlinedTextField(
                        value = snapshot.input,
                        onValueChange = onCodeChange,
                        modifier = Modifier.fillMaxWidth(),
                        enabled = snapshot !is CodeEntryUiState.Connecting &&
                            snapshot !is CodeEntryUiState.Blocked,
                        readOnly = false, // manual entry is always available
                        singleLine = true,
                        isError = validation is CodeValidation.Invalid && snapshot.input.isNotEmpty(),
                        label = { Text("Wormhole code") },
                        placeholder = { Text("7-prefix-suffix") },
                        // Decorative: the field label already names the control.
                        leadingIcon = {
                            Icon(
                                imageVector = WormholeIcons.Link,
                                contentDescription = null,
                                modifier = Modifier.size(space.lg),
                            )
                        },
                        supportingText = {
                            val message = when (validation) {
                                is CodeValidation.Valid -> "Looks like a valid code."
                                is CodeValidation.Invalid ->
                                    if (snapshot.input.isBlank()) "" else validation.reason
                            }
                            if (message.isNotEmpty()) {
                                Text(
                                    text = message,
                                    style = type.bodySmall,
                                    color = if (validation is CodeValidation.Invalid) colors.error
                                    else colors.onSurfaceVariant,
                                    modifier = Modifier.semantics {
                                        if (validation is CodeValidation.Invalid) contentDescription = "Invalid code"
                                    },
                                )
                            }
                        },
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.Text,
                            autoCorrect = false,
                            imeAction = ImeAction.Go,
                        ),
                        keyboardActions = KeyboardActions(onGo = { if (canSubmit) onSubmit() }),
                        shape = shapes.small,
                    )

                    // Paste is an explicit request; the clipboard read is delegated
                    // to the ViewModel/Activity so no I/O occurs in this composable.
                    TextButton(
                        onClick = onPasteClick,
                        modifier = Modifier
                            .heightIn(min = space.xxl)
                            .semantics { contentDescription = "Paste a copied Wormhole code" },
                    ) {
                        // Decorative: the "Paste from clipboard" label carries the meaning.
                        Icon(
                            imageVector = WormholeIcons.Paste,
                            contentDescription = null,
                            modifier = Modifier.size(space.lg),
                        )
                        Spacer(Modifier.size(space.sm))
                        Text("Paste from clipboard")
                    }

                    if (snapshot.scanDenied) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .semantics(mergeDescendants = true) { },
                            horizontalArrangement = Arrangement.spacedBy(space.sm),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(
                                imageVector = WormholeIcons.Error,
                                contentDescription = null, // decorative; text explains the state
                                modifier = Modifier.size(space.lg),
                                tint = colors.onSurfaceVariant,
                            )
                            Text(
                                text = "Camera access is off, so scanning isn't available. You can still type the code above.",
                                style = type.bodySmall,
                                color = colors.onSurfaceVariant,
                            )
                        }
                    }

                    val blocked = snapshot as? CodeEntryUiState.Blocked
                    if (blocked != null) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .semantics(mergeDescendants = true) { },
                            horizontalArrangement = Arrangement.spacedBy(space.sm),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(
                                imageVector = WormholeIcons.Error,
                                contentDescription = null,
                                modifier = Modifier.size(space.lg),
                                tint = colors.error,
                            )
                            Text(
                                text = UiMappers.failureGuidance(blocked.failure),
                                style = type.bodyMedium,
                                color = colors.error,
                            )
                        }
                    }

                    if (snapshot is CodeEntryUiState.Connecting) {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(space.sm),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(
                                imageVector = WormholeIcons.Info,
                                contentDescription = null,
                                modifier = Modifier.size(space.lg),
                                tint = colors.onSurfaceVariant,
                            )
                            Text(
                                text = snapshot.phase.userMessage(),
                                style = type.bodyMedium,
                                color = colors.onSurfaceVariant,
                            )
                        }
                    }

                    if (snapshot is CodeEntryUiState.Failed) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .semantics(mergeDescendants = true) { },
                            horizontalArrangement = Arrangement.spacedBy(space.sm),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(
                                imageVector = WormholeIcons.Error,
                                contentDescription = null,
                                modifier = Modifier.size(space.lg),
                                tint = colors.error,
                            )
                            Text(
                                text = snapshot.error.userMessage(),
                                style = type.bodyMedium,
                                color = colors.error,
                            )
                        }
                    }
                }
            }

            val buttons: @Composable () -> Unit = {
                Button(
                    onClick = onSubmit,
                    enabled = canSubmit,
                    modifier = Modifier
                        .heightIn(min = space.xxl)
                        .semantics { contentDescription = "Connect using this code" },
                    shape = shapes.pill,
                ) {
                    // Decorative: the "Connect" label is announced by the button.
                    Icon(
                        imageVector = WormholeIcons.Link,
                        contentDescription = null,
                        modifier = Modifier.size(space.lg),
                    )
                    Spacer(Modifier.size(space.sm))
                    Text("Connect")
                }
                FilledTonalButton(
                    onClick = onScanClick,
                    enabled = snapshot.engineAvailable && !snapshot.scanDenied &&
                        snapshot !is CodeEntryUiState.Connecting,
                    modifier = Modifier
                        .heightIn(min = space.xxl)
                        .semantics { contentDescription = "Scan a QR code with the camera" },
                    shape = shapes.pill,
                ) {
                    Icon(
                        imageVector = WormholeIcons.Qr,
                        contentDescription = null,
                        modifier = Modifier.size(space.lg),
                    )
                    Spacer(Modifier.size(space.sm))
                    Text("Scan QR code")
                }
                TextButton(
                    onClick = onCancel,
                    modifier = Modifier
                        .heightIn(min = space.xxl)
                        .semantics { contentDescription = "Cancel receiving and go back" },
                ) {
                    Icon(
                        imageVector = WormholeIcons.Back,
                        contentDescription = null,
                        modifier = Modifier.size(space.lg),
                    )
                    Spacer(Modifier.size(space.sm))
                    Text("Cancel")
                }
            }

            if (isWide) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(space.sm),
                    verticalAlignment = Alignment.CenterVertically,
                    content = { buttons() },
                )
            } else {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(space.sm),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    content = { buttons() },
                )
            }

            Spacer(Modifier.heightIn(min = space.sm))
            Text(
                text = "Scanning is optional. The QR code is the same code you can type above.",
                style = type.bodySmall,
                color = colors.onSurfaceVariant,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

/** Preview-only fake state. Never used in production flows. */
@androidx.compose.ui.tooling.preview.Preview(showBackground = true)
@Composable
private fun CodeEntryScreenPreview() {
    val flow = kotlinx.coroutines.flow.MutableStateFlow<CodeEntryUiState>(
        CodeEntryUiState.Blocked(input = ""),
    )
    WormholeTheme {
        CodeEntryScreen(
            state = flow,
            effects = kotlinx.coroutines.flow.emptyFlow(),
            onCodeChange = {},
            onSubmit = {},
            onPasteClick = {},
            onScanClick = {},
            onCancel = {},
            onEffect = {},
        )
    }
}
