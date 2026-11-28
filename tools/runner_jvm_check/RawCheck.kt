import wormhole.core.mailbox.api.*
import wormhole.core.mailbox.session.MailboxSessionFactoryImpl
import kotlinx.coroutines.*
fun main() = runBlocking {
    val f = MailboxSessionFactoryImpl()
    val cfg = MailboxConfig(relayUrl="ws://127.0.0.1:4300/v1")
    val a = f.create(cfg)
    val alloc = a.connectAndAllocate()
    println("CODE=${alloc.code}")
    val f2 = MailboxSessionFactoryImpl()
    val b = f2.create(cfg)
    b.inputCode(alloc.code)
    println("INPUT_OK")
    val ea = async { a.awaitSession() }
    val eb = async { b.awaitSession() }
    println("A=${ea.await().side.value.take(4)} B=${eb.await().side.value.take(4)}")
}
