@file:Suppress("unused")

package io.wormhole.android.platform.foreground

import io.wormhole.android.platform.engine.EngineDestination
import io.wormhole.android.platform.engine.EngineRunner
import io.wormhole.android.platform.engine.EngineSource
import io.wormhole.android.platform.engine.PreparedReceive
import io.wormhole.android.platform.engine.PreparedSend
import io.wormhole.android.platform.engine.RemoteOffer
import io.wormhole.android.platform.engine.UnavailableEngineRunner
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout

/** Upper bound for waiting on an explicit accept/reject decision in production. */
const val OFFER_GATE_TIMEOUT_MS = 300_000L

/*
 * Ownership: Stage 6 agent B4, rewired by the Stage 7 integration lead for the real
 * Stage 4/5 engine.
 *
 * The coordinator is the single source of truth for transfer state. It drives a real
 * Magic Wormhole session through [EngineRunner] (verified Kotlin↔Python engine in
 * `engine/`), mapping protocol steps onto the frozen observable model:
 *
 *   SEND:    createSend -> allocate code (CodeReady) -> begin -> offer -> ANSWER -> stream
 *   RECEIVE: createReceive(code) -> begin -> join -> offer received -> accept -> stream
 *
 * Honesty rules preserved from Stage 6:
 *  - No fabricated bytes, speed, ETA, code, or success. Progress values come only
 *    from the engine callback.
 *  - When no engine is wired (`engine.available == false`), begin() publishes
 *    BLOCKED_ENGINE_UNAVAILABLE exactly as before; no simulated success.
 *  - All display strings are secret-free: the wormhole code is the ONLY secret that
 *    may be surfaced, because the user must read it aloud; it is never logged.
 */

// ---------------------------------------------------------------------------
// Frozen contract model (local mirror of ANDROID/CONTRACTS.md §1-2)
// ---------------------------------------------------------------------------

enum class TransferDirection { SEND, RECEIVE }

enum class TransferStatus {
    QUEUED,
    CONNECTING,
    NEGOTIATING,
    WAITING_FOR_ACCEPT,
    ACTIVE,
    COMPLETED,
    FAILED,
    CANCELLED,
    INTERRUPTED,
    BLOCKED_ENGINE_UNAVAILABLE,
}

enum class FailureCategory {
    NONE,
    NETWORK,
    STORAGE,
    PERMISSION,
    PROTOCOL,
    PEER_REJECTED,
    INSUFFICIENT_SPACE,
    URI_REVOKED,
    ENGINE_UNAVAILABLE,
    INTERNAL,
}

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
    /**
     * Sender-side wormhole code while waiting for the peer, else null.
     * Display-only: the user must be able to read it. Never log this value.
     */
    val code: String? = null,
)

enum class AppState { IDLE, CONNECTING, AWAITING_ACCEPT, TRANSFERRING, RECOVERING, DEGRADED }

sealed interface PlatformEvent {
    data class Progress(val snapshot: TransferProgress) : PlatformEvent
    data class IncomingOffer(val id: String, val summary: String, val senderLabel: String?) : PlatformEvent
    data class StateChanged(val state: AppState) : PlatformEvent
    data class Error(val category: FailureCategory, val message: String) : PlatformEvent
    /** Sender-side: the allocated wormhole code is ready to show. Never logged. */
    data class CodeReady(val id: String, val code: String) : PlatformEvent
}

/** Request to create an outgoing transfer. Carries safe display data and opaque item refs only. */
data class SendRequest(
    val displayName: String,
    val destinationLabel: String? = null,
    val bytesTotal: Long = 0L,
    /** Opaque content references (content:// URI strings) resolved by the wired adapter. */
    val items: List<String> = emptyList(),
)

/** Request to create an incoming transfer. [code] is the peer's wormhole code. */
data class ReceiveRequest(
    val displayName: String = "Incoming transfer",
    val destinationLabel: String? = null,
    val senderLabel: String? = null,
    val summary: String = "Incoming transfer offer",
    val code: String? = null,
)

/** Opaque history query; canonical field shape is owned by Team G (persistence). */
data class HistoryQuery(
    val direction: TransferDirection? = null,
    val status: TransferStatus? = null,
    val limit: Int = 100,
)

