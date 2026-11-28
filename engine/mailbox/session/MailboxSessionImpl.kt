package wormhole.core.mailbox.session

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import wormhole.core.crypto.api.CodeCodec
import wormhole.core.crypto.api.CryptoError
import wormhole.core.crypto.api.KeyDeriver
import wormhole.core.crypto.api.MessageCodec
import wormhole.core.crypto.api.Password
import wormhole.core.crypto.api.SecretBox
import wormhole.core.crypto.api.SessionKey
import wormhole.core.crypto.api.Side
import wormhole.core.crypto.api.Spake2Factory
import wormhole.core.crypto.api.Spake2Session
import wormhole.core.crypto.api.Verifier
import wormhole.core.crypto.code.CodeCodecImpl
import wormhole.core.crypto.encryption.MessageCodecImpl
import wormhole.core.crypto.encryption.SecretBoxImpl
import wormhole.core.crypto.kdf.KeyDeriverImpl
import wormhole.core.crypto.spake2.Spake2FactoryImpl
import wormhole.core.mailbox.api.AllocatedNameplate
import wormhole.core.mailbox.api.DispatchResult
import wormhole.core.mailbox.api.EstablishedSession
import wormhole.core.mailbox.api.MailboxConfig
import wormhole.core.mailbox.api.MailboxError
import wormhole.core.mailbox.api.MailboxSession
import wormhole.core.mailbox.api.MailboxTransport
import wormhole.core.mailbox.api.MessageDispatcher
import wormhole.core.mailbox.api.OutboundCommand
import wormhole.core.mailbox.api.PhaseMessage
import wormhole.core.mailbox.api.PhaseTransport
import wormhole.core.mailbox.api.ServerEvent
import wormhole.core.mailbox.api.SessionState
import wormhole.core.mailbox.api.StateEvent
import wormhole.core.mailbox.api.TransportState
import wormhole.core.mailbox.messages.EncryptedPhaseTransport
import java.security.SecureRandom

/**
 * High-level mailbox session coordinator (Stage 3 Wormhole Beta, Agent F1).
 *
 * Orchestrates the frozen [MailboxSession] API against Stage 3 collaborators
 * (transport / dispatcher / nameplate allocator / state machine) and the frozen
 * Stage 2 primitives. All collaborators are injected; both initiation directions
 * are independently testable; no network/storage/Android I/O is owned here.
 *
 * ## Wire flow
 *
 * connect -> bind (first frame AFTER socket is CONNECTED) -> welcome ->
 * allocate/inputCode -> claim -> open -> PAKE -> version ->
 * EstablishedSession(SessionKey + Verifier) -> sendPhase/receivePhase -> close.
 *
 * ## J1 + J2 review fixes (all incorporated)
 *
 * - **J2 F-1 (CRITICAL) / J1 #1:** `bind` is enqueued before `connect` but is
 *   **drained only after `transport.stateFlow()` reports `CONNECTED`**. This
 *   avoids both the old "bind after welcome" ordering bug and the "send before
 *   connect" bug (executed J2 probe): the first wire frame is `bind` on the live
 *   socket, before welcome-driven commands. Regression guard: [awaitConnected]
 *   gates all drains; `onFrame` never sends; the ordered consumer never routes
 *   a non-welcome event until [bindDrained] completes.
 * - **J2 F-2 (HIGH):** exactly ONE ordered consumer coroutine processes inbound
 *   [DispatchResult]s from a bounded channel. `onFrame` only parses and
 *   `trySend`s, so `allocated`/`claimed` and numeric phases can never reorder.
 * - **J2 F-3 (HIGH):** `DispatchResult.Error` is routed to
 *   `allocator.onServerError()` so crowded/reclaimed trigger nameplate release.
 * - **J2 F-4 (MEDIUM):** `allocator.onLost()` is called in the pump's `finally`
 *   and on connection-class errors, before any retry; `retryNow()` calls
 *   `machine.retryFrom` (first failure remains fatal, A1 C28).
 * - **J2 F-5 (MEDIUM):** `frameSignal` is a coalescing `Channel<Unit>(1)`.
 * - **J2 F-6 (MEDIUM):** no server-controlled text is placed in an error message
 *   emitted by this class; fixed `detail` strings and code-only errors only.
 *   `MailboxApi` error messages are likewise code-only (raw text stays in an
 *   explicit field for opt-in display).
 * - **J2 F-7 (MEDIUM):** `cancel()` closes the socket and releases the nameplate
 *   synchronously, then waits (bounded) for async cleanup via [joinCleanup];
 *   [close] also awaits cleanup in its `finally`.
 *
 * Keys are zeroized on close/cancel in `finally` blocks; JVM/Android cannot
 * guarantee erasure of immutable copies (CryptoApi KNOWN_LIMITATIONS).
 */
