package com.wormhole.android.ui.transfers

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.wormhole.android.ui.model.UiAppState
import com.wormhole.android.ui.model.UiEffect
import com.wormhole.android.ui.model.UiFailure
import com.wormhole.android.ui.model.UiMappers
import com.wormhole.android.ui.model.UiTransfer
import com.wormhole.android.ui.model.UiTransferStatus
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.launch

/**
 * Dashboard + transfer-detail state holder.
 *
 * Owns no sockets, files, paths, secrets or database handles: every command goes through
 * [DashboardCoordinator], which the integration lead binds to the real
 * `TransferCoordinator`. The authoritative list is `coordinator.transfers`; the ViewModel
 * never invents progress, speed, ETA, or success. Boolean coordinator returns are treated
 * as "command accepted" only — the real outcome is observed through the transfers flow.
 */
class TransfersViewModel(
    private val coordinator: DashboardCoordinator,
) : ViewModel() {

    private val _state = MutableStateFlow(
        TransfersUiState(phase = TransfersPhase.LOADING),
    )
    val state: StateFlow<TransfersUiState> = _state.asStateFlow()

    private val _effects = MutableSharedFlow<UiEffect>(
        replay = 0,
        extraBufferCapacity = 16,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    val effects: SharedFlow<UiEffect> = _effects.asSharedFlow()

    private var appState: UiAppState = UiAppState.IDLE

    init {
        observeTransfers()
        observeEvents()
    }

    private fun observeTransfers() {
        viewModelScope.launch {
            coordinator.transfers
                .catch { throwable ->
                    val message = throwable.message?.takeIf { it.isNotBlank() }
                        ?: "Transfer state could not be loaded."
                    _state.value = _state.value.copy(
                        phase = TransfersPhase.ERROR,
                        error = UiTransferError(UiFailure.INTERNAL, message),
                    )
                    _effects.emit(UiEffect.Message(message))
                }
                .collect { snapshots ->
                    _state.value = _state.value.copy(
                        phase = TransfersPhase.READY,
                        transfers = snapshots,
                        error = null,
                        banner = recoveryBanner(snapshots, appState),
                    )
                }
        }
    }

    private fun observeEvents() {
        viewModelScope.launch {
            coordinator.events
                .catch { throwable ->
                    val message = throwable.message?.takeIf { it.isNotBlank() }
                        ?: "Transfer update could not be delivered."
                    _effects.emit(UiEffect.Message(message))
                }
                .collect { event ->
                    when (event) {
                        is DashboardEvent.StateChanged -> {
                            appState = event.state
                            _state.value = _state.value.copy(
                                appState = event.state,
                                banner = recoveryBanner(_state.value.transfers, event.state),
                            )
                        }
                        is DashboardEvent.Error -> {
                            // One-shot: never stored as durable state; state stays authoritative.
                            _effects.emit(UiEffect.Message(event.message.ifBlank { UiMappers.failureGuidance(event.failure) }))
                        }
                        is DashboardEvent.IncomingOffer -> {
                            val label = event.senderLabel?.let { "$it: " }.orEmpty()
                            _effects.emit(UiEffect.Message("$label${event.summary}"))
                        }
                    }
                }
        }
    }

    /** Re-reads the coordinator's current value on STARTED so pending UI survives death/rotation. */
    fun onUiStarted() {
        val snapshots = coordinator.transfers.value
        _state.value = _state.value.copy(
            phase = TransfersPhase.READY,
            transfers = snapshots,
            banner = recoveryBanner(snapshots, appState),
        )
    }

    fun select(id: String?) {
        _state.value = _state.value.copy(selectedId = id)
    }

    /** Starts/attaches FGS for QUEUED or INTERRUPTED transfers. */
    fun begin(id: String) {
        val transfer = _state.value.transfers.firstOrNull { it.id == id }
        when {
            transfer == null -> emitMessage("That transfer is no longer available.")
            transfer.status !in setOf(UiTransferStatus.PREPARING, UiTransferStatus.INTERRUPTED) ->
                emitMessage(UiMappers.failureGuidance(transfer.failure).ifBlank { "This transfer cannot be started." })
            !coordinator.begin(id) -> emitMessage("The transfer could not be started. Check its status.")
        }
        // Outcome is observed via coordinator.transfers; no local success mutation.
    }

    /** Retry is only meaningful where `begin(id)` is supported by the coordinator. */
    fun retry(id: String) = begin(id)

    fun cancel(id: String) {
        val transfer = _state.value.transfers.firstOrNull { it.id == id }
        when {
            transfer == null -> emitMessage("That transfer is no longer available.")
            transfer.isTerminal -> emitMessage("This transfer has already finished.")
            !coordinator.cancel(id) -> emitMessage("The transfer could not be cancelled. Check its status.")
        }
    }

    /**
     * Requests the Activity SAF viewer. Guarded by COMPLETED + non-null verification and
     * destination label (API_SURFACE §4.11). No path/URI is ever constructed here.
     */
    fun openCompleted(id: String) {
        val transfer = _state.value.transfers.firstOrNull { it.id == id }
        val label = transfer?.destinationLabel
        val verification = transfer?.verification
        if (transfer?.status == UiTransferStatus.COMPLETED && label != null && verification != null) {
            _effects.tryEmit(OpenCompleted(label, verification))
        } else {
            emitMessage("This transfer cannot be opened yet.")
        }
    }

    fun deleteHistory(id: String) {
        if (!coordinator.deleteHistory(id)) {
            emitMessage("The history record could not be removed. No files were changed.")
        }
    }

    private fun emitMessage(text: String) {
        _effects.tryEmit(UiEffect.Message(text))
    }

    private fun recoveryBanner(snapshots: List<UiTransfer>, appState: UiAppState): RecoveryBanner? {
        val resumable = snapshots.filter { it.status == UiTransferStatus.INTERRUPTED }.map { it.id }
        val hasBlocked = snapshots.any { it.status == UiTransferStatus.BLOCKED }
        return when {
            hasBlocked || appState == UiAppState.DEGRADED -> RecoveryBanner(
                if (hasBlocked) RecoveryReason.ENGINE_UNAVAILABLE else RecoveryReason.DEGRADED,
            )
            appState == UiAppState.RECOVERING -> RecoveryBanner(RecoveryReason.RECOVERING, resumable)
            resumable.isNotEmpty() -> RecoveryBanner(RecoveryReason.INTERRUPTED, resumable)
            else -> null
        }
    }
}
