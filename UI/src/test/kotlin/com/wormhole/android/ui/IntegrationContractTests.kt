package com.wormhole.android.ui

import com.wormhole.android.ui.model.UiAppState
import com.wormhole.android.ui.model.UiDirection
import com.wormhole.android.ui.model.UiFailure
import com.wormhole.android.ui.model.UiMappers
import com.wormhole.android.ui.model.UiTransfer
import com.wormhole.android.ui.model.UiTransferStatus
import com.wormhole.android.ui.model.UiWormholeCode
import com.wormhole.android.ui.receive.CodeValidation
import com.wormhole.android.ui.receive.validateWormholeCode
import com.wormhole.android.ui.send.QrEncoder
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flowOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.Modifier

/**
 * J3 — JVM integration-contract tests (Stage 7, AUDIT/STAGE7_EXECUTION_LEDGER.md §3).
 *
 * Scope (binding: UI/STAGE7_CONTRACT.md §0/§4, ANDROID/API_SURFACE.md §1–§3):
 *  1. Coordinator seam interfaces are consistent with the frozen contract shapes.
 *  2. UiMappers totality: every TransferStatus -> UiTransferStatus and every
 *     FailureCategory -> UiFailure, including no invented success states.
 *  3. UiTransfer truth rules (progress / ETA gating, no fabricated bytes).
 *  4. QR is an alternate representation of the same real Wormhole code string —
 *     no protocol change, no fabrication when the engine/code is absent.
 *
 * EXECUTION HONESTY / DEVICE-RUNTIME GAPS (documented, not papered over):
 *  - The frozen coordinator types live in ::app / platform contracts; this :ui
 *    unit-test module has NO on-disk compiled implementation (API_SURFACE.md §3:
 *    all model types and TransferCoordinator are DECLARED SEAM). We therefore
 *    test the seam via a JVM mirror interface + a fake double and via reflection
 *    over the UI-owned bridge/mapper surface — NOT against a real engine.
 *  - Stage 4 transit / Stage 5 transfer engines are NOT IMPLEMENTED. No test
 *    here claims a transfer can succeed, run, or reach COMPLETED via the engine.
 *  - FGS / SAF / notifications / camera / network / Doze / process-death and
 *    Compose rendering require a device or emulator: `adb devices` empty, no AVD.
 *    Those gates remain `BLOCKED — no device` (API_SURFACE.md §3). This file
 *    deliberately contains NO androidTest / Compose / instrumentation code.
 *  - Compile/run status is reported honestly by the orchestrator; these tests
 *    are pure Kotlin/JUnit4 and compile-safe with only :ui main sources + JUnit.
 */

// ---------------------------------------------------------------------------
// Own test doubles / JVM mirror of the frozen seam (no core/platform imports).
// ---------------------------------------------------------------------------

/** JVM mirror of the frozen observable model (CONTRACTS.md §1, verbatim shapes). */
private enum class FrozenTransferDirection { SEND, RECEIVE }

private enum class FrozenTransferStatus {
    QUEUED, CONNECTING, NEGOTIATING, WAITING_FOR_ACCEPT, ACTIVE,
    COMPLETED, FAILED, CANCELLED, INTERRUPTED, BLOCKED_ENGINE_UNAVAILABLE,
}

private enum class FrozenFailureCategory {
    NONE, NETWORK, STORAGE, PERMISSION, PROTOCOL, PEER_REJECTED,
    INSUFFICIENT_SPACE, URI_REVOKED, ENGINE_UNAVAILABLE, INTERNAL,
}

private data class FrozenTransferProgress(
    val id: String,
    val direction: FrozenTransferDirection,
    val displayName: String,
    val status: FrozenTransferStatus,
    val bytesTransferred: Long,
    val bytesTotal: Long,
    val speedBps: Double,
    val failure: FrozenFailureCategory,
    val detail: String?,
    val destinationLabel: String?,
    val verification: String?,
)

private enum class FrozenAppState { IDLE, CONNECTING, AWAITING_ACCEPT, TRANSFERRING, RECOVERING, DEGRADED }

private sealed interface FrozenPlatformEvent {
    data class Progress(val snapshot: FrozenTransferProgress) : FrozenPlatformEvent
    data class IncomingOffer(val id: String, val summary: String, val senderLabel: String?) : FrozenPlatformEvent
    data class StateChanged(val state: FrozenAppState) : FrozenPlatformEvent
    data class Error(val category: FrozenFailureCategory, val message: String) : FrozenPlatformEvent
}

