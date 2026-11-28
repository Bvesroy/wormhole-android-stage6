package io.wormhole.android.platform.permissions

import io.wormhole.android.platform.foreground.FailureCategory

/**
 * Pure, JVM-testable decision functions for the minimal Android permission set
 * defined by `ANDROID/CONTRACTS.md` §9 (see also `ANDROID/API_SURFACE.md` §4.12).
 *
 * This file contains NO Android imports and NO secrets. Permission names are
 * represented as plain strings so the logic compiles and runs on a bare JVM;
 * the Android-facing layer is responsible for translating these strings into
 * `Manifest.permission` constants and for performing the actual runtime
 * requests via `ActivityResultContracts.RequestPermission` / `RequestMultiplePermissions`.
 *
 * ## Allowed permissions (the complete set this app may ever request)
 *
 * - [INTERNET] — network access for the transfer transport.
 * - [FOREGROUND_SERVICE] — required to run the dataSync foreground service.
 * - [FOREGROUND_SERVICE_DATA_SYNC] — dataSync service type (API 34+).
 * - [POST_NOTIFICATIONS] — runtime permission on API 33+ only; below API 33
 *   notifications are not a runtime permission and must not be requested.
 *
 * ## Forbidden permissions (never requested, never granted policy-wise)
 *
 * Contacts, location, microphone, camera, accessibility, `READ_EXTERNAL_STORAGE`,
 * `WRITE_EXTERNAL_STORAGE`, and `MANAGE_EXTERNAL_STORAGE` are explicitly rejected
 * by [isRequired], excluded from [requiredPermissions], reported as violations
 * by [assertManifestPolicy], and never carry a truthy result from any decision
 * function. Persistable URI grants obtained via SAF / the share sheet are the
 * ONLY storage access path; no broad storage permission is used (CONTRACTS §4/§6).
 */
object PermissionManager {

    // ------------------------------------------------------------------
    // Permission name constants (values match android.Manifest.permission)
    // ------------------------------------------------------------------

    const val INTERNET: String = "android.permission.INTERNET"
    const val FOREGROUND_SERVICE: String = "android.permission.FOREGROUND_SERVICE"
    const val FOREGROUND_SERVICE_DATA_SYNC: String =
        "android.permission.FOREGROUND_SERVICE_DATA_SYNC"
    const val POST_NOTIFICATIONS: String = "android.permission.POST_NOTIFICATIONS"

    /** API level at which `POST_NOTIFICATIONS` became a runtime permission. */
    const val POST_NOTIFICATIONS_API_LEVEL: Int = 33

    /**
     * The complete, ordered, minimal set of permissions this app declares and
     * may request. Order is stable: declared first, then API-gated additions.
     */
    private val BASE_REQUIRED: List<String> = listOf(
        INTERNET,
        FOREGROUND_SERVICE,
        FOREGROUND_SERVICE_DATA_SYNC,
    )

    /**
     * Every forbidden permission string known to this policy. Matching is done
     * by exact string (the values Android uses in `Manifest.permission`), with
     * case-insensitive comparison in [isForbidden] so that a caller passing an
     * unusual casing cannot smuggle a forbidden permission through.
     *
     * Grouped by category from CONTRACTS §9:
     *  - contacts: READ_CONTACTS, WRITE_CONTACTS, GET_ACCOUNTS
     *  - location: ACCESS_FINE_LOCATION, ACCESS_COARSE_LOCATION,
     *    ACCESS_BACKGROUND_LOCATION
     *  - microphone: RECORD_AUDIO, CAPTURE_AUDIO_OUTPUT
     *  - camera: CAMERA
     *  - accessibility: BIND_ACCESSIBILITY_SERVICE
     *  - storage: READ_EXTERNAL_STORAGE, WRITE_EXTERNAL_STORAGE,
     *    MANAGE_EXTERNAL_STORAGE
     */
    val FORBIDDEN_PERMISSIONS: Set<String> = setOf(
        // contacts
        "android.permission.READ_CONTACTS",
        "android.permission.WRITE_CONTACTS",
        "android.permission.GET_ACCOUNTS",
        // location
        "android.permission.ACCESS_FINE_LOCATION",
        "android.permission.ACCESS_COARSE_LOCATION",
        "android.permission.ACCESS_BACKGROUND_LOCATION",
        // microphone
        "android.permission.RECORD_AUDIO",
        "android.permission.CAPTURE_AUDIO_OUTPUT",
        // camera
        "android.permission.CAMERA",
        // accessibility
        "android.permission.BIND_ACCESSIBILITY_SERVICE",
        // storage
        "android.permission.READ_EXTERNAL_STORAGE",
        "android.permission.WRITE_EXTERNAL_STORAGE",
        "android.permission.MANAGE_EXTERNAL_STORAGE",
    )

