package wormhole.core.transit

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withTimeout
import wormhole.core.crypto.api.AppId
import wormhole.core.crypto.api.KeyDeriver
import wormhole.core.crypto.api.SessionKey
import wormhole.core.crypto.api.Side
import wormhole.core.crypto.kdf.KeyDeriverImpl
import wormhole.core.crypto.transit.TransitCryptoFactoryImpl
import wormhole.core.mailbox.api.PhaseMessage
import wormhole.core.mailbox.api.PhaseTransport
import wormhole.core.transit.api.TransitConfig
import wormhole.core.transit.api.TransitConnection
import wormhole.core.transit.api.TransitEngine
import wormhole.core.transit.api.TransitError
import wormhole.core.transit.api.TransitHints
import wormhole.core.transit.direct.DirectConnector
import wormhole.core.transit.direct.SocketIo
import wormhole.core.transit.negotiation.HintExchange
import wormhole.core.transit.relay.RelayConnector
import wormhole.core.transit.stream.SocketTransitConnection
import java.net.Socket
import java.util.Collections
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Production transit engine. Sockets, hint exchange, handshake racing, and
 * cancellation live here; all cryptography is delegated to the verified
 * Stage 2 core and is never reimplemented in this file.
 *
 * ## Transit key derivation (documented exactly, verified against cmd_send.py)
 *
 * `transitKey = KeyDeriverImpl.transitKey(sessionKey, AppId("lothar.com/wormhole/text-or-file-xfer"))`
 *
 * Upstream `cmd_send.py:243-248` / `cmd_receive.py:283-289` derive with the
 * hard-coded CLI appid `BUG339_APPID + "/transit-key"` regardless of the
 * runtime appid (issue #339). `KeyDeriverImpl.transitKey()` appends that
 * `"/transit-key"` suffix itself, so the [AppId] passed here MUST be exactly
 * `lothar.com/wormhole/text-or-file-xfer`. Callers do not derive separately.
 *
 * ## Race model
 *
 * - listener + all peer `direct-tcp-v1` hints start immediately;
 * - relay hints start after [TransitConfig.relayStaggerMillis] (~2s), with an
 *   additional stagger per priority tier (matching `transit.py:793-820`);
 * - the whole race is bounded by [TransitConfig.totalTimeoutMillis] (~120s);
 * - first socket to finish the byte-exact role handshake wins; on the sender
 *   side it receives `go\n`, losers receive `nevermind\n` and are closed;
 * - on the receiver side each authenticated connection awaits exactly `go\n`;
 *   the first to receive it wins, all others are closed;
 * - cancellation closes every tracked socket and the listener.
 *
 * No global mutable state: each engine instance owns its own scope/socket list.
 */
class TransitEngineImpl(
    private val keyDeriver: KeyDeriver = KeyDeriverImpl,
    /**
     * Unused: [openSender]/[openReceiver] already receive the DERIVED transit
     * key (`TransferEngineImpl` derives it with the CLI appid). Re-deriving it
     * here applied HKDF twice, which produced a relay token and handshake ids
     * that no upstream client could match (symptom: relay pairing hangs and the
     * Python peer reports `BadHandshake: timeout`). Kept in the signature only
     * for source compatibility with [TransitEngineFactory].
     */
    @Suppress("UNUSED_PARAMETER") appId: AppId = AppId(LEGACY_TRANSIT_APP_ID),
    private val cryptoFactory: TransitCryptoFactoryImpl = TransitCryptoFactoryImpl,
) : TransitEngine {

    companion object {
        /** BUG339 CLI appid — see class KDoc. Never the runtime appid. */
        const val LEGACY_TRANSIT_APP_ID: String = "lothar.com/wormhole/text-or-file-xfer"
    }

    private val lifecycle = Lifecycle()
    private val drainedPhases = Collections.synchronizedList(ArrayList<PhaseMessage>())

    /** Phases consumed while searching for the transit payload (for integration). */
    fun drainedPhases(): List<PhaseMessage> = ArrayList(drainedPhases)

    override fun cancel(reason: String) {
        lifecycle.cancel(reason)
    }

    override suspend fun openSender(
        phaseTransport: PhaseTransport,
        transitKey: SessionKey,
        mySide: Side,
        myHints: TransitHints,
        config: TransitConfig,
    ): TransitConnection = open(phaseTransport, transitKey, mySide, myHints, config, isSender = true)

    override suspend fun openReceiver(
        phaseTransport: PhaseTransport,
        transitKey: SessionKey,
        mySide: Side,
        myHints: TransitHints,
        config: TransitConfig,
    ): TransitConnection = open(phaseTransport, transitKey, mySide, myHints, config, isSender = false)

    private suspend fun open(
        phaseTransport: PhaseTransport,
        /** Already-derived transit key; derive nothing here (see constructor KDoc). */
        transitKey: SessionKey,
        mySide: Side,
        myHints: TransitHints,
        config: TransitConfig,
        isSender: Boolean,
    ): TransitConnection {
        lifecycle.reset()
        val scope = lifecycle.scope
            ?: throw TransitError.Internal("engine has no active scope")

        try {
            return withTimeout(config.totalTimeoutMillis) {
                // 1) Start the local listener (so we can advertise its hint)
                // and publish our complete transit payload exactly once.
                val listener = if (config.useRelay || myHints.abilitiesV1.any { it == "direct-tcp-v1" }) {
                    DirectConnector.listen(config).also { lifecycle.trackListener(it) }
                } else null

                val localHints = myHints.hintsV1.toMutableList()
                if (listener != null) localHints.add(listener.hint())
                // Always advertise the default relay hint when relay is enabled.
                if (config.useRelay && localHints.none { (it["type"] as? String) == "relay-v1" }) {
                    localHints.add(linkedMapOf(
                        "type" to "relay-v1",
                        "hints" to listOf(linkedMapOf(
                            "type" to "direct-tcp-v1",
                            "hostname" to config.relayHost,
                            "port" to config.relayPort,
                            "priority" to 0.0,
                        )),
                    ))
                }
                // Original protocol uses NUMERIC phases; when used through
                // RoutedPhaseTransport the phase string is ignored and a
                // numeric one is allocated by the shared writer.
                phaseTransport.send(
                    "0",
                    HintExchange.encode(TransitHints(myHints.abilitiesV1, localHints)),
                )

                // 2) Collect the peer's transit payload.
                val peerHints = waitForPeerHints(phaseTransport, config)
                    ?: throw TransitError.NoConnection("peer did not publish transit hints")

                val directHints = DirectConnector.parseHints(peerHints.hintsV1)
                val relayHints = if (config.useRelay) RelayConnector.parseHints(peerHints.hintsV1) else emptyList()
                val effectiveRelay = if (relayHints.isEmpty() && config.useRelay) {
                    listOf(RelayConnector.defaultHint(config))
                } else relayHints

                if (listener == null && directHints.isEmpty() && effectiveRelay.isEmpty()) {
                    throw TransitError.NoConnection("no transport hints available")
                }

                // 3) Race all contenders.
                race(
                    scope = scope,
                    listener = listener,
                    directHints = directHints,
                    relayHints = effectiveRelay,
                    transitKey = transitKey,
                    isSender = isSender,
                    config = config,
                )
            }
        } catch (e: CancellationException) {
            throw TransitError.Cancelled(e.message ?: "cancelled")
        } catch (e: TransitError) {
            throw e
        } catch (e: Exception) {
            throw TransitError.Internal("open failed", e)
        } finally {
            lifecycle.closeAll()
        }
    }

    private suspend fun waitForPeerHints(
        phaseTransport: PhaseTransport,
        config: TransitConfig,
    ): TransitHints? {
        val deadline = System.currentTimeMillis() + config.totalTimeoutMillis
        var fallback: TransitHints? = null
        var graceDeadline = Long.MAX_VALUE
        while (System.currentTimeMillis() < deadline) {
            // If only an abilities-only payload arrived, give later phases a
            // short grace window to deliver concrete hints, then proceed.
            if (fallback != null && System.currentTimeMillis() >= graceDeadline) return fallback
            // J2-3: run the external PhaseTransport.receive() in a child of our
            // engine scope; cancel() cancels that scope, so this wait cannot
            // outlive the engine. No global state, no leaked job.
            val msg = try {
                lifecycle.scope?.async { phaseTransport.receive() }?.await()
                    ?: return null
            } catch (e: CancellationException) {
                return null
            }
            val hints = HintExchange.parse(msg.plaintext)?.transit
            if (hints != null) {
                if (hints.hintsV1.isNotEmpty()) return hints
                if (fallback == null) {
                    fallback = hints
                    graceDeadline = System.currentTimeMillis() + 2_000L
                }
            }
        }
        return fallback
    }

    /** The shared winner claim — at most one contender may succeed. */
    private class RaceState {
        val claimed = AtomicBoolean(false)
        val winner = CompletableDeferred<SocketTransitConnection>()
        val sockets: MutableSet<Socket> = Collections.synchronizedSet(HashSet<Socket>())
    }

    private suspend fun race(
        scope: CoroutineScope,
        listener: DirectConnector.ListenerHandle?,
        directHints: List<DirectConnector.TcpHint>,
        relayHints: List<RelayConnector.RelayHint>,
        transitKey: SessionKey,
        isSender: Boolean,
        config: TransitConfig,
    ): TransitConnection {
        val state = RaceState()
        val stop = AtomicBoolean(false)

        // Copy-on-write so the listener accept loop can append negotiation
        // jobs while the race finalizer iterates them.
        val jobs = java.util.concurrent.CopyOnWriteArrayList<kotlinx.coroutines.Deferred<Unit>>()

        if (listener != null) {
            jobs.add(scope.async {
                listener.acceptLoop(scope, { stop.get() }) { socket ->
                    lifecycle.trackSocket(socket)
                    jobs.add(scope.async { negotiate(socket, state, stop, transitKey, isSender, config) })
                }
            })
        }

        for (hint in directHints) {
            jobs.add(scope.async {
                try {
                    val socket = DirectConnector.connectOutbound(hint, config)
                    lifecycle.trackSocket(socket)
                    negotiate(socket, state, stop, transitKey, isSender, config)
                } catch (e: TransitError) {
                    // Individual hint failure is non-fatal to the race.
                }
            })
        }

        // Original semantics (A4, transit.py:793-820): relay hints are staggered
        // by ~2s per DESCENDING PRIORITY TIER, not per individual hint. All hints
        // sharing a priority start together; equal priorities are unordered.
        // J2-1 fix: capture an IMMUTABLE tier index per hint. A mutable var
        // captured by async {} would be read after the loop finishes, collapsing
        // all tiers to the same delay (executed probe measured this failure).
        val sortedRelayHints = relayHints.sortedByDescending { it.priority }
        val tierIndices: Map<Double, Int> = sortedRelayHints
            .map { it.priority }
            .distinct()
            .withIndex()
            .associate { (idx, priority) -> priority to idx }
        // J2-2: with no viable direct hints the FIRST relay tier starts at 0s;
        // otherwise it is delayed by one stagger step.
        val noDirectHints = directHints.isEmpty() && listener == null
        for (hint in sortedRelayHints) {
            val myTier = tierIndices.getValue(hint.priority)
            jobs.add(scope.async {
                val tierStep = if (noDirectHints) myTier else myTier + 1
                val staggered = config.relayStaggerMillis * tierStep
                if (staggered > 0) delay(staggered)
                if (stop.get() || !isActive) return@async
                try {
                    val socket = RelayConnector.connectAndPair(hint, keyDeriver, transitKey, config)
                    lifecycle.trackSocket(socket)
                    negotiate(socket, state, stop, transitKey, isSender, config)
                } catch (e: TransitError) {
                    // Individual relay failure is non-fatal to the race.
                }
            })
        }

        try {
            val result = state.winner.await()
            stop.set(true)
            // Close all sockets except the winner; losers already got nevermind
            // (sender) or saw a non-go reply (receiver). Release the winner from
            // lifecycle tracking so the engine's finally block does not close it.
            lifecycle.untrack(result.rawSocket())
            for (s in state.sockets) {
                if (s !== result.rawSocket()) SocketIo.closeQuietly(s)
            }
            return result
        } finally {
            stop.set(true)
            jobs.forEach { if (it.isActive) it.cancel() }
            listener?.close()
        }
    }

    /**
     * Authenticate one socket, claim the winner slot if possible, finalize the
     * decision bytes, and publish the winning connection.
     */
    private suspend fun negotiate(
        socket: Socket,
        state: RaceState,
        stop: AtomicBoolean,
        transitKey: SessionKey,
        isSender: Boolean,
        config: TransitConfig,
    ) {
        try {
            DirectConnector.handshake(socket, keyDeriver, transitKey, isSender, config.handshakeTimeoutMillis)
            if (stop.get()) {
                SocketIo.closeQuietly(socket)
                return
            }
            val crypto = cryptoFactory.create(transitKey, isSender)
            val conn = SocketTransitConnection(socket, crypto)
            if (isSender) {
                // Sender decides: first authenticated connection wins; every
                // later one receives `nevermind\n` and is closed.
                if (state.claimed.compareAndSet(false, true)) {
                    DirectConnector.decideSender(socket, isWinner = true)
                    state.winner.complete(conn)
                } else {
                    DirectConnector.decideSender(socket, isWinner = false)
                    SocketIo.closeQuietly(socket)
                }
            } else {
                // Receiver must await `go\n` on EVERY authenticated connection.
                // Claiming at handshake time would let it pick a different TCP
                // connection than the sender's chosen winner.
                DirectConnector.awaitGo(socket, config.handshakeTimeoutMillis)
                if (state.claimed.compareAndSet(false, true)) {
                    state.winner.complete(conn)
                } else {
                    SocketIo.closeQuietly(socket)
                }
            }
        } catch (e: CancellationException) {
            SocketIo.closeQuietly(socket)
        } catch (e: Exception) {
            SocketIo.closeQuietly(socket)
        }
    }

    /** Per-engine lifecycle: no static/global mutable state. */
    private class Lifecycle {
        @Volatile var scope: CoroutineScope? = null
            private set
        private val sockets: MutableSet<Socket> = Collections.synchronizedSet(HashSet<Socket>())
        private val listeners = Collections.synchronizedList(ArrayList<DirectConnector.ListenerHandle>())
        private val cancelled = AtomicBoolean(false)

        fun reset() {
            closeAll()
            cancelled.set(false)
            scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        }

        fun trackSocket(socket: Socket) {
            if (cancelled.get()) { SocketIo.closeQuietly(socket); return }
            sockets.add(socket)
        }

        /** Stop managing a socket (e.g. the winner handed to the caller). */
        fun untrack(socket: Socket) {
            sockets.remove(socket)
        }

        fun trackListener(listener: DirectConnector.ListenerHandle) {
            if (cancelled.get()) { listener.close(); return }
            listeners.add(listener)
        }

        fun cancel(reason: String) {
            if (cancelled.compareAndSet(false, true)) {
                closeAll()
                scope?.cancel(CancellationException(reason))
            }
        }

        fun closeAll() {
            synchronized(sockets) {
                sockets.forEach { SocketIo.closeQuietly(it) }
                sockets.clear()
            }
            synchronized(listeners) {
                listeners.forEach { it.close() }
                listeners.clear()
            }
        }
    }
}

/** Factory object — creates independent engines with no shared state. */
object TransitEngineFactory {
    fun create(
        keyDeriver: KeyDeriver = KeyDeriverImpl,
        appId: AppId = AppId(TransitEngineImpl.LEGACY_TRANSIT_APP_ID),
    ): TransitEngine = TransitEngineImpl(keyDeriver, appId)
}
