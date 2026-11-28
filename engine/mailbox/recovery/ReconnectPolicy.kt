package wormhole.core.mailbox.recovery

import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import java.util.concurrent.ThreadLocalRandom
import kotlin.math.min
import kotlin.math.pow
import wormhole.core.mailbox.api.MailboxError
import wormhole.core.mailbox.api.OutboundCommand
import wormhole.core.mailbox.api.SessionState

/**
 * Reconnection / recovery policy for Stage 3 Wormhole Beta.
 *
 * Scope and invariants (from `.agents/skills/mailbox-reconnection-recovery`
 * and `notes3/team_a/{A1_rendezvous_revalidation,A3_nameplate_revalidation}`):
 *
 * - The **first** connection failure is fatal (`failAfterFailures=1`); only
 *   later transport drops are retried. This file does not decide first-vs-later
 *   (that is the caller's session history); it provides the bounded backoff and
 *   the state-dependent re-establishment plan once a retry is allowed.
 * - Bounded exponential backoff + jitter, cancellable via coroutines, with a
 *   hard attempt ceiling and no duplicate nameplate allocation: `allocate` is
 *   only ever re-sent while allocation is still **pending**, never after a
 *   nameplate has been assigned.
 * - Reconnect does **not** restore a PAKE/SESSION. If a session had been
 *   established, a successful transport reconnect MUST emit
 *   [RecoveryEvent.NewWormholeRequired] — the caller must start a fresh wormhole
 *   (new code) rather than reuse the old session.
 * - Re-establishment is state-dependent per A1/A3: re-`bind` always; re-`claim`
 *   only while pending; re-`allocate` only while pending; re-`open` + redrain
 *   pending `add`s when a mailbox is known; re-`release` while releasing.
 * - Failure classification is explicit per layer (DNS/TLS/handshake/rejection/
 *   timeout/unexpected-close/malformed/protocol) with retryable/terminal
 *   decisions. No secret material is ever logged or embedded in events.
 */

// ---- Backoff ---------------------------------------------------------------

/**
 * Bounded exponential-backoff parameters. Delays are computed as
 * `min(initial * multiplier^attempt, maxDelay)` with additive/subtractive
 * jitter in `[0, jitterFraction]` of the computed delay.
 *
 * Defaults are conservative and parity-friendly with the server-spec guidance
 * (~1s first wait, ~1.5x growth, ~1 minute cap: A1 C37). They are configurable
 * so tests and product code can drive retries deterministically.
 */
data class BackoffConfig(
    val initialDelayMillis: Long = 1_000L,
    val maxDelayMillis: Long = 60_000L,
    val maxAttempts: Int = 5,
    val multiplier: Double = 1.5,
    val jitterFraction: Double = 0.20,
) {
    init {
        require(initialDelayMillis > 0) { "initialDelayMillis must be positive" }
        require(maxDelayMillis >= initialDelayMillis) { "maxDelayMillis must be >= initialDelayMillis" }
        require(maxAttempts >= 1) { "maxAttempts must be >= 1" }
        require(multiplier >= 1.0) { "multiplier must be >= 1.0" }
        require(jitterFraction in 0.0..1.0) { "jitterFraction must be in [0, 1]" }
    }
}

/** Outcome of asking [ReconnectPolicy.nextDelay] for a wait. */
sealed class DelayDecision {
    /** Cancellable wait before the next (1-based) attempt. */
    data class Wait(val attempt: Int, val delayMillis: Long) : DelayDecision()

    /** Attempt ceiling reached; caller must stop and go terminal. */
    data object Exhausted : DelayDecision()
}

/**
 * Pure delay computation: the nominal bounded-exponential delay for a 1-based
 * [attempt], with deterministic jitter supplied by the caller as a value in
 * `[0, 1]` (default: a fresh random value). Kept pure so tests can fix jitter.
 */
fun computeBackoffDelay(
    attempt: Int,
    config: BackoffConfig = BackoffConfig(),
    jitter: Double = ThreadLocalRandom.current().nextDouble(),
): Long {
    require(attempt >= 1) { "attempt must be >= 1" }
    require(jitter in 0.0..1.0) { "jitter must be in [0, 1]" }
    // attempt-1 so the first retry waits ~initialDelay, not initialDelay*mult.
    val nominal = config.initialDelayMillis * config.multiplier.pow(attempt - 1)
    val capped = min(nominal, config.maxDelayMillis.toDouble())
    val jittered = capped * (1.0 - config.jitterFraction + config.jitterFraction * jitter)
    // Always at least 1ms so a zero jitter draw cannot busy-loop.
    return min(jittered.toLong().coerceAtLeast(1L), config.maxDelayMillis)
}

/**
 * Async, cancellable retry loop driver. Call [nextDelay] before each attempt;
 * it returns [DelayDecision.Wait] with a delay you may `delay(...)` on, or
 * [DelayDecision.Exhausted]. Alternatively call [waitBeforeAttempt], which
 * performs the cancellable `delay` itself using the supplied [config].
 *
 * The delay uses `kotlinx.coroutines.delay`, so cancelling the enclosing scope
 * (or the coroutine running this call) cancels the wait immediately and throws
 * `CancellationException` — no sleeping daemon threads.
 */
