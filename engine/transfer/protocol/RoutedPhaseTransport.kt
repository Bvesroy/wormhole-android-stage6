package wormhole.core.transfer.protocol

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import wormhole.core.mailbox.api.PhaseMessage
import wormhole.core.mailbox.api.PhaseTransport
import wormhole.core.transfer.api.TransferError
import java.util.concurrent.atomic.AtomicInteger

/**
 * Demultiplexes the ordered numeric phase stream by application JSON key so
 * the transfer orchestrator and the transit engine can both consume the same
 * mailbox stream without losing or duplicating messages.
 *
 * Original protocol: all application messages are numeric-phase JSON dicts
 * with keys `transit`, `offer`, `answer`, `error` (possibly co-located).
 * Writes are serialized through one atomic numeric counter so both consumers
 * share a single ordered phase sequence.
 */
class RoutedPhaseTransport(
    private val delegate: PhaseTransport,
    scope: CoroutineScope,
) {
    private val appChannel = Channel<PhaseMessage>(64)
    private val transitChannel = Channel<PhaseMessage>(64)
    private val writeMutex = Mutex()
    private val nextPhase = AtomicInteger(0)

    init {
        scope.launch {
            try {
                while (true) {
                    val msg = delegate.receive()
                    val parsed = try {
                        ApplicationMessage.parse(msg.plaintext)
                    } catch (e: TransferError) {
                        null
                    }
                    if (parsed?.transit != null) transitChannel.send(msg)
                    if (parsed?.offer != null || parsed?.answer != null || parsed?.error != null) appChannel.send(msg)
                    // A phase with no recognized key is ignored (upstream does the same).
                }
            } catch (e: Exception) {
                appChannel.close(e)
                transitChannel.close(e)
            }
        }
    }

    /** View used by the transfer orchestrator (offer/answer/error). */
    val application: PhaseTransport = object : PhaseTransport {
        override suspend fun send(phase: String, plaintext: ByteArray) = write(plaintext)
        override suspend fun receive(): PhaseMessage = appChannel.receive()
        override fun sessionKey() = delegate.sessionKey()
    }

    /** View used by the transit engine (transit hints). */
    val transit: PhaseTransport = object : PhaseTransport {
        override suspend fun send(phase: String, plaintext: ByteArray) = write(plaintext)
        override suspend fun receive(): PhaseMessage = transitChannel.receive()
        override fun sessionKey() = delegate.sessionKey()
    }

    private suspend fun write(plaintext: ByteArray) = writeMutex.withLock {
        delegate.send(nextPhase.getAndIncrement().toString(), plaintext)
    }
}