/** History row (CONTRACTS §7). No secrets, no plaintext, no file contents. */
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
    val transport: String?,
    val destinationLabel: String?,
    val verification: String?,
)

interface TransferCoordinator {
    val transfers: StateFlow<List<TransferProgress>>
    val events: Flow<PlatformEvent>
    fun createSend(params: SendRequest): String
    fun createReceive(params: ReceiveRequest): String
    fun acceptIncoming(id: String): Boolean
    fun rejectIncoming(id: String): Boolean
    fun cancel(id: String): Boolean
    fun begin(id: String): Boolean
    fun history(query: HistoryQuery): Flow<List<TransferRecord>>
    fun deleteHistory(id: String): Boolean
}

// ---------------------------------------------------------------------------
// Declared collaborators (fakeable on JVM)
// ---------------------------------------------------------------------------

/** Persistence seam for transfer metadata and history. */
interface TransferMetadataRepository {
    fun save(record: TransferRecord)
    fun updateStatus(id: String, status: TransferStatus, failure: FailureCategory)
    fun history(query: HistoryQuery): Flow<List<TransferRecord>>
    fun delete(id: String): Boolean

    object NoOp : TransferMetadataRepository {
        override fun save(record: TransferRecord) = Unit
        override fun updateStatus(id: String, status: TransferStatus, failure: FailureCategory) = Unit
        override fun history(query: HistoryQuery): Flow<List<TransferRecord>> = flowOf(emptyList())
        override fun delete(id: String): Boolean = false
    }
}

/** Typed signal that the Stage 4/5 engine is unavailable. */
class EngineUnavailableException(message: String = "Stage 4/5 transfer engine is not implemented") :
    IllegalStateException(message)

/**
 * Resolves opaque item references (content:// URIs) into engine sources.
 * Supplied by the platform wiring; returns an empty list when it cannot resolve.
 */
fun interface SourceResolver {
    fun resolve(itemRefs: List<String>): List<EngineSource>
}

/** Supplies the receive destination (SAF tree or app-private folder) for one transfer. */
fun interface DestinationProvider {
    fun destinationFor(id: String, destinationLabel: String?): EngineDestination?
}

// ---------------------------------------------------------------------------
// Implementation
// ---------------------------------------------------------------------------

