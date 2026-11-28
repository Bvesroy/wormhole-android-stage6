package wormhole.core.transit.relay

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import wormhole.core.crypto.api.KeyDeriver
import wormhole.core.crypto.api.SessionKey
import wormhole.core.crypto.transit.TransitHandshake
import wormhole.core.transit.api.TransitConfig
import wormhole.core.transit.api.TransitError
import wormhole.core.transit.direct.SocketIo
import java.net.InetSocketAddress
import java.net.Socket
import java.security.SecureRandom

/**
 * Relay transport: TCP connect to a `relay-v1` sub-hint, present the sided
 * relay handshake, await `ok\n`, then perform the ordinary role handshake
 * through the relay's byte pipe.
 *
 * Sided handshake (verified against relay regex `transit_server.py:90-95`):
 * ```
 * please relay <64 hex token> for side <16 hex random>\n
 * ```
 * The side bytes come from a fresh [SecureRandom] per attempt (8 bytes,
 * `bytes_to_hexstr(os.urandom(8))` upstream) — no global mutable state.
 *
 * Relay replies are byte-exact: `ok\n` on successful pairing, or
 * `bad handshake\n` / `impatient\n` on failure.
 */
object RelayConnector {

    data class RelayHint(val host: String, val port: Int, val priority: Double = 0.0)

    /** Parse relay sub-hints from a `relay-v1` entry in the peer's hints list. */
    fun parseHints(hints: List<Map<String, Any?>>): List<RelayHint> {
        val out = ArrayList<RelayHint>()
        for (h in hints) {
            if ((h["type"] as? String) != "relay-v1") continue
            val nested = h["hints"] as? List<*> ?: continue
            for (inner in nested) {
                if (inner !is Map<*, *>) continue
                @Suppress("UNCHECKED_CAST")
                val im = inner as Map<String, Any?>
                if ((im["type"] as? String) != "direct-tcp-v1") continue
                val host = im["hostname"] as? String ?: im["host"] as? String ?: continue
                val port = when (val p = im["port"]) {
                    is Number -> p.toInt()
                    is String -> p.toIntOrNull()
                    else -> null
                } ?: continue
                val priority = when (val p = im["priority"]) {
                    is Number -> p.toDouble()
                    else -> 0.0
                }
                if (host.isNotEmpty() && port in 1..65535) {
                    out.add(RelayHint(host, port, priority))
                }
            }
        }
        return out
    }

    /** Generate 8 secure random bytes as 16 lowercase hex chars (fresh per call). */
    fun newSideHex(): String {
        val bytes = ByteArray(8)
        SecureRandom().nextBytes(bytes)
        val chars = "0123456789abcdef".toCharArray()
        val out = CharArray(16)
        for (i in bytes.indices) {
            val v = bytes[i].toInt() and 0xff
            out[2 * i] = chars[v ushr 4]
            out[2 * i + 1] = chars[v and 0x0f]
        }
        return String(out)
    }

    /** Fallback hint from config when the peer supplied no relay hints. */
    fun defaultHint(config: TransitConfig): RelayHint = RelayHint(config.relayHost, config.relayPort)

    /**
     * Connect to the relay, send the sided handshake, and wait for `ok\n`.
     * Returns the connected socket positioned at the start of role handshake.
     */
    suspend fun connectAndPair(
        hint: RelayHint,
        keyDeriver: KeyDeriver,
        transitKey: SessionKey,
        config: TransitConfig,
    ): Socket = withContext(Dispatchers.IO) {
        val socket = Socket()
        try {
            socket.tcpNoDelay = true
            socket.soTimeout = config.connectTimeoutMillis.coalesce()
            socket.connect(InetSocketAddress(hint.host, hint.port), config.connectTimeoutMillis.coalesce())
            socket.soTimeout = config.handshakeTimeoutMillis.coalesce()

            val sideHex = newSideHex()
            val relayHello = TransitHandshake.sidedRelayHandshake(keyDeriver, transitKey, sideHex)
            SocketIo.writeAll(socket, relayHello, "relay handshake")

            val reply = SocketIo.readLine(socket, what = "relay reply")
            if (!reply.contentEquals(TransitHandshake.OK)) {
                val detail = when {
                    reply.contentEquals(TransitHandshake.BAD_HANDSHAKE) -> "bad handshake"
                    reply.contentEquals(TransitHandshake.IMPATIENT) -> "impatient"
                    else -> "unexpected relay reply"
                }
                throw TransitError.RelayFailed(detail)
            }
            socket
        } catch (e: TransitError) {
            SocketIo.closeQuietly(socket)
            throw e
        } catch (e: Exception) {
            SocketIo.closeQuietly(socket)
            throw TransitError.RelayFailed("connect ${hint.host}:${hint.port}: ${e.message ?: e.javaClass.simpleName}")
        }
    }

    private fun Long.coalesce(): Int = when {
        this <= 0 -> 30_000
        this > Int.MAX_VALUE.toLong() -> Int.MAX_VALUE
        else -> toInt()
    }
}
