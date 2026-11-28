package com.wormhole.android.ui.receive

import com.wormhole.android.ui.model.ConnectionPhase
import com.wormhole.android.ui.model.UiFailure
import com.wormhole.android.ui.model.UiSettings
import com.wormhole.android.ui.model.UiTransfer
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow

/**
 * Minimal receive-side capability seam (UI/STAGE7_CONTRACT.md §0/§5).
 *
 * The integration lead binds this to the real `TransferCoordinator` through the
 * canonical `UiBridge` (integration/UiBinding.kt) — no UI file imports ::app,
 * core, platform or data internals. Every method is real; there is no production
 * fake. A JVM fake is trivial for previews/tests.
 *
 * Boolean returns mean "command accepted by the coordinator" only — the real
 * outcome must be observed via [transfers] / [events] (API_SURFACE.md §2).
 */
interface ReceiveCoordinator {
    /** Authoritative list of transfers; source of truth for rendering (§4.7). */
    val transfers: StateFlow<List<UiTransfer>>

    /** One-shot platform signals: progress, incoming offer, app state, error. */
    val events: Flow<ReceiveEvent>

    /**
     * Prepare a receive session from a validated, normalized Wormhole code.
     * The code is passed as an opaque string; the UI never resolves paths or
     * supplies secrets to storage/engine layers. Returns a transfer id.
     */
    fun createReceive(code: String, destinationLabel: String? = null): String

    /** Accept an incoming offer (§4.5/§4.6). Never auto-called by default. */
    fun acceptIncoming(id: String): Boolean

    /** Reject an incoming offer (§4.5/§4.6). */
    fun rejectIncoming(id: String): Boolean

    /** Start / attach the foreground service for a prepared transfer (§4.4). */
    fun begin(id: String): Boolean

    /** Cancel a queued/active transfer (§4.8). */
    fun cancel(id: String): Boolean
}

/** UI-facing, already-mapped one-shot events. No secret-bearing payloads. */
sealed interface ReceiveEvent {
    data class Progress(val snapshot: UiTransfer) : ReceiveEvent
    data class IncomingOffer(val id: String, val summary: String, val senderLabel: String?) : ReceiveEvent
    data class StateChanged(val appState: String) : ReceiveEvent
    data class Error(val failure: UiFailure, val message: String) : ReceiveEvent
}

/**
 * A pending incoming offer presented with explicit Accept / Reject affordances.
 * [summary] and [senderLabel] are safe display strings from the coordinator.
 */
data class IncomingOfferUi(
    val id: String,
    val summary: String,
    val senderLabel: String?,
)

/**
 * Canonical receive workflow state machine (UI/STAGE7_CONTRACT.md §5).
 * Every state is honest: no fabricated code, bytes, speed, ETA or success.
 */
sealed interface ReceiveUiState {
    /** The code currently entered (normalized display form); never logged. */
    val input: String
    val settings: UiSettings

    /** Code entry/edit. Manual entry is always available. */
    data class EnteringCode(
        override val input: String,
        override val settings: UiSettings,
        val scanDenied: Boolean = false,
        val validationMessage: String? = null,
    ) : ReceiveUiState

    /** Validated code submitted; session being established. */
    data class Connecting(
        override val input: String,
        override val settings: UiSettings,
        val transferId: String,
        val phase: ConnectionPhase,
    ) : ReceiveUiState

    /** A real incoming offer arrived; requires an explicit user decision. */
    data class OfferPending(
        override val input: String,
        override val settings: UiSettings,
        val transferId: String,
        val offer: IncomingOfferUi,
    ) : ReceiveUiState

    /** Bytes moving / transfer in progress; only truthful counters are rendered. */
    data class InProgress(
        override val input: String,
        override val settings: UiSettings,
        val transferId: String,
        val transfer: UiTransfer,
    ) : ReceiveUiState

    /** Destination prompt after accept (opaque label only; no path/URI). */
    data class ChoosingDestination(
        override val input: String,
        override val settings: UiSettings,
        val transferId: String,
        val suggestedLabel: String? = null,
    ) : ReceiveUiState

    /** Completed receive. No fabricated verification label. */
    data class Completed(
        override val input: String,
        override val settings: UiSettings,
        val transferId: String,
        val transfer: UiTransfer,
    ) : ReceiveUiState

    /** Non-terminal error notice; user may retry or cancel. */
    data class Failed(
        override val input: String,
        override val settings: UiSettings,
        val failure: UiFailure,
        val canRetry: Boolean,
    ) : ReceiveUiState

    /**
     * Honest engine-absent state (Stage 4/5 not implemented). No code is
     * generated, no progress fabricated. Terminal until engine exists.
     */
    data class Blocked(
        override val input: String,
        override val settings: UiSettings,
        val failure: UiFailure = UiFailure.ENGINE_UNAVAILABLE,
    ) : ReceiveUiState
}

/** One-shot effects for the receive workflow (snackbar / navigation / scanner). */
sealed interface ReceiveUiEffect {
    data class Message(val text: String) : ReceiveUiEffect
    data class Navigate(val route: String) : ReceiveUiEffect
    data object OpenQrScanner : ReceiveUiEffect
    data object RequestPaste : ReceiveUiEffect
    data object RequestPermission : ReceiveUiEffect
    data object Haptic : ReceiveUiEffect
}