    /** Allowed permission strings, kept as a Set for fast membership testing. */
    private val ALLOWED_PERMISSIONS: Set<String> = setOf(
        INTERNET,
        FOREGROUND_SERVICE,
        FOREGROUND_SERVICE_DATA_SYNC,
        POST_NOTIFICATIONS,
    )

    // ------------------------------------------------------------------
    // Pure decision functions
    // ------------------------------------------------------------------

    /**
     * Returns the complete list of permissions required at the given API level.
     * Pure; no Android imports.
     *
     *  - API < 33: [INTERNET], [FOREGROUND_SERVICE], [FOREGROUND_SERVICE_DATA_SYNC]
     *  - API >= 33: the above plus [POST_NOTIFICATIONS]
     *
     * The result is a new immutable list in stable order; it never contains a
     * forbidden permission (see [FORBIDDEN_PERMISSIONS]).
     */
    fun requiredPermissions(apiLevel: Int): List<String> =
        if (apiLevel >= POST_NOTIFICATIONS_API_LEVEL) {
            BASE_REQUIRED + POST_NOTIFICATIONS
        } else {
            BASE_REQUIRED
        }

    /**
     * True iff [permission] is both in the allowed set AND required at the
     * given [apiLevel]. Forbidden permissions (contacts, location, microphone,
     * camera, accessibility, broad storage) are ALWAYS rejected with `false`,
     * even if a caller supplies one in place of an allowed permission. Pure.
     */
    fun isRequired(permission: String, apiLevel: Int): Boolean {
        if (isForbidden(permission)) return false
        return permission in requiredPermissions(apiLevel)
    }

    /**
     * Returns the required permissions at [apiLevel] that are not present in
     * [grantedSet], in the stable order of [requiredPermissions]. Pure.
     *
     * Extra permissions in [grantedSet] (including forbidden ones) are ignored;
     * this function never introduces a forbidden permission into its output.
     */
    fun missingFor(grantedSet: Set<String>, apiLevel: Int): List<String> =
        requiredPermissions(apiLevel).filter { it !in grantedSet }

    /**
     * Maps any permission denial to the frozen [FailureCategory.PERMISSION]
     * (CONTRACTS §1/§9, API_SURFACE §4.10). Pure and unconditional: regardless
     * of which permission was denied, the category is always PERMISSION.
     *
     * This function exists as the single canonical mapping point so that UI and
     * notification code cannot invent alternate failure categories for
     * permission problems.
     */
    fun mapDenial(permission: String): FailureCategory = FailureCategory.PERMISSION

    /**
     * Audits a manifest-declared permission set against this policy. Pure.
     *
     * Returns a list of human-readable, secret-free violation descriptions:
     *  - one entry per forbidden permission present in [presentPermissions];
     *  - one entry per required permission (for [apiLevel]) that is missing;
     *  - one entry for any permission that is neither allowed nor recognized
     *    (unknown/over-broad declaration — fail closed as a violation).
     *
     * An empty list means the manifest is compliant. The default [apiLevel] is
     * 35 (target SDK per CONTRACTS §3), the strictest common case.
     */
    fun assertManifestPolicy(
        presentPermissions: Set<String>,
        apiLevel: Int = 35,
    ): List<String> {
        val violations = mutableListOf<String>()

        for (permission in presentPermissions) {
            when {
                isForbidden(permission) ->
                    violations.add("FORBIDDEN permission declared: $permission")
                permission !in ALLOWED_PERMISSIONS ->
                    violations.add("UNKNOWN / non-minimal permission declared: $permission")
            }
        }

        for (required in requiredPermissions(apiLevel)) {
            if (required !in presentPermissions) {
                violations.add("MISSING required permission: $required")
            }
        }

        return violations
    }

    /**
     * Case-insensitive membership test against [FORBIDDEN_PERMISSIONS].
     * Permission names on Android are case-sensitive in practice, but matching
     * case-insensitively prevents a caller from bypassing the policy by
     * changing only the casing of a forbidden permission string. Pure.
     */
    private fun isForbidden(permission: String): Boolean {
        val lower = permission.lowercase()
        return FORBIDDEN_PERMISSIONS.any { it.lowercase() == lower }
    }
}
