package wormhole.core.transit.direct

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import wormhole.core.crypto.api.KeyDeriver
import wormhole.core.crypto.api.SessionKey
import wormhole.core.crypto.transit.TransitHandshake
import wormhole.core.transit.api.TransitConfig
import wormhole.core.transit.api.TransitError
import wormhole.core.transit.stream.SocketTransitConnection
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Direct TCP transport: one inbound listener plus one outbound connector per
 * parsed `direct-tcp-v1` hint, raced concurrently.
 *
 * Wire order (pinned `transit.py:156-193`):
 *  1. both peers immediately write their role handshake
 *     `transit (sender|receiver) <64hex> ready\n\n`;
 *  2. both read the exact expected counterpart bytes (byte-for-byte, no
 *     regex): sender expects the receiver line, receiver expects sender line;
 *  3. sender sends `go\n` on the winner and `nevermind\n` on every later
 *     authenticated connection;
 *  4. receiver awaits `go\n` exactly; `nevermind\n` or any other bytes mean
 *     this connection lost.
 *
 * Each authenticated connection gets its OWN [SocketTransitConnection] which
 * owns one [wormhole.core.crypto.api.TransitCrypto] instance; the engine closes
 * all losers.
 */
object DirectConnector {

    data class TcpHint(val host: String, val port: Int, val priority: Double = 0.0)

    /** Parse all `direct-tcp-v1` hints from the peer's `hints-v1` list. */
    fun parseHints(hints: List<Map<String, Any?>>): List<TcpHint> = hints.mapNotNull { h ->
        if ((h["type"] as? String) != "direct-tcp-v1") return@mapNotNull null
        val host = h["hostname"] as? String ?: h["host"] as? String ?: return@mapNotNull null
        val port = when (val p = h["port"]) {
            is Number -> p.toInt()
            is String -> p.toIntOrNull()
            else -> null
        } ?: return@mapNotNull null
        val priority = when (val p = h["priority"]) {
            is Number -> p.toDouble()
            is String -> p.toDoubleOrNull() ?: 0.0
            else -> 0.0
        }
        if (host.isEmpty() || port !in 1..65535) null else TcpHint(host, port, priority)
    }

    /**
     * Start a TCP listener on an ephemeral local port and return the resulting
     * hint plus a handle that the engine can close on cancellation.
     */
    fun listen(config: TransitConfig): ListenerHandle {
        val server = ServerSocket(0, 50, InetSocketAddress("127.0.0.1", 0).address)
        server.soTimeout = 200
        val closed = AtomicBoolean(false)
        return ListenerHandle(server, closed)
    }

    class ListenerHandle internal constructor(
        private val server: ServerSocket,
        private val closed: AtomicBoolean,
    ) {
        val port: Int get() = server.localPort
        val host: String get() = "127.0.0.1"

        fun hint(): Map<String, Any?> = mapOf(
            "type" to "direct-tcp-v1",
            "hostname" to host,
            "port" to port,
            "priority" to 0.0,
        )

        /**
         * Accept sockets until [shouldStop] is true or the handle is closed.
         * Runs on the IO dispatcher; the engine cancels the surrounding scope.
         */
        suspend fun acceptLoop(
            scope: CoroutineScope,
            shouldStop: () -> Boolean,
            onSocket: (Socket) -> Unit,
        ) = withContext(Dispatchers.IO) {
            while (!closed.get() && !shouldStop() && isActive) {
                val socket = try {
                    server.accept()
                } catch (e: java.net.SocketTimeoutException) {
                    continue
                } catch (e: Exception) {
                    if (closed.get() || !isActive) break
                    // A transient accept failure should not abort the whole race.
                    continue
                }
                socket.tcpNoDelay = true
                socket.soTimeout = 30_000
                onSocket(socket)
            }
        }

        fun close() {
            if (closed.compareAndSet(false, true)) {
                try { server.close() } catch (_: Exception) { /* best effort */ }
            }
        }
    }

    /**
     * Connect to one direct hint. Returns a negotiated connection or throws.
     * Caller runs this in a coroutine so cancellation closes the socket.
     */
    suspend fun connectOutbound(
        hint: TcpHint,
        config: TransitConfig,
    ): Socket = withContext(Dispatchers.IO) {
        val socket = Socket()
        try {
            socket.tcpNoDelay = true
            socket.soTimeout = config.handshakeTimeoutMillis.coalesce()
            socket.connect(InetSocketAddress(hint.host, hint.port), config.connectTimeoutMillis.coalesce())
            socket
        } catch (e: Exception) {
            SocketIo.closeQuietly(socket)
            throw TransitError.NoConnection("direct ${hint.host}:${hint.port}: ${e.message ?: e.javaClass.simpleName}")
        }
    }

    /**
     * Perform the byte-exact role handshake on an already-connected socket.
     * Returns the raw peer handshake bytes for logging-free verification.
     */
    fun handshake(
        socket: Socket,
        keyDeriver: KeyDeriver,
        transitKey: SessionKey,
        isSender: Boolean,
        handshakeTimeoutMillis: Long,
    ) {
        socket.soTimeout = handshakeTimeoutMillis.coalesce()
        val mine = if (isSender) {
            TransitHandshake.senderHandshake(keyDeriver, transitKey)
        } else {
            TransitHandshake.receiverHandshake(keyDeriver, transitKey)
        }
        val expected = if (isSender) {
            TransitHandshake.receiverHandshake(keyDeriver, transitKey)
        } else {
            TransitHandshake.senderHandshake(keyDeriver, transitKey)
        }
        SocketIo.writeAll(socket, mine, "role handshake")
        val peer = SocketIo.readExactly(socket, expected.size, "peer handshake")
        if (!peer.contentEquals(expected)) {
            throw TransitError.HandshakeFailed("peer role handshake did not match expected bytes")
        }
    }

    /**
     * Sender-only decision step: first authenticated connection wins.
     * `sendGo = true` writes `go\n`; otherwise `nevermind\n` and caller closes.
     */
    fun decideSender(socket: Socket, isWinner: Boolean) {
        if (isWinner) {
            SocketIo.writeAll(socket, TransitHandshake.GO, "go")
        } else {
            SocketIo.writeAll(socket, TransitHandshake.NEVERMIND, "nevermind")
        }
    }

    /** Receiver-only decision step: await exactly `go\n`. */
    fun awaitGo(socket: Socket, timeoutMillis: Long) {
        socket.soTimeout = timeoutMillis.coalesce()
        val go = SocketIo.readLine(socket, maxChars = 32, what = "go decision")
        if (!go.contentEquals(TransitHandshake.GO)) {
            if (go.contentEquals(TransitHandshake.NEVERMIND)) {
                throw TransitError.HandshakeFailed("received nevermind on this connection")
            }
            throw TransitError.HandshakeFailed("expected go, got unexpected bytes")
        }
    }

    /** Socket timeout is an Int; clamp Long values to the valid range. */
    private fun Long.coalesce(): Int = when {
        this <= 0 -> 30_000
        this > Int.MAX_VALUE.toLong() -> Int.MAX_VALUE
        else -> toInt()
    }
}
