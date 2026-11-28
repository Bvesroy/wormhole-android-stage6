import kotlinx.coroutines.*
import wormhole.core.crypto.api.SessionKey
import wormhole.core.mailbox.api.*
import wormhole.core.mailbox.session.MailboxSessionFactoryImpl
import wormhole.core.transfer.api.*
import wormhole.core.transfer.files.*
import wormhole.core.transit.TransitEngineFactory
import wormhole.core.transit.api.TransitConfig
import java.io.*

private class SessionPhaseTransport(
    private val session: MailboxSession,
    private val key: SessionKey,
) : PhaseTransport {
    override suspend fun send(phase: String, plaintext: ByteArray) = session.sendPhase(phase, plaintext)
    override suspend fun receive(): PhaseMessage = session.receivePhase()
    override fun sessionKey(): SessionKey = key
}

fun main(args: Array<String>) = runBlocking {
    val mb = args.getOrNull(0) ?: "ws://127.0.0.1:4300/v1"
    val trHost = args.getOrNull(1) ?: "127.0.0.1"
    val trPort = args.getOrNull(2)?.toIntOrNull() ?: 4301
    val factory = MailboxSessionFactoryImpl()
    val config = MailboxConfig(relayUrl = mb)
    val senderSession = factory.create(config)
    val allocated = senderSession.connectAndAllocate()
    println("CODE_ALLOCATED=yes")
    val receiverSession = factory.create(config)
    receiverSession.inputCode(allocated.code)
    val senderDeferred = async { senderSession.awaitSession() }
    val receiverDeferred = async { receiverSession.awaitSession() }
    val senderEst = senderDeferred.await()
    val receiverEst = receiverDeferred.await()
    println("SESSIONS_ESTABLISHED=yes")
    val tcfg = TransferEngineImpl.TransferConfig(transitConfig = TransitConfig(relayHost = trHost, relayPort = trPort))
    val senderEngine = TransferEngineImpl(
        TransferSessionContext(SessionPhaseTransport(senderSession, senderEst.sessionKey), senderEst.sessionKey, senderEst.side, true),
        TransitEngineFactory.create(), config = tcfg,
    )
    val receiverEngine = TransferEngineImpl(
        TransferSessionContext(SessionPhaseTransport(receiverSession, receiverEst.sessionKey), receiverEst.sessionKey, receiverEst.side, false),
        TransitEngineFactory.create(), config = tcfg,
    )
    val payload = ByteArray(262_144) { (it % 251).toByte() }
    val root = java.nio.file.Files.createTempDirectory("enginecheck-").toFile()
    val hints = { mapOf("abilities-v1" to listOf("direct-tcp-v1", "relay-v1"), "hints-v1" to emptyList<Map<String, Any?>>()) }
    val rj = async {
        val offer = receiverEngine.receiveOffer()
        println("OFFER_ITEMS=" + (offer as? Offer.Files)?.files?.size)
        receiverEngine.answer(Answer.AcceptFile, hints)
        receiverEngine.receive(FileSystemDestinationResolver(root, conflictPolicy = FileDestination.ConflictPolicy.UNIQUE)) {}
    }
    val answer = senderEngine.offer(Offer.file("p.bin", payload.size.toLong()), hints)
    println("ANSWER=$answer")
    val sr = senderEngine.send(listOf(object : TransferSource {
        override val displayName = "p.bin"
        override val size = payload.size.toLong()
        override fun open(): InputStream = ByteArrayInputStream(payload)
    })) {}
    val rr = rj.await()
    println("SENDER_STATE=${sr.state} VERIFIED=${sr.protocolHashVerified}")
    println("RECEIVER_STATE=${rr.state} VERIFIED=${rr.protocolHashVerified}")
    val got = gotFile(root)
    println("BYTES_MATCH=" + (got != null && got.readBytes().contentEquals(payload)))
    val ok = got != null && got.readBytes().contentEquals(payload) &&
        sr.state == TransferState.COMPLETED && rr.state == TransferState.COMPLETED &&
        sr.protocolHashVerified && rr.protocolHashVerified
    println("RESULT=" + if (ok) "PASS" else "FAIL")
    senderEngine.close(); receiverEngine.close()
    senderSession.close(); receiverSession.close()
}

private fun gotFile(root: File): File? = root.walkTopDown().firstOrNull { it.isFile }
