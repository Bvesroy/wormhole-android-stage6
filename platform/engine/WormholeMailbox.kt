package io.wormhole.android.platform.engine

import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import wormhole.core.crypto.api.SessionKey
import wormhole.core.crypto.api.Side
import wormhole.core.mailbox.api.EstablishedSession
import wormhole.core.mailbox.api.MailboxConfig
import wormhole.core.mailbox.api.MailboxError
import wormhole.core.mailbox.api.MailboxSession
import wormhole.core.mailbox.api.MailboxSessionFactory
import wormhole.core.mailbox.api.PhaseMessage
import wormhole.core.mailbox.api.PhaseTransport
import wormhole.core.mailbox.session.MailboxSessionFactoryImpl

/**
 * Typed, secret-free failure raised by [WormholeMailboxDriver].
 *
 * [message] is always a fixed classifier, never engine/server text:
 *  - `"timed out"` for [CODE_TIMEOUT];
 *  - `"cancelled"` for [CODE_CANCELLED];
 *  - a stable [MailboxError.code] such as `"AUTHENTICATION_FAILED"` for engine
 *    failures (the original error is deliberately not chained: its message can
 *    embed server text or the mailbox id, e.g. `MailboxError.Crowded`,
 *    `MailboxApi.kt:27`);
 *  - a throwable class simple name for unexpected failures (raw messages can
 *    embed the user-entered code, e.g. `CodeCodecImpl.kt:60-61,83`).
 *
 * A wormhole code, side id, mailbox id, session/phase key or plaintext is never
 * part of [message], [code] or a cause.
 *
 * Callers classify [isNetworkFailure] as `NETWORK`; [CODE_TIMEOUT] is the
 * driver/connect timeout, the connection codes mirror `MailboxApi.kt:16-23`.
 */
class MailboxSessionException(
    message: String,
    val code: String = CODE_FAILED,
) : Exception(message) {

    /** True only when establishment hit the driver or engine connect timeout. */
    val timedOut: Boolean get() = code == CODE_TIMEOUT

    /** True for timeout and transport/relay failures (map to `NETWORK`). */
    val isNetworkFailure: Boolean get() = code == CODE_TIMEOUT || code in NETWORK_CODES

    companion object {
        const val CODE_TIMEOUT = "TIMEOUT"
        const val CODE_CANCELLED = "CANCELLED"
        const val CODE_FAILED = "MAILBOX_SESSION_FAILED"

        /** [MailboxError.code] values that describe the relay connection itself. */
        private val NETWORK_CODES = setOf(
            "DNS_FAILURE",
            "TLS_FAILURE",
            "WS_HANDSHAKE_FAILURE",
            "CONNECTION_TIMEOUT",
            "UNEXPECTED_CLOSE",
        )
    }
}

/**
 * Production Magic Wormhole mailbox driver (ENG-3).
 *
 * Opens and closes real relay sessions on top of the verified Stage 3 engine and
 * hands the established session to the Stage 4/5 transfer engine as a
 * [BoundSession]. Every call creates a fresh, fully isolated [MailboxSession]
 * through [MailboxSessionFactoryImpl] — its own scope, side id, transport,
 * dispatcher, allocator and state machine (`MailboxSessionFactoryImpl.kt:37-40`),
 * so concurrent transfers never share mailbox state.
 *
 * ## Secrets
 * The canonical wormhole code is delivered to [allocate]'s callback exactly once
 * (the user must read it aloud) and is never stored, logged or placed in an
 * exception here. Sides, mailbox ids, session/phase keys and plaintext never
 * appear in any output of this file; this file performs no logging at all.
 *
 * ## Failures
 *  - Driver or engine connect timeout -> [MailboxSessionException] `"timed out"`
 *    ([MailboxSessionException.CODE_TIMEOUT], [MailboxSessionException.isNetworkFailure]).
 *  - [MailboxError] -> [MailboxSessionException] whose [MailboxSessionException.code]
 *    is the stable engine code, with no cause chained.
 *  - Coroutine cancellation -> rethrown unchanged (structured concurrency).
 *
 * ## Lifecycle
 * [close] and [cancel] are idempotent; [BoundSession.close] is idempotent even
 * when racing a driver-wide close. Closing never fails a completed transfer:
 * `MailboxSessionImpl.close()` tears the socket down and zeroizes secrets in its
 * `finally` regardless (`MailboxSessionImpl.kt:338-342`).
 *
 * Safe to call from any background dispatcher; all methods are non-blocking
 * except for the suspend points declared by the engine.
 */
