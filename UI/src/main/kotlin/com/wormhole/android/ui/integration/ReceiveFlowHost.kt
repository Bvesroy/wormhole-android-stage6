package com.wormhole.android.ui.integration

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.wormhole.android.ui.components.TransferProgress
import com.wormhole.android.ui.components.a11y.statusLabel
import com.wormhole.android.ui.components.formatBytes
import com.wormhole.android.ui.model.UiTransfer
import com.wormhole.android.ui.model.UiTransferStatus
import com.wormhole.android.ui.motion.AnimatedSuccessTick
import com.wormhole.android.ui.receive.CodeEntryScreen
import com.wormhole.android.ui.receive.CodeEntryUiEffect
import com.wormhole.android.ui.receive.DestinationActions
import com.wormhole.android.ui.receive.DestinationScreen
import com.wormhole.android.ui.receive.IncomingOfferScreen
import com.wormhole.android.ui.receive.IncomingOfferUiEffect
import com.wormhole.android.ui.receive.ReceiveUiEffect
import com.wormhole.android.ui.receive.ReceiveUiState
import com.wormhole.android.ui.receive.ReceiveViewModel
import com.wormhole.android.ui.theme.WormholeTheme
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch

/*
 * Integration host for the receive workflow (D4 wiring).
 *
 * One composable owns the whole receive journey so the navigation slot stays a
 * single call site:
 *   code entry -> (real session) -> incoming offer -> accept -> destination ->
 *   progress -> completed.
 *
 * Honesty rules:
 *  - The rendered screen is chosen from ReceiveViewModel.state only; no local
 *    workflow copy can drift from the coordinator-backed state.
 *  - The entered code is never logged, echoed or placed in navigation args; the
 *    clipboard read hands the raw text straight to the ViewModel, which
 *    normalizes it.
 *  - Progress numbers, the progress bar, speed and ETA come only from
 *    UiTransfer + TransferProgress (canShowProgress/canShowEta). No estimate is
 *    synthesized here.
 *  - Scanning and camera permission are not requested by this host; the code
 *    entry screen keeps manual entry usable at all times.
 *
 * @param viewModel the single receive ViewModel bound to the real coordinator.
 * @param onNavigate routes to another top-level destination.
 */
@Composable
fun ReceiveFlowHost(
    viewModel: ReceiveViewModel,
    onNavigate: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val workflow by viewModel.state.collectAsStateWithLifecycle()

    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val showMessage: (String) -> Unit = { text ->
        scope.launch { snackbarHostState.showSnackbar(text) }
    }

    // DestinationScreen takes the persisted settings as a StateFlow. Every
    // ReceiveUiState carries the current UiSettings, so project it from state
    // rather than reading a second settings source.
    val settingsState = remember(viewModel) {
        MutableStateFlow(viewModel.state.value.settings)
    }
    LaunchedEffect(viewModel) {
        viewModel.state.collect { settingsState.value = it.settings }
    }

    // The code-entry effect projection deliberately drops platform-only effects,
    // so the paste request is observed on the canonical flow. The clipboard text
    // is passed to the ViewModel in memory only; it is never logged or stored.
    val clipboard = LocalClipboardManager.current
    LaunchedEffect(viewModel) {
        viewModel.effects.collect { effect ->
            when (effect) {
                ReceiveUiEffect.RequestPaste ->
                    clipboard.getText()?.text?.let(viewModel::onCodeChanged)
                // This host requests no permissions and owns no camera surface:
                // scanning is an optional capability that stays off until wired.
                ReceiveUiEffect.RequestPermission -> Unit
                ReceiveUiEffect.OpenQrScanner -> Unit
                else -> Unit
            }
        }
    }

    Box(modifier = modifier.fillMaxSize()) {
        when (val state = workflow) {
            is ReceiveUiState.EnteringCode,
            is ReceiveUiState.Connecting,
            is ReceiveUiState.Failed,
            is ReceiveUiState.Blocked -> CodeEntryScreen(
                state = viewModel.codeEntryState,
                effects = viewModel.codeEntryEffects,
                onCodeChange = viewModel::onCodeChanged,
                onSubmit = viewModel::onSubmitCode,
                onPasteClick = viewModel::onPasteRequested,
                onScanClick = viewModel::onScanRequested,
                onCancel = viewModel::onCancel,
                onEffect = { effect ->
                    when (effect) {
                        // No camera screen is hosted in this build; the scan
                        // request is an honest no-op and manual entry remains.
                        CodeEntryUiEffect.OpenQrScanner -> Unit
                        // Offer presentation is driven by state in this host.
                        CodeEntryUiEffect.NavigateToOffer -> Unit
                        is CodeEntryUiEffect.Message -> showMessage(effect.text)
                    }
                },
                snackbarHostState = snackbarHostState,
            )

            is ReceiveUiState.OfferPending -> IncomingOfferScreen(
                state = viewModel.incomingOfferState,
                effects = viewModel.incomingOfferEffects,
                onAccept = { viewModel.onAcceptOffer() },
                onReject = { viewModel.onRejectOffer() },
                onReviewFiles = viewModel::onReviewFiles,
                onChooseDestination = viewModel::onChooseDestination,
                onDismissError = viewModel::onDismissError,
                onEffect = { effect ->
                    // The destination step follows an explicit accept in this
                    // workflow; the pre-accept picker intent gets honest guidance
                    // instead of an implicit accept.
                    if (effect is IncomingOfferUiEffect.OpenDestinationPicker) {
                        showMessage("Accept the offer first, then choose where to save.")
                    }
                },
                snackbarHostState = snackbarHostState,
            )

            is ReceiveUiState.ChoosingDestination -> DestinationScreen(
                state = viewModel.destinationState,
                settings = settingsState,
                actions = remember(viewModel) {
                    object : DestinationActions {
                        // The screen launches the SAF picker itself and reports the
                        // result through onTreeSelected; this callback only observes
                        // the user's intent.
                        override fun onChooseFolder() = Unit
                        override fun onUseDefaultDestination() =
                            viewModel.onUseDefaultDestination()
                        override fun onConfirmDestination() =
                            viewModel.onConfirmDestination()
                        override fun onBack() = viewModel.onBackToCodeEntry()
                    }
                },
                onTreeSelected = viewModel::onDestinationTreeSelected,
                effects = viewModel.destinationEffects,
                onEffect = { },
                onSnackbar = showMessage,
                modifier = Modifier,
            )

            is ReceiveUiState.InProgress -> ReceiveProgressContent(
                transfer = state.transfer,
                onCancel = viewModel::onCancel,
            )

            is ReceiveUiState.Completed -> {
                // Persistent success surface: the tick and the verified byte total
                // stay until the user dismisses them. The old 1.4 s auto-navigation
                // unmounted the completion animation and hid the destination.
                ReceiveProgressContent(
                    transfer = state.transfer,
                    onDone = {
                        viewModel.onCancel()
                        onNavigate("transfers")
                    },
                )
            }
        }

        SnackbarHost(
            hostState = snackbarHostState,
            modifier = Modifier.align(Alignment.BottomCenter),
        )
    }
}

