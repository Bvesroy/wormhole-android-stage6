package io.wormhole.android.application.lifecycle

/**
 * Pure, JVM-testable decision module for foreground-service (FGS) lifecycle,
 * deferred maintenance scheduling, and degraded-state notification.
 *
 * This file intentionally has NO Android imports: callers (the Service / the
 * app container) translate each [Decision] into platform actions. All logic is
 * a function of five inputs, so every branch is unit-testable on the JVM.
 *
 * ## Why `dataSync` FGS is the transport owner (CONTRACTS.md §3)
 *
 * Service type `dataSync` covers upload/download, import/export and local file
 * processing. Manifest: `android:foregroundServiceType="dataSync"`,
 * `android:exported="false"`. Permissions: `FOREGROUND_SERVICE`,
 * `FOREGROUND_SERVICE_DATA_SYNC`, `POST_NOTIFICATIONS`, `INTERNET`.
 * `ServiceCompat.startForeground(id, notification,
 * FOREGROUND_SERVICE_TYPE_DATA_SYNC)` passes the type bitmask on API 34+;
 * on API <= 33 no type argument is used.
 *
 * ## Android 14 (API 34) restriction
 *
 * Beginning with Android 14, every foreground service MUST declare an
 * appropriate service type in the manifest and hold the corresponding
 * type-specific permission in addition to FOREGROUND_SERVICE. `dataSync`
 * requires `FOREGROUND_SERVICE_DATA_SYNC`; it has no extra *runtime*
 * prerequisite, but the ongoing notification is mandatory and must be posted
 * before promotion to foreground. Source:
 * https://developer.android.com/develop/background-work/services/fgs/service-types
 *
 * ## Android 15 (API 35) restriction
 *
 * Apps targeting Android 15+ may NOT launch a `dataSync` FGS from a
 * `BOOT_COMPLETED` broadcast receiver; no boot receiver is registered here.
 * Android 15 also tightens background start restrictions: a dataSync FGS
 * started while the app is in the background is permitted only for genuine
 * data-transfer work — which is exactly the `hasActiveTransfer` predicate
 * below. When an active transfer exists but notification permission has been
 * revoked, the app cannot legally post the required ongoing notification, so
 * the policy degrades instead of attempting an illegal start. Source:
 * https://developer.android.com/about/versions/15/behavior-changes-15#fgs-boot-completed
 *
 * ## WorkManager scope (CONTRACTS.md §3)
 *
 * WorkManager is used ONLY for deferrable, non-transport cleanup (history
 * pruning / stale record cleanup). It is NEVER the transport owner: no socket,
 * stream, crypto session, or transfer job runs under WorkManager. A deferred
 * maintenance request is emitted only when no transfer is active, so it can
 * never overlap a live transfer.
 *
 * ## Battery optimization
 *
 * `isBatteryOptimized` does NOT forbid a `dataSync` FGS: an active transfer is
 * legitimate background work and Doze may defer work *only* when no FGS is
 * running. When there is no active transfer, an optimized app is a strong
 * signal to prefer deferred maintenance over unneeded foreground work. If an
 * active transfer exists under battery optimization and notification
 * permission is present, the FGS is retained so the transfer is not killed.
 * (Note: disabling battery optimization does not extend shortService FGS
 * timeouts; shortService is deliberately not used — CONTRACTS.md §3.)
 */
sealed class Decision {
    /** Promote the service to foreground (dataSync). Post the notification first. */
    data object StartFgs : Decision()

    /** Keep an already-running FGS (no start call; refresh notification only on change). */
    data object KeepFgs : Decision()

    /** Remove the ongoing notification and stop the service. */
    data object StopFgs : Decision()

    /**
     * Enqueue a deferrable WorkManager job for cleanup/history pruning ONLY.
     * Never carries a transport task.
     */
    data object ScheduleMaintenance : Decision()

    /** No action this cycle. */
    data object None : Decision()
}

/**
 * Immutable snapshot of the conditions that govern background behavior.
 * All fields are plain values so equality and copy() work in tests.
 *
 * @param isUiVisible whether any app Activity is currently visible/resumed.
 * @param hasActiveTransfer whether at least one non-terminal transfer is live.
 * @param hasNotificationPermission whether POST_NOTIFICATIONS is granted.
 * @param apiLevel device SDK level (`Build.VERSION.SDK_INT` at the call site).
 * @param isBatteryOptimized whether the app is subject to Doze/App Standby
 *   optimization (`PowerManager.isIgnoringBatteryOptimizations()` == false).
 * @param isFgsRunning whether the FGS is currently promoted (idempotency guard:
 *   converts a would-be [Decision.StartFgs] into [Decision.KeepFgs]).
 */
data class BackgroundState(
    val isUiVisible: Boolean,
    val hasActiveTransfer: Boolean,
    val hasNotificationPermission: Boolean,
    val apiLevel: Int,
    val isBatteryOptimized: Boolean,
    val isFgsRunning: Boolean = false,
) {
    init {
        // Supported range is minSdk 26 .. compileSdk 35 (CONTRACTS.md §3).
        require(apiLevel in 26..35) { "apiLevel must be within 26..35, was $apiLevel" }
    }
}

