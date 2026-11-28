package com.wormhole.android.ui.receive

import androidx.compose.runtime.setValue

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
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.wormhole.android.ui.components.DangerButton
import com.wormhole.android.ui.components.PrimaryButton
import com.wormhole.android.ui.components.SecondaryButton
import com.wormhole.android.ui.components.TertiaryButton
import com.wormhole.android.ui.components.WormholeButtonState
import com.wormhole.android.ui.model.UiFailure
import com.wormhole.android.ui.model.UiMappers
import com.wormhole.android.ui.theme.WormholeIcons
import com.wormhole.android.ui.theme.WormholeTheme
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow

/*
 * ============================================================================
 * VIEWMODEL CONTRACT FOR D4 (ReceiveViewModel / incoming-offer portion)
 * ============================================================================
 *
 * D4 owns `ui/.../receive/ReceiveViewModel.kt` (and any receive-side state file).
 * This screen is deliberately stateless: it consumes one StateFlow and one
 * one-shot effect Flow, and reports user intent through callbacks. The ViewModel
 * is the ONLY place that calls the real `TransferCoordinator`
 * (ANDROID/CONTRACTS.md §2 / ANDROID/API_SURFACE.md §2). Never inject mock data
 * into production; a fake coordinator is allowed only in previews/tests.
 *
 * Expected shape (names used by this screen's callbacks must match):
 *
 *   class ReceiveViewModel(
 *       private val coordinator: TransferCoordinator,
 *       private val settings: SettingsRepository,
 *   ) : ViewModel() {
 *       val incomingOfferState: StateFlow<IncomingOfferUiState>
 *       val incomingOfferEffects: SharedFlow<IncomingOfferUiEffect>
 *
 *       fun onOfferReceived(id: String, summary: String, senderLabel: String?)
 *       fun onAcceptOffer()                  // calls coordinator.acceptIncoming(id)
 *       fun onRejectOffer()                  // calls coordinator.rejectIncoming(id)
 *       fun onReviewFiles()                  // toggles the file list locally
 *       fun onChooseDestination()            // emits OpenDestinationPicker effect
 *       fun onDestinationChosen(label: String) // opaque label; never a path
 *       fun onDismissError()                 // clears transient error state
 *       fun onEffectConsumed(effect: IncomingOfferUiEffect)
 *   }
 *
 * Coordinator mapping D4 must perform (no custom mapping in this file):
 *   - `PlatformEvent.IncomingOffer(id, summary, senderLabel)` -> [IncomingOfferUiState.Offering].
 *     `summary` and `senderLabel` are contract-safe; `senderLabel == null` means
 *     "unknown sender" — show no sender row at all, never a fabricated name.
 *   - `coordinator.acceptIncoming(id)` / `rejectIncoming(id)`: the Boolean return
 *     is COMMAND ACCEPTANCE ONLY. The real outcome is observed via
 *     `coordinator.transfers` / `events.Progress` -> [IncomingOfferUiState.Submitted].
 *   - Status -> state: ACTIVE / COMPLETED -> Submitted with a truthful summary;
 *     FAILED(PEER_REJECTED) -> [IncomingOfferUiState.Error] with failure
 *     PEER_REJECTED; CANCELLED -> dismissed; BLOCKED_ENGINE_UNAVAILABLE or
 *     Error(ENGINE_UNAVAILABLE) -> [IncomingOfferUiState.Error] with ENGINE_UNAVAILABLE.
 *   - [IncomingOfferUiState.Error.canRetry] must be true ONLY when a fresh real
 *     offer is still pending and re-accepting it is meaningful (never for
 *     PEER_REJECTED or ENGINE_UNAVAILABLE). The screen's "Try again" button
 *     simply re-invokes onAcceptOffer(); it never fabricates a pending state.
 *   - FailureCategory -> UiFailure via `UiMappers.failure(...)`; message text via
 *     `UiMappers.failureGuidance(...)`. Never echo codes, keys, paths, or URIs.
 *   - No bytesTransferred/speed/ETA are forwarded to this screen: an incoming
 *     offer has no measured progress. No fabricated totals, speed, or completion.
 *   - REQUIRED WIRING NOTE (integration): `incomingOfferState` must be rebuilt on
 *     EVERY transition that changes the offer — `onOfferReceived`, real Progress
 *     status changes, FAILED/BLOCKED, CANCELLED and `onDismissError` — not only on
 *     `onReviewFiles()`. Otherwise this screen stays on Waiting and the offer is
 *     never shown. The file list is supplied by the coordinator when available;
 *     the frozen `IncomingOffer` event carries only `summary`, so an empty list
 *     is rendered honestly as "no file details", never invented.
 *
 * AUTO-ACCEPT RULE (non-negotiable):
 *   There is NO auto-accept path in this composable. An offer is NEVER accepted
 *   without an explicit affirmative user action (the Accept button). The only
 *   place a policy may matter is D4: it may read `settings.current()
 *   .incomingAutoAcceptPolicy` and, ONLY when that explicit user setting is true,
 *   call `coordinator.acceptIncoming(id)` on the user's behalf. The screen then
 *   renders the honest submitted/error state from real events. Default policy is
 *   false (`UiSettings.incomingAutoAcceptPolicy = false`). This screen keeps an
 *   `autoAcceptEnabled` flag in state purely so the UI can state plainly what the
 *   user's policy is; it never triggers acceptance itself.
 *
 * DESTRUCTIVE REJECT:
 *   Reject is a destructive, one-way action. This screen presents an AlertDialog
 *   confirmation before invoking `onRejectOffer`. The ViewModel must call
 *   `coordinator.rejectIncoming(id)` only after that confirmed callback arrives.
 *
 * DESTINATION:
 *   `onChooseDestination()` emits an effect; the Activity owns the SAF picker and
 *   reports an opaque label back through `onDestinationChosen(label)`. The UI
 *   never resolves a path or reads bytes. When no label is chosen, the coordinator
 *   default destination is used and the summary states that honestly.
 */