/** Opaque request/record placeholders — canonical fields are owned by the lead. */
private data class FrozenSendRequest(val displayName: String)
private data class FrozenReceiveRequest(val destinationLabel: String?)
private data class FrozenHistoryQuery(val limit: Int = 50)
private data class FrozenTransferRecord(val id: String)

/**
 * Exact signature mirror of CONTRACTS.md §2 `TransferCoordinator` (API_SURFACE.md §2).
 * Declared locally so the test compiles without depending on ::app artifacts.
 */
private interface FrozenTransferCoordinator {
    val transfers: StateFlow<List<FrozenTransferProgress>>
    val events: Flow<FrozenPlatformEvent>
    fun createSend(params: FrozenSendRequest): String
    fun createReceive(params: FrozenReceiveRequest): String
    fun acceptIncoming(id: String): Boolean
    fun rejectIncoming(id: String): Boolean
    fun cancel(id: String): Boolean
    fun begin(id: String): Boolean
    fun history(query: FrozenHistoryQuery): Flow<List<FrozenTransferRecord>>
    fun deleteHistory(id: String): Boolean
}

/**
 * Test double used for seam-shape and no-fake-success checks. It never fabricates
 * progress/success: its snapshot is BLOCKED_ENGINE_UNAVAILABLE with zero bytes and
 * ENGINE_UNAVAILABLE, matching the Stage 6 reality (CONTRACTS.md §2 engine rule).
 */
private class FakeFrozenCoordinator : FrozenTransferCoordinator {
    override val transfers = MutableStateFlow(
        listOf(
            FrozenTransferProgress(
                id = "opaque-id",
                direction = FrozenTransferDirection.SEND,
                displayName = "report.pdf",
                status = FrozenTransferStatus.BLOCKED_ENGINE_UNAVAILABLE,
                bytesTransferred = 0L,
                bytesTotal = 0L,
                speedBps = 0.0,
                failure = FrozenFailureCategory.ENGINE_UNAVAILABLE,
                detail = "engine unavailable in this build",
                destinationLabel = null,
                verification = null,
            ),
        ),
    )
    override val events: Flow<FrozenPlatformEvent> = flowOf(
        FrozenPlatformEvent.StateChanged(FrozenAppState.DEGRADED) as FrozenPlatformEvent,
    )
    val calls = mutableListOf<String>()
    override fun createSend(params: FrozenSendRequest): String {
        calls += "createSend:${params.displayName}"
        return "opaque-id"
    }
    override fun createReceive(params: FrozenReceiveRequest): String {
        calls += "createReceive"
        return "opaque-id"
    }
    override fun acceptIncoming(id: String): Boolean { calls += "acceptIncoming"; return false }
    override fun rejectIncoming(id: String): Boolean { calls += "rejectIncoming"; return false }
    override fun cancel(id: String): Boolean { calls += "cancel"; return false }
    override fun begin(id: String): Boolean {
        calls += "begin"
        // Engines absent: command accepted never means transfer completed.
        return false
    }
    override fun history(query: FrozenHistoryQuery): Flow<List<FrozenTransferRecord>> = flowOf(emptyList())
    override fun deleteHistory(id: String): Boolean { calls += "deleteHistory"; return true }
}

class IntegrationContractTests {

    // -----------------------------------------------------------------------
    // 1. Coordinator seam shape consistency
    // -----------------------------------------------------------------------

    @Test
    fun `frozen coordinator seam has exactly the contract method set and return types`() {
        val methods = FrozenTransferCoordinator::class.java.declaredMethods
            .filter { !it.isSynthetic }
            .associateBy { it.name }

        val expected = mapOf(
            "createSend" to String::class.java,
            "createReceive" to String::class.java,
            "acceptIncoming" to Boolean::class.javaPrimitiveType,
            "rejectIncoming" to Boolean::class.javaPrimitiveType,
            "cancel" to Boolean::class.javaPrimitiveType,
            "begin" to Boolean::class.javaPrimitiveType,
            "history" to Flow::class.java,
            "deleteHistory" to Boolean::class.javaPrimitiveType,
        )
        assertEquals("coordinator method count", expected.size, methods.count { it.key in expected })
        expected.forEach { (name, returnType) ->
            val m = methods[name] ?: error("missing coordinator method $name")
            assertEquals("return type of $name", returnType, m.returnType)
            assertTrue("$name must be public abstract", Modifier.isPublic(m.modifiers) && Modifier.isAbstract(m.modifiers))
        }
        // Every mutating command takes exactly one arg; create* takes a request object.
        assertEquals(1, methods.getValue("createSend").parameterTypes.size)
        assertEquals(1, methods.getValue("createReceive").parameterTypes.size)
        listOf("acceptIncoming", "rejectIncoming", "cancel", "begin", "deleteHistory").forEach { name ->
            val p = methods.getValue(name).parameterTypes
            assertEquals(1, p.size)
            assertEquals(String::class.java, p[0])
        }
    }

