package com.wormhole.android.ui.send

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import com.wormhole.android.ui.components.TransferProgress
import com.wormhole.android.ui.components.formatBytes
import com.wormhole.android.ui.model.ConnectionPhase
import com.wormhole.android.ui.model.UiFailure
import com.wormhole.android.ui.model.UiTransfer
import com.wormhole.android.ui.model.UiTransferStatus
import com.wormhole.android.ui.model.UiMappers
import com.wormhole.android.ui.model.UiWormholeCode
import com.wormhole.android.ui.motion.AnimatedSuccessTick
import com.wormhole.android.ui.theme.WormholeIcons
import com.wormhole.android.ui.theme.WormholeTheme

/**
 * Send-side connection/code workflow (Stage 7, Team C2).
 *
 * This is a STATELESS composable: all state is passed in, all actions go out through callbacks.
 * It performs NO I/O: no sockets, no crypto, no clipboard, no logging, no analytics, no Room.
 * The ViewModel owns all coordinator calls and one-shot effects.
 *
 * EXPECTED VIEWMODEL CONTRACT (for Team C4 — SendViewModel.kt):
 *  ```
 *  // C4's actual SendUiState (SendUiState.kt) is consumed as follows:
 *  //   Loading / Starting(id) -> phase GENERATING_CODE, code null
 *  //   Connecting(id, code: String?, phase) -> the supplied phase and code
 *  //   Blocked(reason, failure) -> phase BLOCKED, status BLOCKED, that failure
 *  //   Error(failure, message)  -> phase ERROR, that failure and secret-free message
 *  // When C4 supplies a non-null raw code string it wraps it as
 *  //   UiWormholeCode(raw, nameplate, rest) using coordinator-provided parts only;
 *  //   it never constructs a code from local guesses.
 *  StateFlow<SendUiState>  +  SharedFlow<UiEffect>  (collect with collectAsStateWithLifecycle)
 *
 *  Callbacks this screen needs from C4:
 *    onRetry()                         // VM re-attempts via TransferCoordinator; when engine absent
 *                                      // this republishes BLOCKED_ENGINE_UNAVAILABLE, never a fake code
 *    onCancel()                        // VM calls coordinator.cancel(id)
 *    onCopyCode(code: UiWormholeCode)  // VM writes clipboard + emits UiEffect.Copied (snackbar)
 *    onShareCode(code: UiWormholeCode) // VM dispatches ACTION_SEND with raw code text
 *    onQrUnavailable()                 // VM emits snackbar fallback to manual copy/share
 *
 *  Suggested mapping from the contract's SendUiState example:
 *    SendUiState.Loading          -> phase GENERATING_CODE, code null
 *    SendUiState.Connecting(c,p)  -> phase p, code c
 *    SendUiState.Blocked(reason)  -> phase BLOCKED, failure ENGINE_UNAVAILABLE, status BLOCKED
 *    SendUiState.Error(f, d)      -> phase ERROR, failure f
 *  The caller also supplies the mapped UiTransferStatus (from UiMappers.transferStatus) so that
 *  transport info is rendered only when the coordinator actually provides it.
 *  ```
 *
 * HONESTY RULES APPLIED:
 *  - With no engine, C4 passes `phase = BLOCKED`, `failure = ENGINE_UNAVAILABLE`. This screen
 *    renders [UiTransferStatus.BLOCKED] + [UiFailure.ENGINE_UNAVAILABLE] guidance and NO code,
 *    NO QR, NO fake progress, NO "connected" state. Retry is available but honest.
 *  - Transport label ("direct"/"relay") is shown only when [transport] is non-null AND the
 *    status is CONNECTING/TRANSFERRING/COMPLETED. It is never invented.
 *  - Progress indicator is indeterminate and shown only for GENERATING_CODE / WAITING /
 *    CONNECTING / NEGOTIATING phases — it signals a real pending state, never byte progress.
 *  - Copy confirmation is delivered through [snackbarHostState] (C4 emits UiEffect.Copied);
 *    the code itself is NEVER placed in a snackbar, log, or analytics event.
 *
 * MOTION: phase changes fade via WormholeTheme.motion durations/easing; when [reduceMotion]
 * is true the transition duration is 0. Team H owns the reduced-motion CompositionLocal and
 * supplies the flag; no system-settings I/O happens here.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ConnectionScreen(
    phase: ConnectionPhase,
    code: UiWormholeCode?,
    status: UiTransferStatus,
    failure: UiFailure,
    detail: String?,
    transport: String?,
    modifier: Modifier = Modifier,
    /**
     * Real coordinator snapshot for the send-side progress and success phases.
     * Null for every other phase; the progress bar renders only when this model
     * reports `canShowProgress` (real bytes), never for a placeholder.
     */
    transfer: UiTransfer? = null,
    reduceMotion: Boolean = false,
    snackbarHostState: SnackbarHostState = remember { SnackbarHostState() },
    onRetry: () -> Unit = {},
    onCancel: () -> Unit = {},
    onCopyCode: (UiWormholeCode) -> Unit = {},
    onShareCode: (UiWormholeCode) -> Unit = {},
    onQrUnavailable: () -> Unit = {},
    /** Dismiss the persistent success surface (already-verified transfer). */
    onDone: () -> Unit = {},
) {
    val spacing = WormholeTheme.spacing

    Scaffold(
        modifier = modifier.fillMaxSize(),
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = when (phase) {
                            ConnectionPhase.TRANSFERRING -> "Sending"
                            ConnectionPhase.COMPLETED -> "Sent"
                            else -> "Connect"
                        },
                        style = WormholeTheme.typography.titleLarge,
                    )
                },
                actions = {
                    // A completed transfer is already verified; only "Done" remains.
                    if (phase != ConnectionPhase.COMPLETED) {
                        OutlinedButton(onClick = onCancel) {
                            Icon(
                                imageVector = WormholeIcons.Close,
                                contentDescription = null, // decorative: the "Cancel" label names the action
                                modifier = Modifier.size(spacing.md),
                            )
                            Spacer(Modifier.width(spacing.sm))
                            Text("Cancel", style = WormholeTheme.typography.labelLarge)
                        }
                    }
                },
            )
        },
    ) { padding ->
        val transitionSpec = tween<Float>(
            durationMillis = if (reduceMotion) 0 else WormholeTheme.motion.effectiveDuration(WormholeTheme.motion.medium),
            easing = WormholeTheme.motion.standard,
        )

        AnimatedContent(
            targetState = phase,
            transitionSpec = { fadeIn(transitionSpec) togetherWith fadeOut(transitionSpec) },
            label = "connectionPhase",
            modifier = Modifier
                .padding(padding)
                .fillMaxSize(),
        ) { currentPhase ->
            when (currentPhase) {
                ConnectionPhase.IDLE, ConnectionPhase.GENERATING_CODE ->
                    PendingState(
                        headline = "Preparing a secure code…",
                        body = "Setting up an encrypted connection. Nothing is sent until you share the code.",
                        icon = WormholeIcons.Info,
                    )

                ConnectionPhase.CODE_READY ->
                    CodeState(
                        code = code,
                        onCopyCode = onCopyCode,
                        onShareCode = onShareCode,
                        onQrUnavailable = onQrUnavailable,
                        reduceMotion = reduceMotion,
                        transport = null,
                    )

                ConnectionPhase.WAITING_FOR_PEER ->
                    CodeState(
                        code = code,
                        onCopyCode = onCopyCode,
                        onShareCode = onShareCode,
                        onQrUnavailable = onQrUnavailable,
                        reduceMotion = reduceMotion,
                        transport = null,
                        waitingText = "Waiting for the recipient to enter this code…",
                    )

                ConnectionPhase.CONNECTING, ConnectionPhase.NEGOTIATING ->
                    PendingState(
                        headline = "Connecting…",
                        body = "Establishing the encrypted channel. This may take a moment.",
                        transport = truthfulTransport(status, transport),
                        icon = WormholeIcons.Link,
                    )

                ConnectionPhase.CONNECTED ->
                    // Only reached when the coordinator truly reports a connection. No fabricated data.
                    StatusState(
                        headline = "Connected",
                        body = "The secure channel is ready. The transfer will begin shortly.",
                        transport = truthfulTransport(status, transport),
                    )

                ConnectionPhase.TRANSFERRING ->
                    TransferringState(
                        transfer = transfer,
                        transport = truthfulTransport(status, transport),
                        onCancel = onCancel,
                    )

                ConnectionPhase.COMPLETED ->
                    CompletedState(
                        transfer = transfer,
                        transport = truthfulTransport(status, transport),
                        onDone = onDone,
                    )

                ConnectionPhase.BLOCKED ->
                    BlockedState(
                        failure = failure,
                        detail = detail,
                        onRetry = onRetry,
                        onNewTransfer = onCancel,
                    )

                ConnectionPhase.ERROR ->
                    ErrorState(
                        failure = failure,
                        detail = detail,
                        onRetry = onRetry,
                    )
            }
        }
    }
}

