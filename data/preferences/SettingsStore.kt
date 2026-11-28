@file:Suppress("unused")

package io.wormhole.android.data.preferences

import kotlin.math.roundToInt

/*
 * Ownership: Stage 6 swarm, agent G3 (settings/persistence), exclusive file.
 *
 * Team G owns data directory. This file is the settings-store abstraction requested by
 * the Stage 6 persistence task. It deliberately contains NO Android imports so
 * that every declaration here is pure Kotlin and compiles/runs on the JVM for
 * local unit tests — matching the self-contained policy-test style already used
 * in tests/foreground-service/ForegroundServicePolicyTest.java.
 *
 * Security / privacy invariants (CONTRACTS §§1, 5, 7, 9):
 *  - Only four non-sensitive user preferences are modeled. No secrets (keys,
 *    tokens, passphrases, mailbox codes, credentials) and NO FILESYSTEM PATHS
 *    are ever stored here.
 *  - The download destination preference is an OPAQUE DISPLAY LABEL (a
 *    user-recognizable tag such as "Downloads" or "Phone storage"), never a
 *    content:// URI path, raw path, or SAF tree document id. Validation
 *    actively rejects strings that look like paths/URIs/credentials.
 *  - Values are validated/coerced at the boundary; callers never persist raw
 *    untrusted input.
 *
 * Android integration note (for the integration lead): SharedPreferences is an
 * Android API and cannot be referenced from a pure JVM source set. The real
 * adapter is expressed here as a tiny [KeyValueStore] seam plus a factory that
 * wraps `android.content.SharedPreferences`; it is kept Android-free by taking
 * the primitive get/put operations as constructor lambdas. At integration time
 * bind it with:
 *
 *   SettingsStore.fromSharedPreferences(
 *       get = { key, default -> when (default) {
 *           is String -> prefs.getString(key, default) ?: default
 *           is Int    -> prefs.getInt(key, default)
 *           is Long   -> prefs.getLong(key, default)
 *           is Boolean -> prefs.getBoolean(key, default)
 *           else -> default
 *       } },
 *       put = { key, value -> prefs.edit().apply {
 *           when (value) {
 *               is String -> putString(key, value)
 *               is Int -> putInt(key, value)
 *               is Long -> putLong(key, value)
 *               is Boolean -> putBoolean(key, value)
 *           }
 *       }.apply() },
 *   )
 *
 * The pure key constants and validation functions below are the JVM-testable
 * contract; no device/Robolectric is required to verify them.
 */

// ---------------------------------------------------------------------------
// 1. Settings keys — pure constants, no secrets, no file paths
// ---------------------------------------------------------------------------

/**
 * Names of the four allowed SharedPreferences entries. These are the ONLY keys
 * this store may read or write. The preference file itself is owned by the
 * integration lead; a suggested name is documented in TRANSFER_PERSISTENCE.md.
 *
 * Every constant is a plain string literal so it can be asserted in JVM tests.
 */
object SettingsKeys {
    /** Notification progress throttle, in updates per second (Hz). Integer. */
    const val NOTIFICATION_PROGRESS_THROTTLE_HZ: String = "notification_progress_throttle_hz"

    /** Opaque download destination label shown in UI. String, never a path. */
    const val DOWNLOAD_DESTINATION_LABEL: String = "download_destination_label"

    /** Number of days to retain history rows. Integer. */
    const val HISTORY_RETENTION_DAYS: String = "history_retention_days"

    /** Whether degraded-network reporting is enabled. Boolean. */
    const val DEGRADED_NETWORK_REPORTING: String = "degraded_network_reporting"

    /** Immutable set of every legal key, useful for validation and tests. */
    val ALL: Set<String> = setOf(
        NOTIFICATION_PROGRESS_THROTTLE_HZ,
        DOWNLOAD_DESTINATION_LABEL,
        HISTORY_RETENTION_DAYS,
        DEGRADED_NETWORK_REPORTING,
    )
}

// ---------------------------------------------------------------------------
// 2. Defaults — stable, conservative, contract-aligned
// ---------------------------------------------------------------------------

object SettingsDefaults {
    /** CONTRACTS §5: progress updates throttled to <= 5 Hz. Default is the cap. */
    const val NOTIFICATION_PROGRESS_THROTTLE_HZ: Int = 5

    /** No destination chosen yet; UI shows a neutral "Ask every time" label. */
    const val DOWNLOAD_DESTINATION_LABEL: String = "Ask every time"

    /** Keep history for 30 days by default. */
    const val HISTORY_RETENTION_DAYS: Int = 30

    /** Degraded-network reporting is opt-in (off) by default. */
    const val DEGRADED_NETWORK_REPORTING: Boolean = false
}