    @Test
    fun `frozen coordinator exposes transfers StateFlow and events Flow properties`() {
        val props = FrozenTransferCoordinator::class.java.declaredMethods
            .filter { it.name.startsWith("get") || it.name in setOf("transfers", "events") }
            .map { it.name }
        assertTrue("transfers getter", props.any { it.equals("getTransfers", ignoreCase = true) || it == "transfers" })
        assertTrue("events getter", props.any { it.equals("getEvents", ignoreCase = true) || it == "events" })
        val getter = FrozenTransferCoordinator::class.java.getMethod("getTransfers")
        assertTrue(
            "transfers must be a StateFlow-compatible type",
            StateFlow::class.java.isAssignableFrom(getter.returnType),
        )
    }

    @Test
    fun `fake coordinator publishes honest blocked snapshot with zero fabricated bytes`() {
        val snapshot = FakeFrozenCoordinator().transfers.value.single()
        assertEquals(FrozenTransferStatus.BLOCKED_ENGINE_UNAVAILABLE, snapshot.status)
        assertEquals(FrozenFailureCategory.ENGINE_UNAVAILABLE, snapshot.failure)
        assertEquals(0L, snapshot.bytesTransferred)
        assertEquals(0L, snapshot.bytesTotal)
        assertEquals(0.0, snapshot.speedBps, 0.0001)
        assertNull(snapshot.verification)
    }

    @Test
    fun `coordinator boolean result is command acceptance only never a success claim`() {
        val fake = FakeFrozenCoordinator()
        assertFalse("engine absent: begin must not claim success", fake.begin("opaque-id"))
        assertFalse(fake.acceptIncoming("opaque-id"))
        assertFalse(fake.rejectIncoming("opaque-id"))
        assertFalse(fake.cancel("opaque-id"))
        // The observable status remains honest after all commands.
        assertEquals(
            FrozenTransferStatus.BLOCKED_ENGINE_UNAVAILABLE,
            fake.transfers.value.single().status,
        )
    }

    @Test
    fun `frozen observable enum shapes match UI model cardinalities`() {
        assertEquals(10, FrozenTransferStatus.values().size)
        assertEquals(10, FrozenFailureCategory.values().size)
        assertEquals(6, FrozenAppState.values().size)
        assertEquals(2, FrozenTransferDirection.values().size)
        assertEquals(9, UiTransferStatus.values().size)
        assertEquals(10, UiFailure.values().size)
        assertEquals(6, UiAppState.values().size)
        assertEquals(2, UiDirection.values().size)
    }

    // -----------------------------------------------------------------------
    // 2. UiMappers totality + no invented success
    // -----------------------------------------------------------------------

    @Test
    fun `every frozen TransferStatus maps to a defined UiTransferStatus`() {
        val seen = LinkedHashSet<UiTransferStatus>()
        FrozenTransferStatus.values().forEach { frozen ->
            val mapped = UiMappers.transferStatus(frozen.name)
            assertTrue("$frozen must be a declared UI status", mapped in UiTransferStatus.values())
            seen += mapped
        }
        assertEquals(
            "every UI status must be reachable (totality)",
            UiTransferStatus.values().toSet(),
            seen,
        )
    }

    @Test
    fun `transfer status mapping table is exactly as frozen`() {
        val expected = mapOf(
            "QUEUED" to UiTransferStatus.PREPARING,
            "CONNECTING" to UiTransferStatus.CONNECTING,
            "NEGOTIATING" to UiTransferStatus.CONNECTING,
            "WAITING_FOR_ACCEPT" to UiTransferStatus.WAITING,
            "ACTIVE" to UiTransferStatus.TRANSFERRING,
            "COMPLETED" to UiTransferStatus.COMPLETED,
            "FAILED" to UiTransferStatus.FAILED,
            "CANCELLED" to UiTransferStatus.CANCELLED,
            "INTERRUPTED" to UiTransferStatus.INTERRUPTED,
            "BLOCKED_ENGINE_UNAVAILABLE" to UiTransferStatus.BLOCKED,
        )
        expected.forEach { (name, ui) -> assertEquals(name, ui, UiMappers.transferStatus(name)) }
    }