/** Transport is shown only when the coordinator reported it in an active/terminal state. */
private fun truthfulTransport(status: UiTransferStatus, transport: String?): String? =
    transport?.takeIf {
        it.isNotBlank() && status in setOf(
            UiTransferStatus.CONNECTING, UiTransferStatus.TRANSFERRING, UiTransferStatus.COMPLETED,
        )
    }

@Composable
private fun PendingState(
    headline: String,
    body: String,
    transport: String? = null,
    icon: ImageVector = WormholeIcons.Info,
) {
    val spacing = WormholeTheme.spacing
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(spacing.lg),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(spacing.md, Alignment.CenterVertically),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null, // decorative: the headline below names the phase
            tint = WormholeTheme.extendedColors.accentMuted,
            modifier = Modifier.size(spacing.xxl),
        )
        Text(
            text = headline,
            style = WormholeTheme.typography.headlineMedium,
            textAlign = TextAlign.Center,
            modifier = Modifier,
        )
        Text(
            text = body,
            style = WormholeTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        // Indeterminate: signals a real pending operation, not byte-level progress.
        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        TransportLine(transport)
    }
}

@Composable
private fun CodeState(
    code: UiWormholeCode?,
    onCopyCode: (UiWormholeCode) -> Unit,
    onShareCode: (UiWormholeCode) -> Unit,
    onQrUnavailable: () -> Unit,
    reduceMotion: Boolean,
    transport: String? = null,
    waitingText: String? = null,
) {
    val spacing = WormholeTheme.spacing
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(spacing.lg),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(spacing.md),
    ) {
        WormholeCodeDisplay(
            code = code,
            onCopyCode = onCopyCode,
            onShareCode = onShareCode,
            onQrUnavailable = onQrUnavailable,
            reduceMotion = reduceMotion,
        )
        if (waitingText != null && code != null) {
            Text(
                text = waitingText,
                style = WormholeTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                modifier = Modifier,
            )
        }
        TransportLine(transport)
    }
}

