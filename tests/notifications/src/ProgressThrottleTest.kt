package tests.notifications

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

/** JVM decision-table tests for CONTRACTS.md §5 line 84 (<=5 Hz, change-only). */
class ProgressThrottleTest {

    private fun key(bytes: Long, status: String = "ACTIVE") =
        ProgressThrottle.ProgressKey(status, bytes, 1_000L)

    @Test
    fun `first update for an id is always allowed`() {
        val decision = ProgressThrottle.decide(ProgressThrottle.State(), 1_000L, key(0L))
        assertEquals(ProgressThrottle.Decision.ALLOW, decision)
    }

    @Test
    fun `update at 199 ms after last post is rejected as too frequent`() {
        val state = ProgressThrottle.State(lastPostAtMs = 1_000L, lastPosted = key(0L))
        assertEquals(
            ProgressThrottle.Decision.REJECT_TOO_FREQUENT,
            ProgressThrottle.decide(state, 1_199L, key(100L)),
        )
    }

    @Test
    fun `update at exactly 200 ms is allowed`() {
        val state = ProgressThrottle.State(lastPostAtMs = 1_000L, lastPosted = key(0L))
        assertEquals(
            ProgressThrottle.Decision.ALLOW,
            ProgressThrottle.decide(state, 1_200L, key(100L)),
        )
    }

    @Test
    fun `update beyond 200 ms with changed bytes is allowed`() {
        val state = ProgressThrottle.State(lastPostAtMs = 1_000L, lastPosted = key(0L))
        assertEquals(
            ProgressThrottle.Decision.ALLOW,
            ProgressThrottle.decide(state, 5_000L, key(500L)),
        )
    }

    @Test
    fun `unchanged tuple is rejected even when the interval elapsed`() {
        val state = ProgressThrottle.State(lastPostAtMs = 1_000L, lastPosted = key(0L))
        assertEquals(
            ProgressThrottle.Decision.REJECT_UNCHANGED,
            ProgressThrottle.decide(state, 9_999L, key(0L)),
        )
    }

    @Test
    fun `unchanged tuple is rejected before the frequency check`() {
        val state = ProgressThrottle.State(lastPostAtMs = 1_000L, lastPosted = key(0L))
        // Both conditions hold; change-only wins deterministically.
        assertEquals(
            ProgressThrottle.Decision.REJECT_UNCHANGED,
            ProgressThrottle.decide(state, 1_050L, key(0L)),
        )
    }

    @Test
    fun `status change with same bytes counts as change`() {
        val state = ProgressThrottle.State(lastPostAtMs = 1_000L, lastPosted = key(0L, "ACTIVE"))
        assertEquals(
            ProgressThrottle.Decision.ALLOW,
            ProgressThrottle.decide(state, 1_500L, key(0L, "COMPLETED")),
        )
    }

    @Test
    fun `bytesTotal change with same transferred bytes counts as change`() {
        val state = ProgressThrottle.State(lastPostAtMs = 1_000L, lastPosted = key(10L))
        val candidate = ProgressThrottle.ProgressKey("ACTIVE", 10L, 2_000L)
        assertEquals(
            ProgressThrottle.Decision.ALLOW,
            ProgressThrottle.decide(state, 1_300L, candidate),
        )
    }

    @Test
    fun `apply stores new state only on allow`() {
        val initial = ProgressThrottle.State(lastPostAtMs = 1_000L, lastPosted = key(0L))
        val rejected = ProgressThrottle.apply(initial, 1_100L, key(50L))
        assertEquals(initial, rejected)
        val allowed = ProgressThrottle.apply(initial, 1_250L, key(50L))
        assertNotEquals(initial, allowed)
        assertEquals(1_250L, allowed.lastPostAtMs)
        assertEquals(key(50L), allowed.lastPosted)
    }

    @Test
    fun `rejection does not advance the clock so stale state cannot be published`() {
        var state = ProgressThrottle.State(lastPostAtMs = 1_000L, lastPosted = key(0L))
        state = ProgressThrottle.apply(state, 1_050L, key(10L))
        state = ProgressThrottle.apply(state, 1_150L, key(20L))
        // 1_300 is 300 ms after the original post, so the latest candidate is allowed.
        assertEquals(
            ProgressThrottle.Decision.ALLOW,
            ProgressThrottle.decide(state, 1_300L, key(20L)),
        )
    }

    @Test
    fun `clock moving backwards is fail closed`() {
        val state = ProgressThrottle.State(lastPostAtMs = 2_000L, lastPosted = key(0L))
        assertEquals(
            ProgressThrottle.Decision.REJECT_TOO_FREQUENT,
            ProgressThrottle.decide(state, 1_000L, key(50L)),
        )
    }

    @Test
    fun `states are independent per transfer id`() {
        val idA = ProgressThrottle.State(lastPostAtMs = 1_000L, lastPosted = key(0L))
        val freshB = ProgressThrottle.State()
        assertEquals(
            ProgressThrottle.Decision.REJECT_TOO_FREQUENT,
            ProgressThrottle.decide(idA, 1_050L, key(10L)),
        )
        assertEquals(
            ProgressThrottle.Decision.ALLOW,
            ProgressThrottle.decide(freshB, 1_050L, key(10L)),
        )
    }
}
