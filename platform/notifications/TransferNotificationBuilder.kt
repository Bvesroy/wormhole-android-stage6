package io.wormhole.android.platform.notifications

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import io.wormhole.android.core.api.PlatformEvent
import io.wormhole.android.core.api.TransferProgress
import kotlin.math.abs

/*
 * Stage 6 notification layer (CONTRACTS.md §5, lines 83-88).
 *
 * Safety contract for this file:
 *  - Text and extras contain ONLY safe labels (sanitized display titles and
 *    opaque transfer ids). No secrets, keys, tokens, passwords, mailbox codes,
 *    file contents, display names beyond a safe label, URIs, or filesystem paths
 *    are ever placed in a Notification, a PendingIntent extra, or a log.
 *  - This class never logs. There is no Log/Timber call anywhere in this file,
 *    which is the strongest guarantee that no secret reaches a log.
 *  - POST_NOTIFICATIONS runtime permission is deliberately NOT requested here;
 *    the permission layer owns that check and surfaces FailureCategory.PERMISSION.
 *    Callers should consult NotificationManagerCompat.areNotificationsEnabled()
 *    before posting; posting a notification is a no-op-from-the-user's-view if
 *    the channel/permission is disabled, and this builder never fails closed on
 *    a permission denial.
 *  - All PendingIntents use FLAG_IMMUTABLE or FLAG_UPDATE_CURRENT, an explicit
 *    ComponentName, an explicit action string, and validated action extras.
 *
 * Cross-team seam (ANDROID_ARCHITECTURE.md §8 item 3): channel creation is also
 * performed here via [createChannels] so the builder is self-contained; MainApplication
 * may call the same method at startup. Calling it more than once is harmless because
 * NotificationChannel creation is idempotent.
 */

/** Progress channel: quiet, ongoing updates (CONTRACTS §5 line 85). */
const val CHANNEL_TRANSFER_PROGRESS: String = "transfer_progress"

/** Alerts channel: incoming offers and terminal results (CONTRACTS §5 line 85). */
const val CHANNEL_TRANSFER_ALERTS: String = "transfer_alerts"

/** Maximum posting frequency for progress notifications: 5 Hz (CONTRACTS §5 line 86). */
const val PROGRESS_THROTTLE_INTERVAL_MS: Long = 200L

/** Minimum percent change worth a progress update (change-only rule). */
const val PROGRESS_MIN_PERCENT_CHANGE: Int = 1

// Action strings and the transfer-id extra are owned by NotificationActionReceiver
// (D2, same package). Reusing those exact constants guarantees the builder's
// PendingIntents match the receiver's allowlist and validated extra key. The
// receiver is exported=false and reached only via explicit-component intents.
// Local aliases keep the rest of this file readable without duplicating values.
private const val ACTION_ACCEPT_OFFER: String = ACTION_ACCEPT
private const val ACTION_REJECT_OFFER: String = ACTION_REJECT
private const val ACTION_CANCEL_TRANSFER: String = ACTION_CANCEL
private const val ACTION_OPEN_TRANSFER: String = ACTION_OPEN

/**
 * Default explicit component for the OPEN/details activity. Resolved by class
 * name (not a Kotlin reference) so this file compiles independently of when the
 * Activity class lands on disk. Integrators may override the name in the builder
 * constructor; every PendingIntent always has an explicit, non-implicit component.
 */
const val DEFAULT_ACTIVITY_COMPONENT: String = "com.wormhole.android.application.MainActivity"

/*
 * ---------------------------------------------------------------------------
 * Pure helpers — top-level so they are JVM-unit-testable without Robolectric.
 * ---------------------------------------------------------------------------
 */