/**
 * Send-side live progress. Every number comes from [transfer] (the coordinator's
 * snapshot); when the total is unknown [TransferProgress] renders nothing rather
 * than an invented bar. Only a real snapshot may reach this phase.
 */
@Composable
private fun TransferringState(
    transfer: UiTransfer?,
    transport: String?,
    onCancel: () -> Unit,
) {
    val spacing = WormholeTheme.spacing
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(spacing.lg),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(spacing.md, Alignment.CenterVertically),
    ) {
        Icon(
            imageVector = WormholeIcons.Send,
            contentDescription = null, // decorative: the headline names the state
            tint = WormholeTheme.extendedColors.accentMuted,
            modifier = Modifier.size(spacing.xxl),
        )
        Text(
            text = "Sending",
            style = WormholeTheme.typography.headlineMedium,
            textAlign = TextAlign.Center,
            modifier = Modifier,
        )
        if (transfer != null) {
            Text(
                text = transfer.displayName.ifBlank { "Outgoing transfer" },
                style = WormholeTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
            // Animated, truthful bar + measured bytes/speed/ETA.
            TransferProgress(
                transfer = transfer,
                animated = true,
                modifier = Modifier.fillMaxWidth(),
            )
        }
        Text(
            text = "Keep this screen open until the transfer finishes.",
            style = WormholeTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        TransportLine(transport)
        OutlinedButton(onClick = onCancel) {
            Icon(
                imageVector = WormholeIcons.Close,
                contentDescription = null, // decorative: the "Cancel transfer" label names the action
                modifier = Modifier.size(spacing.md),
            )
            Spacer(Modifier.width(spacing.sm))
            Text("Cancel transfer", style = WormholeTheme.typography.labelLarge)
        }
    }
}

/**
 * Persistent send success surface: a one-shot animated tick (keyed by the real
 * transfer id, so it never loops) plus the verified byte total. Nothing here is
 * celebrated unless the coordinator reported COMPLETED.
 */
@Composable
private fun CompletedState(
    transfer: UiTransfer?,
    transport: String?,
    onDone: () -> Unit,
) {
    val spacing = WormholeTheme.spacing
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(spacing.lg),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(spacing.md, Alignment.CenterVertically),
    ) {
        // AnimatedSuccessTick honours reduced motion through WormholeTheme.motion.
        AnimatedSuccessTick(
            transferId = transfer?.id ?: "completed",
            isCompleted = true,
        )
        Text(
            text = "Transfer complete",
            style = WormholeTheme.typography.headlineMedium,
            textAlign = TextAlign.Center,
            modifier = Modifier.semantics { contentDescription = "Transfer complete" },
        )
        if (transfer != null) {
            Text(
                text = transfer.displayName.ifBlank { "Outgoing transfer" },
                style = WormholeTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
            if (transfer.bytesTransferred > 0L) {
                Text(
                    text = "${formatBytes(transfer.bytesTransferred)} sent and verified",
                    style = WormholeTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
            }
        }
        TransportLine(transport)
        Button(onClick = onDone) {
            Icon(
                imageVector = WormholeIcons.Completed,
                contentDescription = null, // decorative: the "Done" label names the action
                modifier = Modifier.size(spacing.md),
            )
            Spacer(Modifier.width(spacing.sm))
            Text("Done", style = WormholeTheme.typography.labelLarge)
        }
    }
}

@Composable
private fun StatusState(headline: String, body: String, transport: String?) {
    val spacing = WormholeTheme.spacing
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(spacing.lg),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(spacing.md, Alignment.CenterVertically),
    ) {
        Icon(
            imageVector = WormholeIcons.Completed,
            contentDescription = null, // decorative: the headline names the state
            tint = WormholeTheme.extendedColors.success,
            modifier = Modifier.size(spacing.xxl),
        )
        Text(text = headline, style = WormholeTheme.typography.headlineMedium)
        Text(
            text = body,
            style = WormholeTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        TransportLine(transport)
    }
}

/**
 * Blocked state. ONLY a real ENGINE_UNAVAILABLE signal may claim the engine is
 * missing. Other blocks (for example a rejected resume of an already finished
 * transfer) show their actual reason and offer a fresh start instead of falsely
 * telling the user transfers are disabled in this build.
 */
@Composable
private fun BlockedState(
    failure: UiFailure,
    detail: String?,
    onRetry: () -> Unit,
    onNewTransfer: () -> Unit,
) {
    val spacing = WormholeTheme.spacing
    val engineUnavailable = failure == UiFailure.ENGINE_UNAVAILABLE
    val body = detail ?: UiMappers.failureGuidance(failure)
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(spacing.lg),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(spacing.md, Alignment.CenterVertically),
    ) {
        Icon(
            imageVector = WormholeIcons.Error,
            contentDescription = null, // decorative: the headline names the blocked state
            tint = MaterialTheme.colorScheme.error,
            modifier = Modifier.size(spacing.xxl),
        )
        Text(
            text = if (engineUnavailable) "Transfers unavailable" else "Transfer blocked",
            style = WormholeTheme.typography.headlineMedium,
            color = MaterialTheme.colorScheme.error,
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Assertive },
        )
        if (engineUnavailable) {
            Text(
                text = UiMappers.failureGuidance(UiFailure.ENGINE_UNAVAILABLE),
                style = WormholeTheme.typography.bodyLarge,
                textAlign = TextAlign.Center,
            )
        }
        // detail is supplied by the coordinator/ViewModel and must be secret-free.
        if (body.isNotBlank() && (!engineUnavailable || detail != null)) {
            Text(
                text = body,
                style = WormholeTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        }
        Text(
            text = "Status: blocked — no code, no transfer, no simulated progress.",
            style = WormholeTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        if (engineUnavailable) {
            RetryButton(onRetry)
        } else {
            Button(onClick = onNewTransfer) {
                Icon(
                    imageVector = WormholeIcons.Add,
                    contentDescription = null, // decorative: the label names the action
                    modifier = Modifier.size(spacing.md),
                )
                Spacer(Modifier.width(spacing.sm))
                Text("Start a new transfer", style = WormholeTheme.typography.labelLarge)
            }
        }
    }
}

@Composable
private fun ErrorState(failure: UiFailure, detail: String?, onRetry: () -> Unit) {
    val spacing = WormholeTheme.spacing
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(spacing.lg),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(spacing.md, Alignment.CenterVertically),
    ) {
        Icon(
            imageVector = WormholeIcons.Error,
            contentDescription = null, // decorative: the headline names the error state
            tint = MaterialTheme.colorScheme.error,
            modifier = Modifier.size(spacing.xxl),
        )
        Text(
            text = "Connection failed",
            style = WormholeTheme.typography.headlineMedium,
            color = MaterialTheme.colorScheme.error,
            modifier = Modifier.semantics {
                liveRegion = LiveRegionMode.Assertive
            },
        )
        Text(
            text = UiMappers.failureGuidance(failure),
            style = WormholeTheme.typography.bodyLarge,
            textAlign = TextAlign.Center,
        )
        if (detail != null) {
            Text(
                text = detail,
                style = WormholeTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        }
        RetryButton(onRetry)
    }
}

@Composable
private fun RetryButton(onRetry: () -> Unit) {
    val spacing = WormholeTheme.spacing
    Button(onClick = onRetry) {
        Icon(
            imageVector = WormholeIcons.Refresh,
            contentDescription = null, // decorative: the "Retry" label names the action
            modifier = Modifier.size(spacing.md),
        )
        Spacer(Modifier.width(spacing.sm))
        Text("Retry", style = WormholeTheme.typography.labelLarge)
    }
}

/** Direct/relay label is rendered only when actually supplied by the coordinator. */
@Composable
private fun TransportLine(transport: String?) {
    if (transport == null) return
    val spacing = WormholeTheme.spacing
    Text(
        text = "Connection type: $transport",
        style = WormholeTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier
            .padding(top = spacing.sm)
            .semantics { contentDescription = "Connection type: $transport" },
    )
}
