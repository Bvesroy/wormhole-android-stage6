package wormhole.core.mailbox.allocation

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import wormhole.core.crypto.api.CodeCodec
import wormhole.core.crypto.api.CryptoError
import wormhole.core.crypto.code.PgpWordList
import wormhole.core.mailbox.api.AllocatedNameplate
import wormhole.core.mailbox.api.MailboxError
import wormhole.core.mailbox.api.OutboundCommand
import wormhole.core.mailbox.api.ServerEvent
import wormhole.core.mailbox.recovery.PendingMessageQueue
import java.security.SecureRandom

/**
 * Nameplate allocation + mailbox lifecycle for Stage 3 Wormhole Beta.
 *
 * Implements the *exact original* lifecycle revalidated in
 * `notes3/team_a/A3_nameplate_revalidation.md` at pinned SHA `e2c3f35`:
 *
 *  1. `allocate` -> `allocated{nameplate}` -> build code with
 *     `CodeCodec.format(nameplate, words)` from two CSPRNG bytes (odd-first PGP).
 *  2. ALWAYS send explicit `claim{nameplate}` after the nameplate is known,
 *     even though allocation auto-claims server-side (A3 §2).
 *  3. `claimed{mailbox}` -> `open{mailbox}`.
 *  4. Release is triggered by the FIRST inbound peer `message` (A3 §3.1);
 *     wire body is `{type:release, nameplate, id}` with **no mailbox field**
 *     (A1 correction, [OutboundCommand.Release]). The code is consumed only
 *     after the server replies `released` (A3 §3.4).
 *  5. `inputCode(code)` parses via [CodeCodec] and claims directly — no
 *     `allocate` command is sent (A3 §5.3).
 *  6. Reconnect asymmetry (A3 §6): Allocator re-sends `allocate` only while
 *     pending; Nameplate re-sends `claim` while pending and `release` while
 *     releasing, nothing once claimed/released; Mailbox re-opens and
 *     re-drains pending adds on every reconnect.
 *  7. Failures (`crowded`, `reclaimed`, invalid nameplate, allocation failure)
 *     surface as [AllocationResult] values; no secret material is logged or
 *     placed in a reason.
 *
 * ## Single owner of pending adds (J1 agreement with G1)
 *
 * This class does **not** own a pending-add buffer. [pendingQueue] — G1's
 * bounded [PendingMessageQueue] — is the single authoritative owner of
 * outbound `add` redrain state. This allocator only records the mailbox id and
 * re-sends `open` on reconnect; the caller supplies the queue (shared with
 * `ReconnectPolicy`) and this class delegates redrain to it via [drainPendingAdds]
 * / [enqueueAdd]. That avoids the duplicate queue J1 rejected and preserves the
 * server's no-dedup invariant (`A2_server_revalidation.md:150-151`).
 *
 * The class owns no transport: it emits [OutboundCommand]s through [send] and
 * accepts server input through [onServerEvent], [onServerError], [onConnected]
 * and [onLost]. All mutating entry points are `suspend` and serialized by a
 * [Mutex], so concurrent frames/callbacks cannot interleave into an illegal
 * state.
 */

// ---- Public result model --------------------------------------------------

/** Stable, secret-free snapshots of the allocator's point in the lifecycle. */
enum class NameplatePhase {
    /** No code path selected yet, or a non-fatal input was ignored. */
    IDLE,
    /** `allocate` sent; waiting for `allocated{nameplate}`. */
    ALLOCATING,
    /** Nameplate known; `claim` sent or queued; waiting for `claimed{mailbox}`. */
    CLAIMING,
    /** `claimed{mailbox}` received; `open{mailbox}` sent or queued. */
    OPEN,
    /** First peer message received; `release` sent or queued. */
    RELEASING,
    /** Server `released` received; code consumed. Terminal. */
    RELEASED,
    /** Terminal failure; see [AllocationResult.Failed]. */
    FAILED,
}

/**
 * Closed set of outputs returned by every mutating entry point.
 *
 * Reasons are static public error codes only — no code, server frame body,
 * PGP word or random byte is ever forwarded into a [Failed] value.
 */
