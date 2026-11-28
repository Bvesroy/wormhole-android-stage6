package tests.processdeath

import io.wormhole.android.application.lifecycle.ProcessDeathRecovery
import io.wormhole.android.application.lifecycle.ProcessDeathRecovery.PersistedTransfer
import io.wormhole.android.application.lifecycle.ProcessDeathRecovery.RecoveryReport
import io.wormhole.android.application.lifecycle.ProcessDeathRecovery.TransferRecordRepository
import io.wormhole.android.application.lifecycle.ProcessDeathRecovery.TransferStatus
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

/**
 * Pure JVM tests for process-death recovery (`ANDROID/PROCESS_DEATH_AND_RECOVERY.md`,
 * `ANDROID/CONTRACTS.md` §1/§7, and the android-lifecycle-management skill §2).
 *
 * The production class `app/src/main/kotlin/application/lifecycle/ProcessDeathRecovery.kt`
 * is imported directly: it has no Android imports and depends only on a small
 * repository interface, so it is JVM-testable. These tests exercise **logic only**;
 * they do not assert any device/OS behavior (no emulator, no `adb devices` evidence —
 * see `AUDIT/STAGE6_EXECUTION_LEDGER.md` §0 lines 18 and 24).
 *
 * INTEGRATION NOTE: files under `tests/**` are outside the app module's default
 * `src/test/kotlin` source set, and JUnit 5 must be on the test classpath (the existing
 * `tests/storage/**` and `tests/foreground-service/**` tests use the same annotations).
 * The integration lead must wire the source set/dependency for `./gradlew test` to see
 * these tests. No such wiring is assumed or claimed here.
 */
class ProcessDeathRecoveryTest {

    private val allStatuses = TransferStatus.entries

    private val terminalStatuses = setOf(
        TransferStatus.COMPLETED,
        TransferStatus.FAILED,
        TransferStatus.CANCELLED,
        TransferStatus.INTERRUPTED,
        TransferStatus.BLOCKED_ENGINE_UNAVAILABLE,
    )

    private val nonTerminalStatuses = setOf(
        TransferStatus.QUEUED,
        TransferStatus.CONNECTING,
        TransferStatus.NEGOTIATING,
        TransferStatus.WAITING_FOR_ACCEPT,
        TransferStatus.ACTIVE,
    )

    // ---------------------------------------------------------------------
    // recoverStatus matrix — 10 statuses x 2 liveness values
    // ---------------------------------------------------------------------

    @Test
    @DisplayName("recoverStatus: every non-terminal status becomes INTERRUPTED after a dead process")
    fun nonTerminalAfterDeathBecomesInterrupted() {
        assertEquals(nonTerminalStatuses, allStatuses - terminalStatuses)
        nonTerminalStatuses.forEach { status ->
            assertEquals(
                TransferStatus.INTERRUPTED,
                ProcessDeathRecovery.recoverStatus(status, wasProcessAlive = false),
                "status=$status",
            )
        }
    }

    @Test
    @DisplayName("recoverStatus: every terminal status is preserved after a dead process")
    fun terminalAfterDeathIsPreserved() {
        assertEquals(5, terminalStatuses.size)
        terminalStatuses.forEach { status ->
            assertEquals(
                status,
                ProcessDeathRecovery.recoverStatus(status, wasProcessAlive = false),
                "status=$status",
            )
        }
    }

    @Test
    @DisplayName("recoverStatus: a live process leaves all 10 statuses unchanged")
    fun liveProcessLeavesAllStatusesUnchanged() {
        assertEquals(10, allStatuses.size)
        allStatuses.forEach { status ->
            assertEquals(
                status,
                ProcessDeathRecovery.recoverStatus(status, wasProcessAlive = true),
                "status=$status",
            )
        }
    }

    @Test
    @DisplayName("recoverStatus matrix is exhaustive: 20 (status, liveness) pairs, no other outcomes")
    fun recoverStatusMatrixIsExhaustive() {
        val observed = linkedSetOf<Pair<TransferStatus, TransferStatus>>()
        for (status in allStatuses) {
            for (alive in listOf(true, false)) {
                observed += status to ProcessDeathRecovery.recoverStatus(status, wasProcessAlive = alive)
            }
        }
        assertEquals(20, allStatuses.size * 2)
        assertEquals(20, observed.map { it.first to it.second }.toSet().size)
        assertTrue(observed.any { (input, output) -> input != output && output == TransferStatus.INTERRUPTED })
        assertTrue(observed.none { (input, output) -> input == TransferStatus.ACTIVE && output == TransferStatus.ACTIVE })
    }

    @Test
    @DisplayName("recoverStatus never reports a 'resume': no non-terminal status survives death")
    fun noResumeOutcomeAfterDeath() {
        allStatuses.forEach { status ->
            val result = ProcessDeathRecovery.recoverStatus(status, wasProcessAlive = false)
            assertFalse(result in nonTerminalStatuses, "death must not leave $status in $result")
        }
    }

    // ---------------------------------------------------------------------
    // recover() orchestration with a deterministic fake repository
    // ---------------------------------------------------------------------

    private class FakeRepo(initial: List<PersistedTransfer>) : TransferRecordRepository {
        var records: MutableList<PersistedTransfer> = initial.toMutableList()
            private set
        var markCalls: Int = 0
            private set
        var lastMarkedIds: List<String> = emptyList()
            private set

        override suspend fun readAll(): List<PersistedTransfer> = records.toList()

