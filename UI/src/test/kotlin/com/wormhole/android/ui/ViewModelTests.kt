@file:Suppress("unused")

package com.wormhole.android.ui

import com.wormhole.android.ui.history.HistoryDetailUiState
import com.wormhole.android.ui.model.ConnectionPhase
import com.wormhole.android.ui.model.HistoryFilter
import com.wormhole.android.ui.model.UiAccent
import com.wormhole.android.ui.model.UiDirection
import com.wormhole.android.ui.model.UiEffect
import com.wormhole.android.ui.model.UiFailure
import com.wormhole.android.ui.model.UiMappers
import com.wormhole.android.ui.model.UiSelectedItem
import com.wormhole.android.ui.model.UiSettings
import com.wormhole.android.ui.model.UiThemeMode
import com.wormhole.android.ui.model.UiTransfer
import com.wormhole.android.ui.model.UiTransferStatus
import com.wormhole.android.ui.receive.CodeEntryUiEffect
import com.wormhole.android.ui.receive.CodeEntryUiState
import com.wormhole.android.ui.receive.CodeValidation
import com.wormhole.android.ui.receive.ReceiveCoordinator
import com.wormhole.android.ui.receive.ReceiveEvent
import com.wormhole.android.ui.receive.ReceiveUiState
import com.wormhole.android.ui.receive.ReceiveViewModel
import com.wormhole.android.ui.receive.validateWormholeCode
import com.wormhole.android.ui.send.SendCoordinator
import com.wormhole.android.ui.send.SendEvent
import com.wormhole.android.ui.send.SendFailure
import com.wormhole.android.ui.send.SendRequest
import com.wormhole.android.ui.send.SendSnapshot
import com.wormhole.android.ui.send.SendStatus
import com.wormhole.android.ui.send.SendUiState
import com.wormhole.android.ui.send.SendViewModel
import com.wormhole.android.ui.settings.SettingsActionOutcome
import com.wormhole.android.ui.settings.SettingsUiState
import com.wormhole.android.ui.transfers.DashboardCoordinator
import com.wormhole.android.ui.transfers.DashboardEvent
import com.wormhole.android.ui.transfers.OpenCompleted
import com.wormhole.android.ui.transfers.RecoveryReason
import com.wormhole.android.ui.transfers.TransfersPhase
import com.wormhole.android.ui.transfers.TransfersViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description

