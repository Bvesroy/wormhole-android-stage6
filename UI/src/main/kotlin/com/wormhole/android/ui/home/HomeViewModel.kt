@file:Suppress("unused")

package com.wormhole.android.ui.home

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.wormhole.android.ui.model.UiAppState
import com.wormhole.android.ui.model.UiEffect
import com.wormhole.android.ui.model.UiFailure
import com.wormhole.android.ui.model.UiMappers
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
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.launch

/*
 * Stage 7 Home ViewModel (Team B3). Binding contract: UI/STAGE7_CONTRACT.md §§0,4,5.
 *
 * BOUNDARY
 *  - The :ui module cannot import ::app internals. [TransferSource] below is the
 *    narrow, UI-owned seam the integration lead binds to the real
 *    `TransferCoordinator` (mapping frozen types through `model/UiMappers.kt`).
 *    It contains NO sockets, crypto, Room, ContentResolver or raw file data.
 *  - Production flows observe the injected source only. This file contains no
 *    fake data: every list row and every event originates from [TransferSource].
 *  - No progress, speed, ETA or success is invented. `UiTransfer.canShowProgress`
 *    / `canShowEta` (lead-owned model) remain the only truth guards.
 *
 * LIFECYCLE
 *  - `state` is a StateFlow and `effects` is a one-shot SharedFlow; both are
 *    `collectAsStateWithLifecycle()`/`LaunchedEffect` friendly (§5).
 *  - `onUiStarted()` re-reads the coordinator's current value so pending UI
 *    survives process death / rotation (android-ui-recovery skill).
 *  - Errors are surfaced exactly once as UiEffect.Message and never silently
 *    swallowed; durable state stays authoritative via the transfers flow.
 */

/**
 * UI-facing one-shot event, already mapped from the frozen `PlatformEvent` by the
 * integration lead. Mirrors `integration/BridgeEvent.kt` without importing app types.
 */
sealed interface UiEvent {
    /** Full snapshot for transient highlight; the list flow stays authoritative. */
    data class Progress(val snapshot: UiTransfer) : UiEvent
    data class IncomingOffer(val id: String, val summary: String, val senderLabel: String?) : UiEvent
    /** App-state name mapped via [UiMappers.appState]. */
    data class StateChanged(val appState: String) : UiEvent
    data class Error(val failure: UiFailure, val message: String) : UiEvent
}

/**
 * The small seam the integration lead binds to the real `TransferCoordinator`.
 *
 * Signature (for the lead):
 * ```
 * interface TransferSource {
 *     val transfers: StateFlow<List<UiTransfer>>
 *     val events: Flow<UiEvent>
 *     val history: Flow<List<UiTransfer>>
 * }
 * ```
 * The lead's adapter maps `coordinator.transfers` and `coordinator.history`
 * through `UiMappers` into `UiTransfer`, and maps `coordinator.events` into
 * [UiEvent]. No fake values are supplied in production; previews/tests may
 * provide a JVM fake that fails closed with `BLOCKED`/`ENGINE_UNAVAILABLE`.
 */
interface TransferSource {
    val transfers: StateFlow<List<UiTransfer>>
    val events: Flow<UiEvent>
    val history: Flow<List<UiTransfer>>
}

/** Why a recovery/status banner is visible on the home screen. */
enum class HomeBannerReason {
    /** Engine absent / STAGE 6 reality: transfers blocked. */
    ENGINE_UNAVAILABLE,
    /** Connectivity degraded; non-fatal. */
    DEGRADED,
    /** Re-attaching after process death or network loss. */
    RECOVERING,
    /** One or more runs were interrupted and may be resumed with begin(id). */
    INTERRUPTED,
}

data class HomeBanner(
    val reason: HomeBannerReason,
    /** Ids eligible for `begin(id)` (only INTERRUPTED runs). */
    val resumableIds: List<String> = emptyList(),
    val message: String,
)

/** Loading / error phases for the home screen (contract §5: every screen has states). */
enum class HomePhase { LOADING, READY, ERROR }

