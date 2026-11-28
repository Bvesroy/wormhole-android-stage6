@file:Suppress("unused")

package io.wormhole.android.platform.notifications

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/*
 * Ownership: Stage 6 swarm, agent D2 (notification actions), exclusive file.
 *
 * MANIFEST NOTE (team A owns AndroidManifest.xml — do not edit it here):
 *   This receiver must be declared with android:exported="false":
 *
 *     <receiver
 *         android:name=".platform.notifications.NotificationActionReceiver"
 *         android:exported="false" />
 *
 *   exported=false is essential: only PendingIntents created by this app (and
 *   the system delivering them on the app's behalf) can reach this component.
 *   No <intent-filter> is declared; actions are delivered exclusively via
 *   explicit-component PendingIntents. The class name above assumes team A maps
 *   the application namespace to this package; if the manifest uses a relative
 *   name, the receiver must remain non-exported and filter-less.
 *
 * PENDINGINTENT FLAGS (CONTRACTS.md §5: "All PendingIntents: FLAG_IMMUTABLE or
 * FLAG_UPDATE_CURRENT; explicit component; action extras validated"):
 *   The notification builder (team D1, same package) must construct each action
 *   PendingIntent with:
 *
 *     val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
 *     PendingIntent.getBroadcast(context, requestCode,
 *         Intent(context, NotificationActionReceiver::class.java)
 *             .setComponent(ComponentName(context, NotificationActionReceiver::class.java))
 *             .setAction(ACTION_ACCEPT)          // one of the four allowlisted actions
 *             .putExtra(EXTRA_TRANSFER_ID, transferId),
 *         flags)
 *
 *   - FLAG_UPDATE_CURRENT: reuses the existing PendingIntent for the same
 *     requestCode/action, refreshing only the transfer-id extra — this keeps
 *     throttled progress updates (<=5 Hz, CONTRACTS §5) from accumulating
 *     stale actions.
 *   - FLAG_IMMUTABLE (mandatory on API 31+/target 35): the sender (this app)
 *     fixes all extras at creation time; a receiver or malicious app cannot
 *     fill in / overwrite extras via PendingIntent.send(... with extras).
 *     This is the platform-level reason the receiver still validates every
 *     extra defensively: never trust intent data even when immutable.
 *   - Explicit component: the Intent names this receiver class directly, so no
 *     other app's receiver can claim the action; combined with exported=false,
 *     only the app's own PendingIntents are deliverable.
 *   Request codes must be stable per (transferId, action) pair so UPDATE_CURRENT
 *   targets exactly one logical action slot.
 *
 * SECURITY MODEL:
 *   - The action string is checked against a fixed allowlist; unknown actions are
 *     ignored. No dynamic action derivation from extras.
 *   - The transfer id is the ONLY extra consumed. It must be a non-empty,
 *     UUID-like token of length <= 64. It is an opaque identifier, never a name,
 *     path, URI or command — nothing from the intent is ever used to locate a
 *     file or resolve a resource.
 *   - All other extras (including any caller-supplied "name", "path", "uri",
 *     "target", etc.) are ignored. No secrets, file contents, raw exception
 *     text, paths or URIs are logged. Logs contain only a fixed tag and a fixed
 *     generic message per rejection — no extra values are interpolated.
 *   - The receiver is stateless: after process recreation there are no live
 *     objects to consult, so the coordinator is the sole source of truth. The
 *     receiver never reconstructs state from intent extras; it re-reads the
 *     transfer's current state from the injected coordinator (which rebuilds
 *     from persisted records) and lets that coordinator reject actions that no
 *     longer apply (e.g. ACCEPT on an already-accepted or cancelled transfer).
 */

/** Actions a notification may emit. Kept private to the allowlist below. */
const val ACTION_ACCEPT = "io.wormhole.android.platform.notifications.action.ACCEPT"
const val ACTION_REJECT = "io.wormhole.android.platform.notifications.action.REJECT"
const val ACTION_CANCEL = "io.wormhole.android.platform.notifications.action.CANCEL"
const val ACTION_OPEN = "io.wormhole.android.platform.notifications.action.OPEN"

