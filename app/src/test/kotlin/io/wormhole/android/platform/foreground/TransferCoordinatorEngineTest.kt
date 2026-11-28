/*
 * Stage 7 engine repair — TEST-1: JVM unit tests for the rewired
 * [TransferCoordinatorImpl] + [io.wormhole.android.platform.engine.EngineRunner].
 *
 * Scope: pure JVM (JUnit 4 + kotlinx-coroutines-test). No Android SDK, no Robolectric,
 * no device, no Gradle run from the authoring agent.
 *
 * Determinism: every test drives the coordinator with a [TestCoroutineScheduler] and an
 * [UnconfinedTestDispatcher] (which reports `isDispatchNeeded == false`, so coordinator
 * coroutines step synchronously) and flushes pending work with `advanceUntilIdle()`.
 * There are no sleeps, no wall-clock waits, and no real sockets.
 *
 * Honesty rules these tests enforce (TransferCoordinatorImpl.kt:41-47):
 *  - the wormhole code is only ever surfaced as display data (`code` / `CodeReady`),
 *    never in `detail`, `Error` messages, or history;
 *  - progress bytes come only from the engine callback, never from guessed totals;
 *  - a transfer reaches COMPLETED only through the engine seam, and a terminal state
 *    is never rewound by a later bookkeeping update;
 *  - without a wired engine, `begin()` fails closed to BLOCKED_ENGINE_UNAVAILABLE.
 *
 * These tests reference the frozen observable model declared in
 * TransferCoordinatorImpl.kt:54-110 and the engine seam in platform/engine/EngineTypes.kt.
 */

@file:Suppress("unused")

package io.wormhole.android.platform.foreground