data class HomeUiState(
    val phase: HomePhase = HomePhase.LOADING,
    val transfers: List<UiTransfer> = emptyList(),
    val recentHistory: List<UiTransfer> = emptyList(),
    val appState: UiAppState = UiAppState.IDLE,
    val banner: HomeBanner? = null,
    val error: UiFailure? = null,
) {
    /** True when a transfer is actively running (drives "View transfers" CTA). */
    val hasActive: Boolean
        get() = transfers.any { !it.isTerminal }

    /** True when the honest engine-unavailable state should be shown. */
    val isBlocked: Boolean
        get() = transfers.any { it.status == UiTransferStatus.BLOCKED } ||
            error == UiFailure.ENGINE_UNAVAILABLE

    /** True when there is nothing at all to render (empty state, not loading/error). */
    val isEmpty: Boolean
        get() = phase == HomePhase.READY && transfers.isEmpty() && recentHistory.isEmpty()
}

/**
 * Lifecycle-aware home state holder.
 *
 * Owns no sockets, files, paths, secrets or database handles: every value is
 * observed from [TransferSource]. Boolean/id-returning commands are delegated to
 * feature ViewModels (Send/Receive/Transfers); home only navigates and resumes.
 */
class HomeViewModel(
    private val source: TransferSource,
) : ViewModel() {

    private val _state = MutableStateFlow(HomeUiState())
    val state: StateFlow<HomeUiState> = _state.asStateFlow()

    private val _effects = MutableSharedFlow<UiEffect>(
        replay = 0,
        extraBufferCapacity = 16,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    val effects: SharedFlow<UiEffect> = _effects.asSharedFlow()

    init {
        observeTransfers()
        observeHistory()
        observeEvents()
        // Recovery skill: restore pending UI immediately from the coordinator's
        // current value rather than waiting for an event that may have been lost.
        restoreFromCurrent()
    }

    // --- observation -------------------------------------------------------

    private fun observeTransfers() {
        viewModelScope.launch {
            source.transfers
                .catch { throwable ->
                    val message = throwable.message?.takeIf { it.isNotBlank() }
                        ?: "Transfer state could not be loaded."
                    _state.value = _state.value.copy(
                        phase = HomePhase.ERROR,
                        error = UiFailure.INTERNAL,
                    )
                    _effects.emit(UiEffect.Message(message))
                }
                .collect { snapshots ->
                    _state.value = _state.value.copy(
                        phase = HomePhase.READY,
                        transfers = snapshots,
                        error = null,
                        banner = bannerFor(snapshots, _state.value.appState),
                    )
                }
        }
    }

    private fun observeHistory() {
        viewModelScope.launch {
            source.history
                .catch { throwable ->
                    // History is secondary: a failure must not blank the home screen.
                    val message = throwable.message?.takeIf { it.isNotBlank() }
                        ?: "Recent transfers could not be loaded."
                    _effects.emit(UiEffect.Message(message))
                }
                .collect { rows ->
                    _state.value = _state.value.copy(recentHistory = rows)
                }
        }
    }

    private fun observeEvents() {
        viewModelScope.launch {
            source.events
                .catch { throwable ->
                    val message = throwable.message?.takeIf { it.isNotBlank() }
                        ?: "A transfer update could not be delivered."
                    _effects.emit(UiEffect.Message(message))
                }
                .collect { event ->
                    when (event) {
                        is UiEvent.StateChanged -> {
                            val mapped = UiMappers.appState(event.appState)
                            _state.value = _state.value.copy(
                                appState = mapped,
                                banner = bannerFor(_state.value.transfers, mapped),
                            )
                        }
                        is UiEvent.Error -> {
                            // One-shot only: never stored as durable state.
                            val guidance = UiMappers.failureGuidance(event.failure)
                            val message = event.message.ifBlank { guidance }
                            if (event.failure == UiFailure.ENGINE_UNAVAILABLE) {
                                _state.value = _state.value.copy(
                                    error = UiFailure.ENGINE_UNAVAILABLE,
                                    banner = bannerFor(
                                        _state.value.transfers,
                                        UiAppState.DEGRADED,
                                        engineUnavailable = true,
                                    ),
                                )
                            }
                            _effects.emit(UiEffect.Message(message.ifBlank { "Something went wrong." }))
                        }
                        is UiEvent.IncomingOffer -> {
                            val sender = event.senderLabel?.let { "$it: " }.orEmpty()
                            _effects.emit(UiEffect.Message("$sender${event.summary}"))
                        }
                        is UiEvent.Progress -> {
                            // Transient highlight only; the snapshot flow is authoritative.
                            val snapshot = event.snapshot
                            if (snapshot.status == UiTransferStatus.BLOCKED) {
                                _state.value = _state.value.copy(
                                    banner = bannerFor(
                                        _state.value.transfers,
                                        _state.value.appState,
                                        engineUnavailable = true,
                                    ),
                                )
                            }
                        }
                    }
                }
        }
    }

    // --- lifecycle ---------------------------------------------------------

    /**
     * Call from the screen's `LaunchedEffect` / lifecycle STARTED. Re-reads the
     * coordinator's current value so pending transfers and banners survive
     * rotation and process death (android-ui-recovery skill).
     */
    fun onUiStarted() {
        restoreFromCurrent()
    }

    private fun restoreFromCurrent() {
        val snapshots = source.transfers.value
        _state.value = _state.value.copy(
            phase = HomePhase.READY,
            transfers = snapshots,
            banner = bannerFor(snapshots, _state.value.appState),
        )
    }

    // --- user actions ------------------------------------------------------

    /** Navigation effects only; the target screens own the actual coordinator calls. */
    fun openSend() = navigate("send")

    fun openReceive() = navigate("receive")

    fun openTransfers() = navigate("transfers")

    fun openHistory() = navigate("history")

    fun openSettings() = navigate("settings")

    fun openTransfer(id: String) = navigate("transfers/$id")

    private fun navigate(route: String) {
        _effects.tryEmit(UiEffect.Navigate(route))
    }

    /**
     * Resume affordance for INTERRUPTED transfers (§4.7). This is intentionally a
     * navigation effect to the transfers screen rather than a direct engine call:
     * the dashboard ViewModel owns `begin(id)` and its honest failure handling.
     */
    fun resumeInterrupted(id: String) = navigate("transfers/$id")

    /** Dismisses a non-fatal banner without mutating authoritative transfer state. */
    fun dismissBanner() {
        _state.value = _state.value.copy(banner = null)
    }

    /**
     * Alias matching B2's `HomeViewModelSource.onDismissNotice()` so the lead's
     * host adapter can forward directly without a wrapper. This ViewModel keeps
     * its contract-required `StateFlow<HomeUiState>` name/shape, so it does not
     * declare `HomeViewModelSource` itself (that would require a second `state`
     * property of a different type; B2's file explicitly permits a host adapter).
     */
    fun onDismissNotice() = dismissBanner()

    /** Alias matching B2's `HomeViewModelSource.onRefresh()`. */
    fun onRefresh() = onUiStarted()

    // --- banner derivation -------------------------------------------------

    /**
     * Prefers the engine-blocked / DEGRADED notices over recovery, then RECOVERING,
     * then explicit INTERRUPTED runs. Never claims active or completed transfers.
     */
    private fun bannerFor(
        snapshots: List<UiTransfer>,
        appState: UiAppState,
        engineUnavailable: Boolean = false,
    ): HomeBanner? {
        val hasBlocked = engineUnavailable || snapshots.any { it.status == UiTransferStatus.BLOCKED }
        val resumable = snapshots
            .filter { it.status == UiTransferStatus.INTERRUPTED }
            .map { it.id }
        return when {
            hasBlocked -> HomeBanner(
                reason = HomeBannerReason.ENGINE_UNAVAILABLE,
                message = UiMappers.failureGuidance(UiFailure.ENGINE_UNAVAILABLE),
            )
            appState == UiAppState.DEGRADED -> HomeBanner(
                reason = HomeBannerReason.DEGRADED,
                message = "Connection quality is reduced. Some transfers may be unavailable.",
            )
            appState == UiAppState.RECOVERING -> HomeBanner(
                reason = HomeBannerReason.RECOVERING,
                resumableIds = resumable,
                message = "Reconnecting to your transfers…",
            )
            resumable.isNotEmpty() -> HomeBanner(
                reason = HomeBannerReason.INTERRUPTED,
                resumableIds = resumable,
                message = "A transfer was interrupted. Tap to resume it.",
            )
            else -> null
        }
    }
}
