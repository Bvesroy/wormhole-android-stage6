package io.wormhole.android.platform.engine

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import wormhole.core.crypto.api.AppId
import wormhole.core.crypto.api.SessionKey
import wormhole.core.crypto.api.Side
import wormhole.core.crypto.api.Verifier
import wormhole.core.crypto.kdf.KeyDeriverImpl
import wormhole.core.mailbox.api.AllocatedNameplate
import wormhole.core.mailbox.api.EstablishedSession
import wormhole.core.mailbox.api.MailboxConfig
import wormhole.core.mailbox.api.MailboxSession
import wormhole.core.mailbox.api.MailboxSessionFactory
import wormhole.core.mailbox.api.PhaseMessage
import wormhole.core.mailbox.api.PhaseTransport
import wormhole.core.mailbox.api.SessionState
import wormhole.core.mailbox.api.StateEvent
import java.util.concurrent.atomic.AtomicInteger

/**
 * Regression for the transit handshake timeout: the sender's deferred mailbox
 * handoff previously exposed the all-zero placeholder key from
 * `BoundSession.awaitEstablished()`, so its relay token could never match the
 * Python peer's token and the relay saw two "lonely" connections.
 */
class WormholeMailboxDriverTest {

    private val realKey = SessionKey(ByteArray(32) { (it + 1).toByte() })
    private val realSide = Side("a1b2c3d4e5f60718")

    private class FakeSession(
        private val key: SessionKey,
        private val side: Side,
    ) : MailboxSession {
        override val state: StateFlow<SessionState> = MutableStateFlow(SessionState.INITIALIZED)
        override val events = emptyFlow<StateEvent>()
        val awaitCalls = AtomicInteger(0)

        override suspend fun connectAndAllocate(): AllocatedNameplate =
            AllocatedNameplate("7", "7-alpha-beta")

        override suspend fun inputCode(code: String) = Unit

        override suspend fun awaitSession(): EstablishedSession {
            awaitCalls.incrementAndGet()
            return EstablishedSession(
                sessionKey = key,
                verifier = Verifier(ByteArray(32)),
                side = side,
                appId = AppId("test"),
                mailboxId = "mailbox-7",
                peerVersion = emptyMap(),
            )
        }

        override suspend fun sendPhase(phase: String, plaintext: ByteArray) = Unit
        override suspend fun receivePhase(): PhaseMessage = PhaseMessage("", "", ByteArray(0))
        override fun phaseTransport(): PhaseTransport = object : PhaseTransport {
            override suspend fun send(phase: String, plaintext: ByteArray) = Unit
            override suspend fun receive(): PhaseMessage = PhaseMessage("", "", ByteArray(0))
            override fun sessionKey(): SessionKey = key
        }
        override suspend fun close(mood: String) = Unit
        override fun cancel(reason: String?) = Unit
    }

    @Test
    fun deferredBoundAwaitEstablishedReturnsRealKeyAndSide() = runBlocking {
        val session = FakeSession(realKey, realSide)
        val driver = WormholeMailboxDriver(
            factory = object : MailboxSessionFactory {
                override fun create(config: MailboxConfig): MailboxSession = session
            },
        )
        var observedCode: String? = null
        val bound = driver.allocate { observedCode = it }

        val (key, side) = bound.awaitEstablished()

        assertEquals("7-alpha-beta", observedCode) // non-vacuity: sender path was taken
        assertArrayEquals(realKey.bytes, key.bytes)
        assertTrue("must not be the all-zero placeholder", key.bytes.any { it != 0.toByte() })
        assertEquals(realSide, side)
        assertEquals(1, session.awaitCalls.get()) // establishment is cached, not repeated

        val realToken = KeyDeriverImpl.transitRelayToken(key)
        assertEquals(KeyDeriverImpl.transitRelayToken(realKey), realToken)
        assertNotEquals(
            "a zero-derived relay token is the exact interop timeout signature",
            KeyDeriverImpl.transitRelayToken(SessionKey(ByteArray(32))),
            realToken,
        )
    }
}
