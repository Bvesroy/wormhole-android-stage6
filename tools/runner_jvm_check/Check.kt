import io.wormhole.android.platform.engine.*
import wormhole.core.mailbox.api.MailboxConfig
import wormhole.core.transit.api.TransitConfig
import java.io.*
import kotlinx.coroutines.*
import java.security.MessageDigest

private class FS(override val displayName: String, private val data: ByteArray) : EngineSource {
    override val size: Long get() = data.size.toLong()
    override fun open(): InputStream = ByteArrayInputStream(data)
}
private class Sink(override val displayName: String, val file: File) : EngineSink {
    override fun open(): OutputStream = file.outputStream()
    override fun publish() = Unit
    override fun discard() { file.delete() }
}
fun main() = runBlocking {
    val mb = MailboxConfig(relayUrl = "wss://relay.magic-wormhole.io/v1")
    val tc = TransitConfig()
    val sender = WormholeEngineRunner({ WormholeMailboxDriver(mb) }, transitConfig = tc)
    val receiver = WormholeEngineRunner({ WormholeMailboxDriver(mb) }, transitConfig = tc)
    var code = ""
    println("STEP=prepareSend")
    val sp = sender.prepareSend("s") { code = it }
    println("CODE=$code")
    println("STEP=prepareReceive rp start")
    val rp = receiver.prepareReceive("r", code)
    println("STEP=both established")
    val data = ByteArray(65536) { (it % 251).toByte() }
    val out = File.createTempFile("runner-", ".bin")
    val rj = async {
        val offer = receiver.awaitOffer(rp)
        println("OFFER=${offer.itemCount} bytes=${offer.totalBytes}")
        println("STEP=receiver answering")
        val dest = object : EngineDestination {
            override fun resolve(relativePath: String, expectedSize: Long): EngineSink = Sink(relativePath, out)
        }
        receiver.acceptAndReceive(rp, dest) { a, b -> }
        println("STEP=receiver receive done")
    }
    println("STEP=sender.send starting")
    val answer = sender.send(sp, listOf(FS("payload.bin", data))) { a, b -> }
    println("STEP=sender.send done")
    val rr = rj.await()
    println("STEP=receiver done")
    val sha = MessageDigest.getInstance("SHA-256").digest(data).joinToString("") { "%02x".format(it) }
    val got = MessageDigest.getInstance("SHA-256").digest(out.readBytes()).joinToString("") { "%02x".format(it) }
    println("SENT_OK=$answer RECV_OK=$rr MATCH=${sha == got}")
    println("RESULT=" + if (sha == got) "PASS" else "FAIL")
}