/**
 * One safe, display-only file row of an incoming offer. Supplying pre-formatted
 * sizes is forbidden: the ViewModel provides raw `sizeBytes` and this screen
 * formats them with [formatSize] so no fabricated or unit-confused values appear.
 */
data class UiOfferItem(
    val displayName: String,
    val sizeBytes: Long,
)

/**
 * Single immutable state for the incoming-offer portion of the receive flow.
 * Each variant corresponds to a real coordinator state — never a simulated one.
 */
sealed interface IncomingOfferUiState {

    /** No offer yet; nothing is rendered except a quiet waiting hint. */
    data object Waiting : IncomingOfferUiState

    /**
     * A real offer arrived. [items] is the safe file list supplied by the
     * coordinator; [summary] is the contract-safe offer summary. [senderLabel]
     * is null when the protocol did not provide one — render no sender row.
     */
    data class Offering(
        val id: String,
        val summary: String,
        val senderLabel: String?,
        val items: List<UiOfferItem>,
        val destinationLabel: String?,
        val autoAcceptEnabled: Boolean = false,
        val filesExpanded: Boolean = false,
        val busy: Boolean = false,
    ) : IncomingOfferUiState

    /** User accepted; awaiting the real outcome via `transfers` / `events`. */
    data class Submitted(
        val id: String,
        val summary: String,
        val destinationLabel: String?,
    ) : IncomingOfferUiState

    /**
     * Honest error. [failure] is mapped from a real FailureCategory; [message]
     * is contract-safe guidance (empty means use [UiMappers.failureGuidance]).
     */
    data class Error(
        val failure: UiFailure,
        val message: String = "",
        val canRetry: Boolean = false,
    ) : IncomingOfferUiState

    /** Offer was rejected or withdrawn; nothing left to act on. */
    data object Dismissed : IncomingOfferUiState
}

/** One-shot effects emitted by D4 and consumed by this screen. */
sealed interface IncomingOfferUiEffect {
    data class Message(val text: String) : IncomingOfferUiEffect
    data object OpenDestinationPicker : IncomingOfferUiEffect
    data object OfferDismissed : IncomingOfferUiEffect
}

/**
 * Incoming offer screen (Stage 7 Team D2).
 *
 * Responsibilities: display the safe offer summary, an optional protocol-provided
 * sender label, the file list with sizes and total, and four actions — Accept,
 * Reject (with confirmation), Review files, and Choose destination. It also shows
 * a clear transfer summary and honest error states (remote PEER_REJECTED and
 * ENGINE_UNAVAILABLE included).
 *
 * No I/O, networking, crypto, clipboard, permission request, or file access occurs
 * here: every mutation is reported through a callback to the injected ViewModel,
 * which owns the real `TransferCoordinator`. No accept happens automatically —
 * only an explicit tap on Accept can invoke `onAccept`.
 */
