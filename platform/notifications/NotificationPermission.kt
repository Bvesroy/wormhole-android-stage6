package io.wormhole.android.platform.notifications

import io.wormhole.android.core.api.FailureCategory

/**
 * Pure, JVM-testable state machine for the `POST_NOTIFICATIONS` runtime
 * permission (Android 13 / API 33+).
 *
 * This file contains NO Android imports. The caller is responsible for
 * supplying the API level and the raw signals returned by the platform:
 *  - `granted`: result of `ContextCompat.checkSelfPermission(...) == GRANTED`
 *  - `showRationale`: result of
 *    `ActivityCompat.shouldShowRequestPermissionRationale(activity, ...)`
 *  - `alreadyRequested`: app-owned flag persisted across process death; it
 *    MUST be true once the permission dialog has been shown at least once.
 *
 * Why [alreadyRequested] is mandatory: `shouldShowRequestPermissionRationale`
 * returns `false` BEFORE the first request as well as after a "Don't ask again"
 * denial. Without the extra flag, UNKNOWN (first ask is safe) and
 * PERMANENT_DENIED (the system will never prompt again) are indistinguishable
 * and the app would silently fail to request notifications on a fresh install.
 *
 * ## Intended ActivityResultContracts.RequestPermission wiring (UI layer)
 *
 * The Activity/Compose layer owns the launcher; this helper only decides
 * *whether* to launch and *what to tell the user*. A typical flow is:
 *
 * ```
 * val requestPermission = registerForActivityResult(
 *     ActivityResultContracts.RequestPermission()
 * ) { isGranted ->
 *     // Persist the "we asked" flag BEFORE inspecting the result so that
 *     // subsequent evaluations cannot fall back into the UNKNOWN state.
 *     prefs.permissionRequested = true
 *     val next = NotificationPermission.state(
 *         apiLevel = Build.VERSION.SDK_INT,
 *         alreadyRequested = prefs.permissionRequested,
 *         granted = isGranted,
 *         showRationale = shouldShowRequestPermissionRationale(Manifest.permission.POST_NOTIFICATIONS),
 *     )
 *     if (next == NotificationPermissionState.PERMANENT_DENIED) {
 *         // No system dialog is possible: route the user to app settings and
 *         // surface FailureCategory.PERMISSION guidance (CONTRACTS §5/§9).
 *     }
 * }
 *
 * // Before starting a dataSync FGS / posting transfer notifications:
 * val state = NotificationPermission.state(
 *     apiLevel = Build.VERSION.SDK_INT,
 *     alreadyRequested = prefs.permissionRequested,
 *     granted = ContextCompat.checkSelfPermission(ctx, POST_NOTIFICATIONS) == GRANTED,
 *     showRationale = ActivityCompat.shouldShowRequestPermissionRationale(act, POST_NOTIFICATIONS),
 * )
 * if (NotificationPermission.shouldRequest(state)) {
 *     // If state == DENIED, show a short rationale first, then launch:
 *     requestPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
 * }
 * ```
 *
 * Only `POST_NOTIFICATIONS` is requested (CONTRACTS §9). Forbidden
 * permissions (contacts, location, camera, storage, ...) are never referenced.
 * All user-facing strings are secret-free and contain no paths, file names,
 * tokens, or private network details (CONTRACTS §5).
 */
enum class NotificationPermissionState {
    /** API < 33: no runtime notification permission exists. */
    NOT_REQUIRED,

    /** API 33+, never asked: the first system prompt is still available. */
    UNKNOWN,

    /** API 33+, granted: notifications may be posted. */
    GRANTED,

    /** API 33+, previously denied but rationale returned true: re-prompt allowed. */
    DENIED,

    /**
     * API 33+, previously denied and rationale returned false: the system will
     * never show the dialog again; the user must visit app settings.
     */
    PERMANENT_DENIED,
}

object NotificationPermission {

    /** API level at which `POST_NOTIFICATIONS` became a runtime permission. */
    const val POST_NOTIFICATIONS_API_LEVEL: Int = 33

