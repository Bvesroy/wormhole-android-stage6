package wormhole.core.mailbox.session

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import wormhole.core.mailbox.api.MailboxError
import wormhole.core.mailbox.api.SessionState
import wormhole.core.mailbox.api.StateEvent

/**
 * Explicit, thread-safe session state machine for Stage 3/Wormhole Beta.
 *
 * All transitions are serialized through a [Mutex] (actor-style): exactly one
 * caller mutates state at a time, so concurrent events cannot interleave into
 * an illegal state. Readers get a lock-free [state]/[stateFlow] snapshot and an
 * immutable event history via [events].
 *
 * ## Inputs
 *
 * [Transition] is the closed set of inputs accepted by [handle]. Every input
 * that is not listed as valid for the current state is rejected: the state is
 * left unchanged, an [InvalidTransition] is returned to the caller, and a
 * `PROTOCOL_ERROR` [StateEvent] is emitted. There are no silent state changes.
 *
 * ## Transition table (happy path mirrors the original lifecycle)
 *
 * | From                  | Event                  | To                     | Notes |
 * |-----------------------|------------------------|------------------------|-------|
 * | INITIALIZED           | CONNECT                | CONNECTING             | socket connect starts |
 * | CONNECTING            | MAILBOX_CONNECTED      | MAILBOX_CONNECTED      | welcome/bind accepted |
 * | MAILBOX_CONNECTED     | NAMEPLATE_ALLOCATED    | NAMEPLATE_ALLOCATED    | `allocated` + code built |
 * | NAMEPLATE_ALLOCATED   | CLAIMED                | WAITING_FOR_PEER       | `claimed{mailbox}` + `open` |
 * | WAITING_FOR_PEER      | PEER_MESSAGE           | PEER_DISCOVERED        | first peer message; release nameplate |
 * | PEER_DISCOVERED       | SESSION_ESTABLISHING   | SESSION_ESTABLISHING   | PAKE/version exchange |
 * | SESSION_ESTABLISHING  | SESSION_READY          | SESSION_READY          | keys verified; Stage 4 handoff |
 * | SESSION_READY         | CLOSE                  | CLOSING                | graceful close(mood) |
 * | CLOSING               | CLOSED                 | CLOSED                 | server `closed` frame |
 *
 * ## Transition table (failures, cancellation, terminal cleanup)
 *
 * | From                  | Event                  | To                     | Class |
 * |-----------------------|------------------------|------------------------|-------|
 * | CONNECTING            | CONNECTION_FAILURE     | CONNECTION_FAILED      | retryable* |
 * | MAILBOX_CONNECTED     | CONNECTION_FAILURE     | CONNECTION_FAILED      | retryable* |
 * | NAMEPLATE_ALLOCATED   | ALLOCATION_FAILURE     | ALLOCATION_FAILED      | retryable* |
 * | WAITING_FOR_PEER      | PEER_TIMEOUT           | PEER_TIMEOUT           | terminal |
 * | SESSION_ESTABLISHING  | AUTHENTICATION_FAILURE | AUTHENTICATION_FAILED  | terminal |
 * | SESSION_ESTABLISHING  | PROTOCOL_FAILURE       | PROTOCOL_ERROR         | terminal |
 * | any non-closing state | CANCEL                 | CANCELLED              | terminal, idempotent |
 * | CLOSING               | CANCEL                 | CLOSED                 | terminal, idempotent |
 * | any failure state     | CLOSE                  | CLOSING                | terminal cleanup |
 * | any failure state     | CANCEL                 | CANCELLED              | idempotent |
 * | CLOSED / CANCELLED    | any                    | (unchanged)            | terminal; CANCEL is a no-op |
 *
 * `*` Per `mailbox-reconnection-recovery`: the **first** connection failure is
 * fatal (`failAfterFailures=1`); later drops are retryable with bounded
 * backoff + jitter, re-`open` and pending-message redrain. The machine itself
 * records the failure class; reconnection policy lives in `core/mailbox/recovery`.
 * A retryable failure never immediately re-enters CONNECTING — a new CONNECT
 * input from the caller is required, and it is only legal from a retryable
 * failure state (see [retryFrom]).
 *
 * Source for the happy path: `notes3/team_a/A3_nameplate_revalidation.md`
 * (allocate → allocated → claim → claimed → open → first peer message →
 * release; close/mood; server `closed` terminal).
 */

