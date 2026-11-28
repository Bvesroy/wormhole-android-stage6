import io.wormhole.android.platform.engine.*
import wormhole.core.mailbox.api.MailboxConfig
import kotlinx.coroutines.*
fun main() = runBlocking {
    val cfg = MailboxConfig(relayUrl = "ws://127.0.0.1:4300/v1")
    val driver = WormholeMailboxDriver(cfg, establishmentTimeoutMillis = 45_000)
    println("driver created")
    try {
        var code=""
        val a = driver.allocate { code=it; println("CODE=$it") }
        println("ALLOCATED")
        println("JOINING code=$code")
        val d2 = WormholeMailboxDriver(cfg, establishmentTimeoutMillis = 45_000)
        val b = d2.join(code)
        println("JOINED")
        a.close(); b.close()
    } catch (e: Throwable) {
        println("ERR=${e.javaClass.simpleName}:${e.message}")
    }
}