    /**
     * Derives the current permission state from raw platform signals. Pure.
     *
     * Transition table (API 33+):
     * | granted | alreadyRequested | showRationale | state            |
     * |---------|------------------|---------------|------------------|
     * | true    | (any)            | (any)         | GRANTED          |
     * | false   | false            | (any)         | UNKNOWN          |
     * | false   | true             | true          | DENIED           |
     * | false   | true             | false         | PERMANENT_DENIED |
     *
     * API < 33 always yields NOT_REQUIRED regardless of the other signals.
     */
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

    /**
     * Convenience alias for [state] so call sites can read as a transition.
     */
    fun resolve(
        apiLevel: Int,
        alreadyRequested: Boolean,
        granted: Boolean,
        showRationale: Boolean,
    ): NotificationPermissionState = state(apiLevel, alreadyRequested, granted, showRationale)

    /**
     * Returns true only when launching `RequestPermission` can actually show a
     * system dialog. Pure.
     *
     * | state            | shouldRequest | reason                                      |
     * |------------------|---------------|---------------------------------------------|
     * | NOT_REQUIRED     | false         | no runtime permission below API 33           |
     * | UNKNOWN          | true          | first request is available                   |
     * | GRANTED          | false         | nothing to request                           |
     * | DENIED           | true          | rationale == true → dialog shown again       |
     * | PERMANENT_DENIED | false         | dialog suppressed; send user to Settings     |
     */
    fun shouldRequest(state: NotificationPermissionState): Boolean = when (state) {
        NotificationPermissionState.NOT_REQUIRED -> false
        NotificationPermissionState.UNKNOWN -> true
        NotificationPermissionState.GRANTED -> false
        NotificationPermissionState.DENIED -> true
        NotificationPermissionState.PERMANENT_DENIED -> false
    }

    /**
     * Raw-signal overload: derives the state via [state] then delegates to
     * [shouldRequest]. Provided for callers that have not materialized the
     * state themselves.
     */
    fun shouldRequest(
        apiLevel: Int,
        alreadyRequested: Boolean,
        granted: Boolean,
        showRationale: Boolean,
    ): Boolean = shouldRequest(state(apiLevel, alreadyRequested, granted, showRationale))

    /**
     * User-facing, secret-free explanation for the current state. Intended for
     * a rationale snippet, a banner, or a Settings hint. Contains no paths,
     * file names, tokens, or private data (CONTRACTS §5). Pure.
     */
    fun explainOutcome(state: NotificationPermissionState): String = when (state) {
        NotificationPermissionState.NOT_REQUIRED ->
            "Notifications are available on this device without an extra permission."
        NotificationPermissionState.UNKNOWN ->
            "Allow notifications so transfer progress and incoming offers can be shown."
        NotificationPermissionState.GRANTED ->
            "Notifications are enabled. Transfer progress and offers will be shown."
        NotificationPermissionState.DENIED ->
            "Notifications are off. Allowing them keeps transfer progress and incoming offers visible."
        NotificationPermissionState.PERMANENT_DENIED ->
            "Notifications are blocked. Enable them in system settings to see transfer progress and incoming offers."
    }

    /**
     * Raw-signal overload of [explainOutcome]. Pure.
     */
    fun explainOutcome(
        apiLevel: Int,
        alreadyRequested: Boolean,
        granted: Boolean,
        showRationale: Boolean,
    ): String = explainOutcome(state(apiLevel, alreadyRequested, granted, showRationale))

    /**
     * Maps any non-granted state to the frozen [FailureCategory.PERMISSION]
     * (CONTRACTS §1/§9 and API_SURFACE §4.10). GRANTED and NOT_REQUIRED map to
     * [FailureCategory.NONE] because there is no permission problem. Pure.
     */
    fun failureCategory(state: NotificationPermissionState): FailureCategory =
        when (state) {
            NotificationPermissionState.GRANTED,
            NotificationPermissionState.NOT_REQUIRED,
            -> FailureCategory.NONE
            NotificationPermissionState.UNKNOWN,
            NotificationPermissionState.DENIED,
            NotificationPermissionState.PERMANENT_DENIED,
            -> FailureCategory.PERMISSION
        }

    /**
     * Raw-signal overload of [failureCategory]. Pure.
     */
    fun failureCategory(
        apiLevel: Int,
        alreadyRequested: Boolean,
        granted: Boolean,
        showRationale: Boolean,
    ): FailureCategory = failureCategory(state(apiLevel, alreadyRequested, granted, showRationale))
}