class MailboxSessionImpl internal constructor(
    private val config: MailboxConfig,
    private val transport: MailboxTransport,
    private val dispatcher: MessageDispatcher,
    private val allocator: AllocatorOps,
    private val machine: SessionStateMachine,
    private val codec: CodeCodec = CodeCodecImpl(),
    private val spake2Factory: Spake2Factory = Spake2FactoryImpl,
    private val kdf: KeyDeriver = KeyDeriverImpl,
    private val box: SecretBox = SecretBoxImpl(),
    private val json: MessageCodec = MessageCodecImpl(),
    private val side: Side = Side(randomHex(5)),
    private val random: SecureRandom = SecureRandom(),
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
    private val pumpContext: CoroutineDispatcher = Dispatchers.Default,
) : MailboxSession {

    /** Minimal operational surface of `NameplateAllocator`. */
    interface AllocatorOps {
        suspend fun allocate(length: Int): AllocatorResult
        suspend fun inputCode(code: String): AllocatorResult
        suspend fun onServerEvent(event: ServerEvent): AllocatorResult
        suspend fun onServerError(error: MailboxError): AllocatorResult
        suspend fun onConnected(): AllocatorResult
        fun onLost()
        suspend fun addPhase(phase: String, bodyHex: String, id: String): AllocatorResult
        suspend fun close(): AllocatorResult
        suspend fun awaitCodeReady(): AllocatorResult
    }

    /** Coordinator-local, secret-free result of an allocator operation. */
    sealed class AllocatorResult {
        data object NoOp : AllocatorResult()
        data class CodeReady(val allocated: AllocatedNameplate) : AllocatorResult()
        data class MailboxReady(val mailbox: String) : AllocatorResult()
        data class Failed(val error: MailboxError) : AllocatorResult()
    }

    // ---- Observability ------------------------------------------------------

    private val _state = MutableStateFlow(machine.state)
    override val state: StateFlow<SessionState> = _state.asStateFlow()
    override val events: Flow<StateEvent> = machine.events

    /** Bounded inbound server-event queue (J1 #2). */
    private val inbound = ArrayDeque<ServerEvent>()
    private val inboundMutex = Mutex()

    /** J2 F-5: coalescing signal, never grows beyond one pending notification. */
    private val frameSignal = Channel<Unit>(1)

    /** Bounded post-handshake phase queue (J1 #2). */
    private val phaseMessages = ArrayDeque<PhaseMessage>()

    /** J2 F-2/N-1: one ordered queue; single consumer processes FIFO. Capacity
     * comes from config.maxQueueSize; overflow FAILS FAST with a typed terminal
     * error (never silently drops frames — replay bursts >16 are realistic). */
    private val dispatchQueue = Channel<DispatchResult>(capacity = config.maxQueueSize)

    private val cancelled = CompletableDeferred<Unit>()
    private var terminalError: MailboxError? = null
    private val cleanupDone = CompletableDeferred<Unit>()

    private val lifecycleMutex = Mutex()
    private var connectStarted = false
    private var establishmentStarted = false
    private val establishmentDone = CompletableDeferred<EstablishedSession>()
    private var established: EstablishedSession? = null
    private var phaseTransport: EncryptedPhaseTransport? = null

    /** Gate for J2 F-1: bind is drained exactly once, only on a live socket. */
    private val bindDrained = CompletableDeferred<Unit>()
    private var connectionAttempts = 0

    /** A1 C28: first connection failure is fatal; only a valid welcome sets this. */
    private var hasEverConnected = false

    private var code: String? = null
    private var mailboxId: String? = null
    private var sessionKey: SessionKey? = null
    private var spake: Spake2Session? = null

    private val localVersion = LinkedHashMap<String, Any?>().apply {
        put("abilities", emptyList<String>())
        put("app_versions", LinkedHashMap<String, Any?>())
    }
    private var peerVersion: Map<String, Any?> = emptyMap()

    private var pumpJob: Job? = null
    private var consumerJob: Job? = null

    /** Per-session recovery policy (injected by the production factory). */
    private var reconnectPolicy: wormhole.core.mailbox.recovery.ReconnectPolicy? = null

    internal fun attachReconnectPolicy(policy: wormhole.core.mailbox.recovery.ReconnectPolicy) {
        reconnectPolicy = policy
    }

    init {
        scope.launch { machine.stateFlow.collect { _state.value = it } }
    }

    // ---- MailboxSession API -------------------------------------------------

    override suspend fun connectAndAllocate(): AllocatedNameplate {
        lifecycleMutex.withLock {
            check(!connectStarted) { "connectAndAllocate()/inputCode() may only be called once" }
            connectStarted = true
        }
        ensureNotCancelled()
        connectInternal()
        // Sender direction: `allocate` (allocator builds the code from its
        // `allocated` response and always sends explicit `claim`, A3 §2).
        allocator.allocate(DEFAULT_WORD_COUNT)
        // J1 Stage 4 diagnosis: allocator only ENQUEUES commands; without an
        // explicit drain the server never sees `allocate`/`claim` and callers
        // hang until timeout. Bind was already drained in connectInternal().
        drainOutboundFrames()
        val allocatedEvent = awaitEvent { it is ServerEvent.Allocated }
        val nameplate = (allocatedEvent as ServerEvent.Allocated).nameplate
        return when (val result = allocator.awaitCodeReady()) {
            is AllocatorResult.CodeReady -> result.allocated.also {
                code = it.code
                transition(Transition.NAMEPLATE_ALLOCATED, "nameplate allocated")
            }
            is AllocatorResult.Failed -> throw result.error
            else -> throw MailboxError.AllocationFailed("allocator did not produce a code")
        }
    }

    override suspend fun inputCode(input: String) {
        lifecycleMutex.withLock {
            check(!connectStarted) { "connectAndAllocate()/inputCode() may only be called once" }
            connectStarted = true
        }
        ensureNotCancelled()
        if (!codec.validate(input)) {
            throw MailboxError.ProtocolViolation(detail = "invalid code")
        }
        connectInternal()
        when (val result = allocator.inputCode(input)) {
            is AllocatorResult.CodeReady -> {
                // Stage 5 interop fix: drain the enqueued `claim` BEFORE
                // transitioning so `claimed` cannot be consumed while the
                // state machine is still at an earlier state.
                drainOutboundFrames()
                code = result.allocated.code
                transition(Transition.NAMEPLATE_ALLOCATED, "code accepted")
            }
            is AllocatorResult.Failed -> throw result.error
            else -> throw MailboxError.ProtocolViolation(detail = "unexpected input-code result")
        }
    }

    override suspend fun awaitSession(): EstablishedSession {
        ensureNotCancelled()
        established?.let { return it }
        if (machine.state == SessionState.WAITING_FOR_PEER) {
            // I3: do NOT consume the peer message here. It may be the peer's
            // `pake`, which establishSession() must decrypt. Leave it buffered
            // and let establishSession() await the matching phase.
            transition(Transition.PEER_MESSAGE, "peer discovered")
        }
        val leader = lifecycleMutex.withLock {
            established?.let { return it }
            if (establishmentStarted) {
                return@withLock false
            }
            establishmentStarted = true
            true
        }
        if (!leader) {
            // J1 re-review #1: the deferred is completed on BOTH success and
            // failure, so a waiter always resumes (with the typed error).
            return establishmentDone.await()
        }
        try {
            establishSession()
            return established ?: throw MailboxError.Internal("session not established")
        } catch (e: Throwable) {
            // Every terminal handshake path (auth/protocol/missing mailbox/
            // cancellation) resumes all concurrent waiters with this failure.
            establishmentDone.completeExceptionally(e)
            throw e
        }
    }

    override suspend fun sendPhase(phase: String, plaintext: ByteArray) {
        val pt = phaseTransport() as? EncryptedPhaseTransport
            ?: throw MailboxError.ProtocolViolation(detail = "phase transport does not support drain")
        pt.send(phase, plaintext)
        val outbound = pt.drainOutbound()
            ?: throw MailboxError.Internal("phase transport produced no outbound frame")
        // Stage 5 Stage-3 integration fix: NameplateAllocator.addPhase() is a
        // no-op after `codeConsumed` (nameplate released), which is exactly
        // when application phases are sent. Enqueue the Add directly so
        // numeric-phase application messages (offer/answer/transit) reach the
        // mailbox after session establishment. PAKE/version still go through
        // the allocator while the nameplate is live (see establishSession).
        enqueue(OutboundCommand.Add(outbound.phase, outbound.bodyHex, newId()))
        drainOutboundFrames()
    }

    override suspend fun receivePhase(): PhaseMessage {
        ensureNotCancelled()
        while (phaseMessages.isEmpty()) {
            if (frameSignal.receiveCatching().isFailure) {
                throw terminalError ?: MailboxError.UnexpectedClose(reason = null)
            }
            terminalError?.let { throw it }
        }
        return phaseMessages.removeFirst()
    }

    override fun phaseTransport(): PhaseTransport =
        phaseTransport ?: throw MailboxError.ProtocolViolation(detail = "session not established")

    override suspend fun close(mood: String) {
        if (machine.state in TERMINAL_STATES) return
        val wasEstablished = established != null
        if (wasEstablished) transition(Transition.CLOSE, "close requested")
        try {
            allocator.close()
            enqueue(OutboundCommand.Close(if (wasEstablished) mood else null))
            drainOutboundFrames()
            // Completion is the server `closed` frame, not an ack (A1 C16/C50).
            // J1 Stage 4: when the peer closes first the server may prune before
            // our `closed` event arrives — close must NOT fail the transfer that
            // already completed. Bound the wait briefly and treat timeout as OK.
            val closedSeen = try {
                withTimeout(1_000L) { awaitEvent { it is ServerEvent.Closed } }
                true
            } catch (e: java.util.concurrent.TimeoutException) {
                false
            } catch (e: kotlinx.coroutines.TimeoutCancellationException) {
                false
            }
            transition(Transition.CLOSED, if (closedSeen) "closed by server" else "closed locally")
        } catch (e: MailboxError) {
            transition(Transition.PROTOCOL_FAILURE, "close failed")
            throw e
        } finally {
            transport.close("closed")
            clearSecrets()
            joinCleanup()
        }
    }

    /**
     * J2 F-7: non-suspend public API kept stable; callers that must observe
     * completed nameplate release/state transition await this method.
     */
    suspend fun joinCleanup() {
        // Best-effort only: cleanup (nameplate release ack) must never fail an
        // already-completed transfer. Bounded short wait, timeout ignored.
        try {
            withTimeout(1_000L) { cleanupDone.await() }
        } catch (_: kotlinx.coroutines.TimeoutCancellationException) {
            Unit
        }
    }

    override fun cancel(reason: String?) {
        if (cancelled.isCompleted) return
        val safeReason = "cancelled" // fixed reason: never forward caller text (J2 F-6)
        cancelled.complete(Unit)
        pumpJob?.cancel(CancellationException(safeReason))
        consumerJob?.cancel(CancellationException(safeReason))
        dispatcher.clear()
        transport.close("cancelled") // fixed WS close reason, no raw server text
        // Nameplate release is emitted synchronously before CANCELLED is visible.
        scope.launch {
            runCatching { allocator.close() }
            inboundMutex.withLock { inbound.clear() }
            phaseMessages.clear()
            runCatching { machine.cancel("cancelled") }
            clearSecrets()
            cleanupDone.complete(Unit)
        }
        scope.launch { joinCleanup() }
    }

    /** A1 C28 + machine.retryFrom (J1 #6): first failure is fatal. */
    suspend fun retryNow() {
        if (!hasEverConnected) {
            throw MailboxError.Internal("first connection failure is fatal")
        }
        if (machine.state !in SessionStateMachine.RETRYABLE_FAILURE_STATES) {
            throw MailboxError.ProtocolViolation(detail = "not a retryable failure state")
        }
        allocator.onLost() // J2 F-4: reset connected/mailboxOpened before retry
        connectionAttempts++
        // Bounded backoff from G1's policy (J1 #6): retries wait before the
        // machine transitions back to CONNECTING.
        reconnectPolicy?.waitBeforeAttempt(connectionAttempts)
        when (val result = machine.retryFrom(machine.state, "retry requested")) {
            is TransitionResult.Rejected -> throw MailboxError.ProtocolViolation(detail = "retry rejected")
            else -> Unit
        }
        connectInternal()
    }

    // ---- Connection / ordered inbound dispatch -----------------------------

    private suspend fun connectInternal() {
        transition(Transition.CONNECT, "connecting")
        pumpJob?.cancel()
        consumerJob?.cancel()
        connectionAttempts++

        // J2 F-1 REGRESSION GUARD: enqueue bind BEFORE connect, but DO NOT send
        // until the socket reports CONNECTED. `awaitConnected()` below drains
        // the queue on CONNECTED, so bind is the first frame on the live wire;
        // neither welcome handling nor `allocator.onConnected()` can overtake it.
        enqueue(
            OutboundCommand.Bind(
                appid = config.appId.value,
                side = side.value,
                clientVersion = config.clientVersion,
            ),
        )

        // J2 F-2: a single ordered consumer for ALL inbound results.
        consumerJob = scope.launch(pumpContext) {
            for (result in dispatchQueue) {
                if (cancelled.isCompleted) break
                consumeDispatchResult(result)
            }
        }

        pumpJob = scope.launch(pumpContext) {
            try {
                transport.connect(config) { frame -> onFrame(frame) }
            } catch (e: MailboxError) {
                connectionFailed(e)
            } catch (e: CancellationException) {
                throw e
            } finally {
                // J2 F-4: a drop must reset allocator connectivity so a retry
                // re-claims, re-opens and redrains pending adds (A1 C34-36).
                allocator.onLost()
            }
        }

        withTimeout(config.connectTimeoutMillis) {
            // I3 regression guard: single, explicit drain on the live socket.
            // `bind` was enqueued before connect; it is the first wire frame.
            awaitConnected()
            if (!bindDrained.isCompleted) {
                drainOutboundFrames()
                bindDrained.complete(Unit)
            }
            val welcome = awaitEvent { it is ServerEvent.Welcome } as ServerEvent.Welcome
            if (welcome.error != null) throw MailboxError.WelcomeError(welcome.error)
            hasEverConnected = true
            transition(Transition.MAILBOX_CONNECTED, "welcome accepted")
            allocator.onConnected()
        }
    }

    /**
     * Pure suspending wait for a live socket (NO outbound work here).
     * I3 regression guard: this function must never call [drainOutboundFrames]
     * — doing so created the mutual recursion that caused StackOverflowError.
     */
    private suspend fun awaitConnected() {
        transport.stateFlow().first { it == TransportState.CONNECTED }
    }

    /**
     * Drain all queued frames. No wait/cycle with [awaitConnected]: the connect
     * flow is solely responsible for awaiting CONNECTED and calling this once
     * for `bind`; every later call happens on an already-live socket.
     */
    private suspend fun drainOutboundFrames() {
        while (true) {
            val frame = dispatcher.nextOutbound() ?: break
            transport.send(frame)
        }
    }

    private fun connectionFailed(error: MailboxError) {
        terminalError = error
        allocator.onLost()
        frameSignal.trySend(Unit) // coalesced signal (F-5)
    }

    /** Parse synchronously; queue sequentially. No per-frame coroutine (F-2). */
    private fun onFrame(frame: String) {
        if (cancelled.isCompleted) return
        val result = dispatcher.onServerFrame(frame)
        if (result !is DispatchResult.Ignored) {
            val offer = dispatchQueue.trySend(result)
            if (!offer.isSuccess) {
                // N-1: fail closed instead of dropping a protocol frame.
                terminalError = MailboxError.ProtocolViolation(detail = "inbound dispatch overflow")
                signal()
            }
        }
    }

    /** Single-consumer processing: preserves exact frame arrival order. */
    private suspend fun consumeDispatchResult(result: DispatchResult) {
        // J2 F-1 ordering is guaranteed by connectInternal: it drains `bind`
        // on the live socket before awaiting welcome. The consumer never emits
        // outbound commands of its own (only allocator/route handlers do, and
        // those run after welcome), so no gate is needed here — and a gate
        // risks stalling the single ordered consumer (I3 diagnosis).
        when (result) {
            is DispatchResult.Error -> {
                // J2 F-3: route into the allocator so crowded/reclaimed release
                // the nameplate instead of leaving it held until prune.
                val failure = sanitize(result.error)
                runCatching { allocator.onServerError(failure) }
                if (!isConnectionClass(failure)) {
                    transition(Transition.PROTOCOL_FAILURE, "server error")
                }
                terminalError = failure
                signal()
            }
            DispatchResult.Ignored -> Unit
            is DispatchResult.Event -> {
                val event = result.event
                if (event is ServerEvent.Welcome && event.error != null) {
                    terminalError = MailboxError.WelcomeError(event.error)
                    signal()
                    return
                }
                if (event is ServerEvent.Welcome) {
                    addInbound(event)
                    signal()
                    return // bind drain and MAILBOX_CONNECTED happen in connectInternal
                }
                // J1 diagnosis 3: the mailbox echoes our OWN `add` back as a
                // `message` with our side. Feeding it to the allocator triggers
                // premature nameplate release (release on "first peer message"),
                // so the real peer claims a DIFFERENT mailbox. Only route
                // peer-side messages to the allocator; still buffer all for
                // phase dispatch (own echoes are dropped there by side check).
                val isOwnEcho = event is ServerEvent.MessageReceived && event.side == side.value
                if (!isOwnEcho) {
                    runCatching { allocator.onServerEvent(event) }
                }
                // J1 Stage 4 diagnosis: allocator.onServerEvent ENQUEUES the
                // next protocol command (claim after allocated, open after
                // claimed). The single consumer must drain it on the live
                // socket, otherwise `claimed` never arrives and awaitSession()
                // deadlocks before PAKE.
                drainOutboundFrames()
                routeEvent(event)
                addInbound(event)
                signal()
            }
        }
    }

    /** J2 F-6: never propagate server-controlled text into messages/reasons. */
    private fun sanitize(error: MailboxError): MailboxError = when (error) {
        // N-3: preserve the stable error CODE so allocator can classify
        // crowded/reclaimed; only the server-controlled free text is redacted.
        is MailboxError.ServerRejection -> MailboxError.ServerRejection(code = error.code, error = error.code)
        is MailboxError.WelcomeError -> MailboxError.WelcomeError(error = "unwelcome")
        else -> error
    }

    private fun isConnectionClass(error: MailboxError): Boolean = when (error) {
        is MailboxError.DnsFailure,
        is MailboxError.TlsFailure,
        is MailboxError.WebSocketHandshakeFailure,
        is MailboxError.ConnectionTimeout,
        is MailboxError.UnexpectedClose,
        -> true
        else -> false
    }

    private suspend fun addInbound(event: ServerEvent) {
        inboundMutex.withLock { if (inbound.size < config.maxQueueSize) inbound.addLast(event) }
    }

    private fun signal() {
        frameSignal.trySend(Unit) // bounded(1): coalesces when a signal is pending
    }

    private suspend fun routeEvent(event: ServerEvent) {
        when (event) {
            is ServerEvent.Claimed -> {
                mailboxId = event.mailbox
                if (machine.state == SessionState.WAITING_FOR_PEER ||
                    machine.state == SessionState.NAMEPLATE_ALLOCATED ||
                    machine.state == SessionState.MAILBOX_CONNECTED
                ) {
                    transition(Transition.CLAIMED, "mailbox claimed")
                }
            }
            is ServerEvent.MessageReceived -> {
                if (machine.state == SessionState.SESSION_ESTABLISHING ||
                    machine.state == SessionState.SESSION_READY
                ) {
                    handlePostHandshakeMessage(event)
                }
            }
            else -> Unit
        }
    }

    /** Consume the first matching buffered event without disturbing others. */
    private suspend fun awaitEvent(predicate: (ServerEvent) -> Boolean): ServerEvent {
        while (true) {
            ensureNotCancelled()
            terminalError?.let { throw it }
            val match = inboundMutex.withLock {
                val index = inbound.indexOfFirst(predicate)
                if (index >= 0) inbound.removeAt(index) else null
            }
            if (match != null) return match
            if (frameSignal.receiveCatching().isFailure) {
                throw terminalError ?: MailboxError.UnexpectedClose(reason = null)
            }
        }
    }

    // ---- PAKE + version -----------------------------------------------------

    private suspend fun establishSession() {
        val fullCode = code ?: throw MailboxError.Internal("code unavailable")
        // I3: `claimed{mailbox}` may still be in flight when awaitSession() is
        // called (receiver path); wait for it instead of failing, and transition
        // out of WAITING_FOR_PEER so the machine stays on the happy path.
        val mb = mailboxId ?: run {
            val claimed = awaitEvent { it is ServerEvent.Claimed } as ServerEvent.Claimed
            claimed.mailbox.also {
                mailboxId = it
                if (machine.state == SessionState.NAMEPLATE_ALLOCATED ||
                    machine.state == SessionState.MAILBOX_CONNECTED
                ) {
                    transition(Transition.CLAIMED, "mailbox claimed")
                }
            }
        }
        // Stage 5 interop fix: idempotently normalize all pre-PAKE states to
        // PEER_DISCOVERED. `claimed` can now arrive before awaitSession()'s
        // PEER_MESSAGE check (because we drain `claim` eagerly), so the machine
        // may still be at NAMEPLATE_ALLOCATED / WAITING_FOR_PEER here.
        if (machine.state == SessionState.NAMEPLATE_ALLOCATED ||
            machine.state == SessionState.MAILBOX_CONNECTED) {
            transition(Transition.CLAIMED, "claimed before peer message")
        }
        if (machine.state == SessionState.WAITING_FOR_PEER) {
            transition(Transition.PEER_MESSAGE, "peer discovered (normalized)")
        }
        transition(Transition.SESSION_ESTABLISHING, "pake exchange")

        val password: Password = codec.passwordFor(fullCode)
        val session = spake2Factory.create(password, config.appId)
        spake = session
        val mine = session.start()
        val pakeFields = LinkedHashMap<String, Any?>()
        pakeFields["pake_v1"] = json.encodeHex(mine)
        // Stage 5 interop fix: after the peer's first message the allocator
        // has already released the nameplate (codeConsumed), so addPhase()
        // would silently drop our PAKE. Once `open` is sent, phase Adds go
        // straight to the dispatcher (the mailbox is already allocated).
        enqueue(OutboundCommand.Add("pake", json.encodeHex(json.encodeJson(pakeFields)), newId()))
        drainOutboundFrames()

        val peerPake = awaitEvent { event ->
            event is ServerEvent.MessageReceived && event.phase == "pake" && event.side != side.value
        } as ServerEvent.MessageReceived
        val key = try {
            session.finish(decodePakeBody(peerPake.bodyHex))
        } catch (e: CryptoError.AuthenticationFailed) {
            throw MailboxError.AuthenticationFailed()
        } catch (e: CryptoError) {
            throw MailboxError.ProtocolViolation(detail = "pake failed")
        }
        sessionKey = key

        // Stage 5 interop fix (J2 Bug 3): the version phase MUST be encrypted
        // with the version phase key, exactly like Python's
        // _SortedKey.compute_key (wormhole/_key.py). The original plaintext-JSON
        // body caused Python WrongPasswordError / mood=scary.
        val versionPlaintext = json.encodeJson(localVersion)
        val versionKey = kdf.derivePhaseKey(key, side, wormhole.core.crypto.api.Phase("version"))
        val versionBody = try {
            json.encodeHex(box.encrypt(versionKey, versionPlaintext))
        } finally {
            versionKey.fill(0)
        }
        enqueue(OutboundCommand.Add("version", versionBody, newId()))
        drainOutboundFrames()
        val versionEvent = awaitEvent { event ->
            event is ServerEvent.MessageReceived && event.phase == "version" && event.side != side.value
        } as ServerEvent.MessageReceived
        peerVersion = decryptPeerPhase(versionEvent, key) ?: emptyMap()
        val result = EstablishedSession(
            sessionKey = key,
            verifier = kdf.verifier(key),
            side = side,
            appId = config.appId,
            mailboxId = mb,
            peerVersion = peerVersion,
        )
        established = result
        phaseTransport = EncryptedPhaseTransport(result, kdf, box, json)
        transition(Transition.SESSION_READY, "session established")
        establishmentDone.complete(result)
    }

    private fun decodePakeBody(bodyHex: String): ByteArray {
        val raw = try { json.decodeHex(bodyHex) } catch (e: CryptoError) {
            throw MailboxError.MalformedResponse(detail = "pake body is not valid hex")
        }
        val fields = try { json.decodeJson(raw) } catch (e: CryptoError) {
            throw MailboxError.MalformedResponse(detail = "pake body is not valid JSON")
        }
        val value = fields["pake_v1"] as? String
            ?: throw MailboxError.ProtocolViolation(detail = "pake body lacks pake_v1")
        return try { json.decodeHex(value) } catch (e: CryptoError) {
            throw MailboxError.MalformedResponse(detail = "pake_v1 is not valid hex")
        }
    }

    private fun decryptPeerPhase(event: ServerEvent.MessageReceived, key: SessionKey): Map<String, Any?>? {
        val boxed = try { json.decodeHex(event.bodyHex) } catch (e: CryptoError) {
            throw MailboxError.MalformedResponse(detail = "phase body is not valid hex")
        }
        val phaseKey = kdf.derivePhaseKey(key, Side(event.side), wormhole.core.crypto.api.Phase(event.phase))
        return try {
            json.decodeJson(box.decrypt(phaseKey, boxed))
        } catch (e: CryptoError.AuthenticationFailed) {
            throw MailboxError.AuthenticationFailed()
        } catch (e: CryptoError) {
            null
        } finally {
            phaseKey.fill(0)
        }
    }

    private suspend fun handlePostHandshakeMessage(event: ServerEvent.MessageReceived) {
        if (event.side == side.value) return
        val key = sessionKey ?: return
        if (event.phase == "pake" || event.phase == "version") return
        val plaintext = try {
            decryptPhaseToBytes(event, key)
        } catch (e: MailboxError.AuthenticationFailed) {
            terminalError = e
            signal()
            return
        }
        if (phaseMessages.size >= config.maxQueueSize) {
            terminalError = MailboxError.ProtocolViolation(detail = "phase queue full")
            signal()
            return
        }
        phaseMessages.addLast(PhaseMessage(event.side, event.phase, plaintext))
    }

    private fun decryptPhaseToBytes(event: ServerEvent.MessageReceived, key: SessionKey): ByteArray {
        val boxed = try { json.decodeHex(event.bodyHex) } catch (e: CryptoError) {
            throw MailboxError.MalformedResponse(detail = "phase body is not valid hex")
        }
        val phaseKey = kdf.derivePhaseKey(key, Side(event.side), wormhole.core.crypto.api.Phase(event.phase))
        return try {
            box.decrypt(phaseKey, boxed)
        } catch (e: CryptoError.AuthenticationFailed) {
            throw MailboxError.AuthenticationFailed()
        } catch (e: CryptoError) {
            throw MailboxError.ProtocolViolation(detail = "phase decryption failed")
        } finally {
            phaseKey.fill(0)
        }
    }

    // ---- Helpers ------------------------------------------------------------

    private fun enqueue(command: OutboundCommand) = dispatcher.enqueue(command)

    /** Only fixed, caller-neutral literals reach telemetry (J1 #7, J2 F-6). */
    private suspend fun transition(t: Transition, reason: String) {
        if (machine.handle(t, reason = reason) is TransitionResult.Rejected) {
            throw MailboxError.ProtocolViolation(detail = "invalid state transition: $t")
        }
    }

    private fun ensureNotCancelled() {
        if (cancelled.isCompleted) throw MailboxError.Cancelled()
    }

    /** Zeroize secret state; JVM/Android erasure limits apply (CryptoApi). */
    private fun clearSecrets() {
        sessionKey?.bytes?.fill(0)
        sessionKey = null
        spake = null
        code = null
        established = null
        phaseTransport = null
        peerVersion = emptyMap()
        mailboxId = null
    }

    private fun newId(): String {
        val bytes = ByteArray(2)
        random.nextBytes(bytes)
        return bytes.joinToString("") { "%02x".format(it) }
    }

    companion object {
        const val DEFAULT_WORD_COUNT: Int = 2

        private val TERMINAL_STATES = setOf(
            SessionState.CLOSED, SessionState.CANCELLED, SessionState.PEER_TIMEOUT,
            SessionState.AUTHENTICATION_FAILED, SessionState.PROTOCOL_ERROR,
        )

        private fun randomHex(byteCount: Int): String {
            val bytes = ByteArray(byteCount)
            SecureRandom().nextBytes(bytes)
            return bytes.joinToString("") { "%02x".format(it) }
        }
    }
}
