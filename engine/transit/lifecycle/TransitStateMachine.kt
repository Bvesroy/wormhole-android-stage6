package wormhole.core.transit.lifecycle

import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import wormhole.core.transit.api.TransitError

/** Internal attempt ledger for one engine; no global state. */
class TransitStateMachine {
    data class AttemptOutcome(val kind: Kind, val label: String, val error: TransitError? = null) {
        enum class Kind { LISTENING, DIRECT_STARTED, RELAY_SCHEDULED, HANDSHAKE_OK, WON, LOST_NEVERMIND, LOST_CLOSED, FAILED, TIMEOUT, CANCELLED, CLOSED }
    }
    private val _outcomes = MutableSharedFlow<AttemptOutcome>(replay = 16, extraBufferCapacity = 64)
    val outcomes: SharedFlow<AttemptOutcome> = _outcomes.asSharedFlow()
    private val lock = Any()
    @Volatile private var winnerClaimed = false
    @Volatile private var firstFailure: TransitError? = null
    val hasWinner: Boolean get() = winnerClaimed
    fun firstFailure(): TransitError? = firstFailure
    fun claimWinner(label: String): Boolean = synchronized(lock) {
        if (winnerClaimed) { _outcomes.tryEmit(AttemptOutcome(AttemptOutcome.Kind.LOST_CLOSED, label)); false }
        else { winnerClaimed = true; _outcomes.tryEmit(AttemptOutcome(AttemptOutcome.Kind.WON, label)); true }
    }
    fun report(kind: AttemptOutcome.Kind, label: String, error: TransitError? = null) = synchronized(lock) {
        if (error != null && firstFailure == null) firstFailure = error
        _outcomes.tryEmit(AttemptOutcome(kind, label, error))
    }
}