/** Closed set of inputs accepted by [SessionStateMachine.handle]. */
enum class Transition {
    CONNECT,
    MAILBOX_CONNECTED,
    NAMEPLATE_ALLOCATED,
    CLAIMED,
    PEER_MESSAGE,
    SESSION_ESTABLISHING,
    SESSION_READY,
    CLOSE,
    CLOSED,
    CONNECTION_FAILURE,
    ALLOCATION_FAILURE,
    PEER_TIMEOUT,
    AUTHENTICATION_FAILURE,
    PROTOCOL_FAILURE,
    CANCEL,
}

/**
 * Recovery classification of a terminal-or-retryable failure, per the
 * `mailbox-reconnection-recovery` skill (DNS/TLS/handshake/rejection/timeout/
 * unexpected-close/malformed are retryable; peer-timeout, authentication and
 * protocol violations are terminal; cancellation is always terminal).
 */
enum class FailureClass {
    RETRYABLE,
    TERMINAL,
}

/** Rejected-input error; the state is guaranteed unchanged. */
data class InvalidTransition(
    val from: SessionState,
    val transition: Transition,
    val detail: String,
) : Exception("$from --$transition--> rejected: $detail")

/** Result of a single serialized input. */
sealed class TransitionResult {
    data class Accepted(val from: SessionState, val to: SessionState) : TransitionResult()
    data class Rejected(val error: InvalidTransition) : TransitionResult()
    /** Terminal state swallowed a redundant input (e.g. repeated CANCEL/CLOSE). */
    data object NoOp : TransitionResult()
}

/**
 * Classify an upstream [MailboxError] for recovery policy.
 *
 * No secret material (keys, codes, plaintext, tokens) is included in the
 * returned reason; only the error code and a caller-supplied, pre-sanitized
 * detail string are propagated.
 */
fun classifyFailure(error: MailboxError): FailureClass = when (error) {
    is MailboxError.DnsFailure,
    is MailboxError.TlsFailure,
    is MailboxError.WebSocketHandshakeFailure,
    is MailboxError.ConnectionTimeout,
    is MailboxError.UnexpectedClose,
    is MailboxError.MalformedResponse,
    is MailboxError.Crowded,
    is MailboxError.AllocationFailed,
    -> FailureClass.RETRYABLE

    is MailboxError.ProtocolViolation,
    is MailboxError.WelcomeError,
    is MailboxError.PeerTimeout,
    is MailboxError.AuthenticationFailed,
    is MailboxError.Cancelled,
    -> FailureClass.TERMINAL

    // ServerRejection/Internal carry caller-defined codes; treat conservatively
    // as terminal so recovery cannot loop on an unclassifiable error.
    is MailboxError.ServerRejection,
    is MailboxError.Internal,
    -> FailureClass.TERMINAL
}

/**
 * Thread-safe session state machine.
 *
 * @param initialState defaults to [SessionState.INITIALIZED]; tests may seed a
 *   different state to exercise individual table rows.
 * @param replayEvents number of recent [StateEvent]s replayed to new event
 *   subscribers; state snapshots are always available via [stateFlow].
 */
