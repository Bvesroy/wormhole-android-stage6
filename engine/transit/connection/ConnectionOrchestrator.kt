package wormhole.core.transit.connection

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import wormhole.core.crypto.api.KeyDeriver
import wormhole.core.crypto.api.SessionKey
import wormhole.core.crypto.transit.TransitCryptoFactoryImpl
import wormhole.core.transit.api.TransitConfig
import wormhole.core.transit.api.TransitConnection
import wormhole.core.transit.api.TransitError
import wormhole.core.transit.direct.DirectConnector
import wormhole.core.transit.direct.SocketIo
import wormhole.core.transit.lifecycle.TransitStateMachine
import wormhole.core.transit.relay.RelayConnector
import wormhole.core.transit.selection.HintSelector
import wormhole.core.transit.stream.SocketTransitConnection
import java.io.IOException
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.util.Collections
import java.util.concurrent.atomic.AtomicBoolean

/**
 * A4 selection semantics (pinned transit.py@e2c3f35): listener + all viable
 * directs immediately; relay tiers staggered by descending priority (0 delay
 * without directs); 120s global deadline + 60s per-connection handshake timer;
 * first completion wins; sender-only nevermind + close for losers; receiver
 * closes losers without that signal; all-fail propagates first failure;
 * plain TCP only (no STUN/TURN/ICE/UPnP). No global state; structured scope.
 */