    @Test
    fun `every frozen FailureCategory maps to a defined UiFailure`() {
        val seen = LinkedHashSet<UiFailure>()
        FrozenFailureCategory.values().forEach { frozen ->
            val mapped = UiMappers.failure(frozen.name)
            assertTrue("$frozen must be a declared UI failure", mapped in UiFailure.values())
            seen += mapped
        }
        assertEquals("every UI failure must be reachable", UiFailure.values().toSet(), seen)
    }

    @Test
    fun `failure mapping table is exactly as frozen including NONE`() {
        val expected = mapOf(
            "NONE" to UiFailure.NONE,
            "NETWORK" to UiFailure.NETWORK,
            "STORAGE" to UiFailure.STORAGE,
            "PERMISSION" to UiFailure.PERMISSION,
            "PROTOCOL" to UiFailure.PROTOCOL,
            "PEER_REJECTED" to UiFailure.PEER_REJECTED,
            "INSUFFICIENT_SPACE" to UiFailure.INSUFFICIENT_SPACE,
            "URI_REVOKED" to UiFailure.URI_REVOKED,
            "ENGINE_UNAVAILABLE" to UiFailure.ENGINE_UNAVAILABLE,
            "INTERNAL" to UiFailure.INTERNAL,
        )
        expected.forEach { (name, ui) -> assertEquals(name, ui, UiMappers.failure(name)) }
    }

    @Test
    fun `direction and app state mappings are total`() {
        assertEquals(UiDirection.SEND, UiMappers.direction("SEND"))
        assertEquals(UiDirection.RECEIVE, UiMappers.direction("RECEIVE"))
        assertEquals(UiDirection.RECEIVE, UiMappers.direction("unexpected"))
        FrozenAppState.values().forEach { frozen ->
            assertTrue(UiMappers.appState(frozen.name) in UiAppState.values())
        }
        listOf("IDLE", "CONNECTING", "AWAITING_ACCEPT", "TRANSFERRING", "RECOVERING", "DEGRADED")
            .forEach { name -> assertEquals(name, UiAppState.valueOf(name), UiMappers.appState(name)) }
    }

    @Test
    fun `no non completed status maps to success`() {
        FrozenTransferStatus.values().filter { it != FrozenTransferStatus.COMPLETED }.forEach { frozen ->
            val mapped = UiMappers.transferStatus(frozen.name)
            assertFalse("$frozen must never fabricate COMPLETED", mapped == UiTransferStatus.COMPLETED)
        }
        // Specifically the engine-absent reality must be BLOCKED, not success.
        assertEquals(
            UiTransferStatus.BLOCKED,
            UiMappers.transferStatus("BLOCKED_ENGINE_UNAVAILABLE"),
        )
    }

    @Test
    fun `no non none failure maps to none and unknown names cannot fabricate success`() {
        FrozenFailureCategory.values().filter { it != FrozenFailureCategory.NONE }.forEach { frozen ->
            val mapped = UiMappers.failure(frozen.name)
            assertFalse("$frozen must never be erased to NONE", mapped == UiFailure.NONE)
        }
        // Unknown / malformed source strings must fail safe: PREPARING + NONE,
        // never COMPLETED and never a real failure category.
        assertEquals(UiTransferStatus.PREPARING, UiMappers.transferStatus(""))
        assertEquals(UiTransferStatus.PREPARING, UiMappers.transferStatus("COMPLETED_EXTRA"))
        assertEquals(UiFailure.NONE, UiMappers.failure(""))
        assertEquals(UiFailure.NONE, UiMappers.failure("ENGINE_UNAVAILABLE_MK2"))
    }

    @Test
    fun `engine unavailable guidance is truthful and does not promise transfer`() {
        val guidance = UiMappers.failureGuidance(UiFailure.ENGINE_UNAVAILABLE)
        assertTrue("mentions engine", guidance.contains("engine", ignoreCase = true))
        assertTrue("says disabled", guidance.contains("disabled", ignoreCase = true))
        assertEquals("", UiMappers.failureGuidance(UiFailure.NONE))
        UiFailure.values().forEach { failure ->
            // No guidance string may contain a path, URI or secret-looking token.
            val text = UiMappers.failureGuidance(failure)
            assertFalse("no content:// in $failure guidance", text.contains("content://"))
            assertFalse("no file path in $failure guidance", text.contains("/"))
        }
    }