/**
 * Stage 7 J2 — pure JVM ViewModel/state tests (local unit tests; no device, no SDK
 * needed). Ownership: `ui/src/test/kotlin/com/wormhole/android/ui/ViewModelTests.kt`.
 *
 * Coverage per assignment + UI/STAGE7_CONTRACT.md §4/§5:
 *  - SendViewModel state transitions (selection → confirming → starting →
 *    connecting/blocked/error), cancel/reject, engine-unavailable handling,
 *    one-shot error effects, and recovery restore.
 *  - TransfersViewModel state transitions, progress/banner derivation, OPEN guard,
 *    cancel/begin commands, one-shot effect replay (no durable error state).
 *  - Code validation (valid / invalid / expired-shaped), progress truth rules
 *    (no ETA when speed 0, no bar when total 0), BLOCKED_ENGINE_UNAVAILABLE mapping.
 *  - History filter/sort and settings persistence/theme via in-memory fakes.
 *
 * HONEST SCOPE: at the time of writing, only [SendViewModel] and
 * [TransfersViewModel] exist on disk. ReceiveViewModel / HistoryViewModel /
 * SettingsViewModel are owned by agents D4 / F4 / G5 and are not yet present, so
 * importing them here would not compile. This file instead tests the contract
 * types those agents declared (CodeEntryUiState, HistoryDetailUiState,
 * SettingsUiState, UiSettings) plus in-memory fake repositories that exercise the
 * same state/effect/persistence semantics. Once those ViewModels land, the
 * corresponding TODO sections should be upgraded to construct them directly.
 * No test here claims to run a device or an Android SDK-dependent test.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ViewModelTests {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    /**
     * Collectors created by [collectInto] live in their own scope, NOT in the
     * `runTest` scope. A `Flow.collect` is an infinite coroutine; leaving it as a
     * child of the test scope makes `runTest` report UncompletedCoroutinesError.
     * Cancelling this scope after each test removes the leak deterministically.
     */
    private var collectorScope: CoroutineScope? = null

    @Before
    fun createCollectorScope() {
        collectorScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    }

    @org.junit.After
    fun cancelCollectors() {
        collectorScope?.cancel()
        collectorScope = null
    }

    // ------------------------------------------------------------------
    // Section 1 — SendViewModel state transitions + engine-unavailable
    // ------------------------------------------------------------------

    @Test
    fun send_loads_then_selects_validated_items() = runTest {
        val coordinator = FakeSendCoordinator()
        val vm = SendViewModel(coordinator)
        assertTrue(vm.state.value is SendUiState.Loading)

        val items = listOf(
            item("key-1", "photo.jpg"),
            item("key-2", "notes.txt"),
        )
        vm.setSelection(items)

        val selecting = vm.state.value as SendUiState.Selecting
        assertEquals(items, selecting.items)
    }

    @Test
    fun send_rejects_invalid_items_and_deduplicates() = runTest {
        val coordinator = FakeSendCoordinator()
        val vm = SendViewModel(coordinator)

        vm.setSelection(
            listOf(
                item("key-1", "photo.jpg"),
                item("key-1", "duplicate.jpg"), // duplicate key
                item("   ", "blank-key.txt"),    // blank key
                item("key-3", "   "),            // blank name
                item("key-4", "huge.bin", sizeBytes = 5L * 1024L * 1024L * 1024L), // > 4 GiB
            ),
        )

        val selecting = vm.state.value as SendUiState.Selecting
        assertEquals(listOf(item("key-1", "photo.jpg")), selecting.items)
        // one-shot effect for each skipped category (no durable error state).
        // validate() uses trySend on a buffered channel, so a late collector still
        // sees every emitted message.
        val emitted = collectInto(vm.effects)
        runCurrent()
        assertTrue(emitted.any { it is UiEffect.Message && it.text.contains("duplicate") })
        assertTrue(emitted.any { it is UiEffect.Message && it.text.contains("no valid reference") })
        assertTrue(emitted.any { it is UiEffect.Message && it.text.contains("no name") })
        assertTrue(emitted.any { it is UiEffect.Message && it.text.contains("4 GiB") })
    }

    @Test
    fun send_confirmation_and_back_navigation_transitions() = runTest {
        val vm = SendViewModel(FakeSendCoordinator())
        val items = listOf(item("k1", "a.pdf", sizeBytes = 12L), item("k2", "b.pdf", sizeBytes = 8L))
        vm.setSelection(items)
        vm.confirmSelection()

        val confirming = vm.state.value as SendUiState.Confirming
        assertEquals(2, confirming.items.size)
        assertEquals(20L, confirming.totalBytes)
        assertTrue(confirming.displayName.contains("+1 more"))

        vm.backToSelection()
        assertEquals(items, (vm.state.value as SendUiState.Selecting).items)
    }

    @Test
    fun send_empty_selection_does_not_advance_and_emits_effect() = runTest {
        val vm = SendViewModel(FakeSendCoordinator())
        vm.confirmSelection() // state still Loading — no-op
        assertTrue(vm.state.value is SendUiState.Loading)

        vm.setSelection(emptyList())
        vm.confirmSelection()
        assertTrue(vm.state.value is SendUiState.Selecting)

        val emitted = collectInto(vm.effects)
        runCurrent()
        assertTrue(emitted.any { it is UiEffect.Message && it.text.contains("at least one") })
    }

    @Test
    fun send_queued_snapshot_shows_code_preparing_not_waiting() = runTest {
        val coordinator = FakeSendCoordinator(beginAccepted = true)
        val vm = SendViewModel(coordinator)
        vm.setSelection(listOf(item("k1", "file.txt")))
        vm.confirmSelection()
        vm.confirmAndStart()

        // The coordinator publishes QUEUED as soon as the transfer is created,
        // before any wormhole code exists. The UI must show "preparing a secure
        // code", never a waiting-for-peer code card that claims the engine is
        // unavailable.
        coordinator.emitSnapshot(
            SendSnapshot(
                id = "transfer-1",
                displayName = "file.txt",
                status = SendStatus.QUEUED,
            ),
        )
        runCurrent()

        val connecting = vm.state.value as SendUiState.Connecting
        assertEquals(ConnectionPhase.GENERATING_CODE, connecting.phase)
        assertNull(connecting.code)
    }

    @Test
    fun send_begin_accepted_reaches_connecting_without_fabricated_code() = runTest {
        val coordinator = FakeSendCoordinator(beginAccepted = true)
        val vm = SendViewModel(coordinator)
        vm.setSelection(listOf(item("k1", "file.txt")))
        vm.confirmSelection()
        vm.confirmAndStart()

        // begin() == true means "command accepted", NOT that a session exists.
        // The VM honestly stays in Starting until a real snapshot arrives.
        val starting = vm.state.value as SendUiState.Starting
        assertEquals("transfer-1", starting.id)
        assertEquals("file.txt", coordinator.lastRequest?.displayName)
        assertEquals(listOf("k1"), coordinator.lastRequest?.itemRefs)

        // Only a real coordinator snapshot may advance to Connecting; the code
        // stays null because the coordinator supplied none (never fabricated).
        coordinator.emitSnapshot(
            SendSnapshot(
                id = "transfer-1",
                displayName = "file.txt",
                status = SendStatus.CONNECTING,
            ),
        )
        runCurrent()
        val connecting = vm.state.value as SendUiState.Connecting
        assertEquals("transfer-1", connecting.id)
        assertNull(connecting.code)
        assertEquals(ConnectionPhase.CONNECTING, connecting.phase)
    }

    @Test
    fun send_begin_rejected_blocks_without_blaming_the_engine() = runTest {
        val coordinator = FakeSendCoordinator(beginAccepted = false)
        val vm = SendViewModel(coordinator)
        vm.setSelection(listOf(item("k1", "file.txt")))
        vm.confirmSelection()
        vm.confirmAndStart()

        val blocked = vm.state.value as SendUiState.Blocked
        assertEquals("transfer-1", coordinator.begunId)
        // begin() == false is "command not accepted", not an engine diagnosis.
        assertEquals(UiFailure.INTERNAL, blocked.failure)
        assertNotEquals(UiFailure.ENGINE_UNAVAILABLE, blocked.failure)
        assertTrue(blocked.reason.isNotBlank())
        assertFalse(blocked.reason.lowercase().contains("unavailable"))

        val emitted = collectInto(vm.effects)
        runCurrent()
        assertTrue(emitted.any { it is UiEffect.Message })
    }

    @Test
    fun send_resume_begin_false_does_not_blame_the_engine() = runTest {
        val coordinator = FakeSendCoordinator(beginAccepted = false)
        val vm = SendViewModel(coordinator)
        vm.resume("transfer-1")

        val blocked = vm.state.value as SendUiState.Blocked
        assertEquals("transfer-1", coordinator.begunId)
        assertNotEquals(UiFailure.ENGINE_UNAVAILABLE, blocked.failure)
        assertTrue(blocked.reason.contains("new transfer"))
        assertFalse(blocked.reason.lowercase().contains("unavailable"))
    }

    @Test
    fun send_snapshot_blocked_engine_unavailable_maps_to_blocked() = runTest {
        val coordinator = FakeSendCoordinator(beginAccepted = true)
        val vm = SendViewModel(coordinator)
        vm.setSelection(listOf(item("k1", "file.txt")))
        vm.confirmSelection()
        vm.confirmAndStart()

        coordinator.emitSnapshot(
            SendSnapshot(
                id = "transfer-1",
                displayName = "file.txt",
                status = SendStatus.BLOCKED_ENGINE_UNAVAILABLE,
                failure = SendFailure.ENGINE_UNAVAILABLE,
            ),
        )
        runCurrent() // let viewModelScope snapshot collector process the emission

        val blocked = vm.state.value as SendUiState.Blocked
        assertEquals(UiFailure.ENGINE_UNAVAILABLE, blocked.failure)
        assertEquals(UiMappers.failureGuidance(UiFailure.ENGINE_UNAVAILABLE), blocked.reason)
    }

    @Test
    fun send_error_event_maps_failure_and_emits_one_shot_message() = runTest {
        val coordinator = FakeSendCoordinator(beginAccepted = true)
        val vm = SendViewModel(coordinator)
        runCurrent() // let viewModelScope event collector subscribe before emitting
        vm.setSelection(listOf(item("k1", "file.txt")))
        vm.confirmSelection()
        vm.confirmAndStart()

        coordinator.emitEvent(SendEvent.Error(SendFailure.NETWORK, "Network dropped"))
        runCurrent() // let viewModelScope collector process the event
        val error = vm.state.value as SendUiState.Error
        assertEquals(UiFailure.NETWORK, error.failure)
        assertEquals("Network dropped", error.message)

        val emitted = collectInto(vm.effects)
        runCurrent()
        assertEquals(1, emitted.count { it is UiEffect.Message && it.text == "Network dropped" })
    }

    @Test
    fun send_engine_unavailable_error_event_maps_to_blocked_not_error() = runTest {
        val coordinator = FakeSendCoordinator(beginAccepted = true)
        val vm = SendViewModel(coordinator)
        runCurrent() // let viewModelScope event collector subscribe before emitting
        vm.setSelection(listOf(item("k1", "file.txt")))
        vm.confirmSelection()
        vm.confirmAndStart()

        coordinator.emitEvent(SendEvent.Error(SendFailure.ENGINE_UNAVAILABLE, ""))
        runCurrent()
        val blocked = vm.state.value as SendUiState.Blocked
        assertEquals(UiFailure.ENGINE_UNAVAILABLE, blocked.failure)
        assertTrue(blocked.reason.contains("not available"))
    }

    @Test
    fun send_cancel_calls_coordinator_and_resets_selection() = runTest {
        val coordinator = FakeSendCoordinator(beginAccepted = true)
        val vm = SendViewModel(coordinator)
        vm.setSelection(listOf(item("k1", "file.txt")))
        vm.confirmSelection()
        vm.confirmAndStart()
        vm.cancel()

        assertEquals("transfer-1", coordinator.cancelledId)
        assertEquals(emptyList<UiSelectedItem>(), (vm.state.value as SendUiState.Selecting).items)
    }

    @Test
    fun send_restore_pending_snapshot_keeps_real_code() = runTest {
        val pending = SendSnapshot(
            "pending-2", "file.txt", SendStatus.WAITING_FOR_ACCEPT,
            code = "8-dinosaur-eating",
        )
        val vm = SendViewModel(FakeSendCoordinator(initialSnapshots = listOf(pending)))
        val connecting = vm.state.value as SendUiState.Connecting
        assertEquals("8-dinosaur-eating", connecting.code)
        assertEquals(ConnectionPhase.WAITING_FOR_PEER, connecting.phase)
    }

    @Test
    fun send_code_ready_event_shows_code_and_qr_phase_immediately() = runTest {
        val coordinator = FakeSendCoordinator(beginAccepted = true)
        val vm = SendViewModel(coordinator)
        runCurrent() // subscribe the event collector before emitting
        vm.setSelection(listOf(item("k1", "file.txt")))
        vm.confirmSelection()
        vm.confirmAndStart()

        // The sender's mailbox allocates the code before the next status update.
        // The UI must switch to the code card (QR + code) at once.
        coordinator.emitEvent(SendEvent.CodeReady("transfer-1", "4-exodus-kiwi"))
        runCurrent()

        val connecting = vm.state.value as SendUiState.Connecting
        assertEquals("4-exodus-kiwi", connecting.code)
        assertEquals(ConnectionPhase.CODE_READY, connecting.phase)
    }

    @Test
    fun send_queued_snapshot_with_code_shows_code_ready_not_preparing() = runTest {
        val coordinator = FakeSendCoordinator(beginAccepted = true)
        val vm = SendViewModel(coordinator)
        vm.setSelection(listOf(item("k1", "file.txt")))
        vm.confirmSelection()
        vm.confirmAndStart()

        coordinator.emitSnapshot(
            SendSnapshot(
                id = "transfer-1",
                displayName = "file.txt",
                status = SendStatus.QUEUED,
                code = "4-exodus-kiwi",
            ),
        )
        runCurrent()

        val connecting = vm.state.value as SendUiState.Connecting
        assertEquals("4-exodus-kiwi", connecting.code)
        assertEquals(ConnectionPhase.CODE_READY, connecting.phase)
    }

    @Test
    fun send_active_snapshot_carries_real_progress() = runTest {
        val coordinator = FakeSendCoordinator(beginAccepted = true)
        val vm = SendViewModel(coordinator)
        vm.setSelection(listOf(item("k1", "file.txt")))
        vm.confirmSelection()
        vm.confirmAndStart()

        coordinator.emitSnapshot(
            SendSnapshot(
                id = "transfer-1",
                displayName = "file.txt",
                status = SendStatus.ACTIVE,
                code = "4-exodus-kiwi",
                bytesTransferred = 40L,
                bytesTotal = 100L,
                speedBps = 2_048.0,
            ),
        )
        runCurrent()

        val transferring = vm.state.value as SendUiState.Transferring
        assertEquals("transfer-1", transferring.id)
        assertEquals(40L, transferring.transfer.bytesTransferred)
        assertEquals(100L, transferring.transfer.bytesTotal)
        assertEquals(0.4f, transferring.transfer.progressFraction)
        assertEquals(UiTransferStatus.TRANSFERRING, transferring.transfer.status)
        assertTrue(transferring.transfer.canShowProgress)
    }

    @Test
    fun send_completed_snapshot_keeps_success_surface_until_done() = runTest {
        val coordinator = FakeSendCoordinator(beginAccepted = true)
        val vm = SendViewModel(coordinator)
        vm.setSelection(listOf(item("k1", "file.txt")))
        vm.confirmSelection()
        vm.confirmAndStart()

        coordinator.emitSnapshot(
            SendSnapshot(
                id = "transfer-1",
                displayName = "file.txt",
                status = SendStatus.COMPLETED,
                bytesTransferred = 100L,
                bytesTotal = 100L,
                verification = "verified",
            ),
        )
        runCurrent()

        val succeeded = vm.state.value as SendUiState.Succeeded
        assertEquals(UiTransferStatus.COMPLETED, succeeded.transfer.status)
        assertEquals(100L, succeeded.transfer.bytesTransferred)
        // The success surface is persistent: it is not replaced by file selection
        // in the same frame, so the one-shot tick can actually be seen.
        assertTrue(vm.state.value is SendUiState.Succeeded)

        vm.finish()
        assertEquals(emptyList<UiSelectedItem>(), (vm.state.value as SendUiState.Selecting).items)
    }

    @Test
    fun receive_real_progress_snapshot_reaches_in_progress() = runTest {
        val coordinator = FakeReceiveCoordinator()
        val vm = ReceiveViewModel(coordinator, MutableStateFlow(UiSettings()))
        runCurrent()
        vm.onCodeChanged("8-dinosaur-eating")
        vm.onSubmitCode()
        runCurrent()

        coordinator.emitTransfer(
            transfer("r1", UiTransferStatus.TRANSFERRING, bytesTransferred = 40L, bytesTotal = 100L),
        )
        runCurrent()
        val inProgress = vm.state.value as ReceiveUiState.InProgress
        assertEquals(40L, inProgress.transfer.bytesTransferred)
        assertEquals(100L, inProgress.transfer.bytesTotal)
    }

    @Test
    fun receive_completed_snapshot_reaches_completed_state() = runTest {
        val coordinator = FakeReceiveCoordinator()
        val vm = ReceiveViewModel(coordinator, MutableStateFlow(UiSettings()))
        runCurrent()
        vm.onCodeChanged("8-dinosaur-eating")
        vm.onSubmitCode()
        runCurrent()

        coordinator.emitTransfer(transfer("r1", UiTransferStatus.COMPLETED, 100L, 100L))
        runCurrent()
        val completed = vm.state.value as ReceiveUiState.Completed
        assertEquals("r1", completed.transferId)
        assertEquals(100L, completed.transfer.bytesTransferred)
    }

    @Test
    fun receive_error_event_leaves_connecting_state() = runTest {
        val coordinator = FakeReceiveCoordinator()
        val vm = ReceiveViewModel(coordinator, MutableStateFlow(UiSettings()))
        runCurrent()
        vm.onCodeChanged("8-dinosaur-eating")
        vm.onSubmitCode()
        runCurrent()
        assertTrue(vm.state.value is ReceiveUiState.Connecting)

        coordinator.emitEvent(ReceiveEvent.Error(UiFailure.NETWORK, "Network dropped"))
        runCurrent()
        val failed = vm.state.value as ReceiveUiState.Failed
        assertEquals(UiFailure.NETWORK, failed.failure)
    }

    // ------------------------------------------------------------------
    // Section 2 — TransfersViewModel transitions, banners, commands
    // ------------------------------------------------------------------

    @Test
    fun transfers_loading_then_ready_from_coordinator() = runTest {
        val coordinator = FakeDashboardCoordinator()
        val vm = TransfersViewModel(coordinator)
        assertEquals(TransfersPhase.LOADING, vm.state.value.phase)

        val transfer = transfer("t1", UiTransferStatus.TRANSFERRING, 50L, 100L, 10.0)
        coordinator.emitTransfers(listOf(transfer))
        runCurrent()
        val state = vm.state.value
        assertEquals(TransfersPhase.READY, state.phase)
        assertEquals(listOf(transfer), state.transfers)
        assertNull(state.banner)
    }

    @Test
    fun transfers_blocked_transfer_shows_engine_unavailable_banner() = runTest {
        val coordinator = FakeDashboardCoordinator()
        val vm = TransfersViewModel(coordinator)
        coordinator.emitTransfers(listOf(transfer("b1", UiTransferStatus.BLOCKED)))
        runCurrent()

        val banner = vm.state.value.banner
        assertEquals(RecoveryReason.ENGINE_UNAVAILABLE, banner?.reason)
        assertTrue(banner!!.resumableIds.isEmpty())
    }

    @Test
    fun transfers_interrupted_banner_exposes_resumable_ids() = runTest {
        val coordinator = FakeDashboardCoordinator()
        val vm = TransfersViewModel(coordinator)
        coordinator.emitTransfers(
            listOf(transfer("i1", UiTransferStatus.INTERRUPTED), transfer("i2", UiTransferStatus.INTERRUPTED)),
        )
        runCurrent()
        val banner = vm.state.value.banner
        assertEquals(RecoveryReason.INTERRUPTED, banner?.reason)
        assertEquals(listOf("i1", "i2"), banner?.resumableIds)
    }

    @Test
    fun transfers_degraded_state_overrides_banner() = runTest {
        val coordinator = FakeDashboardCoordinator()
        val vm = TransfersViewModel(coordinator)
        runCurrent() // let viewModelScope event collector subscribe before emitting
        coordinator.emitEvent(DashboardEvent.StateChanged(com.wormhole.android.ui.model.UiAppState.DEGRADED))
        runCurrent()
        assertEquals(RecoveryReason.DEGRADED, vm.state.value.banner?.reason)
    }

    @Test
    fun transfers_begin_and_cancel_delegate_to_coordinator() = runTest {
        val coordinator = FakeDashboardCoordinator(beginResult = true, cancelResult = true)
        val vm = TransfersViewModel(coordinator)
        coordinator.emitTransfers(listOf(transfer("t1", UiTransferStatus.PREPARING)))
        runCurrent()

        vm.begin("t1")
        assertEquals("t1", coordinator.begunId)
        vm.cancel("t1")
        assertEquals("t1", coordinator.cancelledId)
    }

    @Test
    fun transfers_begin_on_unknown_id_emits_message_only() = runTest {
        val coordinator = FakeDashboardCoordinator()
        val vm = TransfersViewModel(coordinator)
        coordinator.emitTransfers(emptyList())
        runCurrent()

        // SharedFlow(replay = 0): subscribe and let it attach BEFORE emitting.
        val effects = collectInto(vm.effects)
        runCurrent()
        vm.begin("missing")
        runCurrent()
        assertTrue(effects.any { it is UiEffect.Message && it.text.contains("no longer available") })
        assertNull(coordinator.begunId)
    }

    @Test
    fun transfers_retry_delegates_to_begin() = runTest {
        val coordinator = FakeDashboardCoordinator(beginResult = true)
        val vm = TransfersViewModel(coordinator)
        coordinator.emitTransfers(listOf(transfer("t1", UiTransferStatus.INTERRUPTED)))
        runCurrent()

        vm.retry("t1")
        assertEquals("t1", coordinator.begunId)
    }

    @Test
    fun transfers_open_completed_guard_emits_open_effect_only_when_verified() = runTest {
        val coordinator = FakeDashboardCoordinator()
        val vm = TransfersViewModel(coordinator)
        val verified = transfer("c1", UiTransferStatus.COMPLETED).copy(
            destinationLabel = "Downloads/Photos",
            verification = "sha256-ok",
        )
        coordinator.emitTransfers(listOf(verified))
        runCurrent()
        vm.select("c1")
        assertTrue(vm.state.value.canOpenSelected)

        val effects = collectInto(vm.effects)
        runCurrent() // let the SharedFlow collector attach before tryEmit
        vm.openCompleted("c1")
        runCurrent()
        val open = effects.filterIsInstance<OpenCompleted>()
        assertEquals(1, open.size)
        assertEquals("Downloads/Photos", open.first().destinationLabel)
        assertEquals("sha256-ok", open.first().verification)
    }

    @Test
    fun transfers_open_completed_without_verification_emits_message_not_open() = runTest {
        val coordinator = FakeDashboardCoordinator()
        val vm = TransfersViewModel(coordinator)
        coordinator.emitTransfers(
            listOf(transfer("c1", UiTransferStatus.COMPLETED).copy(destinationLabel = "Downloads/Photos")),
        )
        runCurrent()
        val effects = collectInto(vm.effects)
        runCurrent() // let the SharedFlow collector attach before tryEmit
        vm.openCompleted("c1")
        runCurrent()
        assertTrue(effects.none { it is OpenCompleted })
        assertTrue(effects.any { it is UiEffect.Message && it.text.contains("cannot be opened") })
    }

    @Test
    fun transfers_error_event_is_one_shot_not_durable_state() = runTest {
        val coordinator = FakeDashboardCoordinator()
        val vm = TransfersViewModel(coordinator)
        coordinator.emitTransfers(listOf(transfer("t1", UiTransferStatus.TRANSFERRING)))
        runCurrent()

        val effects = collectInto(vm.effects)
        runCurrent() // attach to the replay=0 SharedFlow before emitting
        coordinator.emitEvent(DashboardEvent.Error(UiFailure.NETWORK, "Connection lost"))
        runCurrent()
        assertEquals(1, effects.count { it is UiEffect.Message && it.text == "Connection lost" })
        // authoritative state untouched by an error event
        assertEquals(TransfersPhase.READY, vm.state.value.phase)
        assertNull(vm.state.value.error)
    }

    @Test
    fun transfers_on_ui_started_restores_current_snapshot() = runTest {
        val coordinator = FakeDashboardCoordinator()
        val vm = TransfersViewModel(coordinator)
        val transfer = transfer("t1", UiTransferStatus.INTERRUPTED)
        coordinator.setCurrent(listOf(transfer))

        vm.onUiStarted()
        assertEquals(TransfersPhase.READY, vm.state.value.phase)
        assertEquals(listOf(transfer), vm.state.value.transfers)
        assertEquals(RecoveryReason.INTERRUPTED, vm.state.value.banner?.reason)
    }

    // ------------------------------------------------------------------
    // Section 3 — Code validation (valid / invalid / expired)
    // ------------------------------------------------------------------

    @Test
    fun code_validation_accepts_canonical_codes() {
        assertTrue(validateWormholeCode("7-prefix-suffix") is CodeValidation.Valid)
        assertTrue(validateWormholeCode("  42-alpha-beta-gamma  ") is CodeValidation.Valid)
    }

    @Test
    fun code_validation_rejects_malformed_codes_without_echoing_input() {
        // The real parser normalizes before parsing (lowercases, trims, folds
        // unicode dashes), so uppercase/pasted forms are VALID by design. Only
        // genuinely malformed shapes are rejected here.
        val blank = validateWormholeCode("   ") as CodeValidation.Invalid
        assertTrue(blank.reason.contains("Enter the code"))
        assertFalse(blank.reason.contains("   "))

        // A single word after the nameplate fails the 2–4-word structure rule.
        val tooShort = validateWormholeCode("7-only") as CodeValidation.Invalid
        assertTrue(tooShort.reason.contains("full code"))
        assertFalse(tooShort.reason.contains("only"))

        // A non-digit nameplate is rejected; the raw text is never echoed.
        val badNameplate = validateWormholeCode("abc-prefix-suffix") as CodeValidation.Invalid
        assertTrue(badNameplate.reason.contains("digits"))
        assertFalse(badNameplate.reason.contains("abc"))

        // An illegal character (underscore) is rejected by the character rule.
        val illegalChar = validateWormholeCode("7-alpha_beta") as CodeValidation.Invalid
        assertTrue(illegalChar.reason.contains("lowercase letters"))
        assertFalse(illegalChar.reason.contains("alpha"))

        // Five words exceed the maximum word count.
        val tooMany = validateWormholeCode("7-one-two-three-four-five") as CodeValidation.Invalid
        assertTrue(tooMany.reason.contains("full code"))
    }

    @Test
    fun code_validation_expired_session_is_distinct_error_type() {
        // "Expired" is an engine/peer outcome, not a grammar outcome: the contract
        // type CodeEntryError.ExpiredSession carries a fixed, secret-free message.
        val expired = com.wormhole.android.ui.receive.CodeEntryError.ExpiredSession
        assertTrue(expired is com.wormhole.android.ui.receive.CodeEntryError)
        assertFalse(expired is com.wormhole.android.ui.receive.CodeEntryError.InvalidCode)
        assertFalse(expired is com.wormhole.android.ui.receive.CodeEntryError.PeerRejected)
    }

    @Test
    fun code_entry_blocked_state_has_no_code_and_no_engine() {
        val blocked = CodeEntryUiState.Blocked(input = "7-prefix-suffix")
        assertFalse(blocked.engineAvailable)
        assertEquals(UiFailure.ENGINE_UNAVAILABLE, blocked.failure)
        // scan is an alternate representation; denial keeps manual entry available
        assertFalse(blocked.scanDenied)
        assertTrue(blocked.input.isNotEmpty())
    }

    @Test
    fun code_entry_effects_are_one_shot_types() {
        val message = CodeEntryUiEffect.Message("That code isn't valid. Check it with the sender and try again.")
        assertTrue(message.text.isNotBlank())
        assertTrue(CodeEntryUiEffect.OpenQrScanner is CodeEntryUiEffect)
        assertTrue(CodeEntryUiEffect.NavigateToOffer is CodeEntryUiEffect)
    }

    // ------------------------------------------------------------------
    // Section 4 — Progress truth rules + BLOCKED_ENGINE_UNAVAILABLE mapping
    // ------------------------------------------------------------------

    @Test
    fun progress_no_bar_when_total_is_zero() {
        val zero = transfer("z", UiTransferStatus.TRANSFERRING, bytesTransferred = 10L, bytesTotal = 0L)
        assertFalse(zero.canShowProgress)
        assertEquals(0f, zero.progressFraction)
    }

    @Test
    fun progress_no_bar_when_status_is_not_transferring_or_completed() {
        val waiting = transfer("w", UiTransferStatus.WAITING, 10L, 100L)
        val blocked = transfer("b", UiTransferStatus.BLOCKED, 10L, 100L)
        assertFalse(waiting.canShowProgress)
        assertFalse(blocked.canShowProgress)
    }

    @Test
    fun progress_bar_shown_only_for_transferring_or_completed_with_positive_total() {
        val transferring = transfer("t", UiTransferStatus.TRANSFERRING, 25L, 100L)
        val completed = transfer("c", UiTransferStatus.COMPLETED, 100L, 100L)
        assertTrue(transferring.canShowProgress)
        assertTrue(completed.canShowProgress)
        assertEquals(0.25f, transferring.progressFraction)
        assertEquals(1f, completed.progressFraction)
    }

    @Test
    fun progress_fraction_clamps_to_unit_interval() {
        val over = transfer("o", UiTransferStatus.TRANSFERRING, 150L, 100L)
        val negative = transfer("n", UiTransferStatus.TRANSFERRING, -5L, 100L)
        assertEquals(1f, over.progressFraction)
        assertEquals(0f, negative.progressFraction)
    }

    @Test
    fun eta_hidden_when_speed_is_zero() {
        val stalled = transfer("s", UiTransferStatus.TRANSFERRING, 10L, 100L, speedBps = 0.0)
        assertFalse(stalled.canShowEta)
        assertNull(stalled.etaSeconds)
    }

    @Test
    fun eta_hidden_when_not_transferring_or_nothing_remains() {
        val completed = transfer("c", UiTransferStatus.COMPLETED, 100L, 100L, speedBps = 50.0)
        val doneBytes = transfer("d", UiTransferStatus.TRANSFERRING, 100L, 100L, speedBps = 50.0)
        assertFalse(completed.canShowEta)
        assertNull(completed.etaSeconds)
        assertFalse(doneBytes.canShowEta)
        assertNull(doneBytes.etaSeconds)
    }

    @Test
    fun eta_visible_only_with_positive_speed_and_remaining_bytes() {
        val active = transfer("a", UiTransferStatus.TRANSFERRING, 20L, 120L, speedBps = 20.0)
        assertTrue(active.canShowEta)
        assertEquals(5L, active.etaSeconds)
    }

    @Test
    fun blocked_engine_unavailable_maps_to_blocked_not_completed() {
        assertEquals(UiTransferStatus.BLOCKED, UiMappers.transferStatus("BLOCKED_ENGINE_UNAVAILABLE"))
        assertEquals(UiFailure.ENGINE_UNAVAILABLE, UiMappers.failure("ENGINE_UNAVAILABLE"))
        val blocked = transfer("b", UiMappers.transferStatus("BLOCKED_ENGINE_UNAVAILABLE"))
            .copy(failure = UiMappers.failure("ENGINE_UNAVAILABLE"))
        assertTrue(blocked.isTerminal)
        assertFalse(blocked.canShowProgress)
        assertNull(blocked.etaSeconds)
        assertTrue(UiMappers.failureGuidance(blocked.failure).contains("not available"))
    }

    @Test
    fun app_state_mapping_is_total() {
        assertEquals(com.wormhole.android.ui.model.UiAppState.DEGRADED, UiMappers.appState("DEGRADED"))
        assertEquals(com.wormhole.android.ui.model.UiAppState.RECOVERING, UiMappers.appState("RECOVERING"))
        assertEquals(com.wormhole.android.ui.model.UiAppState.IDLE, UiMappers.appState("UNKNOWN"))
    }

    // ------------------------------------------------------------------
    // Section 5 — History filter/sort (pure derivation over fake rows)
    // ------------------------------------------------------------------

    @Test
    fun history_filter_direction_status_and_query_compose_with_and_semantics() {
        val rows = listOf(
            transfer("h1", UiTransferStatus.COMPLETED).copy(direction = UiDirection.SEND, displayName = "Report.pdf", startedAt = 300L),
            transfer("h2", UiTransferStatus.BLOCKED).copy(direction = UiDirection.RECEIVE, displayName = "photo.png", startedAt = 200L),
            transfer("h3", UiTransferStatus.FAILED).copy(direction = UiDirection.SEND, displayName = "notes.txt", startedAt = 100L),
        )
        val filter = HistoryFilter(
            direction = UiDirection.SEND,
            statuses = setOf(UiTransferStatus.FAILED),
            query = "notes",
            sortNewestFirst = true,
        )
        val result = rows.filter { row ->
            (filter.direction == null || row.direction == filter.direction) &&
                (filter.statuses.isEmpty() || row.status in filter.statuses) &&
                (filter.query.isBlank() || row.displayName.contains(filter.query, ignoreCase = true))
        }
        assertEquals(listOf("h3"), result.map { it.id })
    }

    @Test
    fun history_search_matches_display_name_only_case_insensitive() {
        val rows = listOf(
            transfer("h1", UiTransferStatus.COMPLETED).copy(displayName = "Annual Report.PDF", direction = UiDirection.SEND),
            transfer("h2", UiTransferStatus.COMPLETED).copy(displayName = "photo.png", direction = UiDirection.RECEIVE),
        )
        val matched = rows.filter { it.displayName.contains("report", ignoreCase = true) }
        assertEquals(listOf("h1"), matched.map { it.id })
        // search never touches id / destinationLabel
        val byId = rows.filter { it.id.contains("h2", ignoreCase = true) }
        assertEquals(listOf("h2"), byId.map { it.id })
        assertTrue(rows.none { it.displayName.contains("photo.png".substringBefore('.'), ignoreCase = true) && it.id == "h1" })
    }

    @Test
    fun history_sort_toggle_reverses_newest_vs_oldest() {
        val rows = listOf(
            transfer("older", UiTransferStatus.COMPLETED).copy(startedAt = 100L),
            transfer("newer", UiTransferStatus.COMPLETED).copy(startedAt = 300L),
            transfer("middle", UiTransferStatus.COMPLETED).copy(startedAt = 200L),
        )
        val newest = sortedRows(rows, newestFirst = true)
        val oldest = sortedRows(rows, newestFirst = false)
        assertEquals(listOf("newer", "middle", "older"), newest.map { it.id })
        assertEquals(listOf("older", "middle", "newer"), oldest.map { it.id })
    }

    @Test
    fun history_empty_vs_no_results_distinguishable() {
        val rows = emptyList<UiTransfer>()
        val noRecords = rows.isEmpty()
        val filter = HistoryFilter(statuses = setOf(UiTransferStatus.BLOCKED))
        val filteredOut = rows.filter { it.status in filter.statuses }
        assertTrue(noRecords) // Empty state
        assertTrue(filteredOut.isEmpty()) // NoResults only when unfiltered set was non-empty
        // The ViewModel must track the unfiltered count to tell them apart.
        val withRows = listOf(transfer("h1", UiTransferStatus.COMPLETED))
        assertFalse(withRows.filter { it.status in filter.statuses }.isNotEmpty())
    }

    @Test
    fun history_detail_state_exposes_only_persisted_fields() {
        val persisted = transfer("h1", UiTransferStatus.BLOCKED).copy(
            displayName = "saved.bin",
            failure = UiFailure.ENGINE_UNAVAILABLE,
            completedAt = null,
            verification = null,
        )
        val content = HistoryDetailUiState.Content(persisted)
        val shown = (content as HistoryDetailUiState.Content).transfer
        assertEquals("h1", shown.id)
        assertEquals(UiTransferStatus.BLOCKED, shown.status)
        assertNull(shown.completedAt)
        assertNull(shown.verification)
        assertEquals(UiFailure.ENGINE_UNAVAILABLE, shown.failure)
    }

    @Test
    fun history_detail_not_found_and_error_are_distinct_states() {
        assertTrue(HistoryDetailUiState.Loading is HistoryDetailUiState)
        assertTrue(HistoryDetailUiState.NotFound is HistoryDetailUiState)
        val error = HistoryDetailUiState.Error(UiFailure.INTERNAL, "Couldn't load history")
        assertEquals(UiFailure.INTERNAL, (error as HistoryDetailUiState.Error).failure)
    }

    // ------------------------------------------------------------------
    // Section 6 — Settings persistence via fake repository + theme state
    // ------------------------------------------------------------------

    @Test
    fun settings_fake_repository_round_trips_theme_and_accent() = runTest {
        val repo = FakeSettingsRepository(UiSettings())
        val initial = repo.get().first()
        assertEquals(UiThemeMode.SYSTEM, initial.theme)

        val updated = initial.copy(theme = UiThemeMode.DARK, accent = UiAccent.INDIGO, confirmBeforeSend = false)
        repo.update(updated)

        val after = repo.get().first()
        assertEquals(UiThemeMode.DARK, after.theme)
        assertEquals(UiAccent.INDIGO, after.accent)
        assertFalse(after.confirmBeforeSend)
        assertEquals(1, repo.updateCount)
    }

    @Test
    fun settings_state_change_emits_to_collectors() = runTest {
        val repo = FakeSettingsRepository(UiSettings())
        val observed = collectInto(repo.get())
        runCurrent()
        assertEquals(UiThemeMode.SYSTEM, observed.first().theme)

        repo.update(UiSettings(theme = UiThemeMode.LIGHT))
        runCurrent()
        assertEquals(UiThemeMode.LIGHT, observed.last().theme)
        assertEquals(2, observed.size) // initial + one emission
    }

    @Test
    fun settings_engine_unavailable_banner_is_default_and_honest() {
        val state = SettingsUiState()
        assertTrue(state.engineUnavailable)
        assertTrue(state.showEngineBanner)
        assertTrue(state.engineDetail.contains("ENGINE_UNAVAILABLE"))
        assertTrue(state.engineDetail.contains("cannot"))
    }

    @Test
    fun settings_viewmodel_with_wired_engine_hides_unavailable_banner() = runTest {
        val vm = com.wormhole.android.ui.settings.SettingsViewModel(
            FakeSettingsRepository(UiSettings()),
            engineAvailable = true,
        )
        runCurrent()
        val state = vm.uiState.value
        assertFalse(state.engineUnavailable)
        assertFalse(state.showEngineBanner)
        assertEquals("", state.engineDetail)
    }

    @Test
    fun settings_viewmodel_without_engine_shows_honest_banner() = runTest {
        val vm = com.wormhole.android.ui.settings.SettingsViewModel(
            FakeSettingsRepository(UiSettings()),
            engineAvailable = false,
        )
        runCurrent()
        val state = vm.uiState.value
        assertTrue(state.engineUnavailable)
        assertTrue(state.showEngineBanner)
        assertTrue(state.engineDetail.contains("ENGINE_UNAVAILABLE"))
    }

    @Test
    fun settings_diagnostics_real_flag_and_last_action_preserved() {
        val withDiagnostics = SettingsUiState(
            diagnostics = com.wormhole.android.ui.settings.SettingsDiagnostics(
                entries = listOf(com.wormhole.android.ui.settings.SettingsDiagnosticEntry("Engine", "unavailable")),
                real = true,
            ),
            lastAction = SettingsActionOutcome.UNAVAILABLE,
        )
        assertTrue(withDiagnostics.hasRealDiagnostics)
        assertEquals(SettingsActionOutcome.UNAVAILABLE, withDiagnostics.lastAction)
        assertFalse(SettingsUiState().hasRealDiagnostics)
    }

    @Test
    fun settings_theme_modes_are_exhaustive() {
        assertEquals(3, UiThemeMode.entries.size)
        assertEquals(3, UiAccent.entries.size)
    }

    // ------------------------------------------------------------------
    // Section 7 — one-shot effects are not replayed as durable state
    // ------------------------------------------------------------------

    @Test
    fun ui_effect_message_is_one_shot_type() = runTest {
        val effects = MutableSharedFlow<UiEffect>(replay = 0, extraBufferCapacity = 4)
        // replay=0: a subscriber attached after the emission sees nothing, which
        // is exactly the one-shot contract being asserted here.
        val collected = collectInto(effects)
        runCurrent() // attach before emitting
        effects.tryEmit(UiEffect.Message("Transfer cancelled."))
        runCurrent()
        assertEquals(1, collected.size)
        assertEquals("Transfer cancelled.", (collected.first() as UiEffect.Message).text)
    }

    @Test
    fun copied_effect_and_navigate_effect_are_distinct() {
        assertTrue(UiEffect.Copied is UiEffect)
        assertTrue(UiEffect.Navigate("transfers/t1") is UiEffect)
        assertFalse(UiEffect.Copied is UiEffect.Message)
    }

    // ------------------------------------------------------------------
    // Fakes / helpers (JVM only; no Android classes, no mock data in production)
    // ------------------------------------------------------------------

    private fun item(key: String, name: String, sizeBytes: Long = 1L) =
        UiSelectedItem(key = key, displayName = name, mimeType = null, sizeBytes = sizeBytes)

    private fun transfer(
        id: String,
        status: UiTransferStatus,
        bytesTransferred: Long = 0L,
        bytesTotal: Long = 0L,
        speedBps: Double = 0.0,
    ) = UiTransfer(
        id = id,
        displayName = id,
        direction = UiDirection.SEND,
        status = status,
        bytesTransferred = bytesTransferred,
        bytesTotal = bytesTotal,
        speedBps = speedBps,
    )

    private fun sortedRows(rows: List<UiTransfer>, newestFirst: Boolean): List<UiTransfer> =
        rows.sortedWith(compareBy<UiTransfer> { it.startedAt }.let { cmp ->
            if (newestFirst) cmp.reversed() else cmp
        })

    /**
     * Subscribes to [flow] in a dedicated [CoroutineScope] (not the `runTest` scope,
     * whose infinite `collect` would otherwise be reported as a leaked child) and
     * returns the mutable list that receives emissions. Call `runCurrent()` after
     * producing events so the collector processes them before assertions.
     *
     * IMPORTANT: for `SharedFlow(replay = 0)` the subscription must be established
     * BEFORE the event is emitted — call `runCurrent()` right after `collectInto`
     * when the flow has no replay/buffer.
     */
    private fun <T> TestScope.collectInto(flow: Flow<T>): MutableList<T> {
        val target = mutableListOf<T>()
        val scope = collectorScope
            ?: throw IllegalStateException("collectorScope not initialised; @Before did not run")
        scope.launch { flow.collect { target += it } }
        return target
    }

    private class FakeSendCoordinator(
        private val beginAccepted: Boolean = true,
        initialSnapshots: List<SendSnapshot> = emptyList(),
    ) : SendCoordinator {
        private val _snapshots = MutableStateFlow(initialSnapshots)
        override val snapshots: kotlinx.coroutines.flow.StateFlow<List<SendSnapshot>> = _snapshots

        private val _events = MutableSharedFlow<SendEvent>(replay = 0, extraBufferCapacity = 16)
        override val events: Flow<SendEvent> = _events

        var lastRequest: SendRequest? = null
        var cancelledId: String? = null
        var begunId: String? = null

        override fun createSend(params: SendRequest): String {
            lastRequest = params
            return "transfer-1"
        }

        override fun begin(id: String): Boolean {
            begunId = id
            return beginAccepted
        }

        override fun cancel(id: String): Boolean {
            cancelledId = id
            return true
        }

        fun emitSnapshot(snapshot: SendSnapshot) {
            _snapshots.value = _snapshots.value + snapshot
        }

        fun emitEvent(event: SendEvent) {
            _events.tryEmit(event)
        }
    }

    private class FakeReceiveCoordinator : ReceiveCoordinator {
        private val _transfers = MutableStateFlow<List<UiTransfer>>(emptyList())
        override val transfers: kotlinx.coroutines.flow.StateFlow<List<UiTransfer>> = _transfers
        private val _events = MutableSharedFlow<ReceiveEvent>(replay = 0, extraBufferCapacity = 16)
        override val events: Flow<ReceiveEvent> = _events

        override fun createReceive(code: String, destinationLabel: String?): String = "r1"
        override fun acceptIncoming(id: String): Boolean = true
        override fun rejectIncoming(id: String): Boolean = true
        override fun begin(id: String): Boolean = true
        override fun cancel(id: String): Boolean = true

        fun emitTransfer(transfer: UiTransfer) {
            _transfers.value = _transfers.value.filterNot { it.id == transfer.id } + transfer
        }
        fun emitEvent(event: ReceiveEvent) {
            _events.tryEmit(event)
        }
    }

    private class FakeDashboardCoordinator(
        private val beginResult: Boolean = false,
        private val cancelResult: Boolean = false,
    ) : DashboardCoordinator {
        private val _transfers = MutableStateFlow<List<UiTransfer>>(emptyList())
        override val transfers: kotlinx.coroutines.flow.StateFlow<List<UiTransfer>> = _transfers

        private val _events = MutableSharedFlow<DashboardEvent>(replay = 0, extraBufferCapacity = 16)
        override val events: Flow<DashboardEvent> = _events

        var begunId: String? = null
        var cancelledId: String? = null
        var deletedId: String? = null

        override fun begin(id: String): Boolean {
            begunId = id
            return beginResult
        }

        override fun cancel(id: String): Boolean {
            cancelledId = id
            return cancelResult
        }

        override fun deleteHistory(id: String): Boolean {
            deletedId = id
            return true
        }

        fun setCurrent(list: List<UiTransfer>) {
            _transfers.value = list
        }

        fun emitTransfers(list: List<UiTransfer>) {
            _transfers.value = list
        }

        fun emitEvent(event: DashboardEvent) {
            _events.tryEmit(event)
        }
    }

    private class FakeSettingsRepository(initial: UiSettings) : com.wormhole.android.ui.settings.SettingsRepository {
        private val flow = MutableStateFlow(initial)
        var updateCount: Int = 0
            private set

        override fun get(): Flow<UiSettings> = flow

        override suspend fun update(settings: UiSettings) {
            updateCount++
            flow.value = settings
        }
    }

    /**
     * Sets Dispatchers.Main to a *paused* [StandardTestDispatcher] so ViewModel
     * initialisation does not eagerly drain a coordinator's StateFlow before the
     * test can observe the initial LOADING phase. Tests advance it explicitly with
     * `runCurrent()`.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    class MainDispatcherRule : TestWatcher() {
        private val dispatcher: TestDispatcher = StandardTestDispatcher()
        override fun starting(description: Description) {
            super.starting(description)
            Dispatchers.setMain(dispatcher)
        }

        override fun finished(description: Description) {
            Dispatchers.resetMain()
            super.finished(description)
        }
    }
}