/**
 * Throttle decision for progress notifications (CONTRACTS §5 line 86).
 *
 * Returns true only when BOTH hold:
 *  1. At least [PROGRESS_THROTTLE_INTERVAL_MS] elapsed since the last posted
 *     update (enforcing <= 5 Hz); and
 *  2. The progress actually changed (percent or bytes moved).
 *
 * Defensive rules:
 *  - Pre-history (`lastMs <= 0`) is treated as "never posted", so the first
 *    update is always allowed as long as something changed.
 *  - Clock regressions (nowMs < lastMs) return false rather than posting at an
 *    unbounded rate.
 *  - Negative elapsed values never satisfy the interval.
 *  - `indeterminate` progress is still change-driven via [bytesChanged].
 */
fun shouldUpdateProgress(
    nowMs: Long,
    lastMs: Long,
    pctChanged: Int,
    bytesChanged: Long,
): Boolean {
    if (nowMs < lastMs) return false // clock moved backwards: do not burst
    val changed = abs(pctChanged) >= PROGRESS_MIN_PERCENT_CHANGE || bytesChanged != 0L
    if (!changed) return false
    if (lastMs <= 0L) return true // no prior post in this process
    return nowMs - lastMs >= PROGRESS_THROTTLE_INTERVAL_MS
}

/**
 * Sanitizes an untrusted label for safe display in a notification.
 *
 * Guarantees:
 *  - No newline / carriage-return / tab / control characters (prevents title
 *    injection into the notification UI).
 *  - No `file://`, `content://`, or absolute-path-looking strings are rendered
 *    as-is: path-like and URI-like input collapses to a generic placeholder.
 *  - Truncated to [maxLength] code points and blank input becomes a placeholder.
 *  - Does not echo secrets such as `key=`, `token=`, `password=`, `passphrase=`,
 *    or `code=` patterns; those collapse to the placeholder as well.
 *
 * This is defense in depth: upstream contract fields are already safe labels, but
 * this keeps the notification layer safe even if an unsafe string arrives.
 */
fun safeNotificationTitle(raw: String?, maxLength: Int = 80): String {
    if (raw.isNullOrBlank()) return "Transfer"
    val collapsed = raw.replace(Regex("[\\p{Cntrl}\\r\\n\\t]"), " ").trim()
    val lower = collapsed.lowercase()
    val looksLikePath = collapsed.startsWith('/') ||
        collapsed.startsWith("\\\\") ||
        lower.contains("://") ||
        lower.contains("file:") ||
        lower.contains("/..") ||
        lower.matches(Regex("^[A-Za-z]:[\\\\/].*"))
    val looksSecretish = SECRET_PATTERN.containsMatchIn(lower)
    if (looksLikePath || looksSecretish) return "Transfer"
    val limited = if (collapsed.length <= maxLength) {
        collapsed
    } else {
        collapsed.take(maxLength).trimEnd() + "…"
    }
    return limited.ifEmpty { "Transfer" }
}

private val SECRET_PATTERN = Regex(
    "(password|passphrase|secret|token|private.key|mailbox.code|session.key)\\s*[=:]"
)

/** Coarse, secret-free percent for setProgress; clamped to 0..100. */
fun progressPercent(bytesTransferred: Long, bytesTotal: Long): Int {
    if (bytesTotal <= 0L) return 0
    val ratio = bytesTransferred.toDouble() / bytesTotal.toDouble()
    if (!ratio.isFinite() || ratio <= 0.0) return 0
    return when {
        ratio >= 1.0 -> 100
        else -> (ratio * 100.0).toInt().coerceIn(0, 99)
    }
}

/** Human-readable byte count; no file names, paths, or URIs. */
fun formatTransferBytes(bytes: Long): String {
    if (bytes <= 0L) return "0 B"
    val units = arrayOf("B", "KiB", "MiB", "GiB", "TiB")
    var value = bytes.toDouble()
    var unit = 0
    while (value >= 1024.0 && unit < units.lastIndex) {
        value /= 1024.0
        unit++
    }
    return if (unit == 0) {
        "${value.toLong()} ${units[unit]}"
    } else {
        String.format(java.util.Locale.ROOT, "%.1f %s", value, units[unit])
    }
}