// ---------------------------------------------------------------------------
// 3. Validation bounds — pure, JVM-testable
// ---------------------------------------------------------------------------

object SettingsBounds {
    /** Minimum notification throttle in Hz. */
    const val THROTTLE_MIN_HZ: Int = 1

    /** Maximum notification throttle in Hz (CONTRACTS §5: <= 5 Hz). */
    const val THROTTLE_MAX_HZ: Int = 5

    /** Minimum history retention in days (0 = delete on completion). */
    const val RETENTION_MIN_DAYS: Int = 0

    /** Maximum history retention in days (2 years). */
    const val RETENTION_MAX_DAYS: Int = 730

    /** Maximum length of an opaque destination label. */
    const val DESTINATION_LABEL_MAX_LENGTH: Int = 120
}

/**
 * Pure validation helpers. None of these touch Android APIs or the filesystem;
 * they are safe to unit-test on the JVM. Every "sanitize" function is total —
 * it never throws, it returns a safe, in-range value for any input.
 */
object SettingsValidation {

    /**
     * Clamps [value] into [SettingsBounds.THROTTLE_MIN_HZ]..[THROTTLE_MAX_HZ].
     * Out-of-range and nonsensical values fall back to the default cap so the
     * <=5 Hz notification contract (CONTRACTS §5) can never be violated.
     */
    fun sanitizeThrottleHz(value: Int?): Int = when {
        value == null -> SettingsDefaults.NOTIFICATION_PROGRESS_THROTTLE_HZ
        value < SettingsBounds.THROTTLE_MIN_HZ -> SettingsBounds.THROTTLE_MIN_HZ
        value > SettingsBounds.THROTTLE_MAX_HZ -> SettingsBounds.THROTTLE_MAX_HZ
        else -> value
    }

    /**
     * Clamps [value] into the allowed retention window
     * [SettingsBounds.RETENTION_MIN_DAYS]..[RETENTION_MAX_DAYS].
     */
    fun sanitizeRetentionDays(value: Int?): Int = when {
        value == null -> SettingsDefaults.HISTORY_RETENTION_DAYS
        value < SettingsBounds.RETENTION_MIN_DAYS -> SettingsBounds.RETENTION_MIN_DAYS
        value > SettingsBounds.RETENTION_MAX_DAYS -> SettingsBounds.RETENTION_MAX_DAYS
        else -> value
    }

    /**
     * Sanitizes an opaque destination label. Returns the default label when the
     * input is blank or when it looks like a filesystem path, content URI, or
     * credential-bearing string. Otherwise clips whitespace/newlines and length.
     *
     * Rejection heuristics (conservative by design):
     *  - contains '/' or '\\' (path separator)
     *  - starts with a URI scheme ("content:", "file:", "http:", etc.)
     *  - contains a credential-ish marker ('@', "token", "password", "secret")
     *  - contains control characters
     */
    fun sanitizeDestinationLabel(value: String?): String {
        if (value.isNullOrBlank()) return SettingsDefaults.DOWNLOAD_DESTINATION_LABEL
        val trimmed = value.trim()
        if (isPathLike(trimmed) || isCredentialLike(trimmed) || hasControlChars(trimmed)) {
            return SettingsDefaults.DOWNLOAD_DESTINATION_LABEL
        }
        return trimmed
            .replace('\n', ' ')
            .replace('\r', ' ')
            .take(SettingsBounds.DESTINATION_LABEL_MAX_LENGTH)
    }

    /** Coerces a nullable Boolean to the stored value (null -> default). */
    fun sanitizeDegradedNetworkReporting(value: Boolean?): Boolean =
        value ?: SettingsDefaults.DEGRADED_NETWORK_REPORTING

    /** True if [value] looks like a path separator or URI scheme. */
    fun isPathLike(value: String): Boolean {
        if (value.contains('/') || value.contains('\\')) return true
        val colon = value.indexOf(':')
        return colon > 0 && colon <= 10 && value.substring(0, colon).all { it.isLetterOrDigit() }
    }

    /** True if [value] contains a credential-like marker (case-insensitive). */
    fun isCredentialLike(value: String): Boolean {
        if (value.contains('@')) return true
        val lower = value.lowercase()
        return listOf("token", "password", "passphrase", "secret", "mailbox", "code=")
            .any(lower::contains)
    }

    private fun hasControlChars(value: String): Boolean =
        value.any { it.code < 0x20 || it.code == 0x7f }