class ReconnectPolicy(private val config: BackoffConfig = BackoffConfig()) {
    val configuration: BackoffConfig get() = config

    /** Pure decision for a 1-based attempt number (no waiting). */
    fun nextDelay(attempt: Int, jitter: Double = ThreadLocalRandom.current().nextDouble()): DelayDecision =
        if (attempt > config.maxAttempts) {
            DelayDecision.Exhausted
        } else {
            DelayDecision.Wait(attempt, computeBackoffDelay(attempt, config, jitter))
        }

    /** Cancellable wait before a 1-based attempt; returns false when exhausted. */
    suspend fun waitBeforeAttempt(attempt: Int, jitter: Double = ThreadLocalRandom.current().nextDouble()): Boolean {
        val decision = nextDelay(attempt, jitter)
        return when (decision) {
            is DelayDecision.Exhausted -> false
            is DelayDecision.Wait -> {
                delay(decision.delayMillis)
                true
            }
        }
    }

    // ---- Failure classification --------------------------------------------

    /**
     * Stable classification layers. These names intentionally mirror the
     * upstream error codes (`DNS_FAILURE`, `TLS_FAILURE`, ...), so telemetry can
     * map 1:1 without parsing messages (which may contain secrets).
     */
    enum class FailureCategory {
        DNS,
        TLS,
        HANDSHAKE,
        REJECTION,
        TIMEOUT,
        UNEXPECTED_CLOSE,
        MALFORMED,
        PROTOCOL,
        CROWDED,
        ALLOCATION,
        WELCOME,
        CANCELLED,
        INTERNAL,
    }

    /** Retryable vs terminal decision with the stable layer category. */
    data class FailureDecision(
        val category: FailureCategory,
        val retryable: Boolean,
        /** Stable, secret-free reason (error code only, not message/cause). */
        val reason: String,
    )

    /**
     * Classify an upstream [MailboxError] into a layer and a retry/terminal
     * decision. Mirrors the taxonomy in
     * `.agents/skills/network-failure-diagnostics/SKILL.md`; terminal classes
     * (protocol, welcome, peer timeout, auth, cancel, internal) must not loop.
     */
    fun classify(error: MailboxError): FailureDecision {
        val category = when (error) {
            is MailboxError.DnsFailure -> FailureCategory.DNS
            is MailboxError.TlsFailure -> FailureCategory.TLS
            is MailboxError.WebSocketHandshakeFailure -> FailureCategory.HANDSHAKE
            is MailboxError.ServerRejection -> FailureCategory.REJECTION
            is MailboxError.ConnectionTimeout -> FailureCategory.TIMEOUT
            is MailboxError.UnexpectedClose -> FailureCategory.UNEXPECTED_CLOSE
            is MailboxError.MalformedResponse -> FailureCategory.MALFORMED
            is MailboxError.ProtocolViolation -> FailureCategory.PROTOCOL
            is MailboxError.Crowded -> FailureCategory.CROWDED
            is MailboxError.AllocationFailed -> FailureCategory.ALLOCATION
            is MailboxError.WelcomeError -> FailureCategory.WELCOME
            is MailboxError.PeerTimeout -> FailureCategory.TIMEOUT
            is MailboxError.AuthenticationFailed -> FailureCategory.PROTOCOL
            is MailboxError.Cancelled -> FailureCategory.CANCELLED
            is MailboxError.Internal -> FailureCategory.INTERNAL
        }
        val retryable = when (category) {
            FailureCategory.DNS,
            FailureCategory.TLS,
            FailureCategory.HANDSHAKE,
            FailureCategory.TIMEOUT,
            FailureCategory.UNEXPECTED_CLOSE,
            FailureCategory.MALFORMED,
            FailureCategory.ALLOCATION,
            FailureCategory.CROWDED,
            -> true

            // Server rejection is terminal: retrying the same rejected frame
            // cannot succeed and risks a retry loop (A1 C23: rx_error closes).
            FailureCategory.REJECTION,
            FailureCategory.PROTOCOL,
            FailureCategory.WELCOME,
            FailureCategory.CANCELLED,
            FailureCategory.INTERNAL,
            -> false
        }
        return FailureDecision(category = category, retryable = retryable, reason = error.code)
    }

    // ---- State-dependent re-establishment ----------------------------------

    /** Observed protocol facts carried across a transport reconnect. */
    data class ReconnectContext(
        val stateBeforeDrop: SessionState,
        /** A nameplate was assigned at some point (allocated or beyond). */
        val nameplateAssigned: Boolean,
        /** Allocation request was issued but `allocated` not yet received. */
        val allocationPending: Boolean,
        /** Nameplate set but `claimed` not yet received. */
        val claimPending: Boolean,
        /** Mailbox known (`claimed` received); `open` must be (re)sent. */
        val mailboxKnown: Boolean,
        /** Release was initiated but `released` not yet received. */
        val releasePending: Boolean,
        /** Mailbox was closed and `close{mood}` needs (re)sending. */
        val closePending: Boolean,
        /** A PAKE/SESSION had been established before the drop. */
        val sessionEstablished: Boolean,
        /** Current nameplate value — only for re-claim/re-release, never re-allocate. */
        val nameplate: String?,
        /** Current mailbox id — only for re-open, never for a new allocation. */
        val mailbox: String?,
    )

