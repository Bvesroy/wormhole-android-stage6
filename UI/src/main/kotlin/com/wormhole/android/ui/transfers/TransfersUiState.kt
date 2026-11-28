package com.wormhole.android.ui.transfers

import com.wormhole.android.ui.model.UiAppState
import com.wormhole.android.ui.model.UiEffect
import com.wormhole.android.ui.model.UiFailure
import com.wormhole.android.ui.model.UiTransfer
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow

/**
 * Minimal, UI-safe capability boundary for the active-transfer dashboard and detail screen.
 *
 * The integration lead binds this interface to the real frozen `TransferCoordinator`
 * (ANDROID/CONTRACTS.md §2 / ANDROID/API_SURFACE.md §2) with an adapter that maps
 * `TransferProgress` -> `UiTransfer` through `UiMappers` and `AppState` -> `UiAppState`.
 * Nothing in this interface exposes core/platform/Room types, paths, URIs, or secrets,
 * so it is fakeable on the JVM for Compose previews and ViewModel tests.
 *
 * No production implementation may synthesise transfers, progress, or success. With the
 * Stage 4/5 engines absent, the real coordinator publishes BLOCKED / ENGINE_UNAVAILABLE
 * and the UI renders that honestly.
 */
interface DashboardCoordinator {
    /** Authoritative transfer list (StateFlow current value also restores pending UI on STARTED). */
    val transfers: StateFlow<List<UiTransfer>>

    /** One-shot signals. Never replayed as durable state. */
    val events: Flow<DashboardEvent>

    /** Starts or re-attaches the foreground service. Boolean = command accepted, not completion. */
    fun begin(id: String): Boolean

    /** Cancels an active/queued transfer. Boolean = command accepted. */
    fun cancel(id: String): Boolean

    /** Deletes a history record only; never touches user files. Boolean = command accepted. */
    fun deleteHistory(id: String): Boolean
}

/** One-shot, secret-free events adapted from `PlatformEvent` (API_SURFACE §1.6). */
sealed interface DashboardEvent {
    data class StateChanged(val state: UiAppState) : DashboardEvent

    /** Non-terminal/terminal error notice; message is contract-guaranteed secret-free. */
    data class Error(val failure: UiFailure, val message: String) : DashboardEvent

    /** Receive-side offer; the dashboard may surface it as a message, never read its contents. */
    data class IncomingOffer(val id: String, val summary: String, val senderLabel: String?) : DashboardEvent
}

/**
 * UI effect for opening a completed transfer through the Activity's SAF viewer.
 * Carries only the opaque destination label and verification label — never a path/URI.
 * The Activity resolves the label via SAF; the ViewModel performs no I/O.
 */
data class OpenCompleted(val destinationLabel: String, val verification: String?) : UiEffect

/** Why the dashboard is showing a recovery/degradation banner. */
enum class RecoveryReason {
    INTERRUPTED,
    RECOVERING,
    DEGRADED,
    ENGINE_UNAVAILABLE,
}

data class RecoveryBanner(
    val reason: RecoveryReason,
    /** Transfers the user may legitimately resume via [DashboardCoordinator.begin]. */
    val resumableIds: List<String> = emptyList(),
)

/** Load phase of the dashboard. */
enum class TransfersPhase { LOADING, READY, ERROR }

/**
 * Single immutable dashboard/detail state. All fields are always available so that
 * configuration changes and process death restore without losing selection or filters.
 */
data class TransfersUiState(
    val phase: TransfersPhase = TransfersPhase.LOADING,
    val transfers: List<UiTransfer> = emptyList(),
    val selectedId: String? = null,
    val appState: UiAppState = UiAppState.IDLE,
    val banner: RecoveryBanner? = null,
    val error: UiTransferError? = null,
) {
    val selected: UiTransfer? get() = transfers.firstOrNull { it.id == selectedId }

    val activeCount: Int get() = transfers.count { !it.isTerminal }

    /** True only when the selected transfer may be opened through the SAF viewer. */
    val canOpenSelected: Boolean
        get() = selected?.let { it.status == com.wormhole.android.ui.model.UiTransferStatus.COMPLETED && it.destinationLabel != null && it.verification != null } == true
}

data class UiTransferError(
    val failure: UiFailure,
    val message: String,
)
