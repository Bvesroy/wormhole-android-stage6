package wormhole.core.transfer.progress

import wormhole.core.transfer.api.FileProgress
import wormhole.core.transfer.api.TransferError
import wormhole.core.transfer.api.TransferProgress
import wormhole.core.transfer.api.TransferState

/**
 * Thread-safe progress accumulator. All byte accounting derives from bytes
 * actually accepted by the destination sink (never from bytes read).
 * Throughput is exponentially smoothed and ETA is withheld until enough
 * samples exist, avoiding unstable early estimates.
 */
class ProgressTracker(
    private val totalBytes: Long,
    private val files: List<Pair<String, Long>>,
    private val smoothing: Double = 0.2,
    private val minSamplesForEta: Int = 5,
) {
    private val lock = Any()
    private var state: TransferState = TransferState.CREATED
    private var transferred: Long = 0L
    private var startedAt: Long? = null
    private var completedAt: Long? = null
    private var lastSampleAt: Long = 0L
    private var lastSampleBytes: Long = 0L
    private var smoothedRate: Double = 0.0
    private var samples: Int = 0
    private var error: TransferError? = null
    private val perFile = LinkedHashMap<String, Long>().apply { files.forEach { this[it.first] = 0L } }
    private val fileStates = LinkedHashMap<String, TransferState>().apply { files.forEach { this[it.first] = TransferState.CREATED } }

    fun start() = synchronized(lock) {
        startedAt = System.currentTimeMillis()
        lastSampleAt = startedAt!!
        state = TransferState.CONNECTING
    }

    fun transition(next: TransferState, reason: String? = null) = synchronized(lock) {
        require(legal(state, next)) { "invalid transition $state -> $next${reason?.let { " ($it)" } ?: ""}" }
        state = next
        if (next == TransferState.COMPLETED || next == TransferState.FAILED ||
            next == TransferState.CANCELLED || next == TransferState.VERIFICATION_FAILED ||
            next == TransferState.INTERRUPTED || next == TransferState.REJECTED) {
            completedAt = System.currentTimeMillis()
        }
    }

    fun fileStarted(name: String) = synchronized(lock) { fileStates[name] = TransferState.TRANSFERRING }

    fun fileCompleted(name: String) = synchronized(lock) { fileStates[name] = TransferState.COMPLETED }

    fun fileFailed(name: String, err: TransferError) = synchronized(lock) {
        fileStates[name] = TransferState.FAILED
        perFile[name]?.let { error = err }
    }

    fun recordBytes(name: String, bytes: Long) = synchronized(lock) {
        require(bytes >= 0) { "negative byte delta" }
        val capped = minOf(bytes, maxOf(0L, (files.firstOrNull { it.first == name }?.second ?: Long.MAX_VALUE) - (perFile[name] ?: 0L)))
        perFile[name] = (perFile[name] ?: 0L) + capped
        transferred += capped
        val now = System.currentTimeMillis()
        val elapsed = now - lastSampleAt
        if (elapsed >= 200L) {
            val rate = (transferred - lastSampleBytes) * 1000.0 / elapsed
            smoothedRate = if (smoothedRate == 0.0) rate else smoothing * rate + (1 - smoothing) * smoothedRate
            lastSampleAt = now
            lastSampleBytes = transferred
            samples++
        }
    }

    fun fail(err: TransferError, finalState: TransferState = TransferState.FAILED) = synchronized(lock) {
        error = err
        if (legal(state, finalState)) state = finalState
        completedAt = System.currentTimeMillis()
    }

    fun snapshot(): TransferProgress = synchronized(lock) {
        val eta = if (samples >= minSamplesForEta && smoothedRate > 1.0 && transferred < totalBytes) {
            ((totalBytes - transferred) / smoothedRate * 1000).toLong()
        } else null
        TransferProgress(
            state = state,
            bytesTransferred = transferred,
            bytesTotal = totalBytes,
            perFile = perFile.map { (name, done) ->
                FileProgress(name, done, files.first { it.first == name }.second, fileStates[name] ?: TransferState.CREATED)
            },
            bytesPerSecond = smoothedRate,
            etaMillis = eta,
            startedAtMillis = startedAt,
            completedAtMillis = completedAt,
            currentError = error,
        )
    }

    private fun legal(from: TransferState, to: TransferState): Boolean = when (from) {
        to -> true
        TransferState.CREATED -> to in setOf(TransferState.OFFERING, TransferState.CONNECTING, TransferState.CANCELLED, TransferState.FAILED, TransferState.INTERRUPTED)
        TransferState.OFFERING -> to in setOf(TransferState.WAITING_FOR_ACCEPTANCE, TransferState.CANCELLED, TransferState.FAILED, TransferState.REJECTED)
        TransferState.WAITING_FOR_ACCEPTANCE -> to in setOf(TransferState.ACCEPTED, TransferState.REJECTED, TransferState.CANCELLED, TransferState.FAILED, TransferState.INTERRUPTED)
        TransferState.ACCEPTED, TransferState.CONNECTING -> to in setOf(TransferState.TRANSFERRING, TransferState.CANCELLED, TransferState.FAILED, TransferState.INTERRUPTED)
        TransferState.TRANSFERRING -> to in setOf(TransferState.VERIFYING, TransferState.COMPLETED, TransferState.CANCELLED, TransferState.FAILED, TransferState.INTERRUPTED, TransferState.VERIFICATION_FAILED)
        TransferState.VERIFYING -> to in setOf(TransferState.COMPLETED, TransferState.VERIFICATION_FAILED, TransferState.FAILED, TransferState.CANCELLED)
        else -> false
    }
}
