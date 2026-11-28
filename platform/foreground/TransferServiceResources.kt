package io.wormhole.android.platform.foreground

import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Terminal outcomes of a transfer owned by the foreground service.
 *
 * Every one of these MUST release the wake lock (if one was acquired) and
 * remove the transfer's job from the registry. Non-terminal states
 * (QUEUED/CONNECTING/NEGOTIATING/WAITING_FOR_ACCEPT/ACTIVE) must never call
 * [TransferServiceResources.onTerminal].
 *
 * INTERRUPTED is reported for every transfer still live when the service or
 * process dies: a socket, stream, or crypto session cannot survive process
 * death, so no "resume in place" claim is made.
 */
enum class ServiceTransferTerminal {
    COMPLETED,
    FAILED,
    CANCELLED,
    INTERRUPTED,
    BLOCKED_ENGINE_UNAVAILABLE,
}

/**
 * Minimal injectable wake-lock handle. The Android implementation wraps
 * `PowerManager.WakeLock` (`acquire(timeout)` / `release()` / `isHeld`) from the
 * notification/service layer; this interface keeps the resource owner
 * JVM-unit-testable and prevents accidental acquisition from this class.
 *
 * Ownership rule: [acquire] is called ONLY by [TransferServiceResources.acquireWakeLock]
 * in response to an explicit caller decision. [release] is called on every
 * terminal state and on [TransferServiceResources.close].
 */
interface WakeLockHandle {
    fun acquire(timeoutMs: Long)
    fun release()
    fun isHeld(): Boolean
}

/**
 * Counts only. Deliberately contains no transfer ids, names, paths, URIs,
 * tokens, or any other secret-bearing value, so it is safe to log or expose
 * in a diagnostics dump.
 */
data class ResourceSnapshot(
    val activeTransferCount: Int,
    val wakeLockHeld: Boolean,
    val closed: Boolean,
) {
    init {
        require(activeTransferCount >= 0) { "activeTransferCount must be non-negative" }
    }
}

/**
 * Owns the per-Service coroutine scope, the registry of in-flight transfer
 * jobs, and an optional wake lock. One instance lives exactly as long as one
 * Service instance; it is never held by an Activity or a ViewModel.
 *
 * Concurrency contract:
 *  - All operations are safe from any thread and idempotent where stated.
 *  - A SupervisorJob keeps one failed transfer from cancelling its siblings.
 *  - register() refuses to register a second job under a live id; the caller
 *    must cancel/terminalize the old one first. This prevents duplicate jobs
 *    across service recreation or configuration changes.
 *  - close() is idempotent and is the single place that cancels the scope.
 */
class TransferServiceResources(
    private val wakeLock: WakeLockHandle? = null,
    private val wakeLockTimeoutMs: Long = DEFAULT_WAKE_LOCK_TIMEOUT_MS,
    private val onUnexpectedJobFailure: ((Throwable) -> Unit)? = null,
) {
    companion object {
        const val DEFAULT_WAKE_LOCK_TIMEOUT_MS: Long = 10 * 60 * 1000L // 10 min safety cap
    }

    private val supervisor = SupervisorJob()
    private val exceptionHandler = CoroutineExceptionHandler { _, throwable ->
        // A child failed without the service observing a terminal state.
        // Surface it for diagnostics and release the wake lock; the sibling
        // transfer jobs are unaffected because the parent is a SupervisorJob.
        onUnexpectedJobFailure?.invoke(throwable)
        releaseWakeLock()
    }
    val scope: CoroutineScope = CoroutineScope(supervisor + exceptionHandler)

    private val jobs = ConcurrentHashMap<String, Job>()
    private val closed = AtomicBoolean(false)
    private val wakeLockExplicitlyAcquired = AtomicBoolean(false)

    /** True after close(); used by callers to avoid launching new work. */
    fun isClosed(): Boolean = closed.get()

    /**
     * Registers [job] under [id]. Returns false if the service is closed or a
     * live job already exists for that id. Callers must treat false as
     * "do not start this transfer" (avoids duplicate jobs).
     */
    fun register(id: String, job: Job): Boolean {
        if (closed.get()) {
            job.cancel()
            return false
        }
        val previous = jobs.putIfAbsent(id, job)
        if (previous != null) {
            if (previous.isActive) {
                job.cancel()
                return false
            }
            // Stale completed job: replace it without disturbing live work.
            jobs[id] = job
        }
        if (closed.get()) {
            jobs.remove(id, job)
            job.cancel()
            return false
        }
        return true
    }

    /** Cancels only the job for [id]. Returns true if a job was removed. */
    fun cancel(id: String): Boolean {
        val job = jobs.remove(id) ?: return false
        job.cancel()
        return true
    }

    /** Cancels every registered transfer job but leaves the scope usable. */
    fun cancelAll() {
        val snapshot = jobs.keys.toList()
        snapshot.forEach { cancel(it) }
    }

    /**
     * Acquires the wake lock ONLY when called explicitly. Repeated calls are
     * no-ops. Returns true if the lock is held afterwards.
     */
    fun acquireWakeLock(): Boolean {
        val lock = wakeLock ?: return false
        if (closed.get()) return false
        if (wakeLockExplicitlyAcquired.compareAndSet(false, true)) {
            lock.acquire(wakeLockTimeoutMs)
        }
        return lock.isHeld()
    }

    /**
     * Must be called for every terminal outcome (COMPLETED, FAILED,
     * CANCELLED, INTERRUPTED, BLOCKED_ENGINE_UNAVAILABLE). Removes and cancels
     * the job if still running and releases the wake lock.
     */
    fun onTerminal(id: String, outcome: ServiceTransferTerminal) {
        cancel(id)
        // Regardless of whether a job was registered, a terminal event
        // guarantees wake-lock release. This covers the case where the job
        // was already removed but the lock is still held.
        releaseWakeLock()
    }

    /**
     * Idempotent teardown for Service.onDestroy(). Cancels all transfer jobs
     * and the scope, and releases the wake lock. After close(), register()
     * and acquireWakeLock() are no-ops.
     */
    fun close() {
        if (!closed.compareAndSet(false, true)) return
        cancelAll()
        scope.cancel()
        releaseWakeLock()
    }

    /** Safe-to-log count-only snapshot; never includes ids or payloads. */
    fun snapshot(): ResourceSnapshot = ResourceSnapshot(
        activeTransferCount = jobs.size,
        wakeLockHeld = wakeLock?.isHeld() ?: false,
        closed = closed.get(),
    )

    private fun releaseWakeLock() {
        val lock = wakeLock ?: return
        if (wakeLockExplicitlyAcquired.getAndSet(false)) {
            lock.release()
        }
    }
}