@Composable
fun IncomingOfferScreen(
    state: StateFlow<IncomingOfferUiState>,
    effects: Flow<IncomingOfferUiEffect>,
    onAccept: () -> Unit,
    onReject: () -> Unit,
    onReviewFiles: () -> Unit,
    onChooseDestination: () -> Unit,
    onDismissError: () -> Unit,
    onEffect: (IncomingOfferUiEffect) -> Unit,
    modifier: Modifier = Modifier,
    snackbarHostState: SnackbarHostState? = null,
) {
    val uiState by state.collectAsStateWithLifecycle()
    val colors = WormholeTheme.colorScheme
    val extended = WormholeTheme.extendedColors
    val type = WormholeTheme.typography
    val space = WormholeTheme.spacing
    val shapes = WormholeTheme.shapes
    val elevation = WormholeTheme.elevation

    // Reject confirmation is local UI state only; it never mutates a transfer.
    var confirmReject by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(false) }

    LaunchedEffect(effects) {
        effects.collect { effect ->
            if (effect is IncomingOfferUiEffect.Message && snackbarHostState != null) {
                snackbarHostState.showSnackbar(effect.text)
            }
            onEffect(effect)
        }
    }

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
                text = "Incoming transfer",
                style = type.headlineMedium,
                color = colors.onSurface,
                modifier = Modifier.fillMaxWidth(),
            )

            when (val current = uiState) {
                IncomingOfferUiState.Waiting -> WaitingContent(space, type, colors, contentWidth)
                is IncomingOfferUiState.Offering -> {
                    OfferCard(
                        offer = current,
                        contentWidth = contentWidth,
                        onAccept = onAccept,
                        onRejectRequest = { confirmReject = true },
                        onReviewFiles = onReviewFiles,
                        onChooseDestination = onChooseDestination,
                    )
                }
                is IncomingOfferUiState.Submitted -> {
                    SubmittedCard(current, contentWidth, type, colors, extended, space, shapes, elevation)
                }
                is IncomingOfferUiState.Error -> {
                    ErrorCard(
                        error = current,
                        contentWidth = contentWidth,
                        onDismiss = onDismissError,
                        onAccept = onAccept,
                    )
                }
                IncomingOfferUiState.Dismissed -> {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .widthIn(max = contentWidth)
                            .semantics(mergeDescendants = true) { },
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(space.sm),
                    ) {
                        Icon(
                            imageVector = WormholeIcons.Info,
                            contentDescription = null, // decorative; text explains the state
                            modifier = Modifier.size(space.lg),
                            tint = colors.onSurfaceVariant,
                        )
                        Text(
                            text = "This offer is no longer available.",
                            style = type.bodyMedium,
                            color = colors.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }

    if (confirmReject && uiState is IncomingOfferUiState.Offering) {
        RejectConfirmationDialog(
            onConfirm = {
                confirmReject = false
                onReject()
            },
            onDismiss = { confirmReject = false },
        )
    }
}

@Composable
private fun WaitingContent(
    space: com.wormhole.android.ui.theme.Spacing,
    type: androidx.compose.material3.Typography,
    colors: androidx.compose.material3.ColorScheme,
    contentWidth: androidx.compose.ui.unit.Dp,
) {
    Card(
        modifier = Modifier.fillMaxWidth().widthIn(max = contentWidth),
        shape = WormholeTheme.shapes.medium,
        colors = CardDefaults.cardColors(containerColor = colors.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = WormholeTheme.elevation.low),
    ) {
        Column(
            modifier = Modifier.padding(space.lg),
            verticalArrangement = Arrangement.spacedBy(space.sm),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(space.sm),
            ) {
                Icon(
                    imageVector = WormholeIcons.Info,
                    contentDescription = null, // decorative; heading explains the state
                    modifier = Modifier.size(space.lg),
                    tint = colors.onSurfaceVariant,
                )
                Text(
                    text = "Waiting for an offer",
                    style = type.titleMedium,
                    color = colors.onSurface,
                )
            }
            Text(
                text = "No offer has arrived yet, so there is nothing to review or accept. When the sender offers files, their details and the actions appear here. This screen never accepts anything on its own.",
                style = type.bodyMedium,
                color = colors.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun OfferCard(
    offer: IncomingOfferUiState.Offering,
    contentWidth: androidx.compose.ui.unit.Dp,
    onAccept: () -> Unit,
    onRejectRequest: () -> Unit,
    onReviewFiles: () -> Unit,
    onChooseDestination: () -> Unit,
) {
    val colors = WormholeTheme.colorScheme
    val extended = WormholeTheme.extendedColors
    val type = WormholeTheme.typography
    val space = WormholeTheme.spacing
    val shapes = WormholeTheme.shapes
    val elevation = WormholeTheme.elevation

    val totalBytes = offer.items.sumOf { it.sizeBytes.coerceAtLeast(0L) }
    val busyState = if (offer.busy) WormholeButtonState.Loading else WormholeButtonState.Enabled

    Card(
        modifier = Modifier.fillMaxWidth().widthIn(max = contentWidth),
        shape = shapes.medium,
        colors = CardDefaults.cardColors(containerColor = colors.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = elevation.low),
    ) {
        Column(
            modifier = Modifier.padding(space.lg),
            verticalArrangement = Arrangement.spacedBy(space.md),
        ) {
            // Sender label is shown only when the protocol actually supplied one.
            offer.senderLabel?.takeIf { it.isNotBlank() }?.let { sender ->
                Text(
                    text = "From $sender",
                    style = type.titleMedium,
                    color = colors.onSurface,
                    modifier = Modifier
                        .fillMaxWidth()
                        .semantics(mergeDescendants = true) { contentDescription = "Sender: $sender" },
                )
            }

            // Safe summary from the coordinator; never interpolated with paths/secrets.
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(space.sm),
            ) {
                Icon(
                    imageVector = WormholeIcons.Attach,
                    contentDescription = null, // decorative; summary text is the content
                    modifier = Modifier.size(space.lg),
                    tint = colors.onSurfaceVariant,
                )
                Text(
                    text = offer.summary.ifBlank { "A peer sent you an offer." },
                    style = type.bodyMedium,
                    color = colors.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
            }

            // Clear transfer summary: item count + honest total (no fabricated bytes).
            // The coordinator's offer event carries the file name; per-file sizes
            // arrive with the transfer itself, so nothing is guessed here.
            val summaryText = if (offer.items.isEmpty()) {
                "File details are confirmed after you accept."
            } else {
                "${offer.items.size} ${if (offer.items.size == 1) "file" else "files"} · ${formatSize(totalBytes)} total"
            }
            Text(
                text = summaryText,
                style = type.labelLarge,
                color = colors.onSurface,
                modifier = Modifier
                    .fillMaxWidth()
                    .semantics(mergeDescendants = true) { contentDescription = summaryText },
            )

            if (offer.autoAcceptEnabled) {
                Text(
                    text = "Your settings allow automatic acceptance, but nothing is accepted here until you tap Accept.",
                    style = type.bodySmall,
                    color = extended.warning,
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            HorizontalDivider(color = colors.outlineVariant, thickness = elevation.low)

            TertiaryButton(
                text = if (offer.filesExpanded) "Hide files" else "Review files",
                onClick = onReviewFiles,
                leadingIcon = WormholeIcons.View, // decorative: the label names the action
                modifier = Modifier.semantics {
                    contentDescription = if (offer.filesExpanded) "Hide the offered file list"
                    else "Show the offered file list"
                },
            )

            if (offer.filesExpanded) {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(space.xs),
                ) {
                    if (offer.items.isEmpty()) {
                        Text(
                            text = "The sender did not include a file list.",
                            style = type.bodySmall,
                            color = colors.onSurfaceVariant,
                        )
                    } else {
                        offer.items.forEach { item ->
                            val rowDescription = "${item.displayName}, ${formatSize(item.sizeBytes)}"
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = space.xl)
                                    .semantics(mergeDescendants = true) {
                                        contentDescription = rowDescription
                                    },
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = item.displayName,
                                    style = type.bodyMedium,
                                    color = colors.onSurface,
                                    modifier = Modifier.weight(1f),
                                )
                                Spacer(Modifier.padding(horizontal = space.xs))
                                Text(
                                    text = formatSize(item.sizeBytes),
                                    style = type.labelMedium,
                                    color = colors.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
            }

            SecondaryButton(
                text = if (offer.destinationLabel.isNullOrBlank()) "Choose destination"
                else "Destination: ${offer.destinationLabel}",
                onClick = onChooseDestination,
                leadingIcon = WormholeIcons.Folder, // decorative: label carries the meaning
                modifier = Modifier
                    .fillMaxWidth()
                    .semantics {
                        contentDescription = if (offer.destinationLabel.isNullOrBlank()) {
                            "Choose where to save the incoming files"
                        } else {
                            "Change the destination: ${offer.destinationLabel}"
                        }
                    },
            )

            // Accept is the ONLY path that can trigger coordinator.acceptIncoming.
            PrimaryButton(
                text = "Accept",
                onClick = onAccept,
                state = busyState,
                leadingIcon = WormholeIcons.Save, // decorative: Accept is announced by the label
                modifier = Modifier
                    .fillMaxWidth()
                    .semantics { contentDescription = "Accept this incoming transfer" },
            )

            // Reject is destructive: a confirmation dialog stands between this
            // button and the onReject callback (see RejectConfirmationDialog).
            DangerButton(
                text = "Reject",
                onClick = onRejectRequest,
                state = busyState,
                leadingIcon = WormholeIcons.Cancelled, // decorative: Reject is announced by the label
                modifier = Modifier
                    .fillMaxWidth()
                    .semantics { contentDescription = "Reject this incoming transfer" },
            )
        }
    }
}

@Composable
private fun SubmittedCard(
    submitted: IncomingOfferUiState.Submitted,
    contentWidth: androidx.compose.ui.unit.Dp,
    type: androidx.compose.material3.Typography,
    colors: androidx.compose.material3.ColorScheme,
    extended: com.wormhole.android.ui.theme.ExtendedColors,
    space: com.wormhole.android.ui.theme.Spacing,
    shapes: com.wormhole.android.ui.theme.Shapes,
    elevation: com.wormhole.android.ui.theme.Elevation,
) {
    Card(
        modifier = Modifier.fillMaxWidth().widthIn(max = contentWidth),
        shape = shapes.medium,
        colors = CardDefaults.cardColors(containerColor = extended.successContainer),
        elevation = CardDefaults.cardElevation(defaultElevation = elevation.low),
    ) {
        Column(
            modifier = Modifier.padding(space.lg),
            verticalArrangement = Arrangement.spacedBy(space.sm),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(space.sm),
            ) {
                Icon(
                    imageVector = WormholeIcons.Completed,
                    contentDescription = null, // decorative; heading explains the state
                    modifier = Modifier.size(space.lg),
                    tint = extended.onSuccess,
                )
                Text(
                    text = "Acceptance sent",
                    style = type.titleMedium,
                    color = extended.onSuccess,
                )
            }
            Text(
                text = "Waiting for the sender to begin the transfer. No bytes have been received yet.",
                style = type.bodyMedium,
                color = extended.onSuccess,
            )
            Text(
                text = submitted.summary.ifBlank { "Incoming transfer offer" },
                style = type.bodySmall,
                color = extended.onSuccess,
            )
            submitted.destinationLabel?.takeIf { it.isNotBlank() }?.let { label ->
                Text(
                    text = "Destination: $label",
                    style = type.bodySmall,
                    color = extended.onSuccess,
                )
            }
        }
    }
}

@Composable
private fun ErrorCard(
    error: IncomingOfferUiState.Error,
    contentWidth: androidx.compose.ui.unit.Dp,
    onDismiss: () -> Unit,
    onAccept: () -> Unit,
) {
    val colors = WormholeTheme.colorScheme
    val extended = WormholeTheme.extendedColors
    val type = WormholeTheme.typography
    val space = WormholeTheme.spacing
    val shapes = WormholeTheme.shapes
    val elevation = WormholeTheme.elevation

    // PEER_REJECTED and ENGINE_UNAVAILABLE are handled here, not by inventing progress.
    val message = error.message.ifBlank { UiMappers.failureGuidance(error.failure) }
    val heading = when (error.failure) {
        UiFailure.PEER_REJECTED -> "The sender declined this transfer"
        UiFailure.ENGINE_UNAVAILABLE -> "Transfers are unavailable in this build"
        else -> "The offer could not be completed"
    }

    Card(
        modifier = Modifier.fillMaxWidth().widthIn(max = contentWidth),
        shape = shapes.medium,
        colors = CardDefaults.cardColors(containerColor = extended.dangerContainer),
        elevation = CardDefaults.cardElevation(defaultElevation = elevation.low),
    ) {
        Column(
            modifier = Modifier.padding(space.lg),
            verticalArrangement = Arrangement.spacedBy(space.sm),
        ) {
            Row(
                modifier = Modifier.semantics(mergeDescendants = true) { },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(space.sm),
            ) {
                Icon(
                    imageVector = WormholeIcons.Error,
                    contentDescription = null, // decorative; heading explains the error
                    modifier = Modifier.size(space.lg),
                    tint = extended.onDanger,
                )
                Text(
                    text = heading,
                    style = type.titleMedium,
                    color = extended.onDanger,
                )
            }
            Text(
                text = message,
                style = type.bodyMedium,
                color = extended.onDanger,
            )
            TertiaryButton(
                text = "Done",
                onClick = onDismiss,
                leadingIcon = WormholeIcons.Close, // decorative: label names the action
                modifier = Modifier.semantics { contentDescription = "Dismiss this error" },
            )
            if (error.canRetry) {
                PrimaryButton(
                    text = "Try again",
                    onClick = onAccept,
                    leadingIcon = WormholeIcons.Refresh, // decorative: label names the action
                    modifier = Modifier
                        .fillMaxWidth()
                        .semantics { contentDescription = "Retry accepting the offer" },
                )
            }
        }
    }
}

/** Destructive-action confirmation. Pure UI state; no coordinator call here. */
@Composable
private fun RejectConfirmationDialog(
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    val extended = WormholeTheme.extendedColors
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Reject this transfer?") },
        text = {
            Text(
                "The sender will be told you declined. This cannot be undone.",
                style = WormholeTheme.typography.bodyMedium,
            )
        },
        confirmButton = {
            TertiaryButton(
                text = "Reject",
                onClick = onConfirm,
                leadingIcon = WormholeIcons.Cancelled, // decorative: label names the action
                modifier = Modifier.semantics { contentDescription = "Confirm rejecting this transfer" },
            )
        },
        dismissButton = {
            SecondaryButton(
                text = "Keep offer",
                onClick = onDismiss,
                leadingIcon = WormholeIcons.Back, // decorative: label names the action
                modifier = Modifier.semantics { contentDescription = "Keep this offer and do not reject it" },
            )
        },
        containerColor = WormholeTheme.colorScheme.surface,
        textContentColor = WormholeTheme.colorScheme.onSurface,
        titleContentColor = extended.danger,
    )
}

/**
 * Honest binary byte formatting (IEC units, no locale assumptions, no rounding
 * tricks that could overstate a size). Negative/unknown values render as "Unknown".
 */
internal fun formatSize(bytes: Long): String {
    if (bytes < 0L) return "Unknown size"
    if (bytes < 1024L) return "$bytes B"
    val kib = bytes / 1024L
    if (kib < 1024L) return "$kib KiB"
    val mib = kib / 1024L
    if (mib < 1024L) return "$mib MiB"
    val gib = mib / 1024L
    return "$gib GiB"
}

/** Preview-only fake state. Never used in production flows. */
@androidx.compose.ui.tooling.preview.Preview(showBackground = true)
@Composable
private fun IncomingOfferScreenPreview() {
    val flow = kotlinx.coroutines.flow.MutableStateFlow<IncomingOfferUiState>(
        IncomingOfferUiState.Offering(
            id = "preview-id",
            summary = "A peer wants to send you files",
            senderLabel = null,
            items = listOf(UiOfferItem("photo.jpg", 2_400_000L)),
            destinationLabel = null,
        ),
    )
    WormholeTheme {
        IncomingOfferScreen(
            state = flow,
            effects = kotlinx.coroutines.flow.emptyFlow(),
            onAccept = {},
            onReject = {},
            onReviewFiles = {},
            onChooseDestination = {},
            onDismissError = {},
            onEffect = {},
        )
    }
}