sealed class AllocationResult {
    /** Nothing to emit (duplicate/irrelevant input, or terminal no-op). */
    data object NoOp : AllocationResult()

    /** A code was built (allocation) or accepted (inputCode). */
    data class CodeReady(val allocated: AllocatedNameplate) : AllocationResult()

    /** `claimed{mailbox}` arrived; the caller may start the key exchange. */
    data class MailboxReady(val mailbox: String) : AllocationResult()

    /** Server confirmed `released`; the code is now consumed. */
    data object CodeConsumed : AllocationResult()

    /** Failure with a public, secret-free error code. */
    data class Failed(val code: String, val error: MailboxError) : AllocationResult()
}

/** Public error codes (stable strings, safe to log/telemeter). */
object AllocationErrorCodes {
    const val CROWDED = "CROWDED"
    const val RECLAIMED = "RECLAIMED"
    const val INVALID_NAMEPLATE = "INVALID_NAMEPLATE"
    const val ALLOCATION_FAILED = "ALLOCATION_FAILED"
    const val MALFORMED_CLAIMED = "MALFORMED_CLAIMED"
    const val PROTOCOL_VIOLATION = "PROTOCOL_VIOLATION"
    const val SERVER_ERROR = "SERVER_ERROR"
}

// ---- Implementation -------------------------------------------------------

/**
 * @param codec read-only `CodeCodec` (use `CodeCodecImpl`); used for both
 *   [format] on allocation and [parse] on [inputCode].
 * @param send transport sink for outbound commands; commands are emitted one
 *   at a time, in lifecycle order. The sink must not re-enter this allocator.
 * @param wordlist canonical PGP wordlist; `chooseWords` is odd-first (A3 §4.3).
 * @param random default [SecureRandom]; injectable for deterministic tests.
 * @param wordCount default 2 (upstream `allocate_code` default, A3 §4.1).
 * @param pendingQueue single owner of pending adds (G1's [PendingMessageQueue]);
 *   inject the coordinator's shared instance so redrain is not duplicated.
 */
