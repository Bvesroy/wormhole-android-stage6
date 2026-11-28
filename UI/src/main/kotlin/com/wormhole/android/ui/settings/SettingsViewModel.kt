@file:Suppress("unused")

package com.wormhole.android.ui.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.wormhole.android.ui.model.UiAppState
import com.wormhole.android.ui.model.UiSettings
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/*
 * Ownership: Stage 7 swarm, agent G5 — exclusive file (AUDIT/STAGE7_EXECUTION_LEDGER.md §3,
 * Team G5). Boundaries: UI/STAGE7_CONTRACT.md §0/§1/§5; ANDROID/API_SURFACE.md §4.12.
 *
 * The ViewModel owns NO sockets, crypto, Room, ContentResolver streams or filesystem
 * paths. It observes [SettingsRepository] for the durable [UiSettings] snapshot and
 * calls [SettingsMaintenance] for the small set of settings actions, both supplied by
 * the integration lead at the `WormholeApp` boundary. Production receives the REAL
 * Stage 6 `SettingsStore` adapter; fakes are permitted only in previews/tests.
 *
 * HONESTY: engine availability is never toggled here. The lead injects the real
 * [engineAvailable] flag from UiBridge; [engineUnavailable] is derived from it and the
 * composable shows the informational banner only when the engine really is absent
 * (API_SURFACE §4.12). Maintenance actions report UNAVAILABLE when no real adapter is
 * wired — never a fabricated success.
 */

/**
 * Settings ViewModel. StateFlow<[SettingsUiState]> + one-shot [SharedFlow]<[SettingsEffect]>
 * per UI/STAGE7_CONTRACT.md §5.
 *
 * @param settingsRepository lead-bound persistence seam (real Stage 6 SettingsStore).
 * @param maintenance lead-bound capability seam for maintenance/status actions. May be
 *        null in a build where the platform adapter is not wired; every action then
 *        honestly reports [SettingsActionOutcome.UNAVAILABLE].
 * @param initialAppState observed global app state; defaults to IDLE and is typically
 *        updated by the lead from `coordinator.events` (`StateChanged`).
 * @param io Dispatcher for persistence/side-effect calls; injectable for JVM tests.
 */
