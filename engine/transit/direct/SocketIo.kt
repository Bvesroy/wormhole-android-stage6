package wormhole.core.transit.direct

import wormhole.core.transit.api.TransitError
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.Socket
import java.net.SocketTimeoutException

/**
 * Blocking-socket helpers shared by direct and relay transports.
 *
 * All operations run inside coroutine helpers that either dispatch to IO or
 * bound the socket timeouts, so cancellation is observed promptly: the engine
 * calls [closeQuietly] from `finally`/cancellation handlers. No global state.
 */
internal object SocketIo {

    /** Read exactly [n] bytes or throw a truncation error (EOF is fatal). */
    fun readExactly(socket: Socket, n: Int, what: String): ByteArray {
        val out = ByteArray(n)
        var off = 0
        while (off < n) {
            val count = try {
                socket.getInputStream().read(out, off, n - off)
            } catch (e: SocketTimeoutException) {
                throw TransitError.Timeout("timed out reading $what")
            } catch (e: IOException) {
                throw TransitError.Internal("I/O error reading $what", e)
            }
            if (count < 0) {
                throw TransitError.CorruptRecord("truncated $what: EOF after $off of $n bytes")
            }
            if (count == 0) {
                // A zero-length read on a blocking socket means EOF in practice;
                // avoid a spin loop.
                throw TransitError.CorruptRecord("truncated $what: no progress")
            }
            off += count
        }
        return out
    }

    /**
     * Read one ASCII line terminated by `\n` (max [maxChars] bytes), returning
     * bytes INCLUDING the newline. Used for short protocol replies such as
     * `ok\n` / `bad handshake\n` where the exact length is not known ahead.
     */
    fun readLine(socket: Socket, maxChars: Int = 128, what: String = "line"): ByteArray {
        val out = ByteArrayOutputStream()
        val one = ByteArray(1)
        while (out.size() < maxChars) {
            val n = try {
                socket.getInputStream().read(one)
            } catch (e: SocketTimeoutException) {
                throw TransitError.Timeout("timed out reading $what")
            } catch (e: IOException) {
                throw TransitError.Internal("I/O error reading $what", e)
            }
            if (n < 0) throw TransitError.CorruptRecord("truncated $what: EOF before newline")
            out.write(one[0].toInt())
            if (one[0] == '\n'.code.toByte()) return out.toByteArray()
        }
        throw TransitError.CorruptRecord("$what too long")
    }

    /** Write all bytes, refusing to silently drop partial writes. */
    fun writeAll(socket: Socket, bytes: ByteArray, what: String) {
        try {
            socket.getOutputStream().write(bytes)
            socket.getOutputStream().flush()
        } catch (e: IOException) {
            throw TransitError.Internal("I/O error writing $what", e)
        }
    }

    fun closeQuietly(socket: Socket?) {
        if (socket == null) return
        try { socket.close() } catch (_: Exception) { /* best effort */ }
    }
}
