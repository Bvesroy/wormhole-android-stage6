package wormhole.core.mailbox.session

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import wormhole.core.crypto.api.CodeCodec
import wormhole.core.crypto.code.CodeCodecImpl
import wormhole.core.mailbox.api.AllocatedNameplate
import wormhole.core.mailbox.api.MailboxConfig
import wormhole.core.mailbox.api.MailboxError
import wormhole.core.mailbox.api.MailboxSession
import wormhole.core.mailbox.api.MailboxSessionFactory
import wormhole.core.mailbox.api.MessageDispatcher
import wormhole.core.mailbox.api.OutboundCommand
import wormhole.core.mailbox.api.ServerEvent
import wormhole.core.mailbox.allocation.AllocationResult
import wormhole.core.mailbox.allocation.NameplateAllocator
import wormhole.core.mailbox.recovery.PendingMessageQueue
import wormhole.core.mailbox.recovery.ReconnectPolicy
import wormhole.core.mailbox.websocket.MessageDispatcherImpl
import wormhole.core.mailbox.websocket.OkHttpMailboxTransport
import wormhole.core.crypto.api.Side
import java.security.SecureRandom

/**
 * Production [MailboxSessionFactory] (J1 re-review finding #3).
 *
 * Builds a full, per-session Stage 3 engine from the concrete implementations:
 * [OkHttpMailboxTransport] (TLS defaults untouched), [MessageDispatcherImpl]
 * (strict pinned wire shapes), [NameplateAllocator] with G1's single-owner
 * [PendingMessageQueue], [SessionStateMachine], and [ReconnectPolicy] (held for
 * the session's retry path). Stage 4 obtains a session purely through the
 * frozen API — no test adapter required.
 *
 * Each `create(config)` produces fully isolated instances: its own coroutine
 * scope, side id, transport, dispatcher, allocator and state machine. No global
 * mutable state is shared.
 */
class MailboxSessionFactoryImpl(
    private val codec: CodeCodec = CodeCodecImpl(),
    private val secureRandom: SecureRandom = SecureRandom(),
) : MailboxSessionFactory {

    /** Parent scope for transport-owned coroutines; one per session. */
    private val sessions = mutableListOf<CoroutineScope>()

    override fun create(config: MailboxConfig): MailboxSession {
        val sessionScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        synchronized(sessions) { sessions.add(sessionScope) }

        // Shared dispatcher: the allocator emits commands into it, and the
        // coordinator drains it. One owner per session, no cross-talk.
        val dispatcher: MessageDispatcher = MessageDispatcherImpl(
            maxQueueSize = config.maxQueueSize,
            secureRandom = secureRandom,
        )
        val transport = OkHttpMailboxTransport(sessionScope)
        val pendingQueue = PendingMessageQueue(config.maxQueueSize)
        val allocator = NameplateAllocator(
            codec = codec,
            send = { command -> dispatcher.enqueue(command) },
            wordlist = wormhole.core.crypto.code.PgpWordList.INSTANCE,
            random = secureRandom,
            wordCount = 2,
            pendingQueue = pendingQueue,
        )
        val machine = SessionStateMachine()
        val reconnectPolicy = ReconnectPolicy()

        // Cache the allocator's `allocated` result for the coordinator's
        // `awaitCodeReady()` hook (the pump also routes the same event).
        val cached = AllocatorOutcomeCache()
        val ops = ConcreteAllocatorOps(allocator, cached)

        val session = MailboxSessionImpl(
            config = config,
            transport = transport,
            dispatcher = dispatcher,
            allocator = ops,
            machine = machine,
            codec = codec,
            side = Side(sideHex()),
            random = secureRandom,
            scope = sessionScope,
        )
        // Keep the policy reachable for the session's retry path without a new
        // API surface; it is per-session and never shared.
        session.attachReconnectPolicy(reconnectPolicy)
        return session
    }

    private fun sideHex(): String {
        val bytes = ByteArray(5)
        secureRandom.nextBytes(bytes)
        return bytes.joinToString("") { "%02x".format(it) }
    }

    /** Caches the CodeReady/Failed outcome produced by an `allocated` event. */
    private class AllocatorOutcomeCache {
        private val mutex = Mutex()
        private var last: MailboxSessionImpl.AllocatorResult = MailboxSessionImpl.AllocatorResult.NoOp

        suspend fun set(result: MailboxSessionImpl.AllocatorResult) = mutex.withLock { last = result }
        suspend fun get(): MailboxSessionImpl.AllocatorResult = mutex.withLock { last }
    }

    /** Adapts the concrete `NameplateAllocator` to the coordinator's ops. */
    private class ConcreteAllocatorOps(
        private val allocator: NameplateAllocator,
        private val cache: AllocatorOutcomeCache,
    ) : MailboxSessionImpl.AllocatorOps {
        private suspend fun map(result: AllocationResult): MailboxSessionImpl.AllocatorResult =
            when (result) {
                AllocationResult.NoOp -> MailboxSessionImpl.AllocatorResult.NoOp
                is AllocationResult.CodeReady ->
                    MailboxSessionImpl.AllocatorResult.CodeReady(result.allocated)
                        .also { cache.set(it) }
                is AllocationResult.MailboxReady ->
                    MailboxSessionImpl.AllocatorResult.MailboxReady(result.mailbox)
                AllocationResult.CodeConsumed -> MailboxSessionImpl.AllocatorResult.NoOp
                is AllocationResult.Failed ->
                    MailboxSessionImpl.AllocatorResult.Failed(result.error)
                        .also { cache.set(it) }
            }

        override suspend fun allocate(length: Int): MailboxSessionImpl.AllocatorResult =
            map(allocator.allocate(length))

        override suspend fun inputCode(code: String): MailboxSessionImpl.AllocatorResult =
            map(allocator.inputCode(code))

        override suspend fun onServerEvent(event: ServerEvent): MailboxSessionImpl.AllocatorResult =
            map(allocator.onServerEvent(event))

        override suspend fun onServerError(error: MailboxError): MailboxSessionImpl.AllocatorResult =
            map(allocator.onServerError(error))

        override suspend fun onConnected(): MailboxSessionImpl.AllocatorResult =
            map(allocator.onConnected())

        override fun onLost() = allocator.onLost()

        override suspend fun addPhase(
            phase: String,
            bodyHex: String,
            id: String,
        ): MailboxSessionImpl.AllocatorResult = map(allocator.addPhase(phase, bodyHex, id))

        override suspend fun close(): MailboxSessionImpl.AllocatorResult = map(allocator.close())

        override suspend fun awaitCodeReady(): MailboxSessionImpl.AllocatorResult = cache.get()
    }
}
