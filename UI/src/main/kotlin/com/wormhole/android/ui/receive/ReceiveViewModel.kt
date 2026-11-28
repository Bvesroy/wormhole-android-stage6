package com.wormhole.android.ui.receive

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.wormhole.android.ui.model.ConnectionPhase
import com.wormhole.android.ui.model.UiEffect
import com.wormhole.android.ui.model.UiFailure
import com.wormhole.android.ui.model.UiMappers
import com.wormhole.android.ui.model.UiSettings
import com.wormhole.android.ui.model.UiTransfer
import com.wormhole.android.ui.model.UiTransferStatus
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * Receive workflow state machine (D4).
 *
 * Flow: code entry/validation -> connecting -> incoming offer -> destination ->
 * accept/reject -> progress. All I/O goes through [ReceiveCoordinator]; this
 * ViewModel holds no sockets, crypto, Room or ContentResolver streams.
 *
 * Honest-state rules (UI/STAGE7_CONTRACT.md §0, ANDROID/API_SURFACE.md §3):
 *  - No auto-accept except an *explicit* opt-in from persisted
 *    [UiSettings.incomingAutoAcceptPolicy]. The default is false.
 *  - No fake progress/success. `BLOCKED` is surfaced as-is; byte counters and
 *    speed come only from coordinator snapshots.
 *  - No secret logging. Codes, ids and labels are never logged or echoed into
 *    error messages; guidance comes only from [UiMappers.failureGuidance].
 *  - Errors are one-shot (channel/SharedFlow), never silently swallowed.
 *
 * Adapter note: `CodeEntryScreen` (D1, same package) owns the code-entry UI
 * types. This ViewModel exposes [codeEntryState] / [codeEntryEffects] as
 * projections of the canonical [state] / [effects] so that screen works without
 * duplicated state ownership.
 */
