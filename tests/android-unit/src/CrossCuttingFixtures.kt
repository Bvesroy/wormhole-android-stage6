@file:Suppress("unused")

package tests.androidunit

/**
 * Local, self-contained fixture copies of the frozen cross-cutting contracts.
 *
 * WHY FIXTURES EXIST
 * ------------------
 * This suite is a plain-Kotlin/JUnit JVM suite under `tests/android-unit/**`.
 * The production implementations of these contracts live in other teams'
 * modules (`core/api`, `platform/notifications`, `platform/networking`,
 * `app/.../lifecycle`, `data/...`, `platform/permissions`) which are owned by
 * teams A4/D4/F4/G1/H1 and are NOT guaranteed to be on this suite's plain JVM
 * classpath, nor is any Android SDK / Robolectric runtime required here.
 *
 * To keep the suite runnable with only `junit:junit:4.13.2` + the Kotlin
 * standard library, this file mirrors the *frozen* contract values and pure
 * decision logic from `ANDROID/CONTRACTS.md` §§1, 5, 8, 9 and from the
 * algorithm shapes of the production files, with NO Android imports.
 *
 * SEAMS (see README.md for the full table): each fixture is a faithful copy of
 * a named production declaration. When the integration lead wires these
 * modules into a single JVM test source set, swap the fixture types for the
 * production types by editing the imports in `CrossCuttingContractsTest.kt`;
 * every assertion is written against contract values, not against incidental
 * implementation details, so the tests need no other change.
 *
 * NO INVENTED RESULTS: every value, threshold and transition below is taken
 * from `ANDROID/CONTRACTS.md` (frozen 2026-11-27) and from the cited production
 * declarations. Nothing here claims a device/runtime observation.
 */

// ---------------------------------------------------------------------------
// §1 — observable transfer model (enum completeness + no-secret snapshots)
// ---------------------------------------------------------------------------

enum class TransferDirection { SEND, RECEIVE }

enum class TransferStatus {
    QUEUED, CONNECTING, NEGOTIATING, WAITING_FOR_ACCEPT, ACTIVE,
    COMPLETED, FAILED, CANCELLED, INTERRUPTED, BLOCKED_ENGINE_UNAVAILABLE,
}

enum class FailureCategory {
    NONE, NETWORK, STORAGE, PERMISSION, PROTOCOL, PEER_REJECTED,
    INSUFFICIENT_SPACE, URI_REVOKED, ENGINE_UNAVAILABLE, INTERNAL,
}

enum class AppState { IDLE, CONNECTING, AWAITING_ACCEPT, TRANSFERRING, RECOVERING, DEGRADED }

/**
 * Snapshot mirror of `TransferProgress` (CONTRACTS §1). Fields that can carry
 * text are intentionally the only ones a no-secret scan inspects.
 */
data class TransferProgress(
    val id: String,
    val direction: TransferDirection,
    val displayName: String,
    val status: TransferStatus,
    val bytesTransferred: Long,
    val bytesTotal: Long,
    val speedBps: Double,
    val failure: FailureCategory,
    val detail: String?,
    val destinationLabel: String?,
    val verification: String?,
)

/** Mirror of the §7 metadata record used for status round-trip tests. */
data class TransferRecord(
    val id: String,
    val direction: TransferDirection,
    val displayName: String,
    val itemCount: Int,
    val bytesTotal: Long,
    val startedAt: Long,
    val completedAt: Long?,
    val status: TransferStatus,
    val failureCategory: FailureCategory,
    val transport: String,
    val destinationLabel: String?,
    val verification: String?,
)

// ---------------------------------------------------------------------------
// §5 — throttle decision (200 ms boundary)
// ---------------------------------------------------------------------------

/** CONTRACTS §5: progress notifications throttled to <=5 Hz => 200 ms. */
const val PROGRESS_THROTTLE_INTERVAL_MS: Long = 200L

/**
 * Mirror of `NotificationPolicy.isThrottled` / `NotificationPolicy.decide`
 * throttling half (D4 `platform/notifications/NotificationUpdateManager.kt`).
 * Terminal states are exempt from throttling in the full policy; this helper
 * captures the rate-limit predicate itself.
 */