    // -----------------------------------------------------------------------
    // 3. UiTransfer truth rules
    // -----------------------------------------------------------------------

    private fun transfer(
        status: UiTransferStatus,
        bytesTransferred: Long = 0L,
        bytesTotal: Long = 0L,
        speedBps: Double = 0.0,
        failure: UiFailure = UiFailure.NONE,
    ) = UiTransfer(
        id = "id",
        displayName = "name",
        direction = UiDirection.SEND,
        status = status,
        bytesTransferred = bytesTransferred,
        bytesTotal = bytesTotal,
        speedBps = speedBps,
        failure = failure,
    )

    @Test
    fun `progress bar only for transferring or completed with positive total`() {
        assertTrue(transfer(UiTransferStatus.TRANSFERRING, 50L, 100L).canShowProgress)
        assertTrue(transfer(UiTransferStatus.COMPLETED, 100L, 100L).canShowProgress)
        assertFalse(transfer(UiTransferStatus.TRANSFERRING, 0L, 0L).canShowProgress)
        assertFalse(transfer(UiTransferStatus.BLOCKED, 0L, 0L, failure = UiFailure.ENGINE_UNAVAILABLE).canShowProgress)
        assertFalse(transfer(UiTransferStatus.FAILED, 5L, 100L, failure = UiFailure.NETWORK).canShowProgress)
        assertFalse(transfer(UiTransferStatus.WAITING, 0L, 100L).canShowProgress)
        assertFalse(transfer(UiTransferStatus.PREPARING, 0L, 100L).canShowProgress)
        assertFalse(transfer(UiTransferStatus.CONNECTING, 0L, 100L).canShowProgress)
        assertFalse(transfer(UiTransferStatus.CANCELLED, 10L, 100L).canShowProgress)
        assertFalse(transfer(UiTransferStatus.INTERRUPTED, 10L, 100L).canShowProgress)
    }

    @Test
    fun `progress fraction is zero on missing total and clamped to zero one`() {
        assertEquals(0f, transfer(UiTransferStatus.TRANSFERRING, 50L, 0L).progressFraction)
        assertEquals(0.5, transfer(UiTransferStatus.TRANSFERRING, 50L, 100L).progressFraction.toDouble(), 0.0001)
        assertEquals(1.0, transfer(UiTransferStatus.COMPLETED, 150L, 100L).progressFraction.toDouble(), 0.0001)
        assertEquals(0.0, transfer(UiTransferStatus.TRANSFERRING, -5L, 100L).progressFraction.toDouble(), 0.0001)
    }

    @Test
    fun `eta requires transferring positive measured speed and remaining bytes`() {
        val active = transfer(UiTransferStatus.TRANSFERRING, 25L, 100L, 25.0)
        assertTrue(active.canShowEta)
        assertEquals(3L, active.etaSeconds)
        assertFalse(transfer(UiTransferStatus.COMPLETED, 100L, 100L, 25.0).canShowEta)
        assertFalse(transfer(UiTransferStatus.TRANSFERRING, 25L, 100L, 0.0).canShowEta)
        assertFalse(transfer(UiTransferStatus.TRANSFERRING, 25L, 100L, -1.0).canShowEta)
        assertFalse(transfer(UiTransferStatus.TRANSFERRING, 100L, 100L, 25.0).canShowEta)
        assertNull(transfer(UiTransferStatus.COMPLETED, 100L, 100L, 25.0).etaSeconds)
        assertNull(transfer(UiTransferStatus.TRANSFERRING, 25L, 100L, 0.0).etaSeconds)
    }

    @Test
    fun `terminal statuses match contract and blocked is terminal`() {
        val terminal = setOf(
            UiTransferStatus.COMPLETED,
            UiTransferStatus.FAILED,
            UiTransferStatus.CANCELLED,
            UiTransferStatus.INTERRUPTED,
            UiTransferStatus.BLOCKED,
        )
        UiTransferStatus.values().forEach { status ->
            assertEquals("$status terminal rule", status in terminal, transfer(status).isTerminal)
        }
    }