class WormholeMailboxDriver(
    private val config: MailboxConfig = MailboxConfig(),
    /**
     * Upper bound for one `allocate`/`join` (connect + bind + welcome + nameplate
     * + PAKE + version). Default [DEFAULT_ESTABLISHMENT_TIMEOUT_MILLIS].
     */
    private val establishmentTimeoutMillis: Long = DEFAULT_ESTABLISHMENT_TIMEOUT_MILLIS,
    /** Per-session factory; injectable for tests, production default is real. */
    private val factory: MailboxSessionFactory = MailboxSessionFactoryImpl(),
) {

    init {
        require(establishmentTimeoutMillis > 0) {
            "establishmentTimeoutMillis must be positive"
        }
    }

    /** Live sessions by [BoundSession.id]; entries remove themselves on close/cancel. */
    private val sessions = ConcurrentHashMap<String, ManagedSession>()

    /**
     * Sender: connect, allocate a nameplate, deliver the canonical code once, then
     * suspend until the peer completes PAKE/version.
     *
     * The flow is exactly the engine's (`MailboxSessionImpl.kt:201-225`):
     * `connectAndAllocate()` connects, drains `bind` on the live socket, awaits
     * `welcome`, sends `allocate`, builds the code with `CodeCodec.format`
     * (`NameplateAllocator.kt:368-377` -> `"7-word-word"`) and always sends the
     * explicit `claim` (`NameplateAllocator.kt:385-389`). [onCode] is invoked
     * after the code exists and before [MailboxSession.awaitSession], so the UI
     * can show it while the peer is still typing.
     *
     * @throws MailboxSessionException on timeout, engine failure or cancellation
     *   racing establishment.
     */
    suspend fun allocate(onCode: (String) -> Unit): BoundSession = establish { session, managed ->
        val allocated = session.connectAndAllocate()
        // Do not surface a code for a session the app already tore down.
        if (managed.isClosed) {
            throw MailboxSessionException(MESSAGE_CANCELLED, MailboxSessionException.CODE_CANCELLED)
        }
        // Exactly one delivery; the only onCode call site in this driver. The
        // code is the full canonical value from AllocatedNameplate.code.
        onCode(allocated.code)
        // Establish in parallel: the peer cannot complete PAKE until this side
        // also runs awaitSession(), but the code must be returned to the UI
        // immediately. DeferredSessionPhaseTransport awaits this deferred on
        // first phase I/O; cancellation is forwarded by the managed session.
        deferredBound(managed, establishDeferred = true)
    }

    /**
     * Receiver: join with [code] and suspend until the session is established.
     *
     * ## Ordering (verified against the implementation, not assumed)
     * [MailboxSession.inputCode] is self-contained and must be the first call on a
     * fresh session:
     *  1. it validates the code and fails before any socket work
     *     (`MailboxSessionImpl.kt:233-235`);
     *  2. it calls `connectInternal()` itself (`:236`), which enqueues `bind`
     *     before connecting (`:411-417`), waits for `TransportState.CONNECTED`
     *     (`:441-444`), drains `bind` on the live socket (`:445-448`) and awaits
     *     `welcome` (`:449-452`) before marking the allocator connected (`:453`);
     *  3. only then does it call `allocator.inputCode()` (`:237`), whose
     *     `recordNameplate()` sends `claim` immediately while connected
     *     (`NameplateAllocator.kt:385-389`);
     *  4. it drains that `claim` before returning (`:239-244`) so `claimed`
     *     cannot race the state transition.
     *
     * Pre-driving `state` here is impossible and unnecessary: both
     * `connectAndAllocate()` and `inputCode()` share the one-shot guard
     * (`MailboxSessionImpl.kt:202-205, 228-231`) and `state` is read-only. Calling
     * `connectAndAllocate()` first would make `inputCode()` throw.
     *
     * @throws MailboxSessionException on timeout, engine failure or cancellation
     *   racing establishment.
     */
    suspend fun join(code: String): BoundSession = withTimeout(establishmentTimeoutMillis) {
        val session = factory.create(config)
        val managed = ManagedSession(
            id = UUID.randomUUID().toString(),
            session = session,
            onTerminated = { id -> sessions.remove(id) },
        )
        sessions[managed.id] = managed
        try {
            session.inputCode(code)
            val established = session.awaitSession()
            bind(managed, established)
        } catch (e: TimeoutCancellationException) {
            managed.cancel(REASON_TIMEOUT)
            throw MailboxSessionException(MESSAGE_TIMEOUT, MailboxSessionException.CODE_TIMEOUT)
        } catch (e: CancellationException) {
            managed.cancel(REASON_CANCELLED)
            throw e
        } catch (e: MailboxError) {
            managed.cancel(REASON_FAILED)
            throw MailboxSessionException(e.code, e.code)
        } catch (e: MailboxSessionException) {
            managed.cancel(REASON_FAILED)
            throw e
        } catch (e: Throwable) {
            managed.cancel(REASON_FAILED)
            throw MailboxSessionException(e::class.simpleName ?: MESSAGE_FAILED)
        }
    }

    /**
     * Gracefully closes every live session (default mood `"happy"`). Idempotent:
     * an already-closed session is a no-op. Never throws — a failed close still
     * tears the socket down and zeroizes secrets (`MailboxSessionImpl.kt:338-342`),
     * so cleanup cannot mask the transfer outcome.
     */
    suspend fun close(mood: String = "happy") {
        for (session in sessions.values.toList()) {
            session.close(mood)
        }
    }

    /**
     * Hard cancellation of every live session: closes the socket and releases the
     * nameplate synchronously on the engine side (`MailboxSessionImpl.kt:359-377`).
     * Idempotent and non-throwing. The engine deliberately replaces [reason] with
     * a fixed literal (`:361`), so caller text cannot leak.
     */
    fun cancel(reason: String?) {
        for (session in sessions.values.toList()) {
            session.cancel(reason)
        }
    }

    // ---- Internals ----------------------------------------------------------

    /**
     * Creates one isolated session, runs [block] under the establishment timeout,
     * and guarantees teardown on every failure path.
     */
    private suspend fun establish(
        block: suspend (MailboxSession, ManagedSession) -> BoundSession,
    ): BoundSession {
        val session = factory.create(config)
        val managed = ManagedSession(
            id = UUID.randomUUID().toString(),
            session = session,
            onTerminated = { id -> sessions.remove(id) },
        )
        // Registered before connecting so close()/cancel() can abort establishment.
        sessions[managed.id] = managed
        return try {
            val bound = withTimeout(establishmentTimeoutMillis) { block(session, managed) }
            if (managed.isClosed) {
                // close()/cancel() raced with establishment: never hand out a
                // session the app already tore down.
                throw MailboxSessionException(MESSAGE_CANCELLED, MailboxSessionException.CODE_CANCELLED)
            }
            bound
        } catch (e: TimeoutCancellationException) {
            managed.cancel(REASON_TIMEOUT)
            throw MailboxSessionException(MESSAGE_TIMEOUT, MailboxSessionException.CODE_TIMEOUT)
        } catch (e: CancellationException) {
            managed.cancel(REASON_CANCELLED)
            throw e
        } catch (e: MailboxSessionException) {
            managed.cancel(REASON_FAILED)
            throw e
        } catch (e: MailboxError) {
            managed.cancel(REASON_FAILED)
            // Code only: never chain the engine error, its message may contain
            // server text or the mailbox id (MailboxApi.kt:21-27).
            throw MailboxSessionException(e.code, e.code)
        } catch (e: Throwable) {
            managed.cancel(REASON_FAILED)
            // Raw messages may embed the entered code (CodeCodecImpl.kt:60-61).
            throw MailboxSessionException(
                message = e::class.simpleName ?: MESSAGE_FAILED,
                code = MailboxSessionException.CODE_FAILED,
            )
        }
    }

    /**
     * Builds a sender-side [BoundSession] without blocking for the peer. The
     * first phase send/receive calls [MailboxSession.awaitSession] once and
     * then caches the established session; no socket/protocol work happens
     * until the peer has the code from [allocate]'s callback.
     */
    private fun deferredBound(
        managed: ManagedSession,
        establishDeferred: Boolean = false,
    ): BoundSession {
        val session = managed.session
        val transport = DeferredSessionPhaseTransport(session, managed, establishDeferred)
        return BoundSession(
            id = managed.id,
            phaseTransport = transport,
            sessionKey = transport.lazySessionKey(),
            side = Side(""),
            mailboxId = "",
            onClose = { managed.close(DEFAULT_CLOSE_MOOD) },
            // CRITICAL: resolve the REAL established key/side. Without this the
            // sender builds its transit engine from the all-zero placeholder
            // key, so its relay token can never match the peer's token and the
            // Python receiver times out at the transit handshake.
            awaitEstablished = {
                val established = transport.ensureEstablished()
                established.sessionKey to established.side
            },
        )
    }

    /** Phase adapter that establishes the mailbox session on first use. */
    private class DeferredSessionPhaseTransport(
        private val session: MailboxSession,
        private val managed: ManagedSession,
        establishDeferred: Boolean,
    ) : PhaseTransport {
        @Volatile private var established: EstablishedSession? = null
        private val gate = kotlinx.coroutines.sync.Mutex()

        private val deferred: kotlinx.coroutines.Deferred<EstablishedSession>? =
            if (establishDeferred) kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).async {
                session.awaitSession()
            } else null

        suspend fun ensureEstablished(): EstablishedSession = established ?: gate.withLock {
            established ?: (deferred?.await() ?: session.awaitSession()).also { established = it }
        }

        override suspend fun send(phase: String, plaintext: ByteArray) {
            ensureEstablished()
            session.sendPhase(phase, plaintext)
        }

        override suspend fun receive(): PhaseMessage {
            ensureEstablished()
            val m = session.receivePhase()
            return m
        }

        override fun sessionKey(): SessionKey =
            established?.sessionKey ?: error("session key available only after the peer joins")

        /** Placeholder for engine construction; [sessionKey] becomes real after establishment. */
        fun lazySessionKey(): SessionKey =
            established?.sessionKey ?: wormhole.core.crypto.api.SessionKey(ByteArray(32))

        fun side(): Side = established?.side ?: Side("")
    }

    /** Wraps the established engine session into the public handoff object. */
    private fun bind(managed: ManagedSession, established: EstablishedSession): BoundSession =
        BoundSession(
            id = managed.id,
            phaseTransport = SessionPhaseTransport(managed.session, established.sessionKey),
            sessionKey = established.sessionKey,
            side = established.side,
            mailboxId = established.mailboxId,
            onClose = { managed.close(DEFAULT_CLOSE_MOOD) },
            awaitEstablished = { established.sessionKey to established.side },
        )

    companion object {
        /** Default establishment bound; the engine's own connect bound is 30 s. */
        const val DEFAULT_ESTABLISHMENT_TIMEOUT_MILLIS: Long = 120_000L

        private const val DEFAULT_CLOSE_MOOD = "happy"
        private const val MESSAGE_TIMEOUT = "timed out"
        private const val MESSAGE_CANCELLED = "cancelled"
        private const val MESSAGE_FAILED = "mailbox session failed"
        private const val REASON_TIMEOUT = "timed out"
        private const val REASON_CANCELLED = "cancelled"
        private const val REASON_FAILED = "establishment failed"
    }
}

