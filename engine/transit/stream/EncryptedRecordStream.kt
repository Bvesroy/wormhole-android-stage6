package wormhole.core.transit.stream

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import wormhole.core.crypto.api.TransitCrypto
import wormhole.core.crypto.transit.TransitHandshake
import wormhole.core.transit.api.TransitConnection
import wormhole.core.transit.api.TransitError
import wormhole.core.transit.direct.SocketIo
import java.net.Socket
import java.util.concurrent.atomic.AtomicBoolean

/**
 * One authenticated transit connection: owns exactly ONE [TransitCrypto]
 * instance (with independent send/receive nonce counters) and one TCP socket.
 *
 * ## Framing (normative, verified against `transit.py:216-250`)
 * ```
 * frame := length(4 raw bytes) || blob
 * length = unhexlify(f"{len(blob):08x}")  // 4 bytes encoding 8 lowercase hex chars
 * blob   = nonce(24) || ct+tag            // layout delegated to TransitCrypto
 * ```
 * On receive, upstream computes `int(hexlify(prefix4),16)` — i.e. the four raw
 * bytes are the decoded form of an 8-char lowercase big-endian hex string.
 * We reproduce that: bytes→lowercase-hex→parseInt, then read exactly that many
 * blob bytes and hand the complete frame to [TransitCrypto.decryptRecord],
 * which enforces nonce sequence and authentication.
 *
 * Defenses:
 *  - [MAX_BLOB_BYTES] bounds the declared length BEFORE allocation, preventing
 *    memory exhaustion from a hostile length prefix.
 *  - EOF mid-frame is a [TransitError.CorruptRecord] (truncation), never a
 *    silent short read.
 *  - Writes delegate entirely to [TransitCrypto.encryptRecord] so framing and
 *    nonces stay in the verified crypto layer.
 *  - `close()` is idempotent and safe from cancellation handlers.
 */
class SocketTransitConnection(
    private val socket: Socket,
    override val crypto: TransitCrypto,
    private val maxBlobBytes: Int = DEFAULT_MAX_BLOB_BYTES,
) : TransitConnection {

    private val closed = AtomicBoolean(false)

    companion object {
        /** 64 MiB upper bound on an inbound encrypted blob (DoS guard). */
        const val DEFAULT_MAX_BLOB_BYTES: Int = 64 * 1024 * 1024
        private val HEX = "0123456789abcdef".toCharArray()
    }

    override val isClosed: Boolean get() = closed.get()

    override suspend fun writeRecord(plaintext: ByteArray) {
        checkOpen()
        val framed = crypto.encryptRecord(plaintext)
        withContext(Dispatchers.IO) {
            SocketIo.writeAll(socket, framed, "record frame")
        }
    }

    override suspend fun readRecord(): ByteArray = withContext(Dispatchers.IO) {
        checkOpen()
        // 1) exactly 4 raw length bytes
        val prefix = SocketIo.readExactly(socket, 4, "record length prefix")
        val sb = StringBuilder(8)
        for (b in prefix) {
            val v = b.toInt() and 0xff
            sb.append(HEX[v ushr 4]).append(HEX[v and 0x0f])
        }
        val blobLength = try {
            sb.toString().toLong(16)
        } catch (e: NumberFormatException) {
            throw TransitError.CorruptRecord("invalid record length prefix")
        }
        if (blobLength < 40L) {
            throw TransitError.CorruptRecord("record shorter than SecretBox overhead")
        }
        if (blobLength > maxBlobBytes.toLong() || blobLength > Int.MAX_VALUE.toLong() - 4L) {
            throw TransitError.CorruptRecord("record length exceeds bound")
        }
        // 2) exactly blobLength bytes; EOF is fatal
        val blob = SocketIo.readExactly(socket, blobLength.toInt(), "record body")
        val frame = ByteArray(4 + blob.size)
        System.arraycopy(prefix, 0, frame, 0, 4)
        System.arraycopy(blob, 0, frame, 4, blob.size)
        // 3) verified crypto (nonce equality + MAC)
        try {
            crypto.decryptRecord(frame)
        } catch (e: TransitError) {
            throw e
        } catch (e: Exception) {
            throw TransitError.CorruptRecord("decrypt failed: ${e.message ?: e.javaClass.simpleName}")
        }
    }

    override suspend fun sendGo() {
        checkOpen()
        SocketIo.writeAll(socket, TransitHandshake.GO, "go")
    }

    override suspend fun sendNevermind() {
        checkOpen()
        SocketIo.writeAll(socket, TransitHandshake.NEVERMIND, "nevermind")
    }

    override fun close() {
        if (closed.compareAndSet(false, true)) {
            SocketIo.closeQuietly(socket)
        }
    }

    /** Raw socket accessor for the engine's loser cleanup (not public API). */
    internal fun rawSocket(): Socket = socket

    private fun checkOpen() {
        if (closed.get()) throw TransitError.Internal("connection is closed")
    }
}