class SessionStateMachine(
    initialState: SessionState = SessionState.INITIALIZED,
    private val replayEvents: Int = 64,
) {
    private val mutex = Mutex()
    private val _state = MutableStateFlow(initialState)
    private val _events = MutableSharedFlow<StateEvent>(replay = replayEvents)
    private val _history = ArrayList<StateEvent>()

    val state: SessionState get() = _state.value
    val stateFlow: StateFlow<SessionState> = _state.asStateFlow()
    val events: Flow<StateEvent> = _events.asSharedFlow()

    /** Immutable snapshot of emitted events, oldest first. */
    fun eventHistory(): List<StateEvent> = synchronized(_history) { _history.toList() }

    init {
        require(replayEvents >= 0) { "replayEvents must be non-negative" }
        emit(initialState, "initialized", System.currentTimeMillis())
    }

    /**
     * Process one input under the mutex. This is the only mutating entry point.
     *
     * @param reason human-readable, secret-free explanation of the input.
     * @param failureClass optional explicit classification for failure inputs;
     *   when omitted it is derived from [error] via [classifyFailure].
     * @param error optional upstream error whose `code` is included in the
     *   emitted reason (never its message or cause, which may contain secrets).
     */
    suspend fun handle(
        transition: Transition,
        reason: String? = null,
        error: MailboxError? = null,
        failureClass: FailureClass? = null,
    ): TransitionResult = mutex.withLock {
        val from = _state.value
        val cleanReason = sanitizeReason(reason, error)
        val target = resolve(from, transition, failureClass ?: error?.let(::classifyFailure))

        when {
            target == null -> {
                val failure = InvalidTransition(
                    from = from,
                    transition = transition,
                    detail = cleanReason ?: "no valid transition",
                )
                emit(SessionState.PROTOCOL_ERROR, "invalid_transition:${failure.detail}")
                TransitionResult.Rejected(failure)
            }
            target == from -> TransitionResult.NoOp
            else -> {
                emit(target, cleanReason)
                TransitionResult.Accepted(from = from, to = target)
            }
        }
    }

    /** Retry entry point: only legal from a retryable failure state. */
    suspend fun retryFrom(
        from: SessionState,
        reason: String? = null,
    ): TransitionResult = mutex.withLock {
        if (from !in RETRYABLE_FAILURE_STATES || _state.value != from) {
            val failure = InvalidTransition(from, Transition.CONNECT, "not a retryable failure state")
            emit(SessionState.PROTOCOL_ERROR, "invalid_transition:${failure.detail}")
            return@withLock TransitionResult.Rejected(failure)
        }
        emit(SessionState.CONNECTING, sanitizeReason(reason, null))
        TransitionResult.Accepted(from = from, to = SessionState.CONNECTING)
    }

    /** Idempotent cancellation from any state (CLOSED if already CLOSING). */
    suspend fun cancel(reason: String? = null): TransitionResult =
        handle(Transition.CANCEL, reason = reason ?: "cancelled")

    @Suppress("UNUSED_PARAMETER")
    private fun resolve(
        from: SessionState,
        transition: Transition,
        failureClass: FailureClass?,
    ): SessionState? = when (from) {
        SessionState.INITIALIZED -> when (transition) {
            Transition.CONNECT -> SessionState.CONNECTING
            Transition.CANCEL -> SessionState.CANCELLED
            else -> null
        }

        SessionState.CONNECTING -> when (transition) {
            Transition.MAILBOX_CONNECTED -> SessionState.MAILBOX_CONNECTED
            Transition.CONNECTION_FAILURE -> SessionState.CONNECTION_FAILED
            Transition.CANCEL -> SessionState.CANCELLED
            else -> null
        }

        SessionState.MAILBOX_CONNECTED -> when (transition) {
            Transition.NAMEPLATE_ALLOCATED -> SessionState.NAMEPLATE_ALLOCATED
            Transition.CONNECTION_FAILURE -> SessionState.CONNECTION_FAILED
            Transition.PROTOCOL_FAILURE -> SessionState.PROTOCOL_ERROR
            Transition.CANCEL -> SessionState.CANCELLED
            else -> null
        }

        SessionState.NAMEPLATE_ALLOCATED -> when (transition) {
            Transition.CLAIMED -> SessionState.WAITING_FOR_PEER
            Transition.ALLOCATION_FAILURE -> SessionState.ALLOCATION_FAILED
            Transition.CONNECTION_FAILURE -> SessionState.CONNECTION_FAILED
            Transition.PROTOCOL_FAILURE -> SessionState.PROTOCOL_ERROR
            Transition.CANCEL -> SessionState.CANCELLED
            else -> null
        }

        SessionState.WAITING_FOR_PEER -> when (transition) {
            Transition.PEER_MESSAGE -> SessionState.PEER_DISCOVERED
            Transition.PEER_TIMEOUT -> SessionState.PEER_TIMEOUT
            Transition.CONNECTION_FAILURE -> SessionState.CONNECTION_FAILED
            Transition.PROTOCOL_FAILURE -> SessionState.PROTOCOL_ERROR
            Transition.CANCEL -> SessionState.CANCELLED
            else -> null
        }

        SessionState.PEER_DISCOVERED -> when (transition) {
            Transition.SESSION_ESTABLISHING -> SessionState.SESSION_ESTABLISHING
            Transition.AUTHENTICATION_FAILURE -> SessionState.AUTHENTICATION_FAILED
            Transition.PROTOCOL_FAILURE -> SessionState.PROTOCOL_ERROR
            Transition.CANCEL -> SessionState.CANCELLED
            else -> null
        }

        SessionState.SESSION_ESTABLISHING -> when (transition) {
            Transition.SESSION_READY -> SessionState.SESSION_READY
            Transition.AUTHENTICATION_FAILURE -> SessionState.AUTHENTICATION_FAILED
            Transition.PROTOCOL_FAILURE -> SessionState.PROTOCOL_ERROR
            Transition.CANCEL -> SessionState.CANCELLED
            else -> null
        }

        SessionState.SESSION_READY -> when (transition) {
            Transition.CLOSE -> SessionState.CLOSING
            Transition.CANCEL -> SessionState.CANCELLED
            else -> null
        }

        SessionState.CLOSING -> when (transition) {
            Transition.CLOSED -> SessionState.CLOSED
            Transition.CANCEL -> SessionState.CLOSED
            else -> null
        }

        SessionState.CONNECTION_FAILED,
        SessionState.ALLOCATION_FAILED,
        -> when (transition) {
            Transition.CLOSE -> SessionState.CLOSING
            Transition.CANCEL -> SessionState.CANCELLED
            Transition.CONNECT -> SessionState.CONNECTING
            else -> null
        }

        SessionState.PEER_TIMEOUT,
        SessionState.AUTHENTICATION_FAILED,
        SessionState.PROTOCOL_ERROR,
        -> when (transition) {
            Transition.CLOSE -> SessionState.CLOSING
            Transition.CANCEL -> SessionState.CANCELLED
            else -> null // terminal: require a new wormhole
        }

        SessionState.CLOSED,
        SessionState.CANCELLED,
        -> when (transition) {
            Transition.CANCEL -> from // idempotent
            else -> from // terminal: swallow all other inputs
        }
    }

    /** Emit under the same mutex as the transition, keeping state/event order. */
    private fun emit(next: SessionState, reason: String?, now: Long = System.currentTimeMillis()) {
        val event = StateEvent(state = next, reason = reason, timestampMillis = now)
        _state.value = next
        synchronized(_history) { _history.add(event) }
        _events.tryEmit(event)
    }

    companion object {
        val RETRYABLE_FAILURE_STATES = setOf(
            SessionState.CONNECTION_FAILED,
            SessionState.ALLOCATION_FAILED,
        )

        val TERMINAL_STATES = setOf(
            SessionState.CLOSED,
            SessionState.CANCELLED,
            SessionState.PEER_TIMEOUT,
            SessionState.AUTHENTICATION_FAILED,
            SessionState.PROTOCOL_ERROR,
        )

        /**
         * Reasons are public telemetry. Strip anything resembling a secret and
         * keep only an error `code` (never `message` or `cause`, which could
         * embed a code, key, token or plaintext) plus the caller's sanitized
         * detail. Callers must not pass raw frames here.
         */
        private fun sanitizeReason(reason: String?, error: MailboxError?): String? {
            val parts = buildList {
                error?.code?.let { add("code=$it") }
                reason?.let { add(redact(it)) }
            }
            return parts.joinToString(";").ifEmpty { null }
        }

        private fun redact(input: String): String {
            val trimmed = input.take(160)
            // Defensive redaction: drop anything after common secret delimiters.
            val cut = listOf("key=", "secret=", "token=", "password=", "code=")
                .mapNotNull { trimmed.indexOf(it, ignoreCase = true).takeIf { i -> i >= 0 } }
                .minOrNull()
            val safe = if (cut != null) trimmed.substring(0, cut).trimEnd() else trimmed
            return safe.ifEmpty { "redacted" }
        }
    }
}
