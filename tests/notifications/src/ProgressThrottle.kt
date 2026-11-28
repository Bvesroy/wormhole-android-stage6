package tests.notifications

/**
 * Pure, JVM-only reference implementation of the notification progress rule in
 * ANDROID/CONTRACTS.md §5 line 84: "Progress updates throttled to <=5 Hz and only on
 * change". No Android imports; no runtime behavior is asserted by this file.
 *
 * When platform/notifications/ProgressThrottle.kt lands (Team D, declared seam in
 * ANDROID/NOTIFICATION_ARCHITECTURE.md §5), replace this reference with an import of
 * the production class without changing the test cases.
 */
object ProgressThrottle {
    /** 5 Hz => one post allowed per 200 ms window (inclusive at the boundary). */
    const val MIN_INTERVAL_MS: Long = 200L

    /** The tuple that must change before a new post is allowed. */
    data class ProgressKey(
        val status: String,
        val bytesTransferred: Long,
        val bytesTotal: Long,
    )

    data class State(
        val lastPostAtMs: Long? = null,
        val lastPosted: ProgressKey? = null,
    )

    /**
     * Decision table:
     *  - never posted for this id -> ALLOW
     *  - unchanged (status, transferred, total) -> REJECT (change-only)
     *  - elapsed < MIN_INTERVAL_MS -> REJECT (>5 Hz)
     *  - otherwise -> ALLOW
     *
     * Elapsed is computed with the caller's clock; negative elapsed (clock went
     * backwards) is treated as 0 => REJECT, which is the fail-closed choice.
     */
    fun decide(state: State, nowMs: Long, candidate: ProgressKey): Decision {
        val previous = state.lastPosted ?: return Decision.ALLOW
        if (previous == candidate) return Decision.REJECT_UNCHANGED
        val last = state.lastPostAtMs ?: return Decision.ALLOW
        val elapsed = nowMs - last
        if (elapsed < MIN_INTERVAL_MS) return Decision.REJECT_TOO_FREQUENT
        return Decision.ALLOW
    }

    /** Applies an ALLOW decision, producing the next state. No-op on rejection. */
    fun apply(state: State, nowMs: Long, candidate: ProgressKey): State =
        if (decide(state, nowMs, candidate) == Decision.ALLOW) {
            State(lastPostAtMs = nowMs, lastPosted = candidate)
        } else {
            state
        }

    enum class Decision { ALLOW, REJECT_UNCHANGED, REJECT_TOO_FREQUENT }
}
