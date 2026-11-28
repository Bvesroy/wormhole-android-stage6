@file:Suppress("unused")

package com.wormhole.android.ui.settings

import com.wormhole.android.ui.model.UiAppState
import com.wormhole.android.ui.model.UiSettings
import kotlinx.coroutines.flow.Flow

/*
 * Ownership: Stage 7 swarm, agent G5 — exclusive file (AUDIT/STAGE7_EXECUTION_LEDGER.md §3,
 * Team G5). Boundaries: UI/STAGE7_CONTRACT.md §0/§1/§4/§5; ANDROID/API_SURFACE.md §4.12.
 *
 * This file holds the three UI-local contracts G5 owns:
 *   1. [SettingsRepository] — the MINIMAL persistence seam the integration lead binds
 *      to the real Stage 6 `SettingsStore` (data/preferences/SettingsStore.kt).
 *   2. [SettingsMaintenance] — UI-local capability seams for the settings actions that
 *      must cross the coordinator/platform boundary (history clear, temp cleanup,
 *      diagnostics, notification/permission status). They mirror the frozen API surface
 *      and carry NO engine, socket, crypto, Room, ContentResolver or path internals.
 *   3. [SettingsUiState] + [SettingsPermission] + [SettingsEffect] — durable state and
 *      one-shot effect types consumed by the Settings composables (Team G1–G4).
 *
 * PRIVACY / HONESTY INVARIANTS
 *  - No secret, key, token, passphrase, mailbox code, content:// URI or filesystem path
 *    is ever represented here. [UiSettings.defaultDestinationLabel] is an OPAQUE label.
 *  - Only the four permissions allowed by UI/STAGE7_CONTRACT.md §0.6 and
 *    ANDROID/CONTRACTS.md §9 are modeled: INTERNET, FOREGROUND_SERVICE,
 *    FOREGROUND_SERVICE_DATA_SYNC, POST_NOTIFICATIONS. No camera (except a real QR
 *    scan request owned by Team D), contacts, location, microphone, accessibility,
 *    READ/WRITE_EXTERNAL_STORAGE or MANAGE_EXTERNAL_STORAGE is exposed or requested.
 *  - [engineUnavailable] is injected by the integration lead from UiBridge.engineAvailable
 *    (true when the real Stage 4/5 engine is wired). The data-class default remains TRUE
 *    for previews/tests that intentionally depict an engine-less build; production must
 *    not inherit it. Settings cannot enable or disable the engine.
 *  - [SettingsDiagnosticEntry] values are secret-free, human-readable status lines.
 *    They are rendered as-is; the UI never parses them as paths or codes.
 */

// ---------------------------------------------------------------------------
// 1. Persistence seam — the lead binds this to the real Stage 6 SettingsStore
// ---------------------------------------------------------------------------

/**
 * Minimal settings persistence contract (UI/STAGE7_CONTRACT.md §1:
 * `WormholeApp(coordinator, settings: SettingsRepository, ...)`).
 *
 * The :ui module must not import the data package (contract §0.1), so the integration lead
 * implements this interface once in the wiring layer by adapting the real, verified
 * `io.wormhole.android.data.preferences.SettingsStore` + `SharedPreferencesSettingsStore`
 * (data/preferences/SettingsStore.kt:268-426):
 *
 *  - [get]  emits the current validated snapshot and re-emits on every change. A simple
 *           lead-side adapter can wrap `SettingsStore.snapshot()` in a
 *           `MutableStateFlow` refreshed after each `update`, or bridge the real
 *           `SharedPreferences` change callback. Reads are sanitized by
 *           `SettingsValidation` before they reach the UI.
 *  - [update] persists a sanitized [UiSettings]. It is a suspend function so the real
 *             adapter may perform disk I/O off the main thread.
 *
 * Both directions are total: a repository must never throw for a malformed value; it
 * coerces to safe defaults exactly like `SettingsSnapshot.from(...)` does.
 *
 * Field mapping performed by the lead adapter (UI model → Stage 6 store):
 *  - theme, accent, incomingAutoAcceptPolicy, notificationsEnabled, confirmBeforeSend,
 *    concurrentTransfers are UI-layer preferences not present in the four-key Stage 6
 *    store. Until the lead extends the store, those fields round-trip through the
 *    repository's own in-memory/SharedPreferences copy; only the four Stage 6 keys are
 *    authoritative. This is documented honestly in UI/SETTINGS_INTERFACE.md; no fake
 *    value is presented as engine-backed.
 *  - defaultDestinationLabel maps to `SettingsKeys.DOWNLOAD_DESTINATION_LABEL` and is
 *    validated by `SettingsValidation.sanitizeDestinationLabel` (rejects paths/URIs/
 *    credential-like strings).
 */
interface SettingsRepository {
    /** Current settings and every subsequent persisted change. Never emits secrets. */
    fun get(): Flow<UiSettings>

    /** Persist a complete, sanitized settings snapshot. */
    suspend fun update(settings: UiSettings)
}

// ---------------------------------------------------------------------------
// 2. Capability seams for settings actions (UI-local mirrors, contract §0.1)
// ---------------------------------------------------------------------------

/**
 * Side-effect capabilities used by G5 actions. The integration lead binds these to the
 * real coordinator/platform adapters; production :ui code never imports their internals.
 * A JVM fake is trivial (see UI/SETTINGS_INTERFACE.md "Test doubles").
 *
 * Every method returns a secret-free result enum — never a raw exception message, path
 * or URI. Boolean/unknown outcomes are reported honestly (never fabricated success).
 */