/** The single extra this receiver ever reads. */
const val EXTRA_TRANSFER_ID = "io.wormhole.android.platform.notifications.extra.TRANSFER_ID"

private const val TAG = "NotificationActionReceiver"
private const val MAX_TRANSFER_ID_LENGTH = 64

/**
 * Minimal local seam to the coordinator (CONTRACTS.md §2). Defined here so this
 * file has no compile-time dependency on another team's package: team A wires
 * the real TransferCoordinator in at composition time via
 * NotificationActionCoordinatorHolder.coordinator.
 *
 * [stateOf] resolves the authoritative current state for an id. It is the
 * process-recreation hook: the coordinator must return null when the transfer
 * is unknown and otherwise return a snapshot rebuilt from persisted history —
 * never data taken from the notification extras.
 */
interface NotificationActionCoordinator {
    fun stateOf(id: String): NotificationTransferState?
    fun acceptIncoming(id: String): Boolean
    fun rejectIncoming(id: String): Boolean
    fun cancel(id: String): Boolean
    fun open(id: String): Boolean
}

/**
 * Secret-free view of the state needed to decide whether an action still
 * applies. Mirrors the safe fields of TransferProgress (CONTRACTS.md §1); no
 * paths, URIs or secrets.
 */
data class NotificationTransferState(
    val isIncoming: Boolean,
    val status: NotificationTransferStatus,
    val canOpen: Boolean,
)

enum class NotificationTransferStatus {
    WAITING_FOR_ACCEPT,
    ACTIVE,
    COMPLETED,
    TERMINAL,
}

/** Process-wide injection point; null until team A's application installs it. */
object NotificationActionCoordinatorHolder {
    @Volatile
    var coordinator: NotificationActionCoordinator? = null
}

/**
 * BroadcastReceiver for notification actions ACCEPT / REJECT / CANCEL / OPEN.
 *
 * All intent data is treated as untrusted. Validation order: action allowlist
 * first, then transfer-id format, then (for state-dependent actions) a fresh
 * state read from the coordinator. Any failure is a silent, log-free-with-values
 * early return: the notification action is dropped rather than acted upon.
 */
class NotificationActionReceiver : BroadcastReceiver() {

    /**
     * Lazily resolves the coordinator. If no coordinator has been installed
     * (e.g. a direct broadcast from a test harness with no app object), the
     * action is dropped: fail closed, never invent state from extras.
     */
    private fun coordinator(): NotificationActionCoordinator? =
        NotificationActionCoordinatorHolder.coordinator

    override fun onReceive(context: Context?, intent: Intent?) {
        if (context == null || intent == null) return

        // 1) Allowlist the action string. Intent.getAction() is caller-controlled
        //    in principle; only exact allowlisted values proceed.
        val action = intent.action ?: return
        if (action !in ALLOWED_ACTIONS) {
            logRejected("unknown notification action")
            return
        }

        // 2) Validate the only accepted extra. EXTRA_TRANSFER_ID is an opaque
        //    token: non-empty, UUID-like, length <= 64. No trimming of untrusted
        //    data into a "valid-looking" value; no other extra is consulted.
        val rawId = intent.getStringExtra(EXTRA_TRANSFER_ID) ?: run {
            logRejected("missing transfer id")
            return
        }
        val transferId = normalizeTransferId(rawId) ?: run {
            logRejected("malformed transfer id")
            return
        }

        val coordinator = coordinator() ?: run {
            logRejected("coordinator unavailable")
            return
        }

        // 3) Suspend/IO-capable work uses goAsync so the broadcast is not
        //    killed when onReceive returns. The PendingResult is finished in
        //    a finally block on the IO dispatcher; no main-thread blocking.
        val pending = goAsync()
        dispatch(action, transferId, coordinator, pending)
    }