        override suspend fun markInterrupted(ids: List<String>) {
            markCalls++
            lastMarkedIds = ids.toList()
            records = records.map { record ->
                if (record.id in ids) record.copy(status = TransferStatus.INTERRUPTED) else record
            }.toMutableList()
        }
    }

    private fun runRecovery(
        repo: TransferRecordRepository,
        cleanupCounts: MutableList<Int> = mutableListOf(),
        reports: MutableList<RecoveryReport> = mutableListOf(),
    ) = runBlocking {
        ProcessDeathRecovery(
            repository = repo,
            cleanupAbandonedTempFiles = { cleanupCounts += it },
            onReport = { reports += it },
        ).recover()
    }

    private fun record(id: String, status: TransferStatus) = PersistedTransfer(id = id, status = status)

    @Test
    @DisplayName("recover marks only non-terminal records and reports exact counts")
    fun recoverMarksOnlyNonTerminalRecords() {
        val repo = FakeRepo(
            listOf(
                record("t1", TransferStatus.ACTIVE),
                record("t2", TransferStatus.WAITING_FOR_ACCEPT),
                record("t3", TransferStatus.COMPLETED),
                record("t4", TransferStatus.FAILED),
                record("t5", TransferStatus.CANCELLED),
                record("t6", TransferStatus.INTERRUPTED),
                record("t7", TransferStatus.BLOCKED_ENGINE_UNAVAILABLE),
            ),
        )
        val cleanupCounts = mutableListOf<Int>()
        val reports = mutableListOf<RecoveryReport>()

        runRecovery(repo, cleanupCounts, reports)

        assertEquals(1, repo.markCalls)
        assertEquals(listOf("t1", "t2"), repo.lastMarkedIds)
        assertEquals(
            RecoveryReport(totalRecords = 7, interruptedCount = 2, untouchedTerminalCount = 5),
            reports.single(),
        )
        assertEquals(listOf(2), cleanupCounts)
        assertEquals(TransferStatus.INTERRUPTED, repo.records.first { it.id == "t1" }.status)
        assertEquals(TransferStatus.INTERRUPTED, repo.records.first { it.id == "t2" }.status)
        assertEquals(TransferStatus.COMPLETED, repo.records.first { it.id == "t3" }.status)
    }

    @Test
    @DisplayName("recover is idempotent: a second pass interrupts zero records")
    fun recoverIsIdempotent() {
        val repo = FakeRepo(listOf(record("t1", TransferStatus.ACTIVE)))
        val cleanupCounts = mutableListOf<Int>()
        val reports = mutableListOf<RecoveryReport>()

        runRecovery(repo, cleanupCounts, reports)
        runRecovery(repo, cleanupCounts, reports)

        assertEquals(1, repo.markCalls, "second pass must not call markInterrupted")
        assertEquals(
            listOf(
                RecoveryReport(1, 1, 0),
                RecoveryReport(1, 0, 1),
            ),
            reports,
        )
        assertEquals(listOf(1, 0), cleanupCounts)
    }

    @Test
    @DisplayName("recover on an all-terminal history emits zero counts but still calls cleanup once")
    fun recoverOnTerminalOnlyHistory() {
        val repo = FakeRepo(
            listOf(
                record("a", TransferStatus.COMPLETED),
                record("b", TransferStatus.INTERRUPTED),
                record("c", TransferStatus.BLOCKED_ENGINE_UNAVAILABLE),
            ),
        )
        val cleanupCounts = mutableListOf<Int>()
        val reports = mutableListOf<RecoveryReport>()

        runRecovery(repo, cleanupCounts, reports)

        assertEquals(0, repo.markCalls)
        assertEquals(emptyList<String>(), repo.lastMarkedIds)
        assertEquals(RecoveryReport(3, 0, 3), reports.single())
        assertEquals(listOf(0), cleanupCounts, "cleanup callback runs exactly once per pass")
    }

    @Test
    @DisplayName("recover on an empty history emits a zero report and a single cleanup(0) call")
    fun recoverOnEmptyHistory() {
        val repo = FakeRepo(emptyList())
        val cleanupCounts = mutableListOf<Int>()
        val reports = mutableListOf<RecoveryReport>()

        runRecovery(repo, cleanupCounts, reports)

        assertEquals(0, repo.markCalls)
        assertEquals(RecoveryReport(0, 0, 0), reports.single())
        assertEquals(listOf(0), cleanupCounts)
    }

    @Test
    @DisplayName("recovery report and repository view carry no secret-bearing fields")
    fun reportIsCountsOnly() {
        val reportFields = RecoveryReport::class.java.declaredFields.map { it.name }.toSet()
        assertEquals(
            setOf("totalRecords", "interruptedCount", "untouchedTerminalCount"),
            reportFields,
        )
        val persistedFields = PersistedTransfer::class.java.declaredFields.map { it.name }.toSet()
        assertEquals(setOf("id", "status"), persistedFields)
        assertTrue(persistedFields.none { it.contains("path", ignoreCase = true) })
    }

    @Test
    @DisplayName("every non-terminal status is interrupted through the full recover() path")
    fun fullRecoverPathCoversEveryNonTerminalStatus() {
        val repo = FakeRepo(nonTerminalStatuses.mapIndexed { index, status -> record("n$index", status) })
        val reports = mutableListOf<RecoveryReport>()

        runRecovery(repo, reports = reports)

        assertEquals(5, repo.lastMarkedIds.size)
        assertTrue(repo.records.all { it.status == TransferStatus.INTERRUPTED })
        assertEquals(RecoveryReport(5, 5, 0), reports.single())
    }
}