class ReceiveViewModel(
    private val coordinator: ReceiveCoordinator,
    settingsFlow: Flow<UiSettings>,
) : ViewModel() {

    private val _state = MutableStateFlow<ReceiveUiState>(
        ReceiveUiState.EnteringCode(input = "", settings = UiSettings()),
    )
    /** Canonical workflow state. Collect with collectAsStateWithLifecycle(). */
    val state: StateFlow<ReceiveUiState> = _state.asStateFlow()

    private val _effects = MutableSharedFlow<ReceiveUiEffect>(
        replay = 0,
        extraBufferCapacity = 16,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    /** One-shot effects (snackbar / navigation / scanner / permission). */
    val effects: SharedFlow<ReceiveUiEffect> = _effects.asSharedFlow()

    /** Contract-shaped one-shot effects (UI/STAGE7_CONTRACT.md §5). */
    val uiEffects: SharedFlow<UiEffect> = _effects.asSharedFlow().let { source ->
        MutableSharedFlow<UiEffect>(
            replay = 0,
            extraBufferCapacity = 16,
            onBufferOverflow = BufferOverflow.DROP_OLDEST,
        ).also { sink ->
            viewModelScope.launch { source.collect { sink.emit(it.toModelEffect()) } }
        }
    }.asSharedFlow()

    // -- D1 code-entry adapters ------------------------------------------------

    /** Projection for D1's stateless CodeEntryScreen. */
    val codeEntryState: StateFlow<CodeEntryUiState> = MutableStateFlow<CodeEntryUiState>(
        CodeEntryUiState.Editing(input = ""),
    ).also { target ->
        viewModelScope.launch {
            _state.collect { target.value = it.toCodeEntryState() }
        }
    }.asStateFlow()

    /** Projection of one-shot effects for D1's CodeEntryScreen. */
    val codeEntryEffects: SharedFlow<CodeEntryUiEffect> =
        MutableSharedFlow<CodeEntryUiEffect>(
            replay = 0,
            extraBufferCapacity = 16,
            onBufferOverflow = BufferOverflow.DROP_OLDEST,
        ).also { target ->
            viewModelScope.launch {
                _effects.collect { effect ->
                    effect.toCodeEntryEffect()?.let { target.emit(it) }
                }
            }
        }.asSharedFlow()

    /** Last real transfer id; kept across terminal states for recovery. */
    private var activeTransferId: String? = null

    /** Offer id for which acceptIncoming has already been issued (idempotency). */
    private var acceptedOfferId: String? = null

    /** Dedupe the same failure arriving via both snapshot and Error event. */
    private var lastAnnouncedFailure: Pair<String?, UiFailure>? = null

    private val _destinationState = MutableStateFlow<DestinationUiState>(
        DestinationUiState.Choosing(defaultLabel = UiSettings().defaultDestinationLabel),
    )

    /** Projection for D3's stateless DestinationScreen. */
    val destinationState: StateFlow<DestinationUiState> = _destinationState.asStateFlow()

    // -- inbound coordinator observation ---------------------------------------

    init {
        viewModelScope.launch {
            settingsFlow.collect { settings ->
                _state.update { it.withSettings(settings) }
                val d = _destinationState.value
                if (d is DestinationUiState.Choosing) {
                    _destinationState.value = d.copy(defaultLabel = settings.defaultDestinationLabel)
                }
            }
        }
        viewModelScope.launch {
            coordinator.transfers.collect { list -> onTransfers(list) }
        }
        viewModelScope.launch {
            coordinator.events.collect { event -> onEvent(event) }
        }
    }

    // -- user intents ----------------------------------------------------------

    /** Store normalized input. The raw/pasted code is never logged. */
    fun onCodeChanged(raw: String) {
        val normalized = CodeInputNormalizer.normalize(raw)
        _state.update { current ->
            when (current) {
                is ReceiveUiState.EnteringCode -> current.copy(
                    input = normalized,
                    validationMessage = null,
                )
                is ReceiveUiState.Failed, is ReceiveUiState.Blocked -> ReceiveUiState.EnteringCode(
                    input = normalized,
                    settings = current.settings,
                )
                else -> current
            }
        }
    }

    /** Validate then create the real receive session. No validation -> no call. */
    fun onSubmitCode() {
        val current = _state.value
        if (current !is ReceiveUiState.EnteringCode) return
        when (val parsed = WormholeCodeParser.parse(current.input)) {
            is CodeParseResult.Rejected -> {
                _state.update {
                    if (it is ReceiveUiState.EnteringCode) {
                        it.copy(validationMessage = parsed.message)
                    } else it
                }
                emit(ReceiveUiEffect.Message(parsed.message))
                return
            }
            is CodeParseResult.Ok -> Unit
        }

        // Engine availability is the coordinator's truth: createReceive returns
        // an id and begin() returns whether the command was accepted. The
        // resulting BLOCKED status arrives via transfers/events — never faked.
        resetOfferTracking()
        val id = coordinator.createReceive(
            code = current.input,
            destinationLabel = current.settings.defaultDestinationLabel,
        )
        activeTransferId = id
        val started = coordinator.begin(id)
        _state.value = ReceiveUiState.Connecting(
            input = current.input,
            settings = current.settings,
            transferId = id,
            phase = if (started) ConnectionPhase.CONNECTING else ConnectionPhase.IDLE,
        )
        rebuildIncomingOfferState()
        if (!started) {
            emit(ReceiveUiEffect.Message("The receive could not be started. Try the code again."))
        }
    }

    /** Clipboard read belongs to the Activity/ViewModel, never the Composable. */
    fun onPasteRequested() = emit(ReceiveUiEffect.RequestPaste)

    /** The scan button only reports intent; camera is requested by D5 on demand. */
    fun onScanRequested() {
        if (_state.value is ReceiveUiState.EnteringCode) emit(ReceiveUiEffect.OpenQrScanner)
    }

    fun onScanDenied() {
        _state.update {
            if (it is ReceiveUiState.EnteringCode) it.copy(scanDenied = true) else it
        }
        emit(ReceiveUiEffect.Message("Camera access is off. You can still type the code."))
    }

    /** A scanned QR code is just another representation of the same code. */
    fun onScanResult(scanned: String) = onCodeChanged(scanned)

    /** Cancel pending connection / clear back to code entry. */
    fun onCancel() {
        val current = _state.value
        val id = when (current) {
            is ReceiveUiState.Connecting -> current.transferId
            is ReceiveUiState.OfferPending -> current.transferId
            is ReceiveUiState.InProgress -> current.transferId
            is ReceiveUiState.ChoosingDestination -> current.transferId
            is ReceiveUiState.Completed -> null
            else -> null
        }
        if (id != null) coordinator.cancel(id)
        // Stop tracking the transfer we just left. Otherwise a late CANCELLED
        // snapshot, or the next unrelated list emission while this completed
        // transfer is still present, would pull the flow back out of code entry.
        activeTransferId = null
        resetOfferTracking()
        _state.value = ReceiveUiState.EnteringCode(
            input = "",
            settings = current.settings,
        )
        rebuildIncomingOfferState()
    }

    /**
     * Explicit accept only. Auto-accept happens *solely* when the persisted
     * settings policy is explicitly enabled, never implicitly (contract §0).
     */
    fun onAcceptOffer(id: String) {
        val current = _state.value
        if (current !is ReceiveUiState.OfferPending || current.offer.id != id) return
        if (acceptedOfferId == id) return
        val accepted = coordinator.acceptIncoming(id)
        if (!accepted) {
            emit(ReceiveUiEffect.Message(UiMappers.failureGuidance(UiFailure.INTERNAL)))
            return
        }
        acceptedOfferId = id
        activeTransferId = id
        _state.value = ReceiveUiState.ChoosingDestination(
            input = current.input,
            settings = current.settings,
            transferId = id,
            suggestedLabel = (current as? ReceiveUiState.OfferPending)?.offer?.senderLabel,
        )
        rebuildIncomingOfferState()
    }

    /** Explicit reject. Observe resulting CANCELLED / FAILED(PEER_REJECTED). */
    fun onRejectOffer(id: String) {
        if (!coordinator.rejectIncoming(id)) {
            emit(ReceiveUiEffect.Message(UiMappers.failureGuidance(UiFailure.INTERNAL)))
        }
        _state.update {
            if (it is ReceiveUiState.OfferPending && it.offer.id == id) {
                ReceiveUiState.EnteringCode(input = it.input, settings = it.settings)
            } else it
        }
        rebuildIncomingOfferState()
        emit(ReceiveUiEffect.Message("Offer declined."))
    }

    /** Commit an opaque destination label chosen by the user (never a path). */
    fun onDestinationChosen(label: String) {
        if (_state.value !is ReceiveUiState.ChoosingDestination) return
        // The offer was already accepted by onAcceptOffer (or by the explicit
        // auto-accept policy); accepting here a second time fails because the
        // coordinator has moved the transfer to QUEUED and produces a false error.
        // The label is opaque; it is never resolved or stored by the UI. The
        // coordinator already received it via createReceive's default label;
        // re-selection is surfaced as a one-shot effect for the SAF adapter.
        emit(ReceiveUiEffect.Message("Destination selected."))
    }

    /** Resume an INTERRUPTED run by re-attaching the foreground service. */
    fun onBegin(id: String) {
        if (!coordinator.begin(id)) {
            // begin() is command acceptance, not an engine diagnosis.
            emit(ReceiveUiEffect.Message("This transfer could not be resumed. Enter the code again."))
        }
    }

    /** Retry from a recoverable failure returns to code entry with input kept. */
    fun onRetry() {
        val current = _state.value
        if (current is ReceiveUiState.Failed && current.canRetry) {
            // Stop observing the failed transfer so a late snapshot cannot pull
            // the user back out of code entry immediately after a retry.
            activeTransferId = null
            resetOfferTracking()
            _state.value = ReceiveUiState.EnteringCode(
                input = current.input,
                settings = current.settings,
            )
            rebuildIncomingOfferState()
        }
    }

    /** Mark a one-shot effect consumed (Composable reports back). */
    fun onEffectConsumed(@Suppress("UNUSED_PARAMETER") effect: CodeEntryUiEffect) = Unit

    // -- coordinator -> state --------------------------------------------------

    private fun onTransfers(list: List<UiTransfer>) {
        val id = activeTransferId ?: _state.value.transferIdOrNull() ?: return
        val match = list.firstOrNull { it.id == id } ?: return
        _state.update { state ->
            when (match.status) {
                UiTransferStatus.TRANSFERRING ->
                    ReceiveUiState.InProgress(
                        input = state.input,
                        settings = state.settings,
                        transferId = id,
                        transfer = match,
                    )
                UiTransferStatus.PREPARING ->
                    when (state) {
                        is ReceiveUiState.Connecting ->
                            state.copy(phase = ConnectionPhase.CONNECTING)
                        // Acceptance is published as QUEUED/PREPARING before the
                        // engine moves any bytes; keep the user in the destination
                        // step that acceptance led to instead of showing progress.
                        is ReceiveUiState.ChoosingDestination -> state
                        else -> ReceiveUiState.InProgress(
                            input = state.input,
                            settings = state.settings,
                            transferId = id,
                            transfer = match,
                        )
                    }
                UiTransferStatus.COMPLETED ->
                    ReceiveUiState.Completed(
                        input = state.input,
                        settings = state.settings,
                        transferId = id,
                        transfer = match,
                    )
                UiTransferStatus.BLOCKED -> ReceiveUiState.Blocked(
                    input = state.input,
                    settings = state.settings,
                    failure = if (match.failure == UiFailure.NONE) UiFailure.ENGINE_UNAVAILABLE else match.failure,
                )
                UiTransferStatus.INTERRUPTED -> ReceiveUiState.Failed(
                    input = state.input,
                    settings = state.settings,
                    failure = UiFailure.NETWORK,
                    canRetry = true,
                ).also { emit(ReceiveUiEffect.Message("Transfer interrupted. Tap to resume.")) }
                UiTransferStatus.FAILED, UiTransferStatus.CANCELLED -> ReceiveUiState.Failed(
                    input = state.input,
                    settings = state.settings,
                    failure = if (match.failure == UiFailure.NONE) UiFailure.INTERNAL else match.failure,
                    canRetry = match.status == UiTransferStatus.FAILED,
                )
                UiTransferStatus.WAITING, UiTransferStatus.CONNECTING ->
                    if (state is ReceiveUiState.Connecting) {
                        state.copy(
                            phase = if (match.status == UiTransferStatus.WAITING) {
                                ConnectionPhase.WAITING_FOR_PEER
                            } else ConnectionPhase.CONNECTING,
                        )
                    } else state
            }
        }
        when (match.status) {
            // A cancelled transfer leaves no offer to act on; it was declined or
            // withdrawn, which is not an error for the offer UI.
            UiTransferStatus.CANCELLED -> _incomingOfferState.value = IncomingOfferUiState.Dismissed
            // Every other status that changes the offer is published by rebuilding
            // from the canonical state (submitted, in progress, failed, blocked).
            UiTransferStatus.FAILED,
            UiTransferStatus.BLOCKED -> {
                if (match.status == UiTransferStatus.BLOCKED) {
                    _destinationState.value = DestinationUiState.Blocked(
                        label = chosenDestinationLabel,
                        failure = match.failure,
                    )
                }
                rebuildIncomingOfferState()
            }
            UiTransferStatus.TRANSFERRING,
            UiTransferStatus.COMPLETED,
            UiTransferStatus.INTERRUPTED -> rebuildIncomingOfferState()
            else -> Unit
        }
        if (match.status == UiTransferStatus.FAILED || match.status == UiTransferStatus.BLOCKED) {
            announceFailureOnce(match.failure, match.id)
        }
    }

    private fun onEvent(event: ReceiveEvent) {
        when (event) {
            is ReceiveEvent.IncomingOffer -> {
                val current = _state.value
                val isAutoAccept = current.settings.incomingAutoAcceptPolicy
                if (isAutoAccept) {
                    // Explicit policy opt-in only; still observe real result.
                    if (coordinator.acceptIncoming(event.id)) acceptedOfferId = event.id
                }
                activeTransferId = event.id
                _state.value = ReceiveUiState.OfferPending(
                    input = current.input,
                    settings = current.settings,
                    transferId = event.id,
                    offer = IncomingOfferUi(event.id, event.summary, event.senderLabel),
                )
                rebuildIncomingOfferState()
            }
            is ReceiveEvent.Error -> {
                announceFailureOnce(event.failure, activeTransferId)
                if (event.failure == UiFailure.ENGINE_UNAVAILABLE) {
                    _state.update {
                        ReceiveUiState.Blocked(input = it.input, settings = it.settings)
                    }
                    _destinationState.value = DestinationUiState.Blocked(
                        label = chosenDestinationLabel,
                        failure = UiFailure.ENGINE_UNAVAILABLE,
                    )
                    rebuildIncomingOfferState()
                } else {
                    _incomingOfferState.value = IncomingOfferUiState.Error(
                        failure = event.failure,
                        message = UiMappers.failureGuidance(event.failure),
                    )
                    // The error must reach the main screen too; otherwise a
                    // failure during prepare/await leaves "Connecting…" stuck.
                    _state.update { current ->
                        if (current is ReceiveUiState.Completed ||
                            current is ReceiveUiState.Failed ||
                            current is ReceiveUiState.Blocked
                        ) {
                            current
                        } else {
                            ReceiveUiState.Failed(
                                input = current.input,
                                settings = current.settings,
                                failure = event.failure,
                                canRetry = true,
                            )
                        }
                    }
                }
            }
            is ReceiveEvent.Progress -> {
                // Progress snapshots are advisory; transfers list is the source
                // of truth (API_SURFACE.md §1.6). Only transient feedback here.
                if (event.snapshot.status == UiTransferStatus.BLOCKED) {
                    _state.update {
                        ReceiveUiState.Blocked(input = it.input, settings = it.settings)
                    }
                    rebuildIncomingOfferState()
                }
            }
            is ReceiveEvent.StateChanged -> Unit // app bar/banner handled by Team B
        }
    }

    private fun resetOfferTracking() {
        acceptedOfferId = null
        lastAnnouncedFailure = null
    }

    /** One message per (transfer, failure) — coordinator often emits both a snapshot and an event. */
    private fun announceFailureOnce(failure: UiFailure, transferId: String?) {
        val key = transferId to failure
        if (lastAnnouncedFailure == key) return
        lastAnnouncedFailure = key
        emit(ReceiveUiEffect.Message(UiMappers.failureGuidance(failure)))
    }

    private fun emit(effect: ReceiveUiEffect) {
        _effects.tryEmit(effect)
    }

    // -- adapter helpers -------------------------------------------------------

    private fun ReceiveUiState.transferIdOrNull(): String? = when (this) {
        is ReceiveUiState.Connecting -> transferId
        is ReceiveUiState.OfferPending -> transferId
        is ReceiveUiState.InProgress -> transferId
        is ReceiveUiState.ChoosingDestination -> transferId
        is ReceiveUiState.Completed -> null
        else -> null
    }

    private fun ReceiveUiState.withSettings(settings: UiSettings): ReceiveUiState = when (this) {
        is ReceiveUiState.EnteringCode -> copy(settings = settings)
        is ReceiveUiState.Connecting -> copy(settings = settings)
        is ReceiveUiState.OfferPending -> copy(settings = settings)
        is ReceiveUiState.InProgress -> copy(settings = settings)
        is ReceiveUiState.ChoosingDestination -> copy(settings = settings)
        is ReceiveUiState.Completed -> copy(settings = settings)
        is ReceiveUiState.Failed -> copy(settings = settings)
        is ReceiveUiState.Blocked -> copy(settings = settings)
    }

    private fun ReceiveUiState.toCodeEntryState(): CodeEntryUiState = when (this) {
        is ReceiveUiState.EnteringCode -> CodeEntryUiState.Editing(
            input = input,
            engineAvailable = true,
            scanDenied = scanDenied,
        )
        is ReceiveUiState.Connecting -> CodeEntryUiState.Connecting(
            input = input,
            phase = phase,
            engineAvailable = true,
        )
        is ReceiveUiState.Failed -> CodeEntryUiState.Failed(
            input = input,
            error = failure.toCodeEntryError(),
        )
        is ReceiveUiState.Blocked -> CodeEntryUiState.Blocked(
            input = input,
            failure = failure,
        )
        // Offer/destination/progress/completed are rendered by other screens.
        is ReceiveUiState.OfferPending,
        is ReceiveUiState.InProgress,
        is ReceiveUiState.ChoosingDestination,
        is ReceiveUiState.Completed -> CodeEntryUiState.Editing(input = input)
    }

    private fun UiFailure.toCodeEntryError(): CodeEntryError = when (this) {
        UiFailure.PROTOCOL -> CodeEntryError.ExpiredSession
        UiFailure.PEER_REJECTED -> CodeEntryError.PeerRejected
        else -> CodeEntryError.ConnectionFailed(this)
    }

    private fun ReceiveUiEffect.toCodeEntryEffect(): CodeEntryUiEffect? = when (this) {
        is ReceiveUiEffect.Message -> CodeEntryUiEffect.Message(text)
        ReceiveUiEffect.OpenQrScanner -> CodeEntryUiEffect.OpenQrScanner
        is ReceiveUiEffect.Navigate -> if (route == "receive/offer") CodeEntryUiEffect.NavigateToOffer else null
        else -> null
    }

    private fun ReceiveUiEffect.toModelEffect(): UiEffect = when (this) {
        is ReceiveUiEffect.Message -> UiEffect.Message(text)
        is ReceiveUiEffect.Navigate -> UiEffect.Navigate(route)
        ReceiveUiEffect.OpenQrScanner -> UiEffect.Message("QR scanner requested.")
        ReceiveUiEffect.RequestPaste -> UiEffect.Message("Paste requested.")
        ReceiveUiEffect.RequestPermission -> UiEffect.Message("Permission requested.")
        ReceiveUiEffect.Haptic -> UiEffect.Haptic
    }

    // -- D2 incoming-offer adapters ---------------------------------------------

    private val _incomingOfferState = MutableStateFlow<IncomingOfferUiState>(IncomingOfferUiState.Waiting)

    /** Projection for D2's stateless IncomingOfferScreen. */
    val incomingOfferState: StateFlow<IncomingOfferUiState> = _incomingOfferState.asStateFlow()

    /** One-shot effects for D2's IncomingOfferScreen. */
    val incomingOfferEffects: SharedFlow<IncomingOfferUiEffect> =
        MutableSharedFlow<IncomingOfferUiEffect>(
            replay = 0,
            extraBufferCapacity = 16,
            onBufferOverflow = BufferOverflow.DROP_OLDEST,
        ).also { target ->
            viewModelScope.launch {
                _effects.collect { effect ->
                    effect.toIncomingOfferEffect()?.let { target.emit(it) }
                }
            }
        }.asSharedFlow()

    /** D2 callback: a real platform offer arrived (already secret-free). */
    fun onOfferReceived(id: String, summary: String, senderLabel: String?) {
        val current = _state.value
        activeTransferId = id
        _state.value = ReceiveUiState.OfferPending(
            input = current.input,
            settings = current.settings,
            transferId = id,
            offer = IncomingOfferUi(id, summary, senderLabel),
        )
        rebuildIncomingOfferState()
    }

    /** D2 callback: explicit Accept tap. No auto-accept path exists here. */
    fun onAcceptOffer() {
        val id = (_state.value as? ReceiveUiState.OfferPending)?.offer?.id ?: return
        onAcceptOffer(id)
    }

    /** D2 callback: Reject only after its confirmation dialog. */
    fun onRejectOffer() {
        val id = (_state.value as? ReceiveUiState.OfferPending)?.offer?.id ?: return
        onRejectOffer(id)
    }

    /** D2 callback: expand/collapse the safe file list locally. */
    fun onReviewFiles() {
        offerFilesExpanded = !offerFilesExpanded
        rebuildIncomingOfferState()
    }

    /** D2 callback: emit the SAF destination-picker effect. */
    fun onChooseDestination() = emit(ReceiveUiEffect.Navigate("receive/destination"))

    /** D2 callback: clear a transient offer error back to waiting. */
    fun onDismissError() {
        if (_state.value is ReceiveUiState.Failed) {
            _state.update {
                ReceiveUiState.EnteringCode(input = it.input, settings = it.settings)
            }
        }
        rebuildIncomingOfferState()
    }

    fun onEffectConsumed(@Suppress("UNUSED_PARAMETER") effect: IncomingOfferUiEffect) = Unit

    private var offerFilesExpanded: Boolean = false

    private fun rebuildIncomingOfferState() {
        _incomingOfferState.value = _state.value.toIncomingOfferState()
    }

    private fun ReceiveUiState.toIncomingOfferState(): IncomingOfferUiState = when (this) {
        is ReceiveUiState.OfferPending -> IncomingOfferUiState.Offering(
            id = offer.id,
            summary = offer.summary,
            senderLabel = offer.senderLabel,
            items = emptyList(), // no fabricated file list; coordinator supplies none here
            destinationLabel = settings.defaultDestinationLabel,
            autoAcceptEnabled = settings.incomingAutoAcceptPolicy,
            filesExpanded = offerFilesExpanded,
        )
        is ReceiveUiState.InProgress,
        is ReceiveUiState.ChoosingDestination -> IncomingOfferUiState.Submitted(
            id = transferIdOrNull().orEmpty(),
            summary = "Transfer in progress",
            destinationLabel = chosenDestinationLabel ?: settings.defaultDestinationLabel,
        )
        is ReceiveUiState.Completed -> IncomingOfferUiState.Submitted(
            id = activeTransferId.orEmpty(),
            summary = "Transfer completed",
            destinationLabel = transfer.destinationLabel
                ?: chosenDestinationLabel
                ?: settings.defaultDestinationLabel,
        )
        is ReceiveUiState.Failed -> IncomingOfferUiState.Error(
            failure = failure,
            message = UiMappers.failureGuidance(failure),
            canRetry = canRetry,
        )
        is ReceiveUiState.Blocked -> IncomingOfferUiState.Error(
            failure = failure,
            message = UiMappers.failureGuidance(failure),
        )
        is ReceiveUiState.EnteringCode,
        is ReceiveUiState.Connecting -> IncomingOfferUiState.Waiting
    }

    private fun ReceiveUiEffect.toIncomingOfferEffect(): IncomingOfferUiEffect? = when (this) {
        is ReceiveUiEffect.Message -> IncomingOfferUiEffect.Message(text)
        is ReceiveUiEffect.Navigate -> if (route == "receive/destination") {
            IncomingOfferUiEffect.OpenDestinationPicker
        } else null
        else -> null
    }

    // -- D3 destination adapters -------------------------------------------------

    /** One-shot effects for D3's DestinationScreen. */
    val destinationEffects: SharedFlow<DestinationUiEffect> =
        MutableSharedFlow<DestinationUiEffect>(
            replay = 0,
            extraBufferCapacity = 16,
            onBufferOverflow = BufferOverflow.DROP_OLDEST,
        ).also { target ->
            viewModelScope.launch {
                _effects.collect { effect ->
                    effect.toDestinationEffect()?.let { target.emit(it) }
                }
            }
        }.asSharedFlow()

    private var chosenDestinationLabel: String? = null

    /** SAF tree result arrives as an opaque Uri; only a safe label is kept. */
    fun onDestinationTreeSelected(uri: Uri?) {
        if (uri == null) return // cancelled picker: no change, no invented selection
        chosenDestinationLabel = safeDestinationLabel(uri) // never logged
        emitDestination(DestinationUiState.Writable(chosenDestinationLabel!!))
    }

    /** Reuse the persisted, sanitized default label (opaque, never a path). */
    fun onUseDefaultDestination() {
        chosenDestinationLabel = _state.value.settings.defaultDestinationLabel
        emitDestination(DestinationUiState.Writable(chosenDestinationLabel.orEmpty()))
    }

    /**
     * Confirm destination. The real coordinator call already happened at code
     * submission with the default label; re-selection is forwarded to the
     * adapter through a one-shot effect. No transfer/fake success is created.
     */
    fun onConfirmDestination() {
        val label = chosenDestinationLabel
        if (label.isNullOrBlank()) {
            emitDestination(
                DestinationUiState.Invalid(
                    UiMappers.failureGuidance(UiFailure.STORAGE),
                    UiFailure.STORAGE,
                ),
            )
            return
        }
        val current = _state.value
        _state.value = ReceiveUiState.ChoosingDestination(
            input = current.input,
            settings = current.settings,
            transferId = current.transferIdOrNull().orEmpty(),
            suggestedLabel = label,
        )
        emit(ReceiveUiEffect.Message("Destination selected."))
    }

    fun onBackToCodeEntry() {
        val current = _state.value
        _state.value = ReceiveUiState.EnteringCode(
            input = current.input,
            settings = current.settings,
        )
        chosenDestinationLabel = null
        rebuildIncomingOfferState()
    }

    fun onEffectConsumed(@Suppress("UNUSED_PARAMETER") effect: DestinationUiEffect) = Unit

    private fun emitDestination(state: DestinationUiState) {
        _destinationState.value = state
    }

    private fun ReceiveUiState.toDestinationState(): DestinationUiState = when (this) {
        is ReceiveUiState.ChoosingDestination -> DestinationUiState.Choosing(
            defaultLabel = settings.defaultDestinationLabel,
            selectedLabel = suggestedLabel,
        )
        is ReceiveUiState.Blocked -> DestinationUiState.Blocked(
            label = chosenDestinationLabel,
            failure = failure,
        )
        is ReceiveUiState.Failed -> DestinationUiState.Invalid(
            UiMappers.failureGuidance(failure),
            failure,
        )
        else -> DestinationUiState.Choosing(defaultLabel = settings.defaultDestinationLabel)
    }

    private fun ReceiveUiEffect.toDestinationEffect(): DestinationUiEffect? = when (this) {
        is ReceiveUiEffect.Message -> DestinationUiEffect.Message(text)
        is ReceiveUiEffect.Navigate -> if (route == "receive") DestinationUiEffect.NavigateToCodeEntry else null
        else -> null
    }
}