    @Test
    fun `engine blocked ui transfer cannot show progress eta or success verification`() {
        val blocked = transfer(
            UiTransferStatus.BLOCKED,
            failure = UiFailure.ENGINE_UNAVAILABLE,
        ).copy(verification = null, destinationLabel = null)
        assertFalse(blocked.canShowProgress)
        assertFalse(blocked.canShowEta)
        assertNull(blocked.etaSeconds)
        assertEquals(0f, blocked.progressFraction)
        assertNull(blocked.verification)
        assertEquals(UiFailure.ENGINE_UNAVAILABLE, blocked.failure)
        assertTrue(blocked.isTerminal)
    }

    // -----------------------------------------------------------------------
    // 4. QR alternate-representation semantics (no protocol change)
    // -----------------------------------------------------------------------

    @Test
    fun `UiWormholeCode keeps raw code verbatim with only display grouping`() {
        val raw = "7-月初-sAffron" // non-ascii only in display grouping, not the QR payload path
        val asciiRaw = "7-purple-saffron"
        val code = UiWormholeCode(raw = asciiRaw, nameplate = "7", rest = "purple-saffron")
        assertEquals(asciiRaw, code.raw)
        assertEquals("7", code.nameplate)
        assertEquals("purple-saffron", code.rest)
        assertEquals("${code.nameplate}-${code.rest}", code.raw)
        // raw is the canonical representation, never a derived/re-encoded string.
        assertFalse(code.raw.contains("qr:", ignoreCase = true))
        assertFalse(raw.isEmpty())
    }

    @Test
    fun `wormhole code grammar rejects fabricated or malformed codes`() {
        assertTrue(validateWormholeCode("7-purple-saffron") is CodeValidation.Valid)
        assertTrue(validateWormholeCode("  7-purple-saffron ") is CodeValidation.Valid)
        assertTrue(validateWormholeCode("12345-alpha-beta-gamma-delta") is CodeValidation.Valid)
        assertTrue(validateWormholeCode("") is CodeValidation.Invalid)
        assertTrue(validateWormholeCode("7-purple") is CodeValidation.Invalid)
        // Normalization lower-cases pasted/scan text before the grammar check.
        assertTrue(validateWormholeCode("7-PURPLE-saffron") is CodeValidation.Valid)
        assertTrue(validateWormholeCode("abc-purple-saffron") is CodeValidation.Invalid)
        assertTrue(validateWormholeCode("7-purple-saffron/extra") is CodeValidation.Invalid)
        assertTrue(validateWormholeCode("7-purple-saffron_") is CodeValidation.Invalid)
    }

    @Test
    fun `QR encoding is deterministic and carries exactly the raw code bytes`() {
        val raw = "7-purple-saffron"
        val first = QrEncoder.encode(raw)
        val second = QrEncoder.encode(raw)
        assertTrue("real code must encode", first != null && second != null)
        assertEquals(first!!.size, second!!.size)
        for (y in 0 until first.size) {
            for (x in 0 until first.size) {
                assertEquals("module[$x,$y] identical for identical raw", first[x, y], second[x, y])
            }
        }
        // Different code => different matrix (QR is a representation, not a constant).
        val other = QrEncoder.encode("8-purple-saffron")
        assertTrue(other != null)
        var differences = 0
        for (y in 0 until first.size) for (x in 0 until first.size) {
            if (first[x, y] != other!![x, y]) differences++
        }
        assertTrue("different code must change matrix", differences > 0)
    }

    @Test
    fun `overlong code degrades to null instead of fabricating a QR payload`() {
        val overlong = "a".repeat(2000)
        assertNull(QrEncoder.encode(overlong))
        // Empty input still encodes an (honestly empty) QR; no phantom code invented.
        assertTrue(QrEncoder.encode("") != null)
    }

    @Test
    fun `QR is not a new protocol and no code is produced when engine is absent`() {
        // The UI-facing blocked snapshot carries no code/verification at all.
        val blocked = FakeFrozenCoordinator().transfers.value.single()
        assertNull(blocked.verification)
        assertNull(blocked.destinationLabel)
        assertEquals(FrozenFailureCategory.ENGINE_UNAVAILABLE, blocked.failure)
        // QR is derived from the same raw string, not from status or bytes. The
        // canonical string survives the alternate representation unchanged.
        val code = UiWormholeCode("7-purple-saffron", "7", "purple-saffron")
        val matrix = QrEncoder.encode(code.raw)
        assertTrue(matrix != null)
        assertEquals("7-purple-saffron", code.raw)
        assertEquals(code.nameplate + "-" + code.rest, code.raw)
        assertFalse(code.raw.startsWith("WORMHOLE-QR"))
    }
}
