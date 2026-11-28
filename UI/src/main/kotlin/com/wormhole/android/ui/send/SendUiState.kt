package com.wormhole.android.ui.send

import com.wormhole.android.ui.model.ConnectionPhase
import com.wormhole.android.ui.model.UiFailure
import com.wormhole.android.ui.model.UiSelectedItem
import com.wormhole.android.ui.model.UiTransfer
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow

/**
 * Minimal UI-owned seam for the send workflow (UI/STAGE7_CONTRACT.md §0/§1/§5).
 *
 * The :ui module may not import app/core/platform internals, so this is a
 * UI-local mirror of the frozen `TransferCoordinator` (ANDROID/API_SURFACE.md §2).
 * The integration lead binds it to the real coordinator by mapping the mirror
 * types below onto the frozen contract types. Method names and semantics match
 * the frozen contract verbatim; only the narrow send-side subset is exposed.
 *
 * Invariants (mirrored from the frozen contract):
 *  - [SendRequest.itemRefs] are opaque item references (for example `content://`
 *    URI strings supplied by the SAF adapter). The UI never resolves them to
 *    paths, never opens streams, and never reads bytes.
 *  - [SendRequest.displayName] is a safe, sanitized display label, never a path.
 *  - [SendRequest.destinationLabel] is an opaque label, never a filesystem path.
 *  - `begin` returns command acceptance, NOT completion; the real outcome is
 *    observed through [snapshots] / [events].
 *  - When engines are absent the coordinator publishes
 *    [SendStatus.BLOCKED_ENGINE_UNAVAILABLE] + [SendFailure.ENGINE_UNAVAILABLE].
 *    There is no simulated success.
 */
interface SendCoordinator {
    /** Current snapshots of all known transfers (mirror of `transfers`). */
    val snapshots: StateFlow<List<SendSnapshot>>

    /** Secret-free one-shot events (mirror of `events`). */
    val events: Flow<SendEvent>

    /** Creates an outgoing transfer and returns its opaque transfer id. */
    fun createSend(params: SendRequest): String

    /** Starts/attaches the foreground service; false means command not accepted. */
    fun begin(id: String): Boolean

    /** Cancels an active or queued transfer; safe to call repeatedly. */
    fun cancel(id: String): Boolean
}

/** UI-local mirror of the frozen `SendRequest` (safe fields only). */
data class SendRequest(
    val displayName: String,
    val itemRefs: List<String>,
    val destinationLabel: String? = null,
)

/** UI-local mirror of the frozen `TransferStatus` enum. */
enum class SendStatus {
    QUEUED, CONNECTING, NEGOTIATING, WAITING_FOR_ACCEPT, ACTIVE,
    COMPLETED, FAILED, CANCELLED, INTERRUPTED, BLOCKED_ENGINE_UNAVAILABLE,
}

/** UI-local mirror of the frozen `FailureCategory` enum. */
enum class SendFailure {
    NONE, NETWORK, STORAGE, PERMISSION, PROTOCOL, PEER_REJECTED,
    INSUFFICIENT_SPACE, URI_REVOKED, ENGINE_UNAVAILABLE, INTERNAL,
}

/**
 * UI-local mirror of the frozen `TransferProgress` snapshot. All string fields
 * are secret-free display values supplied by the coordinator.
 */
data class SendSnapshot(
    val id: String,
    val displayName: String,
    val status: SendStatus,
    val failure: SendFailure = SendFailure.NONE,
    val detail: String? = null,
    val itemCount: Int = 1,
    /** Real Wormhole code from the coordinator, or null while none exists. */
    val code: String? = null,
    /** Bytes the engine reports as sent; 0 until a real progress callback. */
    val bytesTransferred: Long = 0L,
    /** Offer total reported by the engine/resolver; 0 when genuinely unknown. */
    val bytesTotal: Long = 0L,
    /** Measured bytes/second from the coordinator; 0 until a real sample exists. */
    val speedBps: Double = 0.0,
    /** Opaque destination label supplied by the coordinator (never a path). */
    val destinationLabel: String? = null,
    /** Engine verification result label, when the coordinator supplies one. */
    val verification: String? = null,
)

/** UI-local mirror of the frozen `PlatformEvent`, narrowed to the send flow. */
sealed interface SendEvent {
    data class Progress(val snapshot: SendSnapshot) : SendEvent
    data class StateChanged(val degraded: Boolean) : SendEvent
    data class Error(val failure: SendFailure, val message: String) : SendEvent

    /**
     * The sender's mailbox allocated the real wormhole code. Display-only: the
     * user must be able to read it. Never logged by the UI.
     */
    data class CodeReady(val id: String, val code: String) : SendEvent
}

/**
 * State machine for the send workflow (UI/STAGE7_CONTRACT.md §5).
 *
 * Flow: [Loading] → [Selecting] → [Confirming] → [Starting] →
 * [Connecting] (code generation/waiting/connected phases) → terminal or
 * blocked/error. [Blocked] and [Error] are reachable from any action and are
 * always honest reflections of coordinator state — never fabricated success.
 */
sealed interface SendUiState {
    data object Loading : SendUiState

    /** User is selecting items; [items] are validated safe display entries. */
    data class Selecting(val items: List<UiSelectedItem>) : SendUiState

    /** Items chosen; awaiting user confirmation before creating the transfer. */
    data class Confirming(
        val items: List<UiSelectedItem>,
        val displayName: String,
        val totalBytes: Long,
    ) : SendUiState

    /** createSend returned an id; begin(id) is being attempted. */
    data class Starting(val id: String) : SendUiState

    /**
     * Transfer session is being established. [code] is the real Wormhole code
     * provided by the coordinator (null while none exists — never fabricated).
     */
    data class Connecting(val id: String, val code: String?, val phase: ConnectionPhase) : SendUiState

    /**
     * The engine is moving real bytes ([transfer] carries the coordinator's
     * counters). Rendered with truthful progress only; nothing is interpolated.
     */
    data class Transferring(
        val id: String,
        val code: String?,
        val transfer: UiTransfer,
    ) : SendUiState

    /**
     * The coordinator reported COMPLETED with a verified protocol hash. The host
     * renders a one-shot animated tick and a persistent "Done" affordance, so
     * success is not reduced to a transient snackbar.
     */
    data class Succeeded(val transfer: UiTransfer) : SendUiState

    /** Honest blocked state (engine unavailable / begin rejected). */
    data class Blocked(val reason: String, val failure: UiFailure) : SendUiState

    /** Terminal or non-terminal error with secret-free guidance. */
    data class Error(val failure: UiFailure, val message: String) : SendUiState
}