import io.wormhole.android.platform.engine.EngineDestination
import io.wormhole.android.platform.engine.EngineRunner
import io.wormhole.android.platform.engine.EngineSink
import io.wormhole.android.platform.engine.EngineSource
import io.wormhole.android.platform.engine.PreparedReceive
import io.wormhole.android.platform.engine.PreparedSend
import io.wormhole.android.platform.engine.RemoteFile
import io.wormhole.android.platform.engine.RemoteOffer
import io.wormhole.android.platform.engine.UnavailableEngineRunner
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.ConnectException
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class TransferCoordinatorEngineTest {

    private lateinit var scheduler: TestCoroutineScheduler
    private lateinit var dispatcher: CoroutineDispatcher
    private lateinit var scope: CoroutineScope

    @Before
    fun setUp() {
        scheduler = TestCoroutineScheduler()
        dispatcher = UnconfinedTestDispatcher(scheduler)
        scope = CoroutineScope(SupervisorJob() + dispatcher)
    }

    @After
    fun tearDown() {
        scope.cancel()
    }

    // -----------------------------------------------------------------------
    // 1. Sender happy path: code allocation -> engine progress -> COMPLETED
    // -----------------------------------------------------------------------

    @Test
    fun sendAllocatesCodeAndCompletesOnEngineSuccess() {
        val engine = FakeEngine().apply {
            sendPhase = { _, onProgress ->
                onProgress(50L, 100L)
                onProgress(100L, 100L)
            }
        }
        val coordinator = newCoordinator(engine)
        val events = recordEvents(coordinator)

        val id = coordinator.createSend(
            SendRequest(
                displayName = "photo.jpg",
                bytesTotal = 100L,
                items = listOf("content://photos/1"),
            ),
        )
        settle()

        val allocated = snapshotOf(coordinator, id)
        assertEquals(
            "the engine-reported code must be visible in the transfers snapshot",
            "7-alpha-beta",
            allocated.code,
        )
        assertEquals(
            "CodeReady must be emitted exactly once for this transfer",
            1,
            events.codesFor(id).size,
        )
        assertEquals("7-alpha-beta", events.codeFor(id))
        assertEquals(TransferStatus.WAITING_FOR_ACCEPT, allocated.status)

        assertTrue("begin() must accept a prepared send", coordinator.begin(id))
        settle()

        val completed = snapshotOf(coordinator, id)
        assertEquals("send must finish COMPLETED on engine success (${facts(completed)})", TransferStatus.COMPLETED, completed.status)
        assertEquals("bytes must come from the engine callbacks", 100L, completed.bytesTransferred)
        assertEquals(100L, completed.bytesTotal)
        assertNotNull("a completed transfer carries a verification label", completed.verification)
        assertEquals("engine.send must be invoked once", 1, engine.sendCalls.size)
        assertTrue(events.sawCompleted(id))
    }

    // -----------------------------------------------------------------------
    // 2. Sender failure mapping
    // -----------------------------------------------------------------------

    @Test
    fun sendMapsEngineFailureToNetworkCategory() {
        val engine = FakeEngine().apply {
            sendPhase = { _, _ -> throw ConnectException("connection refused") }
        }
        val coordinator = newCoordinator(engine)
        val events = recordEvents(coordinator)

        val id = coordinator.createSend(
            SendRequest(
                displayName = "photo.jpg",
                bytesTotal = 100L,
                items = listOf("content://photos/1"),
            ),
        )
        settle()
        assertTrue(coordinator.begin(id))
        settle()

        val failed = snapshotOf(coordinator, id)
        assertEquals("FAILED expected (${facts(failed)})", TransferStatus.FAILED, failed.status)
        assertEquals(FailureCategory.NETWORK, failed.failure)
        assertTrue(
            "an Error event with the NETWORK category is required",
            events.errors().any { it.category == FailureCategory.NETWORK && it.message.contains(id) },
        )
        assertNeverCompleted(coordinator, events, id)
    }

    // -----------------------------------------------------------------------
    // 3-4. Receiver: offer is surfaced, streaming starts only after accept
    // -----------------------------------------------------------------------

    @Test
    fun receiveEmitsOfferThenWaitsForAccept() {
        val engine = FakeEngine().apply {
            remoteOffer = oneFileOffer("report.pdf", 10L)
        }
        val coordinator = newCoordinator(engine)
        val events = recordEvents(coordinator)

        val id = coordinator.createReceive(ReceiveRequest(code = "1-foo-bar"))
        settle()
        assertTrue(coordinator.begin(id))
        settle()

        val waiting = snapshotOf(coordinator, id)
        assertEquals(TransferStatus.WAITING_FOR_ACCEPT, waiting.status)
        assertEquals("offer summary must replace the placeholder name", "report.pdf", waiting.displayName)
        assertEquals("offer bytes must be surfaced exactly as reported", 10L, waiting.bytesTotal)
        assertEquals("no bytes may be counted before streaming", 0L, waiting.bytesTransferred)
        assertEquals(listOf("1-foo-bar"), engine.receiveCodes)
        assertTrue(
            "the engine offer must be surfaced as an IncomingOffer event",
            events.offersFor(id).any { it.summary == "report.pdf" },
        )
        assertTrue(
            "acceptAndReceive must not run before acceptIncoming",
            engine.acceptCalls.isEmpty(),
        )

        settle()
        assertTrue("no streaming may start while the offer waits", engine.acceptCalls.isEmpty())
        assertEquals(TransferStatus.WAITING_FOR_ACCEPT, snapshotOf(coordinator, id).status)
    }

    @Test
    fun unexpectedReceiveCancellationFailsHonestlyInsteadOfStayingConnecting() {
        val engine = FakeEngine().apply {
            failPrepareReceiveWith = CancellationException("engine stopped")
        }
        val coordinator = newCoordinator(engine)
        val events = recordEvents(coordinator)

        val id = coordinator.createReceive(ReceiveRequest(code = "1-foo-bar"))
        settle()
        assertTrue(coordinator.begin(id))
        settle()

        val failed = snapshotOf(coordinator, id)
        assertEquals(TransferStatus.FAILED, failed.status)
        assertTrue(
            "cancellation must publish an Error event, not leave CONNECTING forever",
            events.errors().isNotEmpty(),
        )
        assertNeverCompleted(coordinator, events, id)
    }

    @Test
    fun receiveStartsStreamingOnlyAfterAccept() {
        val engine = FakeEngine().apply {
            remoteOffer = oneFileOffer("report.pdf", 10L)
            receivePhase = { _, onProgress ->
                onProgress(5L, 10L)
                onProgress(10L, 10L)
            }
        }
        val coordinator = newCoordinator(engine)
        val events = recordEvents(coordinator)

        val id = coordinator.createReceive(ReceiveRequest(code = "1-foo-bar"))
        settle()
        assertTrue(coordinator.begin(id))
        settle()
        assertTrue("acceptAndReceive must wait for user accept", engine.acceptCalls.isEmpty())

        assertTrue(coordinator.acceptIncoming(id))
        settle()

        assertEquals("streaming must start exactly once after accept", 1, engine.acceptCalls.size)
        val finished = snapshotOf(coordinator, id)
        assertEquals(
            "an accepted transfer must be COMPLETED after the engine returns (${facts(finished)})",
            TransferStatus.COMPLETED,
            finished.status,
        )
        assertEquals("bytes must come from the receive callbacks", 10L, finished.bytesTransferred)
        assertNotNull("a completed receive carries a verification label", finished.verification)
        assertTrue(events.sawCompleted(id))
    }

    // -----------------------------------------------------------------------
    // 5. Reject path
    // -----------------------------------------------------------------------

    @Test
    fun rejectIncomingCallsEngineRejectAndCancels() {
        val engine = FakeEngine().apply {
            remoteOffer = oneFileOffer("report.pdf", 10L)
        }
        val coordinator = newCoordinator(engine)
        val events = recordEvents(coordinator)

        val id = coordinator.createReceive(ReceiveRequest(code = "1-foo-bar"))
        settle()
        assertTrue(coordinator.begin(id))
        settle()
        assertEquals(TransferStatus.WAITING_FOR_ACCEPT, snapshotOf(coordinator, id).status)

        assertTrue(coordinator.rejectIncoming(id))
        settle()

        assertEquals("engine.reject must be invoked exactly once", 1, engine.rejectCalls.size)
        val cancelled = snapshotOf(coordinator, id)
        assertEquals(TransferStatus.CANCELLED, cancelled.status)
        assertEquals(FailureCategory.PEER_REJECTED, cancelled.failure)
        assertTrue("no streaming may start after a reject", engine.acceptCalls.isEmpty())
        assertTrue("the engine session must be released", engine.cancelCalls.contains(id))
        assertNeverCompleted(coordinator, events, id)
    }

    // -----------------------------------------------------------------------
    // 6. User cancel path
    // -----------------------------------------------------------------------

    @Test
    fun cancelInvokesEngineCancel() {
        val engine = FakeEngine().apply {
            sendPhase = { _, onProgress ->
                onProgress(10L, 100L)
                // Keep the session alive so cancel() has something to stop.
                awaitCancellation()
            }
        }
        val coordinator = newCoordinator(engine)
        val events = recordEvents(coordinator)

        val id = coordinator.createSend(
            SendRequest(
                displayName = "photo.jpg",
                bytesTotal = 100L,
                items = listOf("content://photos/1"),
            ),
        )
        settle()
        assertTrue(coordinator.begin(id))
        settle()
        assertEquals(TransferStatus.ACTIVE, snapshotOf(coordinator, id).status)

        assertTrue(coordinator.cancel(id))
        settle()

        assertTrue("cancel must reach the engine for this id", engine.cancelCalls.contains(id))
        val cancelled = snapshotOf(coordinator, id)
        assertEquals(TransferStatus.CANCELLED, cancelled.status)
        assertEquals("cancel must not invent or erase measured bytes", 10L, cancelled.bytesTransferred)
        assertNeverCompleted(coordinator, events, id)
    }

    // -----------------------------------------------------------------------
    // 7. Fail-closed without an engine
    // -----------------------------------------------------------------------

    @Test
    fun engineUnavailableKeepsHonestBlockedState() {
        val coordinator = newCoordinator(engine = UnavailableEngineRunner)
        val events = recordEvents(coordinator)

        val id = coordinator.createSend(
            SendRequest(
                displayName = "photo.jpg",
                bytesTotal = 100L,
                items = listOf("content://photos/1"),
            ),
        )
        settle()

        assertFalse("begin() must fail closed without an engine", coordinator.begin(id))
        settle()

        val blocked = snapshotOf(coordinator, id)
        assertEquals(TransferStatus.BLOCKED_ENGINE_UNAVAILABLE, blocked.status)
        assertEquals(FailureCategory.ENGINE_UNAVAILABLE, blocked.failure)
        assertEquals("no bytes may be fabricated while blocked", 0L, blocked.bytesTransferred)
        assertNull("a blocked transfer cannot be verified", blocked.verification)
        assertTrue(
            "an ENGINE_UNAVAILABLE Error event is required",
            events.errors().any { it.category == FailureCategory.ENGINE_UNAVAILABLE },
        )
        assertNeverCompleted(coordinator, events, id)
    }

    // -----------------------------------------------------------------------
    // 8. No fabricated progress / success
    // -----------------------------------------------------------------------

    /**
     * The engine accepted the send, never calls `onProgress`, and has not finished.
     * While the engine reports nothing, the only honest state is zero bytes and no
     * success claim (no invented bytes, no invented COMPLETED).
     */
    @Test
    fun noFabricatedProgressWhenEngineReportsNothing() {
        val engine = FakeEngine().apply {
            sendPhase = { _, _ -> awaitCancellation() }
        }
        val coordinator = newCoordinator(engine)
        val events = recordEvents(coordinator)

        val id = coordinator.createSend(
            SendRequest(
                displayName = "photo.jpg",
                bytesTotal = 100L,
                items = listOf("content://photos/1"),
            ),
        )
        settle()
        assertTrue(coordinator.begin(id))
        settle()

        val streaming = snapshotOf(coordinator, id)
        assertEquals(
            "a silent engine must not produce byte counts (${facts(streaming)})",
            0L,
            streaming.bytesTransferred,
        )
        assertNotEquals(
            "a silent engine must not be reported COMPLETED (${facts(streaming)})",
            TransferStatus.COMPLETED,
            streaming.status,
        )
        assertFalse("no COMPLETED snapshot may be published", events.sawCompleted(id))
    }

    /**
     * The engine returns success (per [EngineRunner.send] a return means "all bytes
     * sent and verified") without ever calling `onProgress`. The return may establish
     * the status, but it must not be turned into an invented byte count: the honest
     * value is still the last engine report, i.e. 0.
     */
    @Test
    fun engineSuccessWithoutProgressDoesNotInventBytes() {
        val engine = FakeEngine() // default sendPhase returns immediately without callbacks
        val coordinator = newCoordinator(engine)
        recordEvents(coordinator)

        val id = coordinator.createSend(
            SendRequest(
                displayName = "photo.jpg",
                bytesTotal = 100L,
                items = listOf("content://photos/1"),
            ),
        )
        settle()
        assertTrue(coordinator.begin(id))
        settle()

        val final = snapshotOf(coordinator, id)
        assertEquals(
            "engine success without any progress report must not invent bytes (${facts(final)})",
            0L,
            final.bytesTransferred,
        )
        assertEquals("the engine must have been driven exactly once", 1, engine.sendCalls.size)
    }

    // -----------------------------------------------------------------------
    // 9. The wormhole code is display-only
    // -----------------------------------------------------------------------

    @Test
    fun codeIsNeverPlacedInDetailOrErrors() {
        val code = "9-codex-clockwork"

        val completedCoordinator = newCoordinator(
            FakeEngine().apply {
                codeToReport = code
                sendPhase = { _, onProgress -> onProgress(100L, 100L) }
            },
        )
        val completedEvents = recordEvents(completedCoordinator)
        val completedId = completedCoordinator.createSend(
            SendRequest(
                displayName = "photo.jpg",
                bytesTotal = 100L,
                items = listOf("content://photos/1"),
            ),
        )
        settle()
        assertTrue(completedCoordinator.begin(completedId))
        settle()

        val failedCoordinator = newCoordinator(
            FakeEngine().apply {
                codeToReport = code
                sendPhase = { _, _ -> throw IOException("socket closed") }
            },
        )
        val failedEvents = recordEvents(failedCoordinator)
        val failedId = failedCoordinator.createSend(
            SendRequest(
                displayName = "photo.jpg",
                bytesTotal = 100L,
                items = listOf("content://photos/2"),
            ),
        )
        settle()
        assertTrue(failedCoordinator.begin(failedId))
        settle()

        val completed = snapshotOf(completedCoordinator, completedId)
        assertEquals("the code is legitimate display data on the send snapshot", code, completed.code)
        assertEquals(TransferStatus.COMPLETED, completed.status)
        assertEquals(TransferStatus.FAILED, snapshotOf(failedCoordinator, failedId).status)

        val samples = mutableListOf<TransferProgress>()
        samples += completedCoordinator.transfers.value
        samples += failedCoordinator.transfers.value
        samples += completedEvents.progressSnapshotsFor(completedId)
        samples += failedEvents.progressSnapshotsFor(failedId)
        samples.forEach { sample ->
            assertFalse(
                "detail leaked the wormhole code: ${sample.detail}",
                sample.detail?.contains(code) == true,
            )
        }

        (completedEvents.errors() + failedEvents.errors()).forEach { error ->
            assertFalse(
                "error event leaked the wormhole code: ${error.message}",
                error.message.contains(code),
            )
        }
    }

    // -----------------------------------------------------------------------
    // 10. Unresolvable sources fail honestly
    // -----------------------------------------------------------------------

    @Test
    fun sendWithUnresolvableSourcesFailsHonestly() {
        val engine = FakeEngine()
        val coordinator = newCoordinator(engine, items = emptyList())
        val events = recordEvents(coordinator)

        val id = coordinator.createSend(
            SendRequest(
                displayName = "photo.jpg",
                bytesTotal = 100L,
                items = listOf("content://photos/gone"),
            ),
        )
        settle()
        assertTrue(coordinator.begin(id))
        settle()

        val failed = snapshotOf(coordinator, id)
        assertEquals("FAILED expected (${facts(failed)})", TransferStatus.FAILED, failed.status)
        assertEquals("an unresolvable source is a STORAGE failure", FailureCategory.STORAGE, failed.failure)
        assertEquals("no bytes may be counted when nothing was readable", 0L, failed.bytesTransferred)
        assertTrue(
            "the engine must not receive an offer for unresolvable items",
            engine.sendCalls.isEmpty(),
        )
        assertNeverCompleted(coordinator, events, id)
    }

    // -----------------------------------------------------------------------
    // Fixtures
    // -----------------------------------------------------------------------

    private fun newCoordinator(
        engine: EngineRunner = FakeEngine(),
        items: List<EngineSource> = listOf(FakeSource("photo.jpg", 100L)),
        destination: EngineDestination? = FakeDestination(),
    ): TransferCoordinatorImpl = TransferCoordinatorImpl(
        engine = engine,
        sourceResolver = SourceResolver { _ -> items },
        destinationProvider = DestinationProvider { _, _ -> destination },
        scope = scope,
        dispatcher = dispatcher,
        // Constant clock: measured speed stays 0.0, so no test depends on wall time.
        nowMillis = { 1_000L },
    )

    private fun recordEvents(coordinator: TransferCoordinator): EventLog {
        val log = EventLog()
        // UNDISPATCHED guarantees the collector subscribes before the first emission;
        // a SharedFlow with replay=0 drops values while it has no subscribers.
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            coordinator.events.collect { event -> log.all += event }
        }
        return log
    }

    private fun settle() = scheduler.advanceUntilIdle()

    private fun snapshotOf(coordinator: TransferCoordinator, id: String): TransferProgress =
        coordinator.transfers.value.firstOrNull { it.id == id }
            ?: throw AssertionError("no transfer snapshot published for $id")

    private fun assertNeverCompleted(
        coordinator: TransferCoordinator,
        events: EventLog,
        id: String,
    ) {
        val final = snapshotOf(coordinator, id)
        assertNotEquals("transfer must not end COMPLETED (${facts(final)})", TransferStatus.COMPLETED, final.status)
        assertFalse("transfer must never publish a COMPLETED snapshot", events.sawCompleted(id))
    }

    /** Snapshot description without the wormhole code, so failures never print it. */
    private fun facts(progress: TransferProgress): String =
        "bytes=${progress.bytesTransferred}/${progress.bytesTotal}, status=${progress.status}, " +
            "failure=${progress.failure}, detail=${progress.detail}, verification=${progress.verification}"

    private fun oneFileOffer(name: String, size: Long): RemoteOffer =
        RemoteOffer(files = listOf(RemoteFile(name, size)), totalBytes = size, itemCount = 1)

    private class EventLog {
        val all = CopyOnWriteArrayList<PlatformEvent>()

        fun codesFor(id: String): List<PlatformEvent.CodeReady> =
            all.filterIsInstance<PlatformEvent.CodeReady>().filter { it.id == id }

        fun codeFor(id: String): String? = codesFor(id).firstOrNull()?.code

        fun offersFor(id: String): List<PlatformEvent.IncomingOffer> =
            all.filterIsInstance<PlatformEvent.IncomingOffer>().filter { it.id == id }

        fun errors(): List<PlatformEvent.Error> = all.filterIsInstance<PlatformEvent.Error>()

        fun progressSnapshotsFor(id: String): List<TransferProgress> =
            all.filterIsInstance<PlatformEvent.Progress>()
                .map { it.snapshot }
                .filter { it.id == id }

        fun sawCompleted(id: String): Boolean =
            progressSnapshotsFor(id).any { it.status == TransferStatus.COMPLETED }
    }

    /**
     * Recording engine seam. Suspend phases are injected per test so every callback and
     * failure happens at a deterministic point; nothing here invents bytes or codes.
     */
    private class FakeEngine(override val available: Boolean = true) : EngineRunner {
        val sendCalls = CopyOnWriteArrayList<PreparedSend>()
        val acceptCalls = CopyOnWriteArrayList<PreparedReceive>()
        val rejectCalls = CopyOnWriteArrayList<PreparedReceive>()
        val cancelCalls = CopyOnWriteArrayList<String>()
        val receiveCodes = CopyOnWriteArrayList<String>()

        /** Code delivered through `prepareSend`; null means "never allocate a code". */
        var codeToReport: String? = "7-alpha-beta"

        /** Offer returned by `awaitOffer`; tests override it for receive scenarios. */
        var remoteOffer: RemoteOffer = RemoteOffer(files = emptyList(), totalBytes = 0L, itemCount = 0)

        /** Simulates an engine cancellation that was NOT requested by the user. */
        var failPrepareReceiveWith: Throwable? = null

        var sendPhase: suspend (items: List<EngineSource>, onProgress: (Long, Long) -> Unit) -> Unit =
            { _, _ -> }

        var receivePhase: suspend (destination: EngineDestination, onProgress: (Long, Long) -> Unit) -> Unit =
            { _, _ -> }

        override suspend fun prepareSend(id: String, onCode: (String) -> Unit): PreparedSend {
            codeToReport?.let(onCode)
            return FakePreparedSend(id)
        }

        override suspend fun prepareReceive(id: String, code: String): PreparedReceive {
            receiveCodes += code
            failPrepareReceiveWith?.let { throw it }
            return FakePreparedReceive(id)
        }

        override suspend fun send(
            prepared: PreparedSend,
            items: List<EngineSource>,
            onProgress: (bytesTransferred: Long, bytesTotal: Long) -> Unit,
        ) {
            sendCalls += prepared
            sendPhase(items, onProgress)
        }

        override suspend fun awaitOffer(prepared: PreparedReceive): RemoteOffer = remoteOffer

        override suspend fun acceptAndReceive(
            prepared: PreparedReceive,
            destination: EngineDestination,
            onProgress: (bytesTransferred: Long, bytesTotal: Long) -> Unit,
        ) {
            acceptCalls += prepared
            receivePhase(destination, onProgress)
        }

        override suspend fun reject(prepared: PreparedReceive) {
            rejectCalls += prepared
        }

        override fun cancel(id: String) {
            cancelCalls += id
        }
    }

    private class FakePreparedSend(override val id: String) : PreparedSend

    private class FakePreparedReceive(override val id: String) : PreparedReceive

    private class FakeSource(
        override val displayName: String,
        override val size: Long,
    ) : EngineSource {
        // Content is never read by these tests; the size is what the coordinator accounts.
        override fun open(): InputStream = ByteArrayInputStream(ByteArray(size.coerceIn(0L, 4096L).toInt()))
    }

    private class FakeDestination : EngineDestination {
        override fun resolve(relativePath: String, expectedSize: Long): EngineSink =
            object : EngineSink {
                override val displayName: String = relativePath
                override fun open(): OutputStream = ByteArrayOutputStream()
                override fun publish() = Unit
                override fun discard() = Unit
            }
    }
}
