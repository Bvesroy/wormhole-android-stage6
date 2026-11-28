package wormhole.core.transfer.api

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withTimeout
import wormhole.core.transfer.protocol.RoutedPhaseTransport
import wormhole.core.crypto.api.AppId
import wormhole.core.crypto.api.KeyDeriver
import wormhole.core.crypto.kdf.KeyDeriverImpl
import wormhole.core.mailbox.api.PhaseTransport
import wormhole.core.transfer.directories.DirectoryTransferEngine
import wormhole.core.transfer.integrity.IntegrityVerifier
import wormhole.core.transfer.lifecycle.TransferController
import wormhole.core.transfer.progress.ProgressTracker
import wormhole.core.transfer.protocol.ApplicationMessage
import wormhole.core.transfer.streaming.StreamingEngine
import wormhole.core.transfer.validation.PathSafety
import wormhole.core.transit.api.TransitConfig
import wormhole.core.transit.api.TransitConnection
import wormhole.core.transit.api.TransitEngine
import wormhole.core.transit.api.TransitHints

/**
 * Integration lead's orchestrator: binds the verified mailbox/crypto/transit
 * layers to the transfer engine. Phase protocol (pinned upstream):
 *
 *   sender phase "0": {"transit": ...}
 *   sender phase "1": {"offer": {message|file|directory}}
 *   receiver phase "0": {"transit": ...}   (may be combined with answer)
 *   receiver phase "1": {"answer": {"file_ack|message_ack":"ok"}}
 *   ... transit connection + one stream + final JSON hash ACK ...
 *
 * Numeric phases are ordered by the Stage 3 PhaseTransport. Text transfers
 * use a final mailbox phase with the message content (see [sendText]).
 */