class SettingsViewModel(
    private val settingsRepository: SettingsRepository,
    private val maintenance: SettingsMaintenance? = null,
    initialAppState: UiAppState = UiAppState.IDLE,
    /** Injected by the lead from UiBridge; production builds wire the real engine. */
    engineAvailable: Boolean = true,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) : ViewModel() {

    private val _uiState = MutableStateFlow(
        SettingsUiState(
            appState = initialAppState,
            engineUnavailable = !engineAvailable,
            engineDetail = if (engineAvailable) "" else SettingsUiState.ENGINE_DETAIL,
            loading = true,
        ),
    )
    val uiState: StateFlow<SettingsUiState> = _uiState.asStateFlow()

    private val _effects = MutableSharedFlow<SettingsEffect>(
        replay = 0,
        extraBufferCapacity = 16,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    val effects: SharedFlow<SettingsEffect> = _effects.asSharedFlow()

    init {
        // Durable preference stream: sanitized repository snapshots only.
        viewModelScope.launch {
            settingsRepository.get()
                .catch { emitFatalPreferenceError() }
                .collectLatest { settings -> _uiState.update { it.copy(settings = settings, loading = false) } }
        }
        // Observed status facts: notification + four allowed permissions only.
        refreshStatus()
    }

    // -----------------------------------------------------------------------
    // Preference mutation (theme / accent / destination / policy / prefs)
    // -----------------------------------------------------------------------

    /** Persist a complete settings snapshot. Callers must supply already-valid values. */
    fun updateSettings(settings: UiSettings) = viewModelScope.launch {
        runCatching { withContext(io) { settingsRepository.update(settings) } }
            .onSuccess { _uiState.update { it.copy(settings = settings) } }
            .onFailure { emitMessage(MESSAGE_SAVE_FAILED) }
    }

    fun setTheme(mode: com.wormhole.android.ui.model.UiThemeMode) =
        updateSettings(_uiState.value.settings.copy(theme = mode))

    fun setAccent(accent: com.wormhole.android.ui.model.UiAccent) =
        updateSettings(_uiState.value.settings.copy(accent = accent))

    /** [label] MUST be an opaque display label, never a path/URI/credential. */
    fun setDestinationLabel(label: String?) =
        updateSettings(_uiState.value.settings.copy(defaultDestinationLabel = label?.trim()?.take(120)))

    fun setIncomingAutoAccept(enabled: Boolean) =
        updateSettings(_uiState.value.settings.copy(incomingAutoAcceptPolicy = enabled))

    fun setNotificationsEnabled(enabled: Boolean) =
        updateSettings(_uiState.value.settings.copy(notificationsEnabled = enabled))

    fun setConfirmBeforeSend(enabled: Boolean) =
        updateSettings(_uiState.value.settings.copy(confirmBeforeSend = enabled))

    /** Concurrent transfers clamped to 1..4; never enables the absent engine. */
    fun setConcurrentTransfers(count: Int) =
        updateSettings(_uiState.value.settings.copy(concurrentTransfers = count.coerceIn(1, 4)))

    // -----------------------------------------------------------------------
    // Observed status (AppState, notifications, allowed permissions)
    // -----------------------------------------------------------------------

    /** Called by the lead when `coordinator.events` publishes `StateChanged`. */
    fun onAppStateChanged(state: UiAppState) = _uiState.update { it.copy(appState = state) }

    /** Re-read notification + allowed-permission status from the real platform adapter. */
    fun refreshStatus() = viewModelScope.launch {
        val adapter = maintenance ?: run {
            _uiState.update {
                it.copy(
                    notificationStatus = NotificationStatus.UNKNOWN,
                    permissions = SettingsPermission.ALLOWED.associateWith { PermissionState.UNKNOWN },
                )
            }
            return@launch
        }
        val status = runCatching { withContext(io) { adapter.notificationStatus() } }
            .getOrDefault(NotificationStatus.UNKNOWN)
        val perms = runCatching { withContext(io) { adapter.allowedPermissionStatus() } }
            .getOrDefault(SettingsPermission.ALLOWED.associateWith { PermissionState.UNKNOWN })
            // Strip anything outside the allow-list, even from a faulty adapter.
            .filterKeys { it in SettingsPermission.ALLOWED }
        _uiState.update {
            it.copy(
                notificationStatus = status,
                permissions = SettingsPermission.ALLOWED.associateWith { p -> perms[p] ?: PermissionState.UNKNOWN },
            )
        }
    }

    // -----------------------------------------------------------------------
    // Maintenance actions — history / temp / diagnostics (secret-free)
    // -----------------------------------------------------------------------

    /** Clear transfer HISTORY only. Never deletes user files (persistence skill §3). */
    fun clearHistory() = performAction(
        action = { it.clearHistory() },
        successMessage = MESSAGE_HISTORY_CLEARED,
    )

    /** Remove only app-owned temp files; never user files or history rows. */
    fun cleanupTemp() = performAction(
        action = { it.cleanupTemp() },
        successMessage = MESSAGE_TEMP_CLEANED,
    )

    /** Export a secret-free diagnostics snapshot into state for the screen to display. */
    fun exportDiagnostics() = viewModelScope.launch {
        val adapter = maintenance
        if (adapter == null) {
            _uiState.update { it.copy(lastAction = SettingsActionOutcome.UNAVAILABLE) }
            emitMessage(MESSAGE_NO_IMPLEMENTATION)
            return@launch
        }
        val result = runCatching { withContext(io) { adapter.exportDiagnostics() } }.getOrNull()
        if (result == null || !result.real) {
            _uiState.update { it.copy(lastAction = SettingsActionOutcome.UNAVAILABLE, diagnostics = null) }
            emitMessage(MESSAGE_NO_IMPLEMENTATION)
            return@launch
        }
        _uiState.update { it.copy(lastAction = SettingsActionOutcome.SUCCESS, diagnostics = result) }
        emitMessage(MESSAGE_DIAGNOSTICS_READY)
    }

    private fun performAction(
        action: suspend (SettingsMaintenance) -> SettingsActionOutcome,
        successMessage: String,
    ) = viewModelScope.launch {
        val adapter = maintenance
        if (adapter == null) {
            _uiState.update { it.copy(lastAction = SettingsActionOutcome.UNAVAILABLE) }
            emitMessage(MESSAGE_NO_IMPLEMENTATION)
            return@launch
        }
        val outcome = runCatching { withContext(io) { action(adapter) } }
            .getOrDefault(SettingsActionOutcome.FAILED)
        _uiState.update { it.copy(lastAction = outcome) }
        when (outcome) {
            SettingsActionOutcome.SUCCESS -> emitMessage(successMessage)
            SettingsActionOutcome.FAILED -> emitMessage(MESSAGE_ACTION_FAILED)
            SettingsActionOutcome.UNAVAILABLE -> emitMessage(MESSAGE_NO_IMPLEMENTATION)
        }
    }

    // -----------------------------------------------------------------------
    // Internal helpers
    // -----------------------------------------------------------------------

    private suspend fun emitFatalPreferenceError() {
        _uiState.update { it.copy(loading = false, settings = UiSettings()) }
        emitMessage(MESSAGE_PREFERENCES_UNAVAILABLE)
    }

    private suspend fun emitMessage(text: String) {
        _effects.emit(SettingsEffect.Message(text))
    }

    private companion object {
        const val MESSAGE_SAVE_FAILED = "Preferences could not be saved. Please try again."
        const val MESSAGE_PREFERENCES_UNAVAILABLE = "Saved preferences are unavailable; using defaults."
        const val MESSAGE_HISTORY_CLEARED = "Transfer history cleared. Your files were not touched."
        const val MESSAGE_TEMP_CLEANED = "Temporary files removed. Your files were not touched."
        const val MESSAGE_DIAGNOSTICS_READY = "Diagnostics ready."
        const val MESSAGE_ACTION_FAILED = "The action could not be completed. Please try again."
        const val MESSAGE_NO_IMPLEMENTATION =
            "This action is not available in this build (no real implementation wired)."
    }
}