class NameplateAllocator(
    private val codec: CodeCodec,
    private val send: suspend (OutboundCommand) -> Unit,
    private val wordlist: PgpWordList = PgpWordList.INSTANCE,
    private val random: SecureRandom = SecureRandom(),
    private val wordCount: Int = DEFAULT_WORD_COUNT,
    private val pendingQueue: PendingMessageQueue = PendingMessageQueue(),
) {
    private val mutex = Mutex()

    private var phase: NameplatePhase = NameplatePhase.IDLE
    private var connected: Boolean = false

    // Allocator sub-machine (`_allocator.py:80-97`): pending until `allocated`;
    // never re-issued after success.
    private var allocationPending: Boolean = false
    private var codeLength: Int = wordCount

    // Nameplate sub-machine (`_nameplate.py:175-213`).
    private var nameplate: String? = null
    private var claimPending: Boolean = false
    private var releasePending: Boolean = false
    private var codeConsumed: Boolean = false

    // Mailbox sub-machine (`_mailbox.py:134-239`): mailbox is remembered
    // across reconnects and `open` is re-sent. Pending adds are owned solely
    // by [pendingQueue] (G1); this class only triggers redrain via [drainPendingAdds].
    private var mailbox: String? = null
    private var mailboxOpened: Boolean = false

    /** Immutable snapshot for observability; never carries secret material. */
    fun snapshot(): Snapshot {
        // Lock-free reads of independent fields are sufficient for telemetry;
        // mutating entry points hold [mutex]. Each field is volatile-like via
        // the monitor-free read, so no torn objects are observable. Pending-add
        // depth is available from `pendingQueue.size()` (a suspend call), not here.
        return Snapshot(
            phase = phase,
            connected = connected,
            nameplateKnown = nameplate != null,
            mailbox = mailbox,
            claimPending = claimPending,
            releasePending = releasePending,
            codeConsumed = codeConsumed,
        )
    }

    data class Snapshot(
        val phase: NameplatePhase,
        val connected: Boolean,
        val nameplateKnown: Boolean,
        val mailbox: String?,
        val claimPending: Boolean,
        val releasePending: Boolean,
        val codeConsumed: Boolean,
    )

    // ---- Entry points: code selection -------------------------------------

    /**
     * Allocate path (`Boss.allocate_code` -> `Code.allocate_code`).
     * Sends `allocate` immediately when connected; otherwise stashes [length]
     * and emits it on the next [onConnected] (A3 §1.3).
     */
    suspend fun allocate(length: Int = wordCount): AllocationResult = mutex.withLock {
        if (phase != NameplatePhase.IDLE) return@withLock AllocationResult.NoOp
        if (length < 0) {
            phase = NameplatePhase.FAILED
            return@withLock AllocationResult.Failed(
                AllocationErrorCodes.ALLOCATION_FAILED,
                MailboxError.AllocationFailed("invalid word count"),
            )
        }
        codeLength = length
        allocationPending = true
        phase = NameplatePhase.ALLOCATING
        if (connected) send(OutboundCommand.Allocate)
        AllocationResult.NoOp
    }

    /**
     * Input-code path (`Boss.input_code` -> `Code.set_code`). Parses with
     * [CodeCodec] and claims directly — **no `allocate`** (A3 §5.3). An invalid
     * code yields [AllocationResult.Failed] with code
     * [AllocationErrorCodes.INVALID_NAMEPLATE] and leaves the state IDLE.
     */
    suspend fun inputCode(code: String): AllocationResult = mutex.withLock {
        if (phase != NameplatePhase.IDLE) return@withLock AllocationResult.NoOp
        val parsed = try {
            codec.parse(code)
        } catch (e: CryptoError.InvalidInput) {
            // Never forward e.message: it embeds the user-entered code.
            return@withLock AllocationResult.Failed(
                AllocationErrorCodes.INVALID_NAMEPLATE,
                MailboxError.ProtocolViolation(detail = "invalid code"),
            )
        }
        if (!isValidNameplate(parsed.nameplate)) {
            return@withLock AllocationResult.Failed(
                AllocationErrorCodes.INVALID_NAMEPLATE,
                MailboxError.ProtocolViolation(detail = "invalid nameplate"),
            )
        }
        allocationPending = false
        phase = NameplatePhase.CLAIMING
        val canonical = codec.format(parsed.nameplate, parsed.words)
        recordNameplate(parsed.nameplate)
        // recordNameplate() above already emits the EXPLICIT claim and sets
        // claimPending (A3 §2) — do NOT send a second claim: the server replies
        // "only one claim per connection" (J1 case-2 diagnosis).
        AllocationResult.CodeReady(AllocatedNameplate(parsed.nameplate, canonical))
    }

    // ---- Server event input ------------------------------------------------

    /**
     * Route one already-dispatched [ServerEvent]. Callers pass events from
     * `MessageDispatcher.onServerFrame`; raw frames never enter this class.
     * Server `DispatchResult.Error` values go to [onServerError].
     */
    suspend fun onServerEvent(event: ServerEvent): AllocationResult = mutex.withLock {
        when (event) {
            is ServerEvent.Allocated -> onAllocated(event.nameplate)
            is ServerEvent.Claimed -> onClaimed(event.mailbox)
            is ServerEvent.Released -> onReleased()
            is ServerEvent.MessageReceived -> onPeerMessage()
            // welcome/nameplates/ack/pong/closed are owned by other components.
            else -> AllocationResult.NoOp
        }
    }

    /**
     * Handle a dispatcher-level server error: `crowded`, `reclaimed`, and
     * allocation failures are mapped to the corresponding public codes.
     *
     * The frozen API (`MailboxApi.kt:98-108`) has NO `ServerEvent` error variant;
     * inbound `type:"error"` frames are decoded by `MessageDispatcherImpl` into
     * [MailboxError.ServerRejection] (or [MailboxError.Crowded] for `crowded`).
     * Callers pass `DispatchResult.Error.error` here — never a fabricated server
     * event — so there is no `ErrorFrame` symbol to resolve (J1 §2.4).
     */
    suspend fun onServerError(error: MailboxError): AllocationResult = mutex.withLock {
        when (error) {
            is MailboxError.Crowded -> fail(AllocationErrorCodes.CROWDED, error)
            is MailboxError.AllocationFailed -> fail(AllocationErrorCodes.ALLOCATION_FAILED, error)
            is MailboxError.ServerRejection -> when {
                error.error.equals("crowded", ignoreCase = true) ->
                    fail(AllocationErrorCodes.CROWDED, MailboxError.Crowded(""))
                error.error.equals("reclaimed", ignoreCase = true) ->
                    fail(AllocationErrorCodes.RECLAIMED, error)
                else -> fail(AllocationErrorCodes.SERVER_ERROR, error)
            }
            is MailboxError.ProtocolViolation -> fail(AllocationErrorCodes.PROTOCOL_VIOLATION, error)
            is MailboxError.MalformedResponse -> fail(AllocationErrorCodes.MALFORMED_CLAIMED, error)
            else -> AllocationResult.NoOp
        }
    }

    /** Call after bind/welcome on a (re)connected transport. */
    suspend fun onConnected(): AllocationResult = mutex.withLock {
        if (connected) return@withLock AllocationResult.NoOp
        connected = true

        // Allocator: re-send only while pending; never after success
        // (`_allocator.py:89-97`).
        if (allocationPending && phase == NameplatePhase.ALLOCATING) {
            send(OutboundCommand.Allocate)
        }

        // Nameplate asymmetry (`_nameplate.py:183/186/192/199/210`):
        // claim while pending, release while releasing, nothing once
        // claimed or released.
        val np = nameplate
        if (np != null) {
            if (claimPending) send(OutboundCommand.Claim(np))
            if (releasePending) send(OutboundCommand.Release(np))
        }

        // Mailbox: open is also subscribe — always re-open and re-drain
        // pending adds on reconnect (`_mailbox.py:217`, A3 §6.3). The queue
        // itself is owned by G1's PendingMessageQueue (single owner, J1 fix).
        val box = mailbox
        if (box != null && !codeConsumed && phase != NameplatePhase.FAILED) {
            send(OutboundCommand.Open(box))
            mailboxOpened = true
            drainPendingAdds()
        }
        AllocationResult.NoOp
    }

    /** Call when the transport drops; no frames are emitted here. */
    fun onLost() {
        connected = false
        mailboxOpened = false
    }

    /**
     * Send an outbound `add` for the opened mailbox and record it in the
     * single owner [pendingQueue] for reconnect redrain (A3 §6.3). The queue
     * dedups by command id and bounds memory; this allocator never keeps its
     * own copy. No-op before `claimed`.
     */
    suspend fun addPhase(phaseName: String, bodyHex: String, id: String): AllocationResult =
        mutex.withLock {
            val box = mailbox ?: return@withLock AllocationResult.NoOp
            if (codeConsumed || phase == NameplatePhase.FAILED) {
                return@withLock AllocationResult.NoOp
            }
            val command = OutboundCommand.Add(phaseName, bodyHex, id)
            pendingQueue.enqueue(command)
            if (connected && mailboxOpened) send(command)
            AllocationResult.NoOp
        }

    /** Cancel/close the nameplate side: release if still live (A3 §8.4). */
    suspend fun close(): AllocationResult = mutex.withLock {
        val np = nameplate
        when {
            phase == NameplatePhase.RELEASED || phase == NameplatePhase.FAILED -> AllocationResult.NoOp
            np != null && !codeConsumed && !releasePending -> {
                releasePending = true
                phase = NameplatePhase.RELEASING
                send(OutboundCommand.Release(np))
                AllocationResult.NoOp
            }
            else -> AllocationResult.NoOp
        }
    }

    // ---- Internal state machine steps (caller holds [mutex]) ---------------

    private suspend fun onAllocated(serverNameplate: String): AllocationResult {
        if (phase != NameplatePhase.ALLOCATING || !allocationPending) {
            return AllocationResult.NoOp
        }
        allocationPending = false
        if (!isValidNameplate(serverNameplate)) {
            phase = NameplatePhase.FAILED
            return AllocationResult.Failed(
                AllocationErrorCodes.INVALID_NAMEPLATE,
                MailboxError.ProtocolViolation(detail = "invalid nameplate"),
            )
        }

        // `Allocator.build_and_notify` -> `CodeCodec.format(nameplate, words)`
        // from `choose_words(length)`: odd-first, one SecureRandom byte/word
        // (`_wordlist.py:313-321`). Only the public code value is returned;
        // no word/byte is logged.
        val words = wordlist.chooseWords(codeLength) { random.nextInt(256).toUByte() }
        val code = codec.format(serverNameplate, words.split('-'))

        phase = NameplatePhase.CLAIMING
        recordNameplate(serverNameplate)
        return AllocationResult.CodeReady(AllocatedNameplate(serverNameplate, code))
    }

    /**
     * `N.set_nameplate` (A3 §1.6/§2): remember the nameplate and ALWAYS send an
     * explicit claim when connected; defer to reconnect when offline. Shared
     * by both the allocation and inputCode paths.
     */
    private suspend fun recordNameplate(value: String) {
        nameplate = value
        claimPending = true
        if (connected) send(OutboundCommand.Claim(value))
    }

    /** `claimed{mailbox}` -> `Mailbox.got_mailbox` -> `open{mailbox}`. */
    private suspend fun onClaimed(serverMailbox: String): AllocationResult {
        if (phase != NameplatePhase.CLAIMING) {
            // `_nameplate.py:192-195`: duplicate claimed frames are dropped.
            return AllocationResult.NoOp
        }
        claimPending = false
        if (serverMailbox.isEmpty()) {
            phase = NameplatePhase.FAILED
            return AllocationResult.Failed(
                AllocationErrorCodes.MALFORMED_CLAIMED,
                MailboxError.MalformedResponse(detail = "malformed claimed"),
            )
        }
        mailbox = serverMailbox
        phase = NameplatePhase.OPEN
        if (connected) {
            send(OutboundCommand.Open(serverMailbox))
            mailboxOpened = true
            drainPendingAdds()
        }
        return AllocationResult.MailboxReady(serverMailbox)
    }

    /**
     * First inbound peer message triggers release **before** the message is
     * forwarded to PAKE (`_mailbox.py:165-170`); later messages are no-ops.
     */
    private suspend fun onPeerMessage(): AllocationResult {
        val np = nameplate ?: return AllocationResult.NoOp
        if (phase != NameplatePhase.OPEN || releasePending || codeConsumed) {
            return AllocationResult.NoOp
        }
        releasePending = true
        phase = NameplatePhase.RELEASING
        // Exact body: nameplate only, no mailbox field (A1 correction).
        send(OutboundCommand.Release(np))
        return AllocationResult.NoOp
    }

    /** Server `released` moves `S4B -> S5`; only now is the code consumed. */
    private suspend fun onReleased(): AllocationResult {
        if (phase != NameplatePhase.RELEASING) return AllocationResult.NoOp
        releasePending = false
        codeConsumed = true
        phase = NameplatePhase.RELEASED
        pendingQueue.clear()
        mailboxOpened = false
        return AllocationResult.CodeConsumed
    }

    private suspend fun fail(code: String, error: MailboxError): AllocationResult {
        phase = NameplatePhase.FAILED
        allocationPending = false
        claimPending = false
        releasePending = false
        pendingQueue.clear()
        return AllocationResult.Failed(code, error)
    }

    /** Re-send every queued `add` from the single owner, in insertion order. */
    private suspend fun drainPendingAdds() {
        for (add in pendingQueue.drain()) send(add)
    }

    companion object {
        const val DEFAULT_WORD_COUNT: Int = 2

        /**
         * Upstream `check_valid_nameplate` (`server.py:11-19`) and
         * `_nameplate.py:12-15`: digits only, at most 40 characters. We
         * restrict to ASCII digits because the wire/server contract is ASCII;
         * a Unicode digit would be rejected by the deployed server.
         */
        fun isValidNameplate(nameplate: String): Boolean =
            nameplate.isNotEmpty() && nameplate.length <= 40 &&
                nameplate.all { it in '0'..'9' }
    }
}