class TransferEngineImpl(
    private val context: TransferSessionContext,
    private val transitEngine: TransitEngine,
    private val keyDeriver: KeyDeriver = KeyDeriverImpl,
    private val config: TransferConfig = TransferConfig(),
) : TransferEngine {

    data class TransferConfig(
        val phaseTimeoutMillis: Long = 120_000,
        val transitConfig: TransitConfig = TransitConfig(),
        val bufferSize: Int = StreamingEngine.DEFAULT_BUFFER_SIZE,
    )

    companion object {
        const val TRANSIT_PHASE = "0"
        const val OFFER_PHASE = "1"
        const val ANSWER_PHASE = "1"
        val CLI_APP_ID = AppId("lothar.com/wormhole/text-or-file-xfer")
    }

    private val cancelled = java.util.concurrent.atomic.AtomicBoolean(false)
    private var activeConnection: TransitConnection? = null
    private var activeController: TransferController? = null
    private val _state = MutableStateFlow(TransferState.CREATED)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val routed = RoutedPhaseTransport(context.phaseTransport, scope)

    override fun state(): StateFlow<TransferState> = _state

    /** Releases the routing pump; call when the wormhole session ends. */
    fun close() = scope.cancel("transfer engine closed")

    override fun cancel(reason: String) {
        if (cancelled.compareAndSet(false, true)) {
            activeController?.cancel(reason)
            activeConnection?.close()
            transitEngine.cancel(reason)
        }
    }

    private fun tracker(files: List<Pair<String, Long>>): ProgressTracker =
        ProgressTracker(files.sumOf { it.second }, files)

    /** Emit progress snapshots to the caller at a bounded cadence. */
    private fun startProgressReporter(tracker: ProgressTracker, onProgress: (TransferProgress) -> Unit) {
        scope.launch {
            while (isActive) {
                onProgress(tracker.snapshot())
                delay(200L)
                if (tracker.snapshot().state.let {
                        it == TransferState.COMPLETED || it == TransferState.FAILED ||
                        it == TransferState.CANCELLED || it == TransferState.INTERRUPTED ||
                        it == TransferState.VERIFICATION_FAILED || it == TransferState.REJECTED
                    }) {
                    onProgress(tracker.snapshot())
                    break
                }
            }
        }
    }

    private fun controller(tracker: ProgressTracker): TransferController =
        TransferController(tracker) {
            activeConnection?.close()
            transitEngine.cancel("transfer cancelled")
        }.also {
            activeController = it
            scope.launch { it.state.collect { s -> _state.value = s } }
        }

    // ---- Sender -----------------------------------------------------------

    override suspend fun offer(
        offer: Offer,
        transitHintsProvider: () -> Map<String, Any?>,
    ): Answer = withTimeout(config.phaseTimeoutMillis) {
        val pt = routed.application
        if (!cancelled.get() && offer !is Offer.Text) {
            _state.value = TransferState.OFFERING
            pt.send(TRANSIT_PHASE, ApplicationMessage.transitMessage(hintsFrom(transitHintsProvider)))
        }
        pt.send(OFFER_PHASE, ApplicationMessage.offerMessage(offer))
        lastOffer = offer
        _state.value = TransferState.WAITING_FOR_ACCEPTANCE
        var result: Answer? = null
        while (result == null) {
            val msg = ApplicationMessage.parse(pt.receive().plaintext)
            msg.error?.let { result = Answer.Reject(it) }
            msg.answer?.let { result = it }
        }
        result!!
    }

    override suspend fun send(
        sources: List<TransferSource>,
        onProgress: (TransferProgress) -> Unit,
    ): TransferResult {
        val tracker = tracker(sources.map { it.displayName to it.size })
        startProgressReporter(tracker, onProgress)
        val ctrl = controller(tracker)
        return try {
            ctrl.update(TransferState.CONNECTING)
            val transitKey = keyDeriver.transitKey(context.sessionKey, CLI_APP_ID)
            val connection = transitEngine.openSender(
                routed.transit, transitKey, context.side,
                TransitHints(listOf("direct-tcp-v1", "relay-v1")), config.transitConfig,
            ).also { activeConnection = it }
            ctrl.update(TransferState.TRANSFERRING)
            if (sources.size != 1) {
                throw TransferError.UnsupportedContent("file transfers require exactly one stream; use directory offer for multiple files")
            }
            val result = StreamingEngine.send(sources.single(), connection, ctrl,
                StreamingEngine.Config(config.bufferSize))
            ctrl.update(TransferState.COMPLETED)
            TransferResult(
                TransferState.COMPLETED,
                listOf(CompletedFile(sources.single().displayName, result.bytes, result.localSha256)),
                result.localSha256,
                result.protocolHashVerified,
            )
        } catch (e: TransferError) {
            ctrl.fail(e)
            TransferResult(_state.value, emptyList(), null, false, e)
        } finally {
            activeConnection?.close(); activeConnection = null
        }
    }

    /** Text transfers send the message body in a final numeric phase after ack. */
    suspend fun sendText(message: String, onProgress: (TransferProgress) -> Unit): TransferResult {
        val ctrl = controller(tracker(emptyList()))
        return try {
            ctrl.update(TransferState.CONNECTING)
            routed.application.send("2", message.toByteArray(Charsets.UTF_8))
            ctrl.update(TransferState.COMPLETED)
            TransferResult(TransferState.COMPLETED, emptyList())
        } catch (e: TransferError) {
            ctrl.fail(e)
            TransferResult(_state.value, emptyList(), null, false, e)
        }
    }

    // ---- Receiver ---------------------------------------------------------

    override suspend fun receiveOffer(): Offer = withTimeout(config.phaseTimeoutMillis) {
        val pt = routed.application
        var result: Offer? = null
        while (result == null) {
            val msg = ApplicationMessage.parse(pt.receive().plaintext)
            msg.error?.let { throw TransferError.ProtocolViolation("peer error: $it") }
            msg.offer?.let {
                lastOffer = it
                result = it
            }
        }
        result!!
    }

    override suspend fun answer(
        answer: Answer,
        transitHintsProvider: () -> Map<String, Any?>,
    ) = withTimeout(config.phaseTimeoutMillis) {
        val pt = routed.application
        pt.send(TRANSIT_PHASE, ApplicationMessage.transitMessage(hintsFrom(transitHintsProvider)))
        pt.send(ANSWER_PHASE, ApplicationMessage.answerMessage(answer))
    }

    override suspend fun receive(
        resolver: DestinationResolver,
        onProgress: (TransferProgress) -> Unit,
    ): TransferResult {
        val pendingOffer = lastOffer ?: throw TransferError.ProtocolViolation("receiveOffer() must be called first")
        val entries = when (pendingOffer) {
            is Offer.Files -> pendingOffer.files.map { it.filename to it.filesize }
            is Offer.Directory -> listOf(pendingOffer.dirname to maxOf(0L, pendingOffer.zipsize))
            is Offer.Text -> emptyList()
        }
        val limits = PathSafety.Limits()
        entries.forEach { (name, size) -> PathSafety.validateRelativePath(name, limits); PathSafety.validateMetadataSize(size) }
        resolver.validateStructure(entries.map { TransferEntry(it.first, it.second) })
        val tracker = tracker(entries)
        startProgressReporter(tracker, onProgress)
        val ctrl = controller(tracker)
        return try {
            ctrl.update(TransferState.CONNECTING)
            val transitKey = keyDeriver.transitKey(context.sessionKey, CLI_APP_ID)
            val connection = transitEngine.openReceiver(
                routed.transit, transitKey, context.side,
                TransitHints(listOf("direct-tcp-v1", "relay-v1")), config.transitConfig,
            ).also { activeConnection = it }
            ctrl.update(TransferState.TRANSFERRING)
            val result = when (pendingOffer) {
                is Offer.Files -> {
                    if (pendingOffer.files.size != 1) throw TransferError.UnsupportedContent("multi-file requires directory offer")
                    val f = pendingOffer.files.single()
                    StreamingEngine.receive(resolver.resolve(f.filename, f.filesize), f.filesize, connection, ctrl,
                        StreamingEngine.Config(config.bufferSize))
                }
                is Offer.Directory -> {
                    val root = resolver.localRoot()
                        ?: throw TransferError.UnsupportedContent("directory receive requires a filesystem root; SAF tree extraction must be provided by the platform adapter")
                    DirectoryTransferEngine.receiveZip(
                        java.io.File(root, pendingOffer.dirname),
                        pendingOffer.zipsize, connection, ctrl,
                        StreamingEngine.Config(config.bufferSize),
                    )
                }
                is Offer.Text -> throw TransferError.UnsupportedContent("text transfers handled by receiveText()")
            }
            ctrl.update(TransferState.COMPLETED)
            TransferResult(TransferState.COMPLETED, listOf(CompletedFile(pendingOffer.javaClass.simpleName, result.bytes, result.localSha256)), result.localSha256, result.protocolHashVerified)
        } catch (e: TransferError) {
            ctrl.fail(e)
            TransferResult(_state.value, emptyList(), null, false, e)
        } finally {
            activeConnection?.close(); activeConnection = null
        }
    }

    suspend fun receiveText(onProgress: (TransferProgress) -> Unit): String = withTimeout(config.phaseTimeoutMillis) {
        val body = routed.application.receive().plaintext.toString(Charsets.UTF_8)
        body
    }

    private var lastOffer: Offer? = null
    init {
        // receiveOffer caches the parsed offer for receive()
    }

    private fun hintsFrom(provider: () -> Map<String, Any?>): TransitHints {
        val map = provider()
        @Suppress("UNCHECKED_CAST")
        val abilities = (map["abilities-v1"] as? List<String>) ?: listOf("direct-tcp-v1", "relay-v1")
        @Suppress("UNCHECKED_CAST")
        val hints = (map["hints-v1"] as? List<Map<String, Any?>>) ?: emptyList()
        return TransitHints(abilities, hints)
    }
}
