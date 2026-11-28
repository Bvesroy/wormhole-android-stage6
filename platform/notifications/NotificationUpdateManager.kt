package io.wormhole.android.platform.notifications

// Expected sibling type (Team D, notification builder ownership). This class is
// intentionally referenced only through a narrow, JVM-fakeable interface below:
// the builder is the Android-side executor, this class is the pure decision maker.
import io.wormhole.android.platform.notifications.TransferNotificationBuilder

import io.wormhole.android.core.api.TransferDirection
import io.wormhole.android.core.api.TransferProgress
import io.wormhole.android.core.api.TransferStatus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap

/**
 * Kinds of notification that a transfer snapshot can require.
 *
 * This enum is deliberately free of Android types so the mapping is a pure,
 * JVM-testable function ([NotificationPolicy.kindFor]).
 */
enum class NotificationKind {
    /** Peer offered an incoming transfer: actions ACCEPT / REJECT. */
    INCOMING_OFFER,

    /** Ongoing transfer: actions CANCEL / OPEN, posted on `transfer_progress`. */
    ACTIVE_PROGRESS,

    /** Successful terminal outcome, posted on `transfer_alerts`. */
    COMPLETION,

    /** Unsuccessful terminal outcome, posted on `transfer_alerts`. */
    FAILURE,
}

/**
 * The four post operations plus cancellation the manager needs from the
 * Android notification layer (CONTRACTS §5).
 *
 * Implemented by [TransferNotificationBuilder] in production; faked on the JVM
 * in unit tests. Every argument is already constrained by `core.api` to be a
 * safe, secret-free display value — the manager never passes `detail`, raw
 * paths, URIs, tokens, or byte content to this sink.
 */
interface NotificationSink {
    fun postIncomingOffer(id: String, summary: String, senderLabel: String?)
    fun postProgress(snapshot: TransferProgress)
    fun postCompletion(snapshot: TransferProgress)
    fun postFailure(snapshot: TransferProgress)

    /** Removes the ongoing progress notification for this transfer id. */
    fun cancel(id: String)
}

/**
 * Local source seam. `core.api` already defines the immutable snapshot type, so
 * no local data class is needed: a source is anything that can supply a
 * [Flow] of [TransferProgress] snapshots. This keeps the manager independent
 * of the coordinator's concrete implementation and trivially fakeable.
 */
fun interface ProgressSource {
    fun snapshots(): Flow<TransferProgress>
}

/** Pure decision for one accepted snapshot. */
data class NotificationDecision(
    val kind: NotificationKind,
    val snapshot: TransferProgress,
)

/**
 * All policy decisions as pure functions. No Android imports, no clock reads,
 * no mutable state — fully unit-testable on the JVM.
 */
object NotificationPolicy {
    /** CONTRACTS §5: at most 5 progress updates per second. */
    const val MIN_INTERVAL_MS: Long = 200L

    /**
     * Percent complete for display/dedupe. Guards `bytesTotal <= 0` (never
     * divide by zero) and clamps to 0..100 even for malformed snapshots.
     */
    fun percentComplete(snapshot: TransferProgress): Int {
        val total = snapshot.bytesTotal
        if (total <= 0L) return 0
        val done = snapshot.bytesTransferred.coerceIn(0L, total)
        return ((done.toDouble() / total.toDouble()) * 100.0).toInt().coerceIn(0, 100)
    }

    /** Terminal states must never be throttled away. */
    fun isTerminal(status: TransferStatus): Boolean = when (status) {
        TransferStatus.COMPLETED,
        TransferStatus.FAILED,
        TransferStatus.CANCELLED,
        TransferStatus.INTERRUPTED,
        TransferStatus.BLOCKED_ENGINE_UNAVAILABLE,
        -> true

        TransferStatus.QUEUED,
        TransferStatus.CONNECTING,
        TransferStatus.NEGOTIATING,
        TransferStatus.WAITING_FOR_ACCEPT,
        TransferStatus.ACTIVE,
        -> false
    }

    /**
     * Maps a snapshot to exactly one notification kind (CONTRACTS §5):
     *  - incoming offer: receive side waiting for the peer's accept decision;
     *  - completion: successful terminal state;
     *  - failure: every unsuccessful terminal state, including the fail-closed
     *    ENGINE_UNAVAILABLE state (never mislabelled as success);
     *  - active progress: every non-terminal phase, including setup phases so
     *    the user sees that work was accepted.
     */
    fun kindFor(snapshot: TransferProgress): NotificationKind = when {
        snapshot.status == TransferStatus.WAITING_FOR_ACCEPT &&
            snapshot.direction == TransferDirection.RECEIVE -> NotificationKind.INCOMING_OFFER

        snapshot.status == TransferStatus.COMPLETED -> NotificationKind.COMPLETION

        isTerminal(snapshot.status) -> NotificationKind.FAILURE

        else -> NotificationKind.ACTIVE_PROGRESS
    }

    /**
     * A snapshot is material only when percentage, byte counters, status, or
     * failure category changed. Speed changes alone do not post a notification.
     */
    fun isMaterialChange(previous: TransferProgress?, next: TransferProgress): Boolean {
        if (previous == null) return true
        return percentComplete(previous) != percentComplete(next) ||
            previous.bytesTransferred != next.bytesTransferred ||
            previous.bytesTotal != next.bytesTotal ||
            previous.status != next.status ||
            previous.failure != next.failure
    }