    /** Pure sync dispatch; suspend work is wrapped by goAsync + withContext. */
    private fun dispatch(
        action: String,
        transferId: String,
        coordinator: NotificationActionCoordinator,
        pending: PendingResult,
    ) {
        // Launch on IO via a small helper scope: BroadcastReceiver has no
        // lifecycle-aware scope, so we use a bounded dispatcher and always
        // call pending.finish() exactly once.
        ioScope.dispatch {
            try {
                withContext(Dispatchers.IO) {
                    handleAction(action, transferId, coordinator)
                }
            } finally {
                pending.finish()
            }
        }
    }

    /**
     * Resolves current state from the coordinator (the authoritative, rebuilt
     * source), then applies the action only if that state still permits it.
     * Nothing here is derived from intent extras beyond the validated id.
     */
    private fun handleAction(
        action: String,
        transferId: String,
        coordinator: NotificationActionCoordinator,
    ) {
        when (action) {
            ACTION_ACCEPT -> {
                val state = coordinator.stateOf(transferId) ?: return
                if (!state.isIncoming ||
                    state.status != NotificationTransferStatus.WAITING_FOR_ACCEPT
                ) return
                coordinator.acceptIncoming(transferId)
            }

            ACTION_REJECT -> {
                val state = coordinator.stateOf(transferId) ?: return
                if (!state.isIncoming ||
                    state.status != NotificationTransferStatus.WAITING_FOR_ACCEPT
                ) return
                coordinator.rejectIncoming(transferId)
            }

            ACTION_CANCEL -> {
                val state = coordinator.stateOf(transferId) ?: return
                if (state.status == NotificationTransferStatus.COMPLETED ||
                    state.status == NotificationTransferStatus.TERMINAL
                ) return
                coordinator.cancel(transferId)
            }

            ACTION_OPEN -> {
                val state = coordinator.stateOf(transferId) ?: return
                if (state.status != NotificationTransferStatus.COMPLETED ||
                    !state.canOpen
                ) return
                // Delegated: the receiver never resolves a path from an extra.
                coordinator.open(transferId)
            }

            else -> Unit // defensive: dispatch() already allowlisted
        }
    }

    /** Fixed-message logging only: no extra values, secrets, or paths. */
    private fun logRejected(reason: String) {
        // reason is always one of the internal fixed literals above; never
        // pass caller data here. Log.isLoggable keeps noise down in production.
        if (Log.isLoggable(TAG, Log.DEBUG)) {
            Log.d(TAG, "Ignored notification action: $reason")
        }
    }

    companion object {
        private val ALLOWED_ACTIONS = setOf(ACTION_ACCEPT, ACTION_REJECT, ACTION_CANCEL, ACTION_OPEN)

        /**
         * Transfer-id validation: non-empty, <= 64 chars, and UUID-like.
         * "UUID-like" = strict canonical UUID (36 chars, 8-4-4-4-12 hex with
         * hyphens) or a compact 32-hex form. Both are the only id shapes this
         * app generates (CONTRACTS §2 ids come from UUID.randomUUID()). A
         * length cap is enforced before any regex work to bound cost on
         * hostile inputs. The input is returned unchanged (no trimming): a
         * value with whitespace is malformed, not normalized.
         */
        private val UUID_LIKE = Regex(
            "[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-" +
                "[0-9a-fA-F]{4}-[0-9a-fA-F]{12}|[0-9a-fA-F]{32}",
        )

        fun normalizeTransferId(value: String): String? {
            if (value.isEmpty() || value.length > MAX_TRANSFER_ID_LENGTH) return null
            return if (UUID_LIKE.matches(value)) value else null
        }

        /** Small dispatcher used by goAsync; injectable for JVM tests. */
        private val ioScope = BroadcastDispatchScope(Dispatchers.IO)
    }
}

/** Minimal coroutine launcher so this file does not need an Android lifecycle scope. */
internal class BroadcastDispatchScope(private val dispatcher: CoroutineDispatcher) {
    fun dispatch(block: suspend () -> Unit) {
        CoroutineScope(dispatcher + SupervisorJob()).launch { block() }
    }
}