/**
 * Minimal, truthful receive progress view.
 *
 * Shows only values the coordinator published: display name, status, bytes and
 * the determinate progress bar when `UiTransfer.canShowProgress` is true. No ETA
 * is rendered unless `UiTransfer.canShowEta` is true (handled inside
 * [TransferProgress]); nothing is interpolated or simulated.
 */
@Composable
private fun ReceiveProgressContent(
    transfer: UiTransfer,
    onCancel: (() -> Unit)? = null,
    onDone: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val colors = WormholeTheme.colorScheme
    val type = WormholeTheme.typography
    val space = WormholeTheme.spacing
    val shapes = WormholeTheme.shapes
    val elevation = WormholeTheme.elevation

    val completed = transfer.status == UiTransferStatus.COMPLETED

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = space.lg, vertical = space.xl),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(space.md),
    ) {
        if (completed) {
            AnimatedSuccessTick(transferId = transfer.id, isCompleted = true)
        }

        // Centered to match the tick and the send-side success surface; the old
        // left-aligned heading sat under a centered icon.
        Text(
            text = if (completed) "Transfer complete" else "Receiving",
            style = type.headlineMedium,
            color = colors.onSurface,
            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
            modifier = Modifier
                .fillMaxWidth()
                .semantics { contentDescription = if (completed) "Transfer complete" else "Receiving" },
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
                    text = transfer.displayName.ifBlank { "Incoming transfer" },
                    style = type.titleMedium,
                    color = colors.onSurface,
                    modifier = Modifier.fillMaxWidth(),
                )
                Text(
                    text = statusLabel(transfer.status),
                    style = type.labelLarge,
                    color = colors.onSurfaceVariant,
                )

                // Animated, truthful bar + measured details; no invented values.
                TransferProgress(transfer = transfer, animated = true)

                if (!transfer.canShowProgress && transfer.bytesTransferred > 0L) {
                    val receivedText = "${formatBytes(transfer.bytesTransferred)} received so far"
                    Text(
                        text = receivedText,
                        style = type.bodySmall,
                        color = colors.onSurfaceVariant,
                        modifier = Modifier.semantics { contentDescription = receivedText },
                    )
                }

                // Only a real folder label is shown. The "Ask every time" policy
                // string is not a location and must never read as "Saved to …".
                destinationCopy(transfer.destinationLabel, completed)?.let { copy ->
                    Text(
                        text = copy,
                        style = type.bodySmall,
                        color = colors.onSurfaceVariant,
                    )
                }
            }
        }

        when {
            onDone != null -> Button(
                onClick = onDone,
                modifier = Modifier.fillMaxWidth(),
            ) { Text("Done") }
            onCancel != null -> TextButton(onClick = onCancel) { Text("Cancel") }
        }
    }
}

/**
 * Destination line for the receive card.
 *
 * [label] is the coordinator's opaque folder label (for example "Wormhole").
 * Blank, null and the settings' "ask" policy sentinel produce a truthful generic
 * sentence instead of the nonsense "Saved to Ask every time".
 */
internal fun destinationCopy(label: String?, completed: Boolean): String? {
    val cleaned = label?.trim().orEmpty()
    val isPolicy = cleaned.isEmpty() || cleaned.contains("ask", ignoreCase = true)
    return when {
        isPolicy -> if (completed) {
            "Saved in the app's Wormhole folder"
        } else {
            "Saving in the app's Wormhole folder"
        }
        completed -> "Saved to \u201C$cleaned\u201D"
        else -> "Saving to \u201C$cleaned\u201D"
    }
}
