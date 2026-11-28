package wormhole.core.transfer.streaming

import wormhole.core.transfer.api.TransferDestination
import wormhole.core.transfer.api.TransferError
import wormhole.core.transfer.api.TransferSource
import wormhole.core.transfer.integrity.FinalHashAck
import wormhole.core.transfer.integrity.IntegrityVerifier
import wormhole.core.transfer.lifecycle.TransferController
import wormhole.core.transit.api.TransitConnection
import java.io.EOFException
import java.io.InputStream
import java.io.OutputStream

/**
 * Bounded-memory streaming over a verified transit connection.
 *
 * Wire model (verified from upstream): one wormhole transfer carries ONE
 * transit byte stream — a single file, or a streamed ZIP for a directory
 * (multiple files are NOT sent as independent transit streams). The receiver
 * sends the final `sha256: <hex>` ACK over the same transit pipe.
 *
 * A fixed reusable buffer (default 64 KiB) is used; no whole-file loading.
 * Progress counts bytes accepted by the output sink.
 */
object StreamingEngine {
    const val DEFAULT_BUFFER_SIZE = 64 * 1024
    const val MAX_RECORD_SIZE = 64 * 1024 * 1024

    data class Config(val bufferSize: Int = DEFAULT_BUFFER_SIZE, val maxRecordSize: Int = MAX_RECORD_SIZE) {
        init {
            require(bufferSize in 1024..MAX_RECORD_SIZE) { "invalid buffer size" }
            require(maxRecordSize <= MAX_RECORD_SIZE) { "invalid record size" }
        }
    }

    data class StreamResult(val bytes: Long, val localSha256: String, val protocolHashVerified: Boolean)

    /**
     * Sender: stream [source] as transit records, then await and verify the
     * original final hash ACK. The digest is computed incrementally over the
     * exact bytes sent.
     */
    suspend fun send(
        source: TransferSource,
        connection: TransitConnection,
        controller: TransferController,
        config: Config = Config(),
    ): StreamResult {
        controller.checkCancelled()
        controller.progress.fileStarted(source.displayName)
        val buffer = ByteArray(config.bufferSize)
        val verifier = IntegrityVerifier(source.size)
        var input: InputStream? = null
        try {
            input = source.open()
            while (true) {
                controller.checkCancelled()
                val n = input.read(buffer)
                if (n < 0) break
                if (n == 0) continue
                connection.writeRecord(buffer.copyOf(n))
                verifier.update(buffer, 0, n)
                controller.progress.recordBytes(source.displayName, n.toLong())
            }
            if (source.size >= 0) {
                if (verifier.verifiedBytes() != source.size) throw TransferError.TruncatedTransfer(source.size, verifier.verifiedBytes())
                verifier.verifyLength()
            }
            val hash = verifier.verifyHash(null)
            controller.progress.fileCompleted(source.displayName)
            // Original protocol: receiver sends `{"ack":"ok","sha256":...}` via transit.
            controller.checkCancelled()
            val ack = try {
                connection.readRecord()
            } catch (e: EOFException) {
                throw TransferError.VerificationFailed("peer closed before sending final ACK")
            }
            val received = FinalHashAck.parse(ack)
                ?: throw TransferError.VerificationFailed("malformed final hash ACK")
            if (!received.equals(hash, ignoreCase = true)) {
                throw TransferError.VerificationFailed("final hash ACK mismatch")
            }
            return StreamResult(verifier.verifiedBytes(), hash, true)
        } catch (e: EOFException) {
            throw TransferError.TruncatedTransfer(source.size, controller.progress.snapshot().bytesTransferred)
        } finally {
            input?.close()
        }
    }

    /** Receiver: stream transit records into [destination] until EOF, then send final hash ACK. */
    suspend fun receive(
        destination: TransferDestination,
        expectedSize: Long,
        connection: TransitConnection,
        controller: TransferController,
        config: Config = Config(),
    ): StreamResult {
        controller.checkCancelled()
        controller.progress.fileStarted(destination.displayName)
        val verifier = IntegrityVerifier(if (expectedSize >= 0) expectedSize else -1)
        var output: OutputStream? = null
        try {
            output = destination.open()
            while (true) {
                controller.checkCancelled()
                val record = try {
                    connection.readRecord()
                } catch (e: EOFException) {
                    break // clean end of record stream
                } catch (e: wormhole.core.transit.api.TransitError.CorruptRecord) {
                    // SocketIo maps a clean peer close (EOF at a record boundary)
                    // to CorruptRecord. Accept it as end-of-stream only when no
                    // partial frame was consumed; mid-frame truncation stays fatal.
                    if (e.detail.startsWith("truncated record length prefix: EOF after 0 of") ||
                        e.detail.startsWith("truncated record length prefix: no progress")) break
                    throw e
                } catch (e: wormhole.core.transit.api.TransitError.Timeout) {
                    if (e.detail.contains("record length prefix")) break
                    throw e
                }
                if (record.isEmpty()) continue
                if (record.size > config.maxRecordSize) throw TransferError.ResourceLimitExceeded("record too large")
                output.write(record)
                verifier.update(record)
                controller.progress.recordBytes(destination.displayName, record.size.toLong())
                // Original protocol: the offered size bounds the stream. Stop
                // as soon as it is reached instead of waiting for EOF (which
                // would deadlock: the sender waits for our ACK before closing).
                if (expectedSize >= 0 && verifier.verifiedBytes() >= expectedSize) break
            }
            output.flush()
            if (expectedSize >= 0) verifier.verifyLength()
            val hash = verifier.verifyHash(null)
            controller.progress.fileCompleted(destination.displayName)
            connection.writeRecord(FinalHashAck.format(hash))
            val result = StreamResult(verifier.verifiedBytes(), hash, true)
            destination.publish()
            return result
        } catch (e: TransferError) {
            destination.discard()
            throw e
        } finally {
            output?.close()
        }
    }
}