/**
 * One evaluation result. The platform layer applies [fgs] and [maintenance]
 * independently, and shows [degradedNotification] when true.
 *
 * A single evaluation may legitimately request both a FGS action and deferred
 * maintenance (e.g. StartFgs while pruning stale history), but [ScheduleMaintenance]
 * is emitted from [evaluate] only when no transfer is active, guaranteeing
 * WorkManager never overlaps transport ownership.
 */
data class PolicyResult(
    val fgs: Decision,
    val maintenance: Decision,
    val degradedNotification: Boolean,
)

/**
 * Decides FGS, maintenance and degraded-notification actions from [state].
 *
 * ## Decision table (rows are evaluated top-to-bottom; first match wins for FGS)
 *
 * | UI | Transfer | Notif | API | BatteryOpt | FGS running | FGS decision        | Maintenance          | Degraded notice |
 * |----|----------|-------|-----|------------|-------------|---------------------|----------------------|-----------------|
 * |  T |    T     |   T   | 34+ |      *     |      T      | KeepFgs             | None                 | false           |
 * |  T |    T     |   T   | 34+ |      *     |      F      | StartFgs            | None                 | false           |
 * |  T |    T     |   T   | 26-33|      *     |      T      | KeepFgs             | None                 | false           |
 * |  T |    T     |   T   | 26-33|      *     |      F      | StartFgs            | None                 | false           |
 * |  * |    T     |   F   |  *  |      *     |      T      | StopFgs             | None                 | true            |
 * |  * |    T     |   F   |  *  |      *     |      F      | None                | None                 | true            |
 * |  T |    F     |   *   |  *  |      *     |      T      | StopFgs             | ScheduleMaintenance  | false           |
 * |  T |    F     |   *   |  *  |      *     |      F      | None                | ScheduleMaintenance  | false           |
 * |  F |    F     |   *   |  *  |      T     |      T      | StopFgs             | ScheduleMaintenance  | false           |
 * |  F |    F     |   *   |  *  |      T     |      F      | None                | ScheduleMaintenance  | false           |
 * |  F |    F     |   *   |  *  |      F     |      T      | StopFgs             | None                 | false           |
 * |  F |    F     |   *   |  *  |      F     |      F      | None                | None                 | false           |
 *
 * Legend: `*` = don't care. "Degraded notice" is a separate, high-importance
 * `transfer_alerts` notification (CONTRACTS.md §5) telling the user that the
 * transfer cannot proceed without POST_NOTIFICATIONS.
 *
 * Notes on the table:
 *  - UI visibility does NOT gate an active transfer: a genuine dataSync
 *    transfer is exactly the case Android 14/15 permits from the background.
 *  - Missing notification permission is terminal for the FGS: the ongoing
 *    notification is mandatory, so a running FGS must be stopped and a new one
 *    must not be started. The degraded notice requests the permission instead.
 *  - Battery optimization never cancels an active, permission-granted
 *    transfer; it only makes idle/UI-hidden maintenance preferable.
 *  - Maintenance is scheduled whenever no transfer is active (UI visible or
 *    battery-optimized), but not in the fully idle, unoptimized, UI-hidden
 *    case where there is nothing to clean up from a foreground episode.
 */
fun evaluate(state: BackgroundState): PolicyResult {
    // ------------------------------------------------------------------
    // 1. Active transfer: FGS owns transport when notifications are allowed.
    // ------------------------------------------------------------------
    if (state.hasActiveTransfer) {
        if (!state.hasNotificationPermission) {
            // Ongoing notification is mandatory for FGS on API 26+; without
            // POST_NOTIFICATIONS we must stop any live FGS and tell the user.
            return PolicyResult(
                fgs = if (state.isFgsRunning) Decision.StopFgs else Decision.None,
                maintenance = Decision.None,
                degradedNotification = true,
            )
        }
        // API 34+ requires the FGS type declared + granted (dataSync); the
        // type bitmask is passed by the caller via ServiceCompat.startForeground.
        // API 26-33 uses the legacy startForeground(id, notification) call.
        // Battery optimization is irrelevant to a live dataSync transfer.
        return PolicyResult(
            fgs = if (state.isFgsRunning) Decision.KeepFgs else Decision.StartFgs,
            maintenance = Decision.None,
            degradedNotification = false,
        )
    }

    // ------------------------------------------------------------------
    // 2. No active transfer: never keep foreground work alive needlessly.
    // ------------------------------------------------------------------
    val shouldScheduleMaintenance = state.isUiVisible || state.isBatteryOptimized
    return PolicyResult(
        fgs = if (state.isFgsRunning) Decision.StopFgs else Decision.None,
        maintenance = if (shouldScheduleMaintenance) Decision.ScheduleMaintenance else Decision.None,
        degradedNotification = false,
    )
}

/** True when [apiLevel] requires an explicit FGS type bitmask at startForeground. */
fun requiresFgsTypeBitmask(apiLevel: Int): Boolean = apiLevel >= 34

/**
 * Resolves the concrete service type label for logging/diagnostics only.
 * Returns "dataSync" for API 34+ and "none (legacy)" below that — the caller
 * passes `FOREGROUND_SERVICE_TYPE_DATA_SYNC` on API 34+ and omits the type
 * argument otherwise.
 */
fun fgsTypeLabel(apiLevel: Int): String =
    if (requiresFgsTypeBitmask(apiLevel)) "dataSync" else "none (legacy)"
