package wormhole.core.transit.lifecycle

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.withTimeout
import wormhole.core.crypto.api.KeyDeriver
import wormhole.core.crypto.api.SessionKey
import wormhole.core.crypto.api.Side
import wormhole.core.crypto.kdf.KeyDeriverImpl
import wormhole.core.mailbox.api.PhaseTransport
import wormhole.core.transit.api.TransitConfig
import wormhole.core.transit.api.TransitConnection
import wormhole.core.transit.api.TransitEngine
import wormhole.core.transit.api.TransitError
import wormhole.core.transit.api.TransitHints
import wormhole.core.transit.connection.ConnectionOrchestrator
import wormhole.core.transit.negotiation.HintExchange
import wormhole.core.transit.selection.HintSelector
import java.util.concurrent.atomic.AtomicBoolean

/** F1 engine against the frozen openSender/openReceiver -> TransitConnection contract. */
class TransitEngineImpl(
    private val keyDeriver: KeyDeriver = KeyDeriverImpl,
) : TransitEngine {
    private val machine = TransitStateMachine()
    val outcomes get() = machine.outcomes
    private val handler = CoroutineExceptionHandler { _, t ->
        machine.report(TransitStateMachine.AttemptOutcome.Kind.FAILED,
            "internal:${t.javaClass.simpleName}", TransitError.Internal("engine coroutine failed", t))
    }
    @Volatile private var scope: CoroutineScope? = null
    @Volatile private var orchestrator: ConnectionOrchestrator? = null
    private val closed = AtomicBoolean(false)

    override suspend fun openSender(
        phaseTransport: PhaseTransport, transitKey: SessionKey, mySide: Side,
        myHints: TransitHints, config: TransitConfig,
    ): TransitConnection = open(phaseTransport, transitKey, myHints, config, true)

    override suspend fun openReceiver(
        phaseTransport: PhaseTransport, transitKey: SessionKey, mySide: Side,
        myHints: TransitHints, config: TransitConfig,
    ): TransitConnection = open(phaseTransport, transitKey, myHints, config, false)

    private suspend fun open(
        phaseTransport: PhaseTransport, transitKey: SessionKey, myHints: TransitHints,
        config: TransitConfig, isSender: Boolean,
    ): TransitConnection {
        if (closed.get()) throw TransitError.Cancelled("engine closed")
        val engineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO + handler)
        scope = engineScope
        try {
            return withTimeout(config.totalTimeoutMillis) {
                phaseTransport.send("transit", HintExchange.encode(myHints))
                val peerHints = waitForPeerHints(phaseTransport, config)
                    ?: throw TransitError.NoConnection("peer did not publish transit hints")
                val selection = HintSelector.select(peerHints.hintsV1, config.useRelay)
                val runner = ConnectionOrchestrator(engineScope, machine, keyDeriver, config, isSender, transitKey)
                orchestrator = runner
                runner.race(selection.directHints, selection.relayTiers)
            }
        } catch (e: CancellationException) {
            val err = TransitError.Cancelled(e.message ?: "cancelled")
            machine.report(TransitStateMachine.AttemptOutcome.Kind.CANCELLED, "engine-cancelled", err)
            throw err
        } catch (e: TransitError) { throw e }
        catch (e: Exception) { throw TransitError.Internal("open failed", e) }
    }

    private suspend fun waitForPeerHints(phaseTransport: PhaseTransport, config: TransitConfig): TransitHints? {
        val deadline = System.currentTimeMillis() + config.totalTimeoutMillis
        while (System.currentTimeMillis() < deadline) {
            val msg = phaseTransport.receive()
            val parsed = HintExchange.parse(msg.plaintext)
            if (parsed?.transit != null) return parsed.transit
        }
        return null
    }

    override fun cancel(reason: String) {
        orchestrator?.cancel(reason)
        machine.report(TransitStateMachine.AttemptOutcome.Kind.CANCELLED, "cancel:$reason")
    }
    fun close() {
        if (!closed.compareAndSet(false, true)) return
        orchestrator?.close()
        scope?.cancel(CancellationException("transit engine closed"))
        scope = null
    }
    fun firstFailure(): TransitError? = orchestrator?.firstFailure() ?: machine.firstFailure()
}