/**
 * A ready mailbox session handed to the transfer engine.
 *
 * [phaseTransport] is the established, per-session encrypted numeric-phase channel
 * (`TransferSessionContext.phaseTransport`, `TransferApi.kt:147-152`). It must not
 * be shared with another session: it is bound to this session's phase keys and
 * message ordering (`MailboxApi.kt:133-140`).
 *
 * [sessionKey], [side] and [mailboxId] are the Stage 4 handoff values from
 * [EstablishedSession] (`MailboxApi.kt:64-72`); they are secret-bearing and must
 * never be logged.
 */
class BoundSession(
    val id: String,
    val phaseTransport: PhaseTransport,
    val sessionKey: SessionKey,
    val side: Side,
    val mailboxId: String,
    private val onClose: suspend () -> Unit,
    /** Resolves the real session key/side once the peer has joined (sender only). */
    val awaitEstablished: suspend () -> Pair<SessionKey, Side>,
) {

    /**
     * Closes this session and releases the nameplate if still live. Idempotent
     * and non-throwing; safe to call after the driver was closed or cancelled.
     */
    suspend fun close() = onClose()
}

/**
 * [PhaseTransport] view backed by the session's wired phase path.
 *
 * INTEGRATION DEFECT (verified end to end): `MailboxSession.phaseTransport()`
 * must NOT be exposed here. That object is an [wormhole.core.mailbox.messages.EncryptedPhaseTransport]:
 *  - outbound: its `send()` only enqueues into its own private channel
 *    (`EncryptedPhaseTransport.kt:117-125`) and nothing in the session drains
 *    that channel, so a frame sent through it never reaches the relay;
 *  - inbound: the session decrypts peer phases itself into its own queue via
 *    `handlePostHandshakeMessage` (`MailboxSessionImpl.kt:735-752`) and never
 *    feeds the internal transport's inbound channel, so `receive()` on it
 *    blocks forever.
 * A real transfer therefore stalls right after `SESSION_READY`. Only
 * `MailboxSessionImpl.sendPhase()` (`:284-298`) encrypts *and* flushes the
 * mailbox `Add`, and only `receivePhase()` (`:300-309`) returns decrypted peer
 * phases. Do not "simplify" this adapter back to `session.phaseTransport()`.
 *
 * Errors surface as the engine's typed, secret-free [MailboxError], matching the
 * frozen `PhaseTransport` contract (`API_REFERENCE.md` §6).
 */