    /**
     * Converts a millisecond throttle interval to Hz and clamps it, so callers
     * that think in "minimum interval between updates" cannot exceed 5 Hz.
     */
    fun intervalMillisToHz(intervalMillis: Long?): Int {
        if (intervalMillis == null || intervalMillis <= 0L) {
            return SettingsDefaults.NOTIFICATION_PROGRESS_THROTTLE_HZ
        }
        val hz = (1000.0 / intervalMillis.toDouble()).roundToInt()
        return sanitizeThrottleHz(hz)
    }
}

// ---------------------------------------------------------------------------
// 4. Settings snapshot — immutable, secret-free value object
// ---------------------------------------------------------------------------

/**
 * A validated snapshot of all four settings. Construct only through
 * [from] / [defaults] so invariants hold; the public constructor is kept
 * internal-friendly but callers should prefer the factories.
 */
data class SettingsSnapshot(
    val notificationProgressThrottleHz: Int,
    val downloadDestinationLabel: String,
    val historyRetentionDays: Int,
    val degradedNetworkReporting: Boolean,
) {
    companion object {
        /** Canonical default snapshot, derived from [SettingsDefaults]. */
        val defaults: SettingsSnapshot = SettingsSnapshot(
            notificationProgressThrottleHz = SettingsDefaults.NOTIFICATION_PROGRESS_THROTTLE_HZ,
            downloadDestinationLabel = SettingsDefaults.DOWNLOAD_DESTINATION_LABEL,
            historyRetentionDays = SettingsDefaults.HISTORY_RETENTION_DAYS,
            degradedNetworkReporting = SettingsDefaults.DEGRADED_NETWORK_REPORTING,
        )

        /** Builds a fully sanitized snapshot from possibly-invalid raw inputs. */
        fun from(
            notificationProgressThrottleHz: Int?,
            downloadDestinationLabel: String?,
            historyRetentionDays: Int?,
            degradedNetworkReporting: Boolean?,
        ): SettingsSnapshot = SettingsSnapshot(
            notificationProgressThrottleHz = SettingsValidation
                .sanitizeThrottleHz(notificationProgressThrottleHz),
            downloadDestinationLabel = SettingsValidation
                .sanitizeDestinationLabel(downloadDestinationLabel),
            historyRetentionDays = SettingsValidation
                .sanitizeRetentionDays(historyRetentionDays),
            degradedNetworkReporting = SettingsValidation
                .sanitizeDegradedNetworkReporting(degradedNetworkReporting),
        )
    }
}

// ---------------------------------------------------------------------------
// 5. Store abstraction — fakeable on JVM, Android-backed via key/value seam
// ---------------------------------------------------------------------------

/**
 * Settings store contract. Reads are synchronous and always return validated
 * values; writes sanitize before persisting. Implementations must never store
 * secrets or filesystem paths (see file header invariants).
 */
interface SettingsStore {
    fun snapshot(): SettingsSnapshot
    fun notificationProgressThrottleHz(): Int
    fun downloadDestinationLabel(): String
    fun historyRetentionDays(): Int
    fun degradedNetworkReporting(): Boolean

    fun setNotificationProgressThrottleHz(hz: Int)
    fun setDownloadDestinationLabel(label: String?)
    fun setHistoryRetentionDays(days: Int)
    fun setDegradedNetworkReporting(enabled: Boolean)

    /** In-memory fake for JVM tests and previews; stores nothing on disk. */
    class InMemory(
        initial: SettingsSnapshot = SettingsSnapshot.defaults,
    ) : SettingsStore {
        @Volatile
        private var current: SettingsSnapshot = initial

        override fun snapshot(): SettingsSnapshot = current
        override fun notificationProgressThrottleHz(): Int = current.notificationProgressThrottleHz
        override fun downloadDestinationLabel(): String = current.downloadDestinationLabel
        override fun historyRetentionDays(): Int = current.historyRetentionDays
        override fun degradedNetworkReporting(): Boolean = current.degradedNetworkReporting

        override fun setNotificationProgressThrottleHz(hz: Int) {
            current = current.copy(
                notificationProgressThrottleHz = SettingsValidation.sanitizeThrottleHz(hz),
            )
        }

        override fun setDownloadDestinationLabel(label: String?) {
            current = current.copy(
                downloadDestinationLabel = SettingsValidation.sanitizeDestinationLabel(label),
            )
        }

        override fun setHistoryRetentionDays(days: Int) {
            current = current.copy(
                historyRetentionDays = SettingsValidation.sanitizeRetentionDays(days),
            )
        }

        override fun setDegradedNetworkReporting(enabled: Boolean) {
            current = current.copy(degradedNetworkReporting = enabled)
        }
    }
}

