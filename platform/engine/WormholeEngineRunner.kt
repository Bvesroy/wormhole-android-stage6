package io.wormhole.android.platform.engine

import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.TimeoutCancellationException
import wormhole.core.transfer.api.Answer
import wormhole.core.transfer.api.DestinationResolver
import wormhole.core.transfer.api.FileSpec
import wormhole.core.transfer.api.Offer
import wormhole.core.transfer.api.TransferDestination
import wormhole.core.transfer.api.TransferEngineImpl
import wormhole.core.transfer.api.TransferEntry
import wormhole.core.transfer.api.TransferError
import wormhole.core.transfer.api.TransferResult
import wormhole.core.transfer.api.TransferSessionContext
import wormhole.core.transfer.api.TransferSource
import wormhole.core.transfer.api.TransferState
import wormhole.core.transit.TransitEngineFactory

/*
 * Stage 6/7 engine runner: the only bridge between the coordinator-facing
 * [EngineRunner] seam and the verified Stage 3/4/5 Kotlin engine
 * (`engine/`, packages `wormhole.core.*`).
 *
 * Ownership: one [WormholeMailboxDriver] + one mailbox session + one
 * [TransferEngineImpl] per prepared transfer id. The registry is keyed by the
 * coordinator's opaque id so unrelated transfers never share mutable engine
 * state (`TransferEngineImpl` is not safe for concurrent calls on one instance).
 * Every registry entry is released exactly once (idempotent [cancel]).
 *
 * Honesty rules:
 *  - progress is forwarded verbatim from the engine; nothing is invented;
 *  - thrown messages are secret-free: no wormhole code, mailbox id, peer text,
 *    or filesystem path is interpolated (causes are preserved for diagnostics);
 *  - nothing in this file logs.
 */

/** Peer declined the offer (or answered with something other than a file ack). */
class PeerRejectedException(message: String = "peer rejected the transfer") : Exception(message)

/** Secret-free engine failure with the original cause kept for diagnostics. */
class EngineFailureException(message: String, cause: Throwable? = null) : Exception(message, cause)

/**
 * Default application hints. The transit engine appends its own listener hint and
 * the default relay hint; the transfer engine falls back to the same abilities
 * when the map is empty, so this mirrors the documented defaults
 * (`TransferEngineImpl.hintsFrom`).
 */
private fun defaultHints(): Map<String, Any?> = linkedMapOf(
    "abilities-v1" to listOf("direct-tcp-v1", "relay-v1"),
    "hints-v1" to emptyList<Map<String, Any?>>(),
)

/**
 * Drives the verified Kotlin Magic Wormhole engine for one transfer id.
 *
 * A fresh [WormholeMailboxDriver] is created per prepared transfer so hard
 * cancellation is scoped to that id ([WormholeMailboxDriver.cancel] tears down
 * every session the driver owns). Shutdown order: cancel the transfer engine,
 * release its routing pump, then cancel the mailbox session; a completed
 * transfer closes its mailbox gracefully first ([BoundSession.close]).
 *
 * Callers must not invoke two methods for the same id concurrently; [cancel] is
 * safe from any thread and idempotent.
 */