    /** True when a non-terminal update falls inside the 200 ms throttle window. */
    fun isThrottled(
        nowMs: Long,
        lastPostedMs: Long?,
        minIntervalMs: Long = MIN_INTERVAL_MS,
    ): Boolean {
        if (lastPostedMs == null) return false
        val interval = minIntervalMs.coerceAtLeast(0L)
        return nowMs - lastPostedMs < interval
    }

    /**
     * The single pure gate used by [NotificationUpdateManager]. Returns `null`
     * when the snapshot must be dropped (duplicate or throttled).
     *
     * Guarantees:
     *  - identical progress signature -> dropped (deduplication);
     *  - non-terminal inside [minIntervalMs] of the last post -> dropped;
     *  - terminal states always pass the throttle (but still dedupe), so no
     *    completion/failure is ever swallowed by the rate limit;
     *  - the first snapshot for an id always passes.
     */
    fun decide(
        previous: TransferProgress?,
        previousPostedMs: Long?,
        next: TransferProgress,
        nowMs: Long,
        minIntervalMs: Long = MIN_INTERVAL_MS,
    ): NotificationDecision? {
        if (!isMaterialChange(previous, next)) return null
        if (!isTerminal(next.status) && isThrottled(nowMs, previousPostedMs, minIntervalMs)) {
            return null
        }
        return NotificationDecision(kindFor(next), next)
    }

    /**
     * Stable notification id for a transfer. Deterministic, non-cryptographic,
     * always positive, and derived only from the opaque id — never logged.
     */
    fun stableNotificationId(id: String): Int {
        val hashed = id.hashCode() and Int.MAX_VALUE
        return if (hashed == 0) 1 else hashed
    }
}

/** Last snapshot accepted for an id, with the wall-clock time it was posted. */
private data class PostedState(
    val snapshot: TransferProgress,
    val postedAtMs: Long,
)

/**
 * Subscribes to a [Flow] of transfer snapshots and drives Android notifications
 * through a [NotificationSink].
 *
 * Responsibilities (CONTRACTS §5):
 *  - subscribe/unsubscribe without owning transport (no sockets, no Context);
 *  - deduplicate and throttle progress at <= 5 Hz via [NotificationPolicy];
 *  - map status to the correct notification kind via [NotificationPolicy.kindFor],
 *    delegating all actual posting/cancelling to [TransferNotificationBuilder]
 *    through [NotificationSink];
 *  - cancel the ongoing progress notification for every terminal state.
 *
 * No logging exists in this class: ids, names, diagnostics and failure details
 * are never written to logs (no secrets in logs). Any diagnostics needed by
 * tests should assert on the injected fake sink, not on log output.
 *
 * Thread-safety: state is keyed by transfer id in a [ConcurrentHashMap] and
 * each flow is collected sequentially by its launching coroutine. Multiple
 * sources may feed distinct ids concurrently; the same id should have one
 * owner source (the coordinator).
 */
class NotificationUpdateManager(
    private val sink: NotificationSink,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
    private val minIntervalMs: Long = NotificationPolicy.MIN_INTERVAL_MS,
) {
    private val posted = ConcurrentHashMap<String, PostedState>()

    /**
     * Convenience binding for the production builder. The builder is expected
     * to implement [NotificationSink]; if its final shape differs, the
     * composition root supplies an adapter implementing that interface instead
     * — no decision logic in this file changes.
     */
    fun bind(builder: TransferNotificationBuilder): NotificationUpdateManager {
        // Route through Any so this compiles regardless of whether the builder
        // is final; fail loudly (at composition time, not during a transfer)
        // when it does not honor the sink contract.
        val adapter = (builder as Any) as? NotificationSink
            ?: throw IllegalArgumentException(
                "TransferNotificationBuilder must implement NotificationSink"
            )
        return NotificationUpdateManager(
            sink = adapter,
            clockMs = clockMs,
            minIntervalMs = minIntervalMs,
        )
    }

    /** Launches collection of [source] in [scope]; the returned Job can cancel it. */
    fun observe(source: ProgressSource, scope: CoroutineScope): Job =
        observe(source.snapshots(), scope)

    /** Launches collection of a raw snapshot [Flow] in [scope]. */
    fun observe(source: Flow<TransferProgress>, scope: CoroutineScope): Job = scope.launch {
        source.collect { snapshot -> onSnapshot(snapshot) }
    }

    /**
     * Applies the pure decision and performs the resulting side effect. This is
     * the only method that touches [sink]; it is safe to call from a fake clock
     * in JVM tests by injecting [clockMs].
     */
    fun onSnapshot(snapshot: TransferProgress) {
        val nowMs = clockMs()
        val previousState = posted[snapshot.id]
        val decision = NotificationPolicy.decide(
            previous = previousState?.snapshot,
            previousPostedMs = previousState?.postedAtMs,
            next = snapshot,
            nowMs = nowMs,
            minIntervalMs = minIntervalMs,
        ) ?: return

        posted[snapshot.id] = PostedState(snapshot, nowMs)

        when (decision.kind) {
            NotificationKind.INCOMING_OFFER -> sink.postIncomingOffer(
                snapshot.id,
                snapshot.displayName,
                snapshot.destinationLabel,
            )

            NotificationKind.ACTIVE_PROGRESS -> sink.postProgress(snapshot)

            NotificationKind.COMPLETION -> {
                sink.postCompletion(snapshot)
                sink.cancel(snapshot.id)
            }

            NotificationKind.FAILURE -> {
                sink.postFailure(snapshot)
                sink.cancel(snapshot.id)
            }
        }
    }

    /** Drops all remembered snapshots, e.g. when the foreground service stops. */
    fun reset() {
        posted.clear()
    }
}