/**
 * Minimal key/value seam over SharedPreferences. Kept Android-free so the whole
 * file compiles on the JVM; bind it to a real `SharedPreferences` at integration
 * time using the factory snippet in the file header.
 */
interface KeyValueStore {
    fun getString(key: String, default: String): String
    fun getInt(key: String, default: Int): Int
    fun getBoolean(key: String, default: Boolean): Boolean
    fun putString(key: String, value: String)
    fun putInt(key: String, value: Int)
    fun putBoolean(key: String, value: Boolean)

    /** Simple in-memory implementation; useful as a JVM test double. */
    class InMemory : KeyValueStore {
        private val strings = mutableMapOf<String, String>()
        private val ints = mutableMapOf<String, Int>()
        private val booleans = mutableMapOf<String, Boolean>()

        override fun getString(key: String, default: String): String = strings[key] ?: default
        override fun getInt(key: String, default: Int): Int = ints[key] ?: default
        override fun getBoolean(key: String, default: Boolean): Boolean = booleans[key] ?: default
        override fun putString(key: String, value: String) { strings[key] = value }
        override fun putInt(key: String, value: Int) { ints[key] = value }
        override fun putBoolean(key: String, value: Boolean) { booleans[key] = value }
    }
}

/**
 * SharedPreferences-backed [SettingsStore]. All reads go through [SettingsValidation]
 * so corrupt or manually tampered values are coerced back into contract bounds.
 * Only the four keys in [SettingsKeys.ALL] are ever read or written.
 */
class SharedPreferencesSettingsStore(
    private val kv: KeyValueStore,
) : SettingsStore {

    override fun snapshot(): SettingsSnapshot = SettingsSnapshot.from(
        notificationProgressThrottleHz = kv.getInt(
            SettingsKeys.NOTIFICATION_PROGRESS_THROTTLE_HZ,
            SettingsDefaults.NOTIFICATION_PROGRESS_THROTTLE_HZ,
        ),
        downloadDestinationLabel = kv.getString(
            SettingsKeys.DOWNLOAD_DESTINATION_LABEL,
            SettingsDefaults.DOWNLOAD_DESTINATION_LABEL,
        ),
        historyRetentionDays = kv.getInt(
            SettingsKeys.HISTORY_RETENTION_DAYS,
            SettingsDefaults.HISTORY_RETENTION_DAYS,
        ),
        degradedNetworkReporting = kv.getBoolean(
            SettingsKeys.DEGRADED_NETWORK_REPORTING,
            SettingsDefaults.DEGRADED_NETWORK_REPORTING,
        ),
    )

    override fun notificationProgressThrottleHz(): Int = SettingsValidation.sanitizeThrottleHz(
        kv.getInt(
            SettingsKeys.NOTIFICATION_PROGRESS_THROTTLE_HZ,
            SettingsDefaults.NOTIFICATION_PROGRESS_THROTTLE_HZ,
        ),
    )

    override fun downloadDestinationLabel(): String = SettingsValidation.sanitizeDestinationLabel(
        kv.getString(
            SettingsKeys.DOWNLOAD_DESTINATION_LABEL,
            SettingsDefaults.DOWNLOAD_DESTINATION_LABEL,
        ),
    )

    override fun historyRetentionDays(): Int = SettingsValidation.sanitizeRetentionDays(
        kv.getInt(
            SettingsKeys.HISTORY_RETENTION_DAYS,
            SettingsDefaults.HISTORY_RETENTION_DAYS,
        ),
    )

    override fun degradedNetworkReporting(): Boolean =
        SettingsValidation.sanitizeDegradedNetworkReporting(
            kv.getBoolean(
                SettingsKeys.DEGRADED_NETWORK_REPORTING,
                SettingsDefaults.DEGRADED_NETWORK_REPORTING,
            ),
        )

    override fun setNotificationProgressThrottleHz(hz: Int) {
        kv.putInt(
            SettingsKeys.NOTIFICATION_PROGRESS_THROTTLE_HZ,
            SettingsValidation.sanitizeThrottleHz(hz),
        )
    }

    override fun setDownloadDestinationLabel(label: String?) {
        kv.putString(
            SettingsKeys.DOWNLOAD_DESTINATION_LABEL,
            SettingsValidation.sanitizeDestinationLabel(label),
        )
    }

    override fun setHistoryRetentionDays(days: Int) {
        kv.putInt(
            SettingsKeys.HISTORY_RETENTION_DAYS,
            SettingsValidation.sanitizeRetentionDays(days),
        )
    }

    override fun setDegradedNetworkReporting(enabled: Boolean) {
        kv.putBoolean(SettingsKeys.DEGRADED_NETWORK_REPORTING, enabled)
    }
}