interface SettingsMaintenance {
    /**
     * Clear transfer HISTORY ONLY. Mirrors `TransferCoordinator.deleteHistory(id)` and
     * the "history row ≠ user file" invariant (ANDROID/API_SURFACE.md §2.3; persistence
     * skill §1/§3). Must never delete user files.
     */
    suspend fun clearHistory(): SettingsActionOutcome

    /**
     * Remove only app-owned temporary/cache artifacts. Must not touch user files or
     * history rows. Returns [SettingsActionOutcome.UNAVAILABLE] when the platform
     * adapter is not wired yet.
     */
    suspend fun cleanupTemp(): SettingsActionOutcome

    /**
     * Produce a secret-free diagnostics snapshot: versions, app state, counts and
     * status labels. No keys, tokens, codes, paths, URIs or file contents.
     */
    suspend fun exportDiagnostics(): SettingsDiagnostics

    /** Current notification status (mirrors POST_NOTIFICATIONS + channel state). */
    suspend fun notificationStatus(): NotificationStatus

    /** Status of the four allowed permissions (nothing else is queried or shown). */
    suspend fun allowedPermissionStatus(): Map<SettingsPermission, PermissionState>
}

/** Honest result of a settings maintenance action. */
enum class SettingsActionOutcome {
    /** The operation completed and was verified by the real implementation. */
    SUCCESS,
    /** The operation was attempted but did not complete; UI shows a non-fatal message. */
    FAILED,
    /** No real implementation is wired in this build; UI must say so, not claim success. */
    UNAVAILABLE,
}

/**
 * Notification capability state. `GRANTED`/`DENIED` mirror the user-grantable
 * `POST_NOTIFICATIONS` permission; `SCREEN_SETTINGS` means OS-level banners are off.
 */
enum class NotificationStatus { GRANTED, DENIED, DISABLED_IN_SETTINGS, UNKNOWN }

/** Tri-state permission result for an allowed permission. */
enum class PermissionState { GRANTED, DENIED, UNKNOWN }

/** Only the four permissions permitted by contract §0.6 / CONTRACTS §9 are modeled. */
enum class SettingsPermission {
    INTERNET,
    FOREGROUND_SERVICE,
    FOREGROUND_SERVICE_DATA_SYNC,
    POST_NOTIFICATIONS,
    ;

    companion object {
        /** Immutable, ordered set — the ONLY permissions Settings may display. */
        val ALLOWED: List<SettingsPermission> = listOf(
            INTERNET,
            FOREGROUND_SERVICE,
            FOREGROUND_SERVICE_DATA_SYNC,
            POST_NOTIFICATIONS,
        )
    }
}

/** One secret-free diagnostic line. [label] and [value] are display strings only. */
data class SettingsDiagnosticEntry(val label: String, val value: String)

/** Secret-free diagnostics payload returned by [SettingsMaintenance.exportDiagnostics]. */
data class SettingsDiagnostics(
    val entries: List<SettingsDiagnosticEntry> = emptyList(),
    val exportedAtMillis: Long = 0L,
    /** True when the real exporter produced this payload; false for a stub/empty result. */
    val real: Boolean = false,
)

// ---------------------------------------------------------------------------
// 3. Durable UI state + one-shot effects
// ---------------------------------------------------------------------------

/**
 * Settings screen state (UI/STAGE7_CONTRACT.md §5: StateFlow<UiState> +
 * SharedFlow<UiEffect>). One instance is held per settings screen and survives
 * configuration change in the ViewModel.
 *
 * [settings] is the single source of truth for user preferences. All other fields are
 * observed facts, never invented values:
 *  - [appState] mirrors `AppState`; expect DEGRADED with the absent engine.
 *  - [engineUnavailable] is TRUE until a real engine exists; the composable MUST show
 *    the honest engine-unavailable banner (API_SURFACE §4.12).
 *  - [notificationStatus] / [permissions] describe only allowed permissions.
 *  - [lastAction] reports the most recent maintenance action, if any.
 */
data class SettingsUiState(
    val settings: UiSettings = UiSettings(),
    val appState: UiAppState = UiAppState.IDLE,
    val engineUnavailable: Boolean = true,
    val engineDetail: String = ENGINE_DETAIL,
    val notificationStatus: NotificationStatus = NotificationStatus.UNKNOWN,
    val permissions: Map<SettingsPermission, PermissionState> = emptyMap(),
    val diagnostics: SettingsDiagnostics? = null,
    val lastAction: SettingsActionOutcome? = null,
    val loading: Boolean = false,
) {
    companion object {
        /** Fixed, secret-free explanation of why transfers are blocked. */
        const val ENGINE_DETAIL: String =
            "Transfers are unavailable in this build: the transfer engines are not " +
                "implemented (ENGINE_UNAVAILABLE). Settings cannot enable them."
    }

    /** True when the UI should render the permanent engine-unavailable banner. */
    val showEngineBanner: Boolean get() = engineUnavailable

    /** True when diagnostics payload came from a real implementation and is non-empty. */
    val hasRealDiagnostics: Boolean get() = diagnostics?.real == true && diagnostics.entries.isNotEmpty()
}

/** One-shot settings effects (snackbars/navigation); never stored as durable state. */
sealed interface SettingsEffect {
    data class Message(val text: String) : SettingsEffect
    data class Navigate(val route: String) : SettingsEffect
}