fun isThrottled(nowMs: Long, lastPostedMs: Long?, intervalMs: Long = PROGRESS_THROTTLE_INTERVAL_MS): Boolean {
    if (lastPostedMs == null) return false
    val interval = if (intervalMs < 0L) 0L else intervalMs
    return nowMs - lastPostedMs < interval
}

/** Mirror of `shouldUpdateProgress` (D4 TransferNotificationBuilder.kt): change-only + 200 ms. */
fun shouldUpdateProgress(nowMs: Long, lastMs: Long, pctChanged: Int, bytesChanged: Long): Boolean {
    if (nowMs < lastMs) return false
    val changed = kotlin.math.abs(pctChanged) >= 1 || bytesChanged != 0L
    if (!changed) return false
    if (lastMs <= 0L) return true
    return nowMs - lastMs >= PROGRESS_THROTTLE_INTERVAL_MS
}

/** Mirror of `NotificationPolicy.isTerminal` — terminal states must never be throttled away. */
fun isTerminal(status: TransferStatus): Boolean = when (status) {
    TransferStatus.COMPLETED, TransferStatus.FAILED, TransferStatus.CANCELLED,
    TransferStatus.INTERRUPTED, TransferStatus.BLOCKED_ENGINE_UNAVAILABLE -> true
    else -> false
}

// ---------------------------------------------------------------------------
// §9 — permission state machine (API 33+ POST_NOTIFICATIONS)
// ---------------------------------------------------------------------------

/** Mirror of `NotificationPermissionState` (I1 `platform/notifications/NotificationPermission.kt`). */
enum class NotificationPermissionState {
    NOT_REQUIRED, UNKNOWN, GRANTED, DENIED, PERMANENT_DENIED,
}

object NotificationPermissionFixture {
    const val POST_NOTIFICATIONS_API_LEVEL: Int = 33

    /** Exact transition table documented on the production object. */
    fun state(
        apiLevel: Int,
        alreadyRequested: Boolean,
        granted: Boolean,
        showRationale: Boolean,
    ): NotificationPermissionState = when {
        apiLevel < POST_NOTIFICATIONS_API_LEVEL -> NotificationPermissionState.NOT_REQUIRED
        granted -> NotificationPermissionState.GRANTED
        !alreadyRequested -> NotificationPermissionState.UNKNOWN
        showRationale -> NotificationPermissionState.DENIED
        else -> NotificationPermissionState.PERMANENT_DENIED
    }

    fun shouldRequest(state: NotificationPermissionState): Boolean = when (state) {
        NotificationPermissionState.NOT_REQUIRED -> false
        NotificationPermissionState.UNKNOWN -> true
        NotificationPermissionState.GRANTED -> false
        NotificationPermissionState.DENIED -> true
        NotificationPermissionState.PERMANENT_DENIED -> false
    }

    fun failureCategory(state: NotificationPermissionState): FailureCategory = when (state) {
        NotificationPermissionState.GRANTED, NotificationPermissionState.NOT_REQUIRED -> FailureCategory.NONE
        else -> FailureCategory.PERMISSION
    }
}

/** CONTRACTS §9: exactly these four permissions may be declared. */
val ALLOWED_PERMISSIONS: Set<String> = setOf(
    "android.permission.INTERNET",
    "android.permission.FOREGROUND_SERVICE",
    "android.permission.FOREGROUND_SERVICE_DATA_SYNC",
    "android.permission.POST_NOTIFICATIONS",
)

/** CONTRACTS §9: forbidden permission families (never declared or requested). */
val FORBIDDEN_PERMISSION_FRAGMENTS: List<String> = listOf(
    "READ_EXTERNAL_STORAGE", "WRITE_EXTERNAL_STORAGE", "MANAGE_EXTERNAL_STORAGE",
    "READ_CONTACTS", "ACCESS_FINE_LOCATION", "ACCESS_COARSE_LOCATION",
    "RECORD_AUDIO", "CAMERA", "BIND_ACCESSIBILITY_SERVICE",
)

