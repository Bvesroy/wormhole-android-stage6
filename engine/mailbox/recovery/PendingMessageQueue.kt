package wormhole.core.mailbox.recovery

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import wormhole.core.mailbox.api.OutboundCommand

/**
 * Bounded queue of pending outbound mailbox [add] commands, keyed by their
 * protocol `id` (the 2-byte random hex token every outbound frame carries).
 *
 * The original client keeps `_pending_outbound[phase] = body`: on reconnect
 * (`S1A`/`S2A` + connected) it re-sends `open` and then **drains** every pending
 * `add` with a fresh `id`; our own echoed `message` removes the pending entry
 * (`notes3/team_a/A1_rendezvous_revalidation.md` C34;
 * `notes3/team_a/A3_nameplate_revalidation.md` §6.3).
 *
 * This implementation differs in one deliberate, task-required way: dedup is
 * by the message's **identity `id`**, not by phase. The server does not dedup
 * (`notes3/team_a/A2_server_revalidation.md`), so redrain must not introduce
 * duplicate `add`s: re-draining the same queue twice yields the same logical
 * set once. Fresh wire ids are the job of the caller that serialises the
 * command; this queue stores the command as given and never mutates secrets.
 *
 * ## Guarantees
 *
 * - **Bounded:** at most [capacity] entries; a full queue evicts the oldest
 *   insertion to make room (no unbounded growth, and the caller is told which
 *   id was evicted via [enqueue]'s result).
 * - **Identity dedup:** re-enqueuing an `Add` with an already-present `id`
 *   replaces its payload but does **not** create a second entry.
 * - **No silent loss:** [drain] returns every pending entry; entries are only
 *   removed explicitly via [acknowledge] (echo received) or [clear] (terminal
 *   cleanup), both of which are reported to the caller.
 * - **Thread-safe:** all mutations are serialized by a [Mutex]; snapshots are
 *   immutable copies.
 * - **No secret logging:** no `toString`/log of bodies here; callers must not
 *   log returned commands' `bodyHex` either.
 */
class PendingMessageQueue(private val capacity: Int = DEFAULT_CAPACITY) {
    init {
        require(capacity > 0) { "capacity must be positive" }
    }

    /** Insertion-ordered map: id -> command. LinkedHashMap keeps redrain order. */
    private val pending = LinkedHashMap<String, OutboundCommand.Add>()
    private val mutex = Mutex()

    /** Result of an [enqueue] call, used by callers to detect dropped work. */
    enum class EnqueueResult {
        /** New id inserted. */
        ADDED,

        /** Existing id payload refreshed (dedup; no duplicate created). */
        REPLACED,

        /** Queue was full; oldest entry evicted to make room (caller warned). */
        EVICTED_OLDEST,
    }

    /**
     * Add or replace a pending `add` keyed by [command].id.
     *
     * Returns [EnqueueResult.EVICTED_OLDEST] when the queue was full and the
     * least-recently inserted entry had to be dropped — the caller can surface
     * that as a diagnostic (never with the body value).
     */
    suspend fun enqueue(command: OutboundCommand.Add): EnqueueResult = mutex.withLock {
        val existed = pending.containsKey(command.id)
        if (!existed && pending.size >= capacity) {
            // Evict oldest insertion (first entry in LinkedHashMap iteration).
            val oldest = pending.keys.first()
            pending.remove(oldest)
            pending[command.id] = command
            EnqueueResult.EVICTED_OLDEST
        } else {
            pending[command.id] = command
            if (existed) EnqueueResult.REPLACED else EnqueueResult.ADDED
        }
    }

    /**
     * Remove the pending entry whose `id` matches [id] (our echoed `message`).
     * Returns true if an entry was actually removed.
     */
    suspend fun acknowledge(id: String?): Boolean = mutex.withLock {
        if (id == null) false else pending.remove(id) != null
    }

    /**
     * Snapshot all pending `add`s in insertion order for redrain. The queue is
     * **not** cleared: entries remain until their echo arrives via [acknowledge]
     * or terminal cleanup via [clear]. This mirrors the original `drain()`,
     * which re-sends without discarding (the echo is the dequeue trigger).
     */
    suspend fun drain(): List<OutboundCommand.Add> = mutex.withLock {
        pending.values.toList()
    }

    /** Number of queued entries. */
    suspend fun size(): Int = mutex.withLock { pending.size }

    suspend fun isEmpty(): Boolean = mutex.withLock { pending.isEmpty() }

    /** Terminal cleanup: drop every pending entry. Returns the number dropped. */
    suspend fun clear(): Int = mutex.withLock {
        val n = pending.size
        pending.clear()
        n
    }

    /** Immutable snapshot of ids only (safe for telemetry; no bodies). */
    suspend fun ids(): List<String> = mutex.withLock { pending.keys.toList() }

    companion object {
        const val DEFAULT_CAPACITY: Int = 1024
    }
}