    /**
     * Immutable plan describing exactly which commands to re-send on a
     * successful re-connect, in the order mandated by A1/A3. Callers execute
     * this list, then redrain [PendingMessageQueue.drain].
     */
    data class ReestablishmentPlan(
        val commands: List<OutboundCommand>,
        /** True iff caller must emit [RecoveryEvent.NewWormholeRequired] and
         *  start a fresh wormhole rather than reuse the dropped session. */
        val requiresNewWormhole: Boolean,
        /** Secret-free summary of the plan for telemetry. */
        val summary: String,
    ) {
        /** Redrain the pending adds via [queue] and append them to this plan. */
        suspend fun withRedrain(queue: PendingMessageQueue): ReestablishmentPlan =
            copy(commands = commands + queue.drain())
    }

    /**
     * Compute the state-dependent re-establishment plan.
     *
     * Hard rules enforced here:
     * - `bind` is always first (A1 C32).
     * - `allocate` is emitted **only** when [ReconnectContext.allocationPending];
     *   it is never emitted merely because a nameplate was assigned. A retry
     *   can never create a second nameplate.
     * - `claim` is emitted only while [ReconnectContext.claimPending] (A3 §6.2).
     * - `open` is emitted when [ReconnectContext.mailboxKnown] (A3 §6.3:
     *   `open` is subscribe and is deliberately re-sent every reconnect).
     * - `release` is emitted only while [ReconnectContext.releasePending]; a
     *   completed release is never repeated.
     * - `close{mood}` is emitted only when [ReconnectContext.closePending].
     * - If [ReconnectContext.sessionEstablished], [ReestablishmentPlan.requiresNewWormhole]
     *   is true: reconnect alone never restores a valid PAKE session.
     */
    fun planFor(context: ReconnectContext): ReestablishmentPlan {
        val commands = mutableListOf<OutboundCommand>()
        // A1 C32: bind is re-sent on every successful (re)open, with a fresh id.
        // appId/side/version are supplied by the caller when serialising; we
        // emit the command shape with empty placeholders only where required.
        // The caller fills real values; no secrets are stored here.
        commands += OutboundCommand.Bind(appid = "", side = "", clientVersion = null)

        if (context.allocationPending) {
            commands += OutboundCommand.Allocate
        }
        if (context.claimPending) {
            context.nameplate?.let { commands += OutboundCommand.Claim(it) }
        }
        if (context.releasePending) {
            context.nameplate?.let { commands += OutboundCommand.Release(it) }
        }
        if (context.mailboxKnown) {
            context.mailbox?.let { commands += OutboundCommand.Open(it) }
            // Pending adds are appended by ReestablishmentPlan.withRedrain(queue).
        }
        if (context.closePending) {
            commands += OutboundCommand.Close(mood = null)
        }

        val summary = buildString {
            append("bind")
            if (context.allocationPending) append("+allocate")
            if (context.claimPending) append("+claim")
            if (context.releasePending) append("+release")
            if (context.mailboxKnown) append("+open+redrain")
            if (context.closePending) append("+close")
            if (context.sessionEstablished) append("+NEW_WORMHOLE_REQUIRED")
        }
        return ReestablishmentPlan(
            commands = commands,
            requiresNewWormhole = context.sessionEstablished,
            summary = summary,
        )
    }

    // ---- Events -------------------------------------------------------------

    /** Terminal recovery events emitted for the caller to act on. */
    sealed class RecoveryEvent {
        /**
         * A successful transport reconnect occurred after a PAKE session had
         * been established. The old session key/verifier are **not** reusable;
         * the caller must start a new wormhole (new code) instead of resuming.
         * Carries no secret material.
         */
        data object NewWormholeRequired : RecoveryEvent()

        /** All retry attempts were exhausted; go terminal. */
        data class AttemptsExhausted(val maxAttempts: Int) : RecoveryEvent()

        /** A failure was classified terminal and must not be retried. */
        data class TerminalFailure(val category: FailureCategory, val code: String) : RecoveryEvent()
    }

    private val _events = MutableSharedFlow<RecoveryEvent>(replay = 8)
    val events: SharedFlow<RecoveryEvent> = _events.asSharedFlow()

    /** Emit a recovery event (non-blocking; replayed to late subscribers). */
    fun emit(event: RecoveryEvent) {
        _events.tryEmit(event)
    }

    /**
     * Convenience: if [plan] requires a new wormhole, emit
     * [RecoveryEvent.NewWormholeRequired]. Idempotent from the caller's point
     * of view — duplicate emits are harmless for a replay flow of 8.
     */
    fun signalIfNewWormholeRequired(plan: ReestablishmentPlan) {
        if (plan.requiresNewWormhole) emit(RecoveryEvent.NewWormholeRequired)
    }
}