// ---------------------------------------------------------------------------
// §3 / F4 — background decision table
// ---------------------------------------------------------------------------

sealed class Decision {
    data object StartFgs : Decision()
    data object KeepFgs : Decision()
    data object StopFgs : Decision()
    data object ScheduleMaintenance : Decision()
    data object None : Decision()
}

data class BackgroundState(
    val isUiVisible: Boolean,
    val hasActiveTransfer: Boolean,
    val hasNotificationPermission: Boolean,
    val apiLevel: Int,
    val isBatteryOptimized: Boolean,
    val isFgsRunning: Boolean = false,
) {
    init {
        require(apiLevel in 26..35) { "apiLevel must be within 26..35, was $apiLevel" }
    }
}

data class PolicyResult(
    val fgs: Decision,
    val maintenance: Decision,
    val degradedNotification: Boolean,
)

/** Mirror of `evaluate(state)` (F4 BackgroundPolicy.kt), decision table verbatim. */
fun evaluateBackground(state: BackgroundState): PolicyResult {
    if (state.hasActiveTransfer) {
        if (!state.hasNotificationPermission) {
            return PolicyResult(
                fgs = if (state.isFgsRunning) Decision.StopFgs else Decision.None,
                maintenance = Decision.None,
                degradedNotification = true,
            )
        }
        return PolicyResult(
            fgs = if (state.isFgsRunning) Decision.KeepFgs else Decision.StartFgs,
            maintenance = Decision.None,
            degradedNotification = false,
        )
    }
    val shouldScheduleMaintenance = state.isUiVisible || state.isBatteryOptimized
    return PolicyResult(
        fgs = if (state.isFgsRunning) Decision.StopFgs else Decision.None,
        maintenance = if (shouldScheduleMaintenance) Decision.ScheduleMaintenance else Decision.None,
        degradedNotification = false,
    )
}

/** Mirror of `requiresFgsTypeBitmask`: API 34+ must pass the dataSync type bitmask. */
fun requiresFgsTypeBitmask(apiLevel: Int): Boolean = apiLevel >= 34

// ---------------------------------------------------------------------------
// §8 — network classification (no polling; VALIDATED + INTERNET; 3 transports)
// ---------------------------------------------------------------------------

/**
 * Pure mirror of the §8 network classifier shape (H1). The production file is
 * `platform/networking/**`; it is not on the plain JVM classpath of this suite.
 * Only the frozen contract inputs are modelled: VALIDATED, INTERNET and the
 * three allowed transports. No SSID/BSSID/IP/private detail is represented.
 */
data class NetworkSnapshotFixture(
    val validated: Boolean,
    val internet: Boolean,
    val wifi: Boolean,
    val cellular: Boolean,
    val ethernet: Boolean,
)

enum class NetworkClass { ONLINE, OFFLINE }

fun classifyNetwork(s: NetworkSnapshotFixture): NetworkClass =
    if (s.validated && s.internet && (s.wifi || s.cellular || s.ethernet)) {
        NetworkClass.ONLINE
    } else {
        NetworkClass.OFFLINE
    }

/** §8: monitoring is callback-based; a polling flag is never a valid online signal. */
fun classifyNetworkWithPolling(s: NetworkSnapshotFixture, pollingEnabled: Boolean): NetworkClass =
    if (pollingEnabled) NetworkClass.OFFLINE else classifyNetwork(s)

// ---------------------------------------------------------------------------
// §7 / G1 — record status round-trip (enum name <-> status, fail-closed)
// ---------------------------------------------------------------------------

/** Mirror of `TransferConverters` in `data/database/TransferDatabase.kt` (G1). */
object RecordStatusConvertersFixture {
    fun statusToString(value: TransferStatus): String = value.name

    fun stringToStatus(value: String): TransferStatus = TransferStatus.valueOf(value)

    fun failureToString(value: FailureCategory): String = value.name

    fun stringToFailure(value: String): FailureCategory = FailureCategory.valueOf(value)
}
