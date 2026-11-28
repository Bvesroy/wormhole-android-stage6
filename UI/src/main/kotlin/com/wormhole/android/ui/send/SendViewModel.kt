package com.wormhole.android.ui.send

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.wormhole.android.ui.model.ConnectionPhase
import com.wormhole.android.ui.model.UiDirection
import com.wormhole.android.ui.model.UiEffect
import com.wormhole.android.ui.model.UiFailure
import com.wormhole.android.ui.model.UiMappers
import com.wormhole.android.ui.model.UiSelectedItem
import com.wormhole.android.ui.model.UiTransfer
import com.wormhole.android.ui.model.UiTransferStatus
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch

internal const val SEND_MAX_ITEMS = 100
internal const val SEND_MAX_ITEM_BYTES = 4L * 1024L * 1024L * 1024L

/**
 * Send workflow ViewModel (UI/STAGE7_CONTRACT.md §5; Team C4).
 *
 * Depends only on the UI-owned [SendCoordinator] seam — never on core/platform
 * internals, sockets, ContentResolver streams, or Room. All I/O and engine
 * access stay behind the injected coordinator. Every emitted state is derived
 * from coordinator calls/observations; no fake progress, success, or codes.
 */
class SendViewModel(
    private val coordinator: SendCoordinator,
) : ViewModel() {

    private val _state = MutableStateFlow<SendUiState>(SendUiState.Loading)
    val state: StateFlow<SendUiState> = _state.asStateFlow()

    private val _effects = Channel<UiEffect>(Channel.BUFFERED)
    val effects: Flow<UiEffect> = _effects.receiveAsFlow()

    /** Transfer id created by the last [confirmAndStart], observed for outcomes. */
    private var activeId: String? = null

    init {
        // Recovery: restore pending UI from coordinator state on STARTED/init
        // (android-ui-recovery skill). Never invent a selection or code.
        restorePending()
        observeCoordinator()
    }

    // --- selection ---------------------------------------------------------

    /** Replaces the selection with a validated list. Invalid items are rejected. */
    fun setSelection(items: List<UiSelectedItem>) {
        val validated = validate(items)
        _state.value = if (validated.isEmpty()) {
            SendUiState.Selecting(emptyList())
        } else {
            SendUiState.Selecting(validated)
        }
    }

    /** Adds items to the current selection, de-duplicating by key. */
    fun addItems(items: List<UiSelectedItem>) {
        val current = (state.value as? SendUiState.Selecting)?.items.orEmpty()
        setSelection(current + items)
    }

    fun removeItem(key: String) {
        val current = (state.value as? SendUiState.Selecting)?.items.orEmpty()
        setSelection(current.filterNot { it.key == key })
    }

    /** Moves from selection to confirmation. No transfer is created here. */
    fun confirmSelection() {
        val selecting = state.value as? SendUiState.Selecting ?: return
        if (selecting.items.isEmpty()) {
            emitMessage("Choose at least one file to send.")
            return
        }
        _state.value = SendUiState.Confirming(
            items = selecting.items,
            displayName = displayNameFor(selecting.items),
            totalBytes = selecting.items.sumOf { it.sizeBytes.coerceAtLeast(0L) },
        )
    }

    fun backToSelection() {
        val confirming = state.value as? SendUiState.Confirming ?: return
        _state.value = SendUiState.Selecting(confirming.items)
    }

    // --- creation / start --------------------------------------------------

    /**
     * Calls createSend(...) then begin(id) — the exact §4.4 flow. Only safe
     * display data and opaque item references cross the boundary.
     */
    fun confirmAndStart(destinationLabel: String? = null) {
        val confirming = state.value as? SendUiState.Confirming ?: return
        val items = confirming.items
        if (items.isEmpty()) {
            emitMessage("Choose at least one file to send.")
            return
        }

        val request = SendRequest(
            displayName = confirming.displayName.ifBlank { displayNameFor(items) },
            // `key` is the opaque item reference supplied by the SAF/selection
            // adapter; the UI never resolves it to a path or reads its bytes.
            itemRefs = items.map { it.key },
            destinationLabel = destinationLabel,
        )

        val id = try {
            coordinator.createSend(request)
        } catch (t: Throwable) {
            _state.value = SendUiState.Error(
                UiFailure.INTERNAL,
                "The send could not be created. Please try again.",
            )
            return
        }

        activeId = id
        _state.value = SendUiState.Starting(id)

        val accepted = try {
            coordinator.begin(id)
        } catch (t: Throwable) {
            false
        }

        if (!accepted) {
            // begin() acceptance is not proof that the engine is missing. A rejected
            // command means this transfer cannot be started; say so truthfully.
            _state.value = SendUiState.Blocked(
                reason = "The transfer could not be started. Choose your files and start a new transfer.",
                failure = UiFailure.INTERNAL,
            )
            emitMessage("The transfer could not be started.")
        } else {
            // Remain in Starting until a real snapshot/event arrives. No phase
            // or code is invented here (contract §0 rule 3 / §5).
            _state.value = SendUiState.Starting(id)
        }
    }

    /** Re-attempt begin(id) after an interruption (§4.7 recovery affordance). */
    fun resume(id: String) {
        activeId = id
        _state.value = SendUiState.Starting(id)
        val accepted = try {
            coordinator.begin(id)
        } catch (t: Throwable) {
            false
        }
        if (!accepted) {
            // A finished/failed session cannot be re-begun with the same id. That is
            // NOT an engine-unavailable condition — only a real ENGINE_UNAVAILABLE
            // snapshot/event may claim the engine is missing.
            _state.value = SendUiState.Blocked(
                reason = "The transfer could not be resumed. Start a new transfer.",
                failure = UiFailure.INTERNAL,
            )
        }
    }

    fun cancel() {
        activeId?.let { coordinator.cancel(it) }
        activeId = null
        _state.value = SendUiState.Selecting(emptyList())
    }

    fun acknowledgeError() {
        activeId = null
        _state.value = SendUiState.Selecting(emptyList())
    }

    /**
     * Dismiss the persistent success surface. The transfer is already verified
     * complete, so nothing is cancelled and no engine call is made.
     */
    fun finish() {
        activeId = null
        _state.value = SendUiState.Selecting(emptyList())
    }

    // --- observation -------------------------------------------------------

    private fun observeCoordinator() {
        viewModelScope.launch {
            coordinator.snapshots.collect { snapshots ->
                val id = activeId ?: return@collect
                val snapshot = snapshots.firstOrNull { it.id == id } ?: return@collect
                applySnapshot(snapshot)
            }
        }
        viewModelScope.launch {
            coordinator.events.collect { event ->
                when (event) {
                    is SendEvent.Progress -> {
                        if (event.snapshot.id == activeId) applySnapshot(event.snapshot)
                    }
                    is SendEvent.CodeReady -> {
                        // The code is allocated before the coordinator publishes the
                        // next status, so show the real code + QR immediately.
                        if (activeId == null || event.id == activeId) {
                            activeId = event.id
                            appendPhase(ConnectionPhase.CODE_READY, event.code)
                        }
                    }
                    is SendEvent.Error -> {
                        val mapped = UiMappers.failure(event.failure.name)
                        if (mapped == UiFailure.ENGINE_UNAVAILABLE || mapped == UiFailure.URI_REVOKED) {
                            _state.value = SendUiState.Blocked(
                                reason = event.message.ifBlank { UiMappers.failureGuidance(mapped) },
                                failure = mapped,
                            )
                        } else {
                            _state.value = SendUiState.Error(mapped, event.message)
                        }
                        emitMessage(event.message.ifBlank { UiMappers.failureGuidance(mapped) })
                    }
                    is SendEvent.StateChanged -> {
                        if (event.degraded && _state.value is SendUiState.Connecting) {
                            emitMessage("Connection quality is reduced.")
                        }
                    }
                }
            }
        }
    }

    /** Maps a real snapshot into the state machine; never invents a code. */
    private fun applySnapshot(snapshot: SendSnapshot) {
        // The code is displayed only when the coordinator actually supplied one.
        val code = snapshot.code ?: currentCode()
        when (snapshot.status) {
            // QUEUED means the coordinator has created the transfer but has not
            // allocated a code yet. Once a real code exists (QUEUED + code, or a
            // CONNECTING snapshot right after allocation) the code card and its QR
            // are shown immediately — that is what the user asked for after Send.
            SendStatus.QUEUED ->
                if (code != null) {
                    appendPhase(ConnectionPhase.CODE_READY, code)
                } else {
                    appendPhase(ConnectionPhase.GENERATING_CODE, null)
                }
            SendStatus.CONNECTING ->
                if (code != null) {
                    appendPhase(ConnectionPhase.CODE_READY, code)
                } else {
                    appendPhase(ConnectionPhase.CONNECTING, null)
                }
            SendStatus.NEGOTIATING -> appendPhase(ConnectionPhase.NEGOTIATING, code)
            SendStatus.WAITING_FOR_ACCEPT -> appendPhase(ConnectionPhase.WAITING_FOR_PEER, code)
            SendStatus.ACTIVE -> setTransferring(snapshot, code)
            SendStatus.COMPLETED -> {
                // Persistent success surface (one-shot animated tick in the host).
                _state.value = SendUiState.Succeeded(snapshot.toUiTransfer())
                emitMessage("Transfer complete: ${snapshot.displayName}")
            }
            SendStatus.FAILED -> {
                val mapped = UiMappers.failure(snapshot.failure.name)
                _state.value = SendUiState.Error(
                    mapped,
                    snapshot.detail?.ifBlank { UiMappers.failureGuidance(mapped) }
                        ?: UiMappers.failureGuidance(mapped),
                )
            }
            SendStatus.CANCELLED -> {
                _state.value = SendUiState.Selecting(emptyList())
                emitMessage("Transfer cancelled.")
            }
            SendStatus.INTERRUPTED -> emitMessage("Transfer interrupted. Use Resume to continue.")
            SendStatus.BLOCKED_ENGINE_UNAVAILABLE -> {
                _state.value = SendUiState.Blocked(
                    reason = UiMappers.failureGuidance(UiFailure.ENGINE_UNAVAILABLE),
                    failure = UiFailure.ENGINE_UNAVAILABLE,
                )
            }
        }
    }

    /** Real byte progress for the sending side; nothing is synthesized. */
    private fun setTransferring(snapshot: SendSnapshot, code: String?) {
        val id = activeId ?: return
        if (snapshot.id != id) return
        val transfer = snapshot.toUiTransfer()
        val current = _state.value as? SendUiState.Transferring
        // Skip a redundant emission so a stable snapshot does not recompose the bar.
        if (current != null && current.transfer == transfer) return
        _state.value = SendUiState.Transferring(id = id, code = code, transfer = transfer)
    }

    /**
     * Mirrors a send snapshot onto the canonical UI transfer model. Direction,
     * counters, speed and failure all come from the coordinator; defaults stay
     * zero so the progress bar is never shown for an unknown total.
     */
    private fun SendSnapshot.toUiTransfer(): UiTransfer = UiTransfer(
        id = id,
        displayName = displayName,
        direction = UiDirection.SEND,
        status = status.toUiStatus(),
        bytesTransferred = bytesTransferred.coerceAtLeast(0L),
        bytesTotal = bytesTotal.coerceAtLeast(0L),
        speedBps = speedBps.takeIf { it.isFinite() && it > 0.0 } ?: 0.0,
        failure = UiMappers.failure(failure.name),
        detail = detail,
        destinationLabel = destinationLabel,
        verification = verification,
        itemCount = itemCount.coerceAtLeast(1),
    )

    private fun SendStatus.toUiStatus(): UiTransferStatus = when (this) {
        SendStatus.QUEUED -> UiTransferStatus.PREPARING
        SendStatus.CONNECTING -> UiTransferStatus.CONNECTING
        SendStatus.NEGOTIATING -> UiTransferStatus.CONNECTING
        SendStatus.WAITING_FOR_ACCEPT -> UiTransferStatus.WAITING
        SendStatus.ACTIVE -> UiTransferStatus.TRANSFERRING
        SendStatus.COMPLETED -> UiTransferStatus.COMPLETED
        SendStatus.FAILED -> UiTransferStatus.FAILED
        SendStatus.CANCELLED -> UiTransferStatus.CANCELLED
        SendStatus.INTERRUPTED -> UiTransferStatus.INTERRUPTED
        SendStatus.BLOCKED_ENGINE_UNAVAILABLE -> UiTransferStatus.BLOCKED
    }

    private fun appendPhase(phase: ConnectionPhase, code: String?) {
        val id = activeId ?: return
        // A late/duplicate code or status event must never pull the UI backwards
        // out of real progress or a completed transfer.
        val current = _state.value
        if (current is SendUiState.Transferring || current is SendUiState.Succeeded) return
        val currentPhase = (current as? SendUiState.Connecting)?.phase
        if (currentPhase == phase && currentCode() == code) return
        _state.value = SendUiState.Connecting(id = id, code = code, phase = phase)
    }

    /** Last real code observed from the coordinator, if any. */
    private fun currentCode(): String? = when (val current = _state.value) {
        is SendUiState.Connecting -> current.code
        is SendUiState.Transferring -> current.code
        else -> null
    }

    /** Restore pending UI from coordinator state (skill: android-ui-recovery). */
    private fun restorePending() {
        val pending = coordinator.snapshots.value.firstOrNull { snapshot ->
            snapshot.status in setOf(
                SendStatus.QUEUED,
                SendStatus.CONNECTING,
                SendStatus.NEGOTIATING,
                SendStatus.WAITING_FOR_ACCEPT,
                SendStatus.ACTIVE,
            )
        } ?: return
        activeId = pending.id
        if (pending.status == SendStatus.ACTIVE) {
            _state.value = SendUiState.Transferring(
                id = pending.id,
                code = pending.code,
                transfer = pending.toUiTransfer(),
            )
            return
        }
        _state.value = SendUiState.Connecting(
            id = pending.id,
            // The coordinator may already have allocated the real code; never
            // discard it on process/state restoration.
            code = pending.code,
            phase = when (pending.status) {
                SendStatus.WAITING_FOR_ACCEPT -> ConnectionPhase.WAITING_FOR_PEER
                SendStatus.QUEUED, SendStatus.CONNECTING, SendStatus.NEGOTIATING ->
                    if (pending.code != null) ConnectionPhase.CODE_READY else ConnectionPhase.CONNECTING
                else -> ConnectionPhase.CONNECTING
            },
        )
    }

    // --- validation --------------------------------------------------------

    /** Rejects invalid/unsafe selections; keeps only well-formed safe items. */
    private fun validate(items: List<UiSelectedItem>): List<UiSelectedItem> {
        if (items.size > SEND_MAX_ITEMS) {
            emitMessage("You can send up to $SEND_MAX_ITEMS items at once.")
            return emptyList()
        }
        val seen = HashSet<String>()
        val kept = ArrayList<UiSelectedItem>(items.size)
        for (item in items) {
            if (item.key.isBlank()) {
                emitMessage("An item has no valid reference and was skipped.")
                continue
            }
            if (item.displayName.isBlank()) {
                emitMessage("An item has no name and was skipped.")
                continue
            }
            if (item.sizeBytes > SEND_MAX_ITEM_BYTES) {
                emitMessage("An item is larger than 4 GiB and was skipped.")
                continue
            }
            if (!seen.add(item.key)) {
                emitMessage("A duplicate item was skipped.")
                continue
            }
            kept += item
        }
        return kept
    }

    private fun displayNameFor(items: List<UiSelectedItem>): String = when {
        items.isEmpty() -> ""
        items.size == 1 -> items.first().displayName
        else -> "${items.first().displayName} +${items.size - 1} more"
    }

    private fun emitMessage(text: String) {
        _effects.trySend(UiEffect.Message(text))
    }
}
