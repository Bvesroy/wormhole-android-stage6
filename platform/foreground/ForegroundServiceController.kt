package io.wormhole.android.platform.foreground

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Build
import androidx.core.content.ContextCompat

/**
 * Controller for the foreground transfer service. It is the ONLY place that
 * starts, binds, or stops the service from an Activity/Context.
 *
 * Grounded in `ANDROID/CONTRACTS.md` §3 (FGS contract, frozen 2026-11-27):
 *  - dataSync foreground service, `android:exported="false"`, target SDK 35,
 *    minSdk 26, compileSdk 35.
 *  - `POST_NOTIFICATIONS` is checked EXTERNALLY (caller supplies the result);
 *    this class never requests permissions itself.
 *  - API 26+ uses `ContextCompat.startForegroundService`.
 *  - Android 15 forbids launching a dataSync FGS from BOOT_COMPLETED. There is
 *    no boot entry point here: every public method requires a caller-supplied
 *    [Context] from a user-visible component (Activity or app Context after a
 *    user action). Nothing in this file listens for or reacts to boot.
 *  - Actions: ACTION_START / ACTION_CANCEL / ACTION_STOP only.
 *  - Extras are action-safe scalars (no URIs, paths, tokens, or secrets) and
 *    the intent targets an explicit component in this app's package.
 *
 * No logging is performed here. Typed results carry only enum reasons and
 * action names, so nothing secret can reach a log through this API.
 */
class ForegroundServiceController(
    private val serviceComponent: ComponentName,
) {
    companion object {
        const val ACTION_START = "io.wormhole.android.platform.foreground.action.START"
        const val ACTION_CANCEL = "io.wormhole.android.platform.foreground.action.CANCEL"
        const val ACTION_STOP = "io.wormhole.android.platform.foreground.action.STOP"

        const val EXTRA_TRANSFER_ID = "io.wormhole.android.platform.foreground.extra.TRANSFER_ID"
        const val EXTRA_ACTION = "io.wormhole.android.platform.foreground.extra.ACTION"

        /** Opaque reason; never contains an exception message with user data. */
        enum class FailureReason {
            NOTIFICATION_PERMISSION_REQUIRED, // API 33+ and POST_NOTIFICATIONS not granted
            START_NOT_ALLOWED,                // ForegroundServiceStartNotAllowedException
            SECURITY_EXCEPTION,               // SecurityException (permission/manifest)
            BOOT_SOURCE_FORBIDDEN,            // caller attempted a boot-originated start
            INVALID_ARGUMENT,                 // blank id or unsupported action
        }

        /** Structured outcome of any controller operation. */
        sealed interface Result {
            data object Success : Result
            data class Failure(val reason: FailureReason) : Result
        }
    }

    /**
     * Starts (or re-delivers an action to) the foreground service.
     *
     * @param context caller Context; must originate from a user-visible action,
     *   never from a BOOT_COMPLETED receiver (CONTRACTS §3 / ADR-001).
     * @param action one of [ACTION_START], [ACTION_CANCEL], [ACTION_STOP].
     * @param transferId opaque id for START/CANCEL; ignored for STOP. Never a
     *   filesystem path or secret.
     * @param hasNotificationPermission externally checked `POST_NOTIFICATIONS`
     *   grant state. Required true on API 33+ (TIRAMISU); ignored below that.
     * @param fromBoot if true, the call is rejected: Android 15 forbids
     *   launching a dataSync FGS from BOOT_COMPLETED. This controller exposes
     *   no boot receiver; the parameter exists so a caller cannot silently
     *   funnel a boot event through the start path.
     */
    fun start(
        context: Context,
        action: String,
        transferId: String? = null,
        hasNotificationPermission: Boolean,
        fromBoot: Boolean = false,
    ): Result {
        if (fromBoot) return Result.Failure(FailureReason.BOOT_SOURCE_FORBIDDEN)
        if (action !in setOf(ACTION_START, ACTION_CANCEL, ACTION_STOP)) {
            return Result.Failure(FailureReason.INVALID_ARGUMENT)
        }
        if (action != ACTION_STOP && transferId.isNullOrBlank()) {
            return Result.Failure(FailureReason.INVALID_ARGUMENT)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !hasNotificationPermission) {
            return Result.Failure(FailureReason.NOTIFICATION_PERMISSION_REQUIRED)
        }

        val intent = buildIntent(action, transferId)
        return try {
            // CONTRACTS §3 / minSdk 26: always the compat entry point on this
            // compile SDK. (minSdk is 26, so the branch is always taken; kept
            // explicit to document the API contract.)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                ContextCompat.startForegroundService(context, intent)
            } else {
                context.startService(intent)
            }
            Result.Success
        } catch (e: SecurityException) {
            Result.Failure(FailureReason.SECURITY_EXCEPTION)
        } catch (e: IllegalStateException) {
            // On API 31+ the platform throws
            // ForegroundServiceStartNotAllowedException (a subclass of
            // IllegalStateException) when background start limits apply.
            // It is caught via the base type so this file needs no import
            // outside android.content/androidx.core; API gating keeps the
            // classification accurate.
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                e.javaClass.name == "android.app.ForegroundServiceStartNotAllowedException"
            ) {
                Result.Failure(FailureReason.START_NOT_ALLOWED)
            } else {
                // Do not leak arbitrary exception messages; no secrets in logs.
                throw e
            }
        }
    }

    /** Convenience for the three supported actions. */
    fun startTransfer(
        context: Context,
        transferId: String,
        hasNotificationPermission: Boolean,
    ): Result = start(context, ACTION_START, transferId, hasNotificationPermission)

    fun cancelTransfer(
        context: Context,
        transferId: String,
        hasNotificationPermission: Boolean,
    ): Result = start(context, ACTION_CANCEL, transferId, hasNotificationPermission)

    fun stopService(context: Context): Result =
        start(context, ACTION_STOP, null, hasNotificationPermission = true)

    /**
     * Binds to the service. Binding does NOT require POST_NOTIFICATIONS and is
     * not a start path, so it cannot violate the BOOT_COMPLETED restriction.
     * Returns [Result.Success] when the platform accepts the bind request;
     * connection callbacks are delivered to [connection].
     */
    fun bind(context: Context, connection: ServiceConnection): Result = try {
        val intent = Intent().setComponent(serviceComponent)
        if (context.bindService(intent, connection, Context.BIND_AUTO_CREATE)) {
            Result.Success
        } else {
            Result.Failure(FailureReason.SECURITY_EXCEPTION)
        }
    } catch (e: SecurityException) {
        Result.Failure(FailureReason.SECURITY_EXCEPTION)
    }

    /** Unbinds a previously bound connection; safe to call more than once. */
    fun unbind(context: Context, connection: ServiceConnection) {
        try {
            context.unbindService(connection)
        } catch (_: IllegalArgumentException) {
            // Already unbound / never bound — idempotent by design.
        }
    }

    /**
     * Builds an explicit-component intent. Using [Intent.setComponent] (rather
     * than an implicit action) guarantees the intent resolves only to this
     * app's private, non-exported service. Extras are scalar, secret-free
     * values only.
     */
    private fun buildIntent(action: String, transferId: String?): Intent =
        Intent(action).setComponent(serviceComponent).apply {
            // Explicit package scoping, even though setComponent already pins
            // the package; belt-and-braces against implicit resolution.
            setPackage(serviceComponent.packageName)
            putExtra(EXTRA_ACTION, action)
            if (!transferId.isNullOrBlank()) {
                putExtra(EXTRA_TRANSFER_ID, transferId)
            }
        }
}