class WormholeEngineRunner(
    private val driverFactory: () -> WormholeMailboxDriver = { WormholeMailboxDriver() },
    private val hints: () -> Map<String, Any?> = { defaultHints() },
    /** Transit configuration; tests point this at a local relay via adb reverse. */
    private val transitConfig: wormhole.core.transit.api.TransitConfig = wormhole.core.transit.api.TransitConfig(),
) : EngineRunner {

    override val available: Boolean = true

    /** Per-id isolation boundary. */
    private val sessions = ConcurrentHashMap<String, SessionState>()

    // ------------------------------------------------------------------
    // Preparation
    // ------------------------------------------------------------------

    override suspend fun prepareSend(id: String, onCode: (String) -> Unit): PreparedSend {
        val driver = driverFactory()
        val bound = driver.allocate(onCode)
        install(id, driver, bound, isSender = true, engine = null)
        return SendHandle(id)
    }

    override suspend fun prepareReceive(id: String, code: String): PreparedReceive {
        val driver = driverFactory()
        val bound = driver.join(code)
        val engine = TransferEngineImpl(
            TransferSessionContext(bound.phaseTransport, bound.sessionKey, bound.side, false),
            TransitEngineFactory.create(),
            config = TransferEngineImpl.TransferConfig(transitConfig = transitConfig),
        )
        install(id, driver, bound, isSender = false, engine = engine)
        return ReceiveHandle(id)
    }

    // ------------------------------------------------------------------
    // Sender
    // ------------------------------------------------------------------

    override suspend fun send(
        prepared: PreparedSend,
        items: List<EngineSource>,
        onProgress: (bytesTransferred: Long, bytesTotal: Long) -> Unit,
    ) {
        val state = sessionFor(prepared.id, isSender = true)
        var completed = false
        try {
            // The sender's session key only exists after the peer joins; build the
            // engine now using the real values (never a fabricated key).
            val (realKey, realSide) = state.bound.awaitEstablished()
            state.engine = TransferEngineImpl(
                TransferSessionContext(
                    phaseTransport = state.bound.phaseTransport,
                    sessionKey = realKey,
                    side = realSide,
                    isSender = true,
                ),
                TransitEngineFactory.create(),
                config = TransferEngineImpl.TransferConfig(transitConfig = transitConfig),
            )
            val offer = Offer.Files(items.map { FileSpec(it.displayName, it.size) })
            val answer = drive { state.engine!!.offer(offer) { hints() } }
            if (answer !is Answer.AcceptFile) throw PeerRejectedException()

            val result = drive {
                state.engine!!.send(items.map { EngineSourceAdapter(it) }) { progress ->
                    onProgress(progress.bytesTransferred, progress.bytesTotal)
                }
            }
            requireVerifiedComplete(result)
            completed = true
        } finally {
            if (completed) runCatching { state.bound.close() }
            cancel(prepared.id)
        }
    }

    // ------------------------------------------------------------------
    // Receiver
    // ------------------------------------------------------------------

    override suspend fun awaitOffer(prepared: PreparedReceive): RemoteOffer {
        val state = sessionFor(prepared.id, isSender = false)
        val offer = drive { state.engine!!.receiveOffer() }
        return when (offer) {
            is Offer.Files -> RemoteOffer(
                files = offer.files.map { RemoteFile(it.filename, it.filesize) },
                totalBytes = offer.files.sumOf { it.filesize },
                itemCount = offer.files.size,
            )

            is Offer.Text -> RemoteOffer(
                files = emptyList(),
                totalBytes = 0L,
                itemCount = 0,
                isText = true,
                text = offer.message,
            )

            is Offer.Directory -> {
                val bytes = offer.numbytes.coerceAtLeast(0L)
                RemoteOffer(
                    files = listOf(RemoteFile(offer.dirname, bytes)),
                    totalBytes = bytes,
                    itemCount = 1,
                )
            }
        }
    }

    override suspend fun acceptAndReceive(
        prepared: PreparedReceive,
        destination: EngineDestination,
        onProgress: (bytesTransferred: Long, bytesTotal: Long) -> Unit,
    ) {
        val state = sessionFor(prepared.id, isSender = false)
        var completed = false
        try {
            drive { state.engine!!.answer(Answer.AcceptFile) { hints() } }
            val result = drive {
                state.engine!!.receive(EngineDestinationResolver(destination)) { progress ->
                    onProgress(progress.bytesTransferred, progress.bytesTotal)
                }
            }
            requireVerifiedComplete(result)
            completed = true
        } finally {
            if (completed) runCatching { state.bound.close() }
            cancel(prepared.id)
        }
    }

    override suspend fun reject(prepared: PreparedReceive) {
        val state = sessions[prepared.id] ?: return
        if (state.isSender) return
        runCatching { state.engine!!.answer(Answer.Reject("declined")) { hints() } }
        runCatching { state.bound.close() }
        cancel(prepared.id)
    }

    // ------------------------------------------------------------------
    // Cancellation / release
    // ------------------------------------------------------------------

    override fun cancel(id: String) {
        sessions.remove(id)?.release("cancelled")
    }

    // ------------------------------------------------------------------
    // Session registry
    // ------------------------------------------------------------------

    private fun install(
        id: String,
        driver: WormholeMailboxDriver,
        bound: BoundSession,
        isSender: Boolean,
        engine: TransferEngineImpl? = null,
    ) {
        val previous = sessions.put(id, SessionState(driver, bound, engine, isSender))
        previous?.release("superseded")
    }

    private fun sessionFor(id: String, isSender: Boolean): SessionState {
        val state = sessions[id] ?: throw EngineFailureException("no prepared transfer session")
        if (state.isSender != isSender) throw EngineFailureException("prepared session has the wrong role")
        return state
    }

    private class SessionState(
        /** Owns the one live mailbox session; sync hard-cancel is driver-scoped. */
        val driver: WormholeMailboxDriver,
        val bound: BoundSession,
        var engine: TransferEngineImpl?,
        val isSender: Boolean,
    ) {
        private val released = AtomicBoolean(false)

        fun release(reason: String) {
            if (!released.compareAndSet(false, true)) return
            runCatching { engine?.cancel(reason) }
            runCatching { engine?.close() }
            // BoundSession has no sync cancel; the driver owns the session and
            // its cancel() is the engine's synchronous teardown path.
            runCatching { driver.cancel(reason) }
        }
    }

    private data class SendHandle(override val id: String) : PreparedSend
    private data class ReceiveHandle(override val id: String) : PreparedReceive

    // ------------------------------------------------------------------
    // Error mapping and helpers
    // ------------------------------------------------------------------

    /**
     * Runs one engine step, translating the verified engine's typed contract
     * errors into the coordinator's classification surface:
     *
     *  - [TransferError.NetworkFailure] -> [IOException] (coordinator: NETWORK);
     *  - every other [TransferError] -> [EngineFailureException] (secret-free);
     *  - phase timeouts (`withTimeout`) -> [EngineFailureException], never a
     *    silent cancellation.
     */
    private suspend fun <T> drive(block: suspend () -> T): T = try {
        block()
    } catch (e: TransferError) {
        throw mapTransferError(e)
    } catch (e: TimeoutCancellationException) {
        throw EngineFailureException("timed out waiting for the peer", e)
    }

    private fun requireVerifiedComplete(result: TransferResult) {
        if (result.state != TransferState.COMPLETED) {
            val failure = result.error
            if (failure != null) throw mapTransferError(failure)
            throw EngineFailureException("transfer ended: ${result.state}")
        }
        if (!result.protocolHashVerified) throw EngineFailureException("hash not verified")
    }

    private fun mapTransferError(error: TransferError): Throwable = when (error) {
        is TransferError.InvalidOffer -> EngineFailureException("invalid offer", error)
        is TransferError.ProtocolViolation -> EngineFailureException("protocol violation", error)
        is TransferError.AuthenticationFailed -> EngineFailureException("authentication failed", error)
        is TransferError.NetworkFailure -> IOException("network failure", error)
        is TransferError.VerificationFailed -> EngineFailureException("verification failed", error)
        is TransferError.TruncatedTransfer -> EngineFailureException("truncated transfer", error)
        is TransferError.UnsupportedContent -> EngineFailureException("unsupported content", error)
        is TransferError.SourceUnavailable -> EngineFailureException("source unavailable", error)
        is TransferError.DestinationUnavailable -> EngineFailureException("destination unavailable", error)
        is TransferError.DestinationConflict -> EngineFailureException("destination conflict", error)
        is TransferError.UnsafePath -> EngineFailureException("unsafe path", error)
        is TransferError.ResourceLimitExceeded -> EngineFailureException("resource limit exceeded", error)
        is TransferError.Cancelled -> EngineFailureException("transfer cancelled", error)
        is TransferError.Interrupted -> EngineFailureException("transfer interrupted", error)
        is TransferError.Internal -> EngineFailureException("engine internal error", error)
    }
}

// ---------------------------------------------------------------------------
// Platform <-> core adapters
// ---------------------------------------------------------------------------

/** [EngineSource] is already the core source shape; only the type differs. */
private class EngineSourceAdapter(private val source: EngineSource) : TransferSource {
    override val displayName: String get() = source.displayName
    override val size: Long get() = source.size
    override fun open(): InputStream = source.open()
}

/** Stages through the platform sink; publish/discard stay platform-owned. */
private class EngineSinkDestination(private val sink: EngineSink) : TransferDestination {
    override val displayName: String get() = sink.displayName
    override fun open() = sink.open()
    override fun publish() = sink.publish()
    override fun discard() = sink.discard()
}

/**
 * Delegates every peer-supplied path decision to the platform destination.
 * Structure validation is a no-op: the engine's PathSafety already validates
 * each relative path and size before any write.
 */
private class EngineDestinationResolver(
    private val destination: EngineDestination,
) : DestinationResolver {
    override fun resolve(relativePath: String, expectedSize: Long): TransferDestination =
        EngineSinkDestination(destination.resolve(relativePath, expectedSize))

    override fun validateStructure(entries: List<TransferEntry>) = Unit

    override fun localRoot(): File? = destination.localRoot()
}