class ConnectionOrchestrator(
    private val scope: CoroutineScope,
    private val machine: TransitStateMachine,
    private val keyDeriver: KeyDeriver,
    private val config: TransitConfig,
    private val isSender: Boolean,
    private val transitKey: SessionKey,
) {
    private val cancelled = AtomicBoolean(false)
    private val sockets = Collections.synchronizedSet(mutableSetOf<Socket>())
    private val jobs = Collections.synchronizedList(mutableListOf<kotlinx.coroutines.Job>())
    private val acceptJobs = Collections.synchronizedList(mutableListOf<kotlinx.coroutines.Job>())
    private val winner = CompletableDeferred<TransitConnection>()
    @Volatile private var winningSocket: Socket? = null
    @Volatile private var firstFailure: TransitError? = null
    private val failureLock = Mutex()

    fun cancel(reason: String) {
        if (!cancelled.compareAndSet(false, true)) return
        synchronized(failureLock) { if (firstFailure == null) firstFailure = TransitError.Cancelled(reason) }
        machine.report(TransitStateMachine.AttemptOutcome.Kind.CANCELLED, "cancel:$reason")
        if (!winner.isCompleted) winner.cancel(CancellationException(reason))
        jobs.toList().forEach { it.cancel() }
        acceptJobs.toList().forEach { it.cancel() }
        closeAll()
    }

    suspend fun race(
        directHints: List<HintSelector.DirectHint>,
        relayTiers: Map<Double, List<RelayConnector.RelayHint>>,
        listenPort: Int = 0,
    ): TransitConnection = withContext(scope.coroutineContext) {
        val listener: ServerSocket? = try {
            ServerSocket(listenPort, 50).also { it.soTimeout = LISTEN_POLL_MS }
        } catch (e: Exception) {
            val err = mapError(e, "listener bind")
            recordFailure(err)
            machine.report(TransitStateMachine.AttemptOutcome.Kind.FAILED, "listener-bind", err)
            null
        }
        if (listener != null) {
            machine.report(TransitStateMachine.AttemptOutcome.Kind.LISTENING, "listener:${listener.localPort}")
            jobs.add(launch(Dispatchers.IO) { acceptLoop(listener) })
        }
        for (hint in directHints) {
            machine.report(TransitStateMachine.AttemptOutcome.Kind.DIRECT_STARTED, "direct:${hint.host}:${hint.port}")
            jobs.add(launch(Dispatchers.IO) { attemptDirect(hint) })
        }
        machine.report(TransitStateMachine.AttemptOutcome.Kind.RELAY_SCHEDULED, "relay:tiers=${relayTiers.size}")
        val baseDelay = if (directHints.isNotEmpty() || listener != null) config.relayStaggerMillis else 0L
        val tiers = relayTiers.keys.sortedDescending()
        tiers.forEachIndexed { tierIndex, priority ->
            val stagger = if (baseDelay == 0L) 0L else baseDelay * (tierIndex + 1)
            for (hint in relayTiers[priority].orEmpty()) {
                jobs.add(launch(Dispatchers.IO) {
                    if (stagger > 0) delay(stagger)
                    if (cancelled.get() || !isActive || winner.isCompleted) return@launch
                    attemptRelay(hint)
                })
            }
        }
        if (listener == null && directHints.isEmpty() && relayTiers.isEmpty()) {
            val err = TransitError.NoConnection("no contenders for connection")
            recordFailure(err)
            throw err
        }
        try {
            val result = withTimeout(config.totalTimeoutMillis) { winner.await() }
            cancelled.set(true)
            jobs.toList().forEach { it.cancel() }
            acceptJobs.toList().forEach { it.cancel() }
            closeAllLosers()
            closeQuietlyServer(listener)
            result
        } catch (e: TimeoutCancellationException) {
            val err = TransitError.Timeout("race exceeded ${config.totalTimeoutMillis}ms")
            recordFailure(err)
            machine.report(TransitStateMachine.AttemptOutcome.Kind.TIMEOUT, "global-deadline", err)
            cancelled.set(true)
            jobs.toList().forEach { it.cancel() }
            acceptJobs.toList().forEach { it.cancel() }
            closeAll()
            closeQuietlyServer(listener)
            throw err
        } catch (e: CancellationException) {
            val err = TransitError.Cancelled(e.message ?: "cancelled")
            recordFailure(err)
            machine.report(TransitStateMachine.AttemptOutcome.Kind.CANCELLED, "race-cancelled", err)
            closeAll()
            closeQuietlyServer(listener)
            throw err
        } catch (e: TransitError) {
            jobs.toList().forEach { it.cancel() }
            acceptJobs.toList().forEach { it.cancel() }
            closeAll()
            closeQuietlyServer(listener)
            throw e
        } finally {
            closeQuietlyServer(listener)
        }
    }

    private suspend fun acceptLoop(server: ServerSocket) {
        while (!cancelled.get() && currentCoroutineContext().isActive && !server.isClosed) {
            val socket = try {
                server.accept()
            } catch (e: SocketTimeoutException) {
                continue
            } catch (e: IOException) {
                if (cancelled.get() || !currentCoroutineContext().isActive || server.isClosed) break
                machine.report(TransitStateMachine.AttemptOutcome.Kind.FAILED, "accept:${e.javaClass.simpleName}")
                break
            }
            socket.tcpNoDelay = true
            track(socket)
            acceptJobs.add(scope.launch(Dispatchers.IO) { negotiateWithHandshakeTimeout(socket, "inbound") })
        }
    }

    private suspend fun attemptDirect(hint: HintSelector.DirectHint) {
        val socket = try {
            withTimeout(config.connectTimeoutMillis) {
                withContext(Dispatchers.IO) {
                    val s = Socket()
                    try {
                        s.tcpNoDelay = true
                        s.soTimeout = clampInt(config.handshakeTimeoutMillis)
                        s.connect(InetSocketAddress(hint.host, hint.port), clampInt(config.connectTimeoutMillis))
                        s
                    } catch (e: Exception) { SocketIo.closeQuietly(s); throw e }
                }
            }
        } catch (e: Exception) {
            val err = mapError(e, "direct ${hint.host}:${hint.port}")
            recordFailure(err)
            machine.report(TransitStateMachine.AttemptOutcome.Kind.FAILED, "direct:${hint.host}:${hint.port}", err)
            return
        }
        track(socket)
        negotiateWithHandshakeTimeout(socket, "direct:${hint.host}:${hint.port}")
    }

    private suspend fun attemptRelay(hint: RelayConnector.RelayHint) {
        val socket = try {
            withTimeout(config.connectTimeoutMillis + config.handshakeTimeoutMillis) {
                withContext(Dispatchers.IO) { RelayConnector.connectAndPair(hint, keyDeriver, transitKey, config) }
            }
        } catch (e: Exception) {
            val err = mapError(e, "relay ${hint.host}:${hint.port}")
            recordFailure(err)
            machine.report(TransitStateMachine.AttemptOutcome.Kind.FAILED, "relay:${hint.host}:${hint.port}", err)
            return
        }
        track(socket)
        negotiateWithHandshakeTimeout(socket, "relay:${hint.host}:${hint.port}")
    }

    private suspend fun negotiateWithHandshakeTimeout(socket: Socket, label: String) {
        try {
            withTimeout(PER_CONNECTION_TIMEOUT_MS) { negotiate(socket, label) }
        } catch (e: TimeoutCancellationException) {
            val err = TransitError.HandshakeFailed("handshake exceeded ${PER_CONNECTION_TIMEOUT_MS}ms")
            recordFailure(err)
            machine.report(TransitStateMachine.AttemptOutcome.Kind.FAILED, "$label:handshake-timeout", err)
            SocketIo.closeQuietly(socket)
        } catch (e: CancellationException) {
            SocketIo.closeQuietly(socket)
        } catch (e: TransitError) {
            recordFailure(e)
            machine.report(TransitStateMachine.AttemptOutcome.Kind.FAILED, "$label:error", e)
            SocketIo.closeQuietly(socket)
        } catch (e: Exception) {
            val err = TransitError.Internal("negotiate failed", e)
            recordFailure(err)
            machine.report(TransitStateMachine.AttemptOutcome.Kind.FAILED, "$label:error", err)
            SocketIo.closeQuietly(socket)
        }
    }

    private suspend fun negotiate(socket: Socket, label: String) = withContext(Dispatchers.IO) {
        withTimeout<Unit>(config.handshakeTimeoutMillis) {
            DirectConnector.handshake(socket, keyDeriver, transitKey, isSender, config.handshakeTimeoutMillis)
        }
        machine.report(TransitStateMachine.AttemptOutcome.Kind.HANDSHAKE_OK, "$label:handshake")
        if (winner.isCompleted || cancelled.get()) { loseAfterHandshake(socket, label); return@withContext }
        if (!machine.claimWinner("$label:winner")) { loseAfterHandshake(socket, label); return@withContext }
        try {
            withTimeout<Unit>(config.handshakeTimeoutMillis) {
                if (isSender) DirectConnector.decideSender(socket, isWinner = true)
                else DirectConnector.awaitGo(socket, config.handshakeTimeoutMillis)
            }
        } catch (e: Exception) {
            val err = TransitError.HandshakeFailed("decision failed: ${e.javaClass.simpleName}")
            recordFailure(err)
            machine.report(TransitStateMachine.AttemptOutcome.Kind.FAILED, "$label:decision", err)
            SocketIo.closeQuietly(socket)
            return@withContext
        }
        winningSocket = socket
        winner.complete(SocketTransitConnection(socket, TransitCryptoFactoryImpl.create(transitKey, isSender)))
    }

    private fun loseAfterHandshake(socket: Socket, label: String) {
        if (isSender) {
            runCatching { DirectConnector.decideSender(socket, isWinner = false) }
            machine.report(TransitStateMachine.AttemptOutcome.Kind.LOST_NEVERMIND, "$label:loser")
        } else {
            machine.report(TransitStateMachine.AttemptOutcome.Kind.LOST_CLOSED, "$label:loser")
        }
        SocketIo.closeQuietly(socket)
    }

    private suspend fun recordFailure(error: TransitError) {
        failureLock.withLock { if (firstFailure == null) firstFailure = error }
    }
    fun firstFailure(): TransitError? = firstFailure

    private fun mapError(e: Throwable, detail: String): TransitError = when (e) {
        is TransitError -> e
        is TimeoutCancellationException -> TransitError.Timeout("$detail timed out")
        is CancellationException -> TransitError.Cancelled(detail)
        is SocketTimeoutException -> TransitError.Timeout("$detail socket timeout")
        is IOException -> TransitError.NoConnection("$detail: ${e.javaClass.simpleName}")
        else -> TransitError.Internal(detail, e)
    }
    private fun clampInt(value: Long): Int = when {
        value <= 0 -> 30_000
        value > Int.MAX_VALUE.toLong() -> Int.MAX_VALUE
        else -> value.toInt()
    }
    private fun track(socket: Socket) {
        if (cancelled.get()) { SocketIo.closeQuietly(socket); return }
        sockets.add(socket)
    }
    private fun closeAll() {
        synchronized(sockets) { for (s in sockets) SocketIo.closeQuietly(s); sockets.clear() }
    }
    private fun closeAllLosers() {
        val keep = winningSocket
        synchronized(sockets) {
            for (s in sockets) if (s !== keep) SocketIo.closeQuietly(s)
            sockets.clear()
            if (keep != null) sockets.add(keep)
        }
    }
    fun close() {
        cancelled.set(true)
        jobs.toList().forEach { it.cancel() }
        acceptJobs.toList().forEach { it.cancel() }
        if (winner.isCompleted) closeAllLosers() else closeAll()
        if (!winner.isCompleted) winner.cancel(CancellationException("closed"))
        machine.report(TransitStateMachine.AttemptOutcome.Kind.CLOSED, "engine-closed")
    }
    private companion object {
        const val PER_CONNECTION_TIMEOUT_MS = 60_000L
        const val LISTEN_POLL_MS = 200
        fun closeQuietlyServer(server: ServerSocket?) {
            if (server == null) return
            try { if (!server.isClosed) server.close() } catch (_: IOException) { }
        }
    }
}