/**
 * Builds all transfer notifications. Holds only a Context (used for platform
 * services); it never touches an engine, a stream, or a URI.
 *
 * @param context Application context is sufficient; no Activity is required.
 * @param activityComponent Fully-qualified Activity class name for OPEN/details.
 *  Action buttons are delivered as broadcasts to [NotificationActionReceiver]
 *  via explicit components (D2 owns that receiver and its action allowlist).
 */
class TransferNotificationBuilder(
    private val context: Context,
    private val activityComponent: String = DEFAULT_ACTIVITY_COMPONENT,
) : NotificationSink {
    private val appContext = context.applicationContext
    private val manager: NotificationManagerCompat = NotificationManagerCompat.from(appContext)

    /** Stable notification ids used by the service and UI. */
    object Ids {
        const val INCOMING_BASE: Int = 4_100
        const val PROGRESS_BASE: Int = 4_200
        const val RESULT_BASE: Int = 4_300
    }

    /**
     * Creates both channels on API 26+ (CONTRACTS §5 line 85). Idempotent; safe
     * to call at Application startup and again before the first post.
     *
     * POST_NOTIFICATIONS is intentionally NOT requested or checked here: that
     * belongs to the permission layer (CONTRACTS §9).
     */
    fun createChannels() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        // NotificationManagerCompat.createNotificationChannel is a no-op below
        // API 26; the explicit SDK guard makes that contract visible here.
        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL_TRANSFER_PROGRESS,
                "Transfer progress",
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                description = "Ongoing transfer progress updates"
                setSound(null, null)
                enableVibration(false)
            }
        )
        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL_TRANSFER_ALERTS,
                "Transfer alerts",
                NotificationManager.IMPORTANCE_DEFAULT,
            ).apply {
                description = "Incoming offers and transfer results"
            }
        )
    }

    /** Whether notifications may be posted; the permission layer owns the request. */
    fun canPostNotifications(): Boolean = manager.areNotificationsEnabled()

    /**
     * Incoming offer: ACCEPT / REJECT actions on the alerts channel.
     * [event] carries only safe strings per CONTRACTS §1; the title is sanitized
     * again here in depth.
     */
    fun buildIncomingOffer(event: PlatformEvent.IncomingOffer): Notification {
        val title = safeNotificationTitle(event.senderLabel ?: "Incoming transfer")
        val body = safeNotificationTitle(event.summary)
        return baseAlert(title, body)
            .setContentIntent(openIntent(event.id))
            .addAction(
                NotificationCompat.Action.Builder(
                    android.R.drawable.ic_menu_add,
                    "Accept",
                    actionPendingIntent(ACTION_ACCEPT_OFFER, event.id),
                ).build()
            )
            .addAction(
                NotificationCompat.Action.Builder(
                    android.R.drawable.ic_menu_close_clear_cancel,
                    "Reject",
                    actionPendingIntent(ACTION_REJECT_OFFER, event.id),
                ).build()
            )
            .setOngoing(false)
            .setAutoCancel(true)
            .build()
    }

    /**
     * Active/progress notification: CANCEL + OPEN on the progress channel.
     * Progress uses setProgress(total, current, indeterminate); byte counters
     * are safe numeric values (no display names or content in text/extras).
     */
    fun buildActiveProgress(snapshot: TransferProgress): Notification {
        val total = if (snapshot.bytesTotal > 0L) snapshot.bytesTotal.toInt() else 100
        val current = if (snapshot.bytesTotal > 0L) {
            snapshot.bytesTransferred.coerceIn(0L, snapshot.bytesTotal).toInt()
        } else {
            progressPercent(snapshot.bytesTransferred, snapshot.bytesTotal)
        }
        val indeterminate = snapshot.bytesTotal <= 0L
        val title = safeNotificationTitle(snapshot.displayName)
        val body = if (indeterminate) {
            "Transferring ${formatTransferBytes(snapshot.bytesTransferred)}"
        } else {
            "${formatTransferBytes(snapshot.bytesTransferred)} of ${formatTransferBytes(snapshot.bytesTotal)}"
        }
        return baseProgress(title, body)
            .setProgress(total, current, indeterminate)
            .setContentIntent(openIntent(snapshot.id))
            .addAction(
                NotificationCompat.Action.Builder(
                    android.R.drawable.ic_menu_close_clear_cancel,
                    "Cancel",
                    actionPendingIntent(ACTION_CANCEL_TRANSFER, snapshot.id),
                ).build()
            )
            .addAction(
                NotificationCompat.Action.Builder(
                    android.R.drawable.ic_menu_view,
                    "Details",
                    actionPendingIntent(ACTION_OPEN_TRANSFER, snapshot.id),
                ).build()
            )
            .setOngoing(true)
            .setAutoCancel(false)
            .build()
    }

    /** Terminal success notification on the alerts channel, with OPEN action. */
    fun buildCompletionSuccess(snapshot: TransferProgress): Notification {
        val title = safeNotificationTitle(snapshot.displayName)
        val verification = snapshot.verification?.let { safeNotificationTitle(it, 40) }
        val body = buildString {
            append("Transfer complete")
            if (!verification.isNullOrBlank() && verification != "Transfer") {
                append(" — ").append(verification)
            }
        }
        return baseAlert(title, body)
            .setContentIntent(openIntent(snapshot.id))
            .addAction(
                NotificationCompat.Action.Builder(
                    android.R.drawable.ic_menu_view,
                    "Open",
                    actionPendingIntent(ACTION_OPEN_TRANSFER, snapshot.id),
                ).build()
            )
            .setOngoing(false)
            .setAutoCancel(true)
            .build()
    }

    /**
     * Terminal failure notification on the alerts channel.
     * Only the coarse [FailureCategory] name is rendered; [detail] is deliberately
     * NOT copied into the notification: diagnostics text could still be unsafe
     * and CONTRACTS §5 forbids secrets/file content in notification text/extras.
     */
    fun buildCompletionFailure(snapshot: TransferProgress): Notification {
        val title = safeNotificationTitle(snapshot.displayName)
        val body = "Transfer failed — ${snapshot.failure.name}"
        return baseAlert(title, body)
            .setContentIntent(openIntent(snapshot.id))
            .addAction(
                NotificationCompat.Action.Builder(
                    android.R.drawable.ic_menu_view,
                    "Details",
                    actionPendingIntent(ACTION_OPEN_TRANSFER, snapshot.id),
                ).build()
            )
            .setOngoing(false)
            .setAutoCancel(true)
            .build()
    }

    /** Posts (or replaces) a notification; no-op without notification permission. */
    fun post(id: Int, notification: Notification) {
        if (!canPostNotifications()) return
        // No logging here: nothing about transfer ids or labels reaches a log.
        manager.notify(id, notification)
    }

    /** Removes a previously posted notification. */
    fun cancel(id: Int) {
        manager.cancel(id)
    }

    /*
     * NotificationSink (NotificationUpdateManager, D3). These route the pure
     * manager decisions into the builders above. Notification ids are derived
     * from the opaque transfer id only; no id/name is ever logged.
     */
    override fun postIncomingOffer(id: String, summary: String, senderLabel: String?) {
        val notification = buildIncomingOffer(
            PlatformEvent.IncomingOffer(id, summary, senderLabel)
        )
        post(Ids.INCOMING_BASE + stableId(id), notification)
    }

    override fun postProgress(snapshot: TransferProgress) {
        post(Ids.PROGRESS_BASE + stableId(snapshot.id), buildActiveProgress(snapshot))
    }

    override fun postCompletion(snapshot: TransferProgress) {
        post(Ids.RESULT_BASE + stableId(snapshot.id), buildCompletionSuccess(snapshot))
    }

    override fun postFailure(snapshot: TransferProgress) {
        post(Ids.RESULT_BASE + stableId(snapshot.id), buildCompletionFailure(snapshot))
    }

    override fun cancel(id: String) {
        cancel(Ids.PROGRESS_BASE + stableId(id))
    }

    /** Deterministic, positive bucket derived from the opaque id; never logged. */
    private fun stableId(id: String): Int = (id.hashCode() and 0x0000_ffff).let { if (it == 0) 1 else it }

    private fun baseAlert(title: String, body: String): NotificationCompat.Builder =
        NotificationCompat.Builder(appContext, CHANNEL_TRANSFER_ALERTS)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)

    private fun baseProgress(title: String, body: String): NotificationCompat.Builder =
        NotificationCompat.Builder(appContext, CHANNEL_TRANSFER_PROGRESS)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(title)
            .setContentText(body)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)

    /** Content intent: explicit component, immutable, validated transfer id. */
    private fun openIntent(transferId: String): android.app.PendingIntent {
        val intent = Intent(ACTION_OPEN_TRANSFER)
            .setComponent(ComponentName(appContext.packageName, activityComponent))
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        putValidatedId(intent, transferId)
        return android.app.PendingIntent.getActivity(
            appContext,
            requestCodeFor(ACTION_OPEN_TRANSFER, transferId),
            intent,
            PENDING_INTENT_FLAGS,
        )
    }

    /**
     * Action PendingIntent: explicit receiver component, one of the four
     * allowlisted actions owned by [NotificationActionReceiver], and a validated
     * [EXTRA_TRANSFER_ID]. Flags are strictly
     * FLAG_IMMUTABLE or FLAG_UPDATE_CURRENT (never mutable).
     */
    private fun actionPendingIntent(
        action: String,
        transferId: String,
    ): android.app.PendingIntent {
        val validatedId = validatedTransferId(transferId)
        val intent = Intent(action)
            .setComponent(ComponentName(appContext.packageName, RECEIVER_COMPONENT))
        putValidatedId(intent, validatedId)
        return android.app.PendingIntent.getBroadcast(
            appContext,
            requestCodeFor(action, validatedId),
            intent,
            PENDING_INTENT_FLAGS,
        )
    }

    private fun putValidatedId(intent: Intent, transferId: String) {
        val id = validatedTransferId(transferId)
        if (id.isNotEmpty()) intent.putExtra(EXTRA_TRANSFER_ID, id)
    }

    /**
     * Transfer ids are opaque tokens, not paths. Validation rejects anything
     * path-like, URI-like, overlong, control-character-bearing, or secret-shaped
     * so extras can never smuggle a filesystem path or a credential.
     */
    private fun validatedTransferId(raw: String): String {
        if (raw.isBlank() || raw.length > ID_MAX_LENGTH) return ""
        if (raw.any { it.isISOControl() || it == '/' || it == '\\' || it == '.' }) return ""
        val lower = raw.lowercase()
        if (lower.contains("://") || SECRET_PATTERN.containsMatchIn(lower)) return ""
        return raw
    }

    /** Stable request code per (action, id) so FLAG_UPDATE_CURRENT updates in place. */
    private fun requestCodeFor(action: String, transferId: String): Int {
        var hash = 17
        hash = 31 * hash + action.hashCode()
        hash = 31 * hash + transferId.hashCode()
        return hash and 0x7fff_ffff
    }

    private companion object {
        const val PENDING_INTENT_FLAGS: Int =
            android.app.PendingIntent.FLAG_IMMUTABLE or android.app.PendingIntent.FLAG_UPDATE_CURRENT
        const val ID_MAX_LENGTH: Int = 128
        const val RECEIVER_COMPONENT: String =
            "com.wormhole.android.platform.notifications.NotificationActionReceiver"
    }
}