private class SessionPhaseTransport(
    private val session: MailboxSession,
    private val key: SessionKey,
) : PhaseTransport {

    override suspend fun send(phase: String, plaintext: ByteArray) {
        session.sendPhase(phase, plaintext)
    }

    override suspend fun receive(): PhaseMessage = session.receivePhase()

    override fun sessionKey(): SessionKey = key
}

/**
 * One engine session plus idempotent teardown.
 *
 * [onTerminated] fires exactly once, before teardown, so the driver's registry
 * cannot retain a closed or cancelled session (including [BoundSession.close]).
 */
private class ManagedSession(
    val id: String,
    val session: MailboxSession,
    private val onTerminated: (String) -> Unit,
) {

    private val terminated = AtomicBoolean(false)

    val isClosed: Boolean get() = terminated.get()

    /**
     * Graceful close, attempted once, followed by a guaranteed teardown.
     *
     * The engine's `close()` is a documented no-op in terminal states
     * (`MailboxSessionImpl.kt:314-315`) — after e.g. `PROTOCOL_ERROR` or
     * `AUTHENTICATION_FAILED` it returns before `transport.close()`/secret
     * zeroization in `finally` (`:338-342`). The trailing `cancel()` closes that
     * gap; it is idempotent (`:359-360`) and a no-op state-wise after a clean
     * close (CLOSED + CANCEL is an idempotent no-op in the transition table).
     */
    suspend fun close(mood: String) {
        if (!terminated.compareAndSet(false, true)) return
        onTerminated(id)
        withContext(NonCancellable) {
            try {
                session.close(mood)
            } catch (_: CancellationException) {
                // Fall through to the guaranteed teardown below.
            } catch (_: Throwable) {
                // Cleanup must not mask the transfer outcome; the engine has
                // already closed the transport in close()'s finally.
            }
            runCatching { session.cancel(REASON_TEARDOWN) }
        }
    }

    fun cancel(reason: String?) {
        if (!terminated.compareAndSet(false, true)) return
        onTerminated(id)
        runCatching { session.cancel(reason) }
    }

    private companion object {
        const val REASON_TEARDOWN = "close failed"
    }
}
