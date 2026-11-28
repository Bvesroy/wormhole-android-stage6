package wormhole.core.transfer.lifecycle

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import wormhole.core.transfer.api.TransferError
import wormhole.core.transfer.api.TransferState
import wormhole.core.transfer.progress.ProgressTracker
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Owns cancellation state and coordinates the progress tracker. All transfer
 * loops check [isCancelled] between records and close resources in finally.
 */
class TransferController(
    val progress: ProgressTracker,
    private val onCancel: () -> Unit = {},
) {
    private val cancelled = AtomicBoolean(false)
    private val _state = MutableStateFlow(TransferState.CREATED)
    val state: StateFlow<TransferState> get() = _state

    fun isCancelled(): Boolean = cancelled.get()

    fun checkCancelled() {
        if (cancelled.get()) throw TransferError.Cancelled()
    }

    fun update(state: TransferState, reason: String? = null) {
        progress.transition(state, reason)
        _state.value = state
    }

    fun cancel(reason: String = "cancelled") {
        if (cancelled.compareAndSet(false, true)) {
            try { onCancel() } catch (_: Throwable) {}
        }
    }

    fun fail(err: TransferError, finalState: TransferState = TransferState.FAILED) {
        progress.fail(err, finalState)
        _state.value = finalState
    }
}