class TransferCoordinatorImpl(
    private val repository: TransferMetadataRepository = TransferMetadataRepository.NoOp,
    private val startService: (id: String) -> Boolean = { false },
    private val engine: EngineRunner = UnavailableEngineRunner,
    private val sourceResolver: SourceResolver = SourceResolver { emptyList() },
    private val destinationProvider: DestinationProvider = DestinationProvider { _, _ -> null },
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
    private val dispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val nowMillis: () -> Long = { System.currentTimeMillis() },
    /** Bound the offer accept/reject wait; null keeps deterministic tests unbounded. */
    private val offerGateTimeoutMs: Long? = null,
) : TransferCoordinator {

    private val _transfers = MutableStateFlow<List<TransferProgress>>(emptyList())
    override val transfers: StateFlow<List<TransferProgress>> = _transfers.asStateFlow()

    private val _events = MutableSharedFlow<PlatformEvent>(extraBufferCapacity = 64)
    override val events: Flow<PlatformEvent> = _events.asSharedFlow()

    /** Per-id state map — the isolation boundary between unrelated transfers. */
    private val states = linkedMapOf<String, TransferProgress>()
    private val lock = Any()

    private val jobs = ConcurrentHashMap<String, Job>()
    private val gate = ConcurrentHashMap<String, CompletableDeferred<Boolean>>()
    private val preparedSends = ConcurrentHashMap<String, CompletableDeferred<PreparedSend>>()
    private val preparedReceives = ConcurrentHashMap<String, CompletableDeferred<PreparedReceive>>()
    private val pendingItems = ConcurrentHashMap<String, List<String>>()
    private val pendingCodes = ConcurrentHashMap<String, String>()
    private val startedAt = ConcurrentHashMap<String, Long>()
    private val lastSample = ConcurrentHashMap<String, Pair<Long, Long>>()

    override fun createSend(params: SendRequest): String {
        val id = create(
            direction = TransferDirection.SEND,
            displayName = params.displayName,
            destinationLabel = params.destinationLabel,
            bytesTotal = params.bytesTotal,
            extra = null,
        )
        pendingItems[id] = params.items
        if (engine.available && params.items.isNotEmpty()) {
            val prepared = CompletableDeferred<PreparedSend>()
            preparedSends[id] = prepared
            jobs["prepare:$id"] = scope.launch(dispatcher) {
                try {
                    update(id, TransferStatus.CONNECTING, FailureCategory.NONE, "Allocating code")
                    val handle = engine.prepareSend(id) { code ->
                        updateCode(id, code)
                        emit(PlatformEvent.CodeReady(id, code))
                        update(id, TransferStatus.WAITING_FOR_ACCEPT, FailureCategory.NONE, "Waiting for the peer")
                        emit(PlatformEvent.StateChanged(AppState.AWAITING_ACCEPT))
                    }
                    prepared.complete(handle)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    prepared.completeExceptionally(e)
                    failFromThrowable(id, e)
                }
            }
        }
        return id
    }

    override fun createReceive(params: ReceiveRequest): String {
        val id = create(
            direction = TransferDirection.RECEIVE,
            displayName = params.displayName,
            destinationLabel = params.destinationLabel,
            bytesTotal = 0L,
            extra = params,
        )
        params.code?.let { pendingCodes[id] = it }
        return id
    }

    private fun create(
        direction: TransferDirection,
        displayName: String,
        destinationLabel: String?,
        bytesTotal: Long,
        extra: ReceiveRequest?,
    ): String {
        val id = UUID.randomUUID().toString()
        val snapshot = TransferProgress(
            id = id,
            direction = direction,
            displayName = safeDisplay(displayName),
            status = if (direction == TransferDirection.RECEIVE) {
                TransferStatus.WAITING_FOR_ACCEPT
            } else {
                TransferStatus.QUEUED
            },
            bytesTransferred = 0L,
            bytesTotal = bytesTotal.coerceAtLeast(0L),
            speedBps = 0.0,
            failure = FailureCategory.NONE,
            detail = null,
            destinationLabel = destinationLabel?.let(::safeLabel),
            verification = null,
        )

        runCatching {
            synchronized(lock) {
                if (states.containsKey(id)) return@synchronized
                states[id] = snapshot
                publishLocked(snapshot)
            }
            repository.save(
                TransferRecord(
                    id = id,
                    direction = direction,
                    displayName = snapshot.displayName,
                    itemCount = 1,
                    bytesTotal = snapshot.bytesTotal,
                    startedAt = nowMillis(),
                    completedAt = null,
                    status = snapshot.status,
                    failureCategory = FailureCategory.NONE,
                    transport = null,
                    destinationLabel = snapshot.destinationLabel,
                    verification = null,
                ),
            )
        }.onFailure { error ->
            emitError(FailureCategory.INTERNAL, "Could not persist transfer metadata", id, error)
        }

        // No IncomingOffer here: a real offer is only emitted after the peer's
        // offer arrives (beginReceive -> awaitOffer). Emitting at creation showed
        // a phantom offer before any peer was connected.
        return id
    }

    override fun begin(id: String): Boolean {
        val current = snapshot(id) ?: return false
        runCatching { startService(id) }

        if (!engine.available) {
            // Honest fail-closed path preserved for builds without the engine.
            update(id, TransferStatus.BLOCKED_ENGINE_UNAVAILABLE, FailureCategory.ENGINE_UNAVAILABLE,
                "Transfer engine unavailable in this build")
            emitError(FailureCategory.ENGINE_UNAVAILABLE, "Transfer engine unavailable in this build", id)
            emit(PlatformEvent.StateChanged(AppState.DEGRADED))
            return false
        }

        return when (current.direction) {
            TransferDirection.SEND -> beginSend(id)
            TransferDirection.RECEIVE -> beginReceive(id)
        }
    }

    private fun beginSend(id: String): Boolean {
        if (jobs.containsKey("send:$id")) return false
        startedAt[id] = nowMillis()
        jobs["send:$id"] = scope.launch(dispatcher) {
            try {
                val prepared = preparedSends[id]?.await()
                    ?: throw EngineUnavailableException("send session was not prepared")
                val items = sourceResolver.resolve(pendingItems[id].orEmpty())
                if (items.isEmpty()) {
                    update(id, TransferStatus.FAILED, FailureCategory.STORAGE,
                        "Selected files are no longer available")
                    return@launch
                }
                val total = items.sumOf { it.size.coerceAtLeast(0L) }
                update(id, TransferStatus.WAITING_FOR_ACCEPT, FailureCategory.NONE, "Waiting for the peer")
                updateBytes(id, 0L, total)
                emit(PlatformEvent.StateChanged(AppState.AWAITING_ACCEPT))
                engine.send(prepared, items) { sent, all ->
                    onEngineProgress(id, sent, all)
                }
                update(id, TransferStatus.COMPLETED, FailureCategory.NONE, null, verification = "verified")
                emit(PlatformEvent.StateChanged(AppState.IDLE))
            } catch (e: CancellationException) {
                // A user-initiated cancel is already reflected as CANCELLED.
                // Any other cancellation must not leave the UI stuck at a
                // non-terminal state with no error event.
                if (snapshot(id)?.status != TransferStatus.CANCELLED) failFromThrowable(id, e)
            } catch (e: Throwable) {
                failFromThrowable(id, e)
            } finally {
                runCatching { engine.cancel(id) }
                jobs.remove("send:$id")
            }
        }
        return true
    }

    private fun beginReceive(id: String): Boolean {
        if (jobs.containsKey("receive:$id")) return false
        val code = pendingCodes[id]
        if (code.isNullOrBlank()) {
            update(id, TransferStatus.FAILED, FailureCategory.PROTOCOL, "No wormhole code was provided")
            return false
        }
        startedAt[id] = nowMillis()
        jobs["receive:$id"] = scope.launch(dispatcher) {
            try {
                update(id, TransferStatus.CONNECTING, FailureCategory.NONE, "Connecting")
                val prepared = engine.prepareReceive(id, code)
                update(id, TransferStatus.NEGOTIATING, FailureCategory.NONE, "Exchanging offer")
                val offer = engine.awaitOffer(prepared)
                updateOffer(id, offer)
                update(id, TransferStatus.WAITING_FOR_ACCEPT, FailureCategory.NONE,
                    "Incoming offer — review and accept")
                emit(PlatformEvent.IncomingOffer(id, offer.summary, null))
                emit(PlatformEvent.StateChanged(AppState.AWAITING_ACCEPT))

                val accepted = awaitGate(id)
                if (!accepted) {
                    runCatching { engine.reject(prepared) }
                    update(id, TransferStatus.CANCELLED, FailureCategory.PEER_REJECTED, "Offer rejected")
                    return@launch
                }
                val destination = destinationProvider.destinationFor(id, snapshot(id)?.destinationLabel)
                    ?: run {
                        update(id, TransferStatus.FAILED, FailureCategory.STORAGE,
                            "No destination is available for this transfer")
                        return@launch
                    }
                // Publish where bytes actually go, so the receive card can say
                // "Saved to “Wormhole”" instead of echoing the "Ask every time"
                // policy label it was created with.
                destination.displayLabel?.let { updateDestinationLabel(id, it) }
                update(id, TransferStatus.ACTIVE, FailureCategory.NONE, null)
                emit(PlatformEvent.StateChanged(AppState.TRANSFERRING))
                engine.acceptAndReceive(prepared, destination) { received, total ->
                    onEngineProgress(id, received, total)
                }
                update(id, TransferStatus.COMPLETED, FailureCategory.NONE, null, verification = "verified")
                emit(PlatformEvent.StateChanged(AppState.IDLE))
            } catch (e: CancellationException) {
                // A user-initiated cancel is already reflected as CANCELLED.
                // Any other cancellation must not leave the UI stuck at a
                // non-terminal state with no error event.
                if (snapshot(id)?.status != TransferStatus.CANCELLED) failFromThrowable(id, e)
            } catch (e: Throwable) {
                failFromThrowable(id, e)
            } finally {
                runCatching { engine.cancel(id) }
                jobs.remove("receive:$id")
            }
        }
        return true
    }

    private suspend fun awaitGate(id: String): Boolean {
        val deferred = gate.getOrPut(id) { CompletableDeferred() }
        // An offer that is never accepted/rejected must not leave the job
        // suspended forever at WAITING_FOR_ACCEPT. The timeout is optional so
        // deterministic virtual-time tests can keep an unbounded gate.
        val timeoutMs = offerGateTimeoutMs
        return if (timeoutMs == null) {
            deferred.await()
        } else {
            withTimeout(timeoutMs) { deferred.await() }
        }
    }

    override fun acceptIncoming(id: String): Boolean {
        val current = snapshot(id) ?: return false
        if (current.direction != TransferDirection.RECEIVE) return false
        if (current.status != TransferStatus.WAITING_FOR_ACCEPT) return false
        update(id, TransferStatus.QUEUED, FailureCategory.NONE, "Offer accepted")
        gate.getOrPut(id) { CompletableDeferred() }.complete(true)
        return true
    }

    override fun rejectIncoming(id: String): Boolean {
        val current = snapshot(id) ?: return false
        if (current.direction != TransferDirection.RECEIVE) return false
        if (current.isTerminal()) return false
        // Publish the terminal state BEFORE completing the gate/cancelling work,
        // so a cancellation racing through the catch block sees CANCELLED and
        // does not emit a spurious FAILED + Error.
        val updated = update(id, TransferStatus.CANCELLED, FailureCategory.PEER_REJECTED, "Offer rejected")
        gate.getOrPut(id) { CompletableDeferred() }.complete(false)
        return updated
    }

    override fun cancel(id: String): Boolean {
        if (snapshot(id) == null) return false
        // Same ordering rule as rejectIncoming: status first, then cancellation.
        val updated = update(id, TransferStatus.CANCELLED, FailureCategory.NONE, "Cancelled by user")
        gate[id]?.complete(false)
        runCatching { engine.cancel(id) }
        jobs["send:$id"]?.cancel()
        jobs["receive:$id"]?.cancel()
        jobs["prepare:$id"]?.cancel()
        return updated
    }

    override fun history(query: HistoryQuery): Flow<List<TransferRecord>> =
        runCatching { repository.history(query) }
            .getOrElse { flowOf(emptyList()) }

    override fun deleteHistory(id: String): Boolean = runCatching {
        repository.delete(id)
        repository.updateStatus(id, TransferStatus.CANCELLED, FailureCategory.NONE)
        true
    }.getOrDefault(false)

    // -----------------------------------------------------------------------
    // Internal helpers — all per-id and runCatching-isolated
    // -----------------------------------------------------------------------

    private fun snapshot(id: String): TransferProgress? = synchronized(lock) { states[id] }

    private fun update(
        id: String,
        status: TransferStatus,
        failure: FailureCategory,
        detail: String?,
        verification: String? = null,
    ): Boolean {
        var changed = false
        runCatching {
            synchronized(lock) {
                val previous = states[id] ?: return@synchronized
                if (previous.status == status && previous.failure == failure && detail == previous.detail) {
                    if (verification == null) return@synchronized
                }
                val next = previous.copy(
                    status = status,
                    failure = failure,
                    detail = detail?.let(::safeDisplay),
                    verification = verification ?: previous.verification,
                )
                states[id] = next
                publishLocked(next)
                changed = true
            }
            repository.updateStatus(id, status, failure)
            synchronized(lock) { states[id] }?.let { emit(PlatformEvent.Progress(it)) }
        }.onFailure { error ->
            emitError(FailureCategory.INTERNAL, "State update failed for transfer", id, error)
        }
        return changed
    }

    private fun updateCode(id: String, code: String) {
        synchronized(lock) {
            val previous = states[id] ?: return@synchronized
            val next = previous.copy(code = code)
            states[id] = next
            publishLocked(next)
        }
    }

    /** Publishes the real destination folder label (opaque, never a path). */
    private fun updateDestinationLabel(id: String, label: String) {
        if (label.isBlank()) return
        synchronized(lock) {
            val previous = states[id] ?: return@synchronized
            val next = previous.copy(destinationLabel = safeLabel(label))
            states[id] = next
            publishLocked(next)
        }
    }

    private fun updateOffer(id: String, offer: RemoteOffer) {
        synchronized(lock) {
            val previous = states[id] ?: return@synchronized
            val next = previous.copy(
                displayName = safeDisplay(offer.summary),
                bytesTotal = offer.totalBytes.coerceAtLeast(0L),
                detail = "Incoming offer — review and accept",
            )
            states[id] = next
            publishLocked(next)
        }
    }

    private fun updateBytes(id: String, transferred: Long, total: Long) {
        val now = nowMillis()
        val previousSample = lastSample.put(id, now to transferred)
        var speed = 0.0
        if (previousSample != null) {
            val (prevTime, prevBytes) = previousSample
            val dt = (now - prevTime).coerceAtLeast(1L)
            if (now - prevTime in 1..5_000 && transferred >= prevBytes) {
                speed = ((transferred - prevBytes) * 1000.0) / dt
            }
        }
        synchronized(lock) {
            val previous = states[id] ?: return@synchronized
            val next = previous.copy(
                bytesTransferred = transferred.coerceAtLeast(0L),
                bytesTotal = if (total > 0) total else previous.bytesTotal,
                speedBps = speed,
            )
            states[id] = next
            publishLocked(next)
        }
    }

    private fun onEngineProgress(id: String, transferred: Long, total: Long) {
        val current = snapshot(id) ?: return
        if (current.status != TransferStatus.ACTIVE) {
            update(id, TransferStatus.ACTIVE, FailureCategory.NONE, null)
            emit(PlatformEvent.StateChanged(AppState.TRANSFERRING))
        }
        updateBytes(id, transferred, total)
    }

    private fun failFromThrowable(id: String, error: Throwable) {
        val category = classify(error)
        val detail = safeDisplay(error::class.simpleName ?: "error")
        update(id, TransferStatus.FAILED, category, detail)
        emitError(category, "Transfer failed", id, error)
        emit(PlatformEvent.StateChanged(AppState.IDLE))
    }

    /** Map engine failures onto the frozen, secret-free categories. */
    private fun classify(error: Throwable): FailureCategory = when {
        error is io.wormhole.android.platform.engine.EngineUnavailable -> FailureCategory.ENGINE_UNAVAILABLE
        error is kotlinx.coroutines.TimeoutCancellationException -> FailureCategory.NETWORK
        error is io.wormhole.android.platform.engine.PeerRejectedException -> FailureCategory.PEER_REJECTED
        error is io.wormhole.android.platform.engine.MailboxSessionException -> FailureCategory.NETWORK
        error is java.net.UnknownHostException ||
            error is java.net.ConnectException ||
            error is java.net.SocketTimeoutException ||
            error is java.io.IOException && error !is java.io.FileNotFoundException -> FailureCategory.NETWORK
        error is java.io.FileNotFoundException -> FailureCategory.STORAGE
        error is SecurityException -> FailureCategory.PERMISSION
        error is OutOfMemoryError -> FailureCategory.INSUFFICIENT_SPACE
        else -> FailureCategory.INTERNAL
    }

    /** Recomputes the exposed list from the per-id map. Called while holding [lock]. */
    private fun publishLocked(snapshot: TransferProgress) {
        _transfers.value = states.values.toList()
    }

    private fun emit(event: PlatformEvent) {
        val delivered = runCatching { _events.tryEmit(event) }.getOrDefault(false)
        if (!delivered) {
            scope.launch(dispatcher) { runCatching { _events.emit(event) } }
        }
    }

    private fun emitError(
        category: FailureCategory,
        message: String,
        id: String? = null,
        cause: Throwable? = null,
    ) {
        val safe = buildString {
            append(safeDisplay(message))
            if (id != null) append(" [id=").append(id).append(']')
            if (cause != null) append(" (").append(cause::class.simpleName ?: "error").append(')')
        }
        emit(PlatformEvent.Error(category, safe))
    }

    /** Secret-free display clipping: never expose paths, URIs, or raw exception text. */
    private fun safeDisplay(value: String): String =
        value.take(200).replace('\n', ' ').replace('\r', ' ')

    /** Opaque labels only; no path resolution, no URI decoding. */
    private fun safeLabel(value: String): String =
        value.take(120).replace('\n', ' ').replace('\r', ' ')

    private fun TransferProgress.isTerminal(): Boolean = status in setOf(
        TransferStatus.COMPLETED, TransferStatus.FAILED,
        TransferStatus.CANCELLED, TransferStatus.INTERRUPTED,
        TransferStatus.BLOCKED_ENGINE_UNAVAILABLE,
    )
}
