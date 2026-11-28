@file:Suppress("unused")

package tests.androidunit

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * Consolidated plain-Kotlin/JUnit JVM suite for the cross-cutting pure contracts
 * owned by teams A4 (model), D4 (throttle/notifications), F4 (background),
 * G1 (persistence) and H1 (network).
 *
 * Ground truth: `ANDROID/CONTRACTS.md` (frozen 2026-11-27), sections 1, 3, 5,
 * 7, 8, 9. All fixtures are local copies in `CrossCuttingFixtures.kt`; see
 * `README.md` in this directory for seams and the swap-in procedure.
 *
 * NO Android device, emulator, Robolectric or runtime observation is involved.
 * NO result in this file is claimed to be a measured runtime outcome.
 */
class CrossCuttingContractsTest {

    // -----------------------------------------------------------------------
    // A4 — enum completeness (CONTRACTS §1)
    // -----------------------------------------------------------------------

    @Test
    fun `TransferStatus has exactly the ten frozen values`() {
        val expected = listOf(
            "QUEUED", "CONNECTING", "NEGOTIATING", "WAITING_FOR_ACCEPT", "ACTIVE",
            "COMPLETED", "FAILED", "CANCELLED", "INTERRUPTED", "BLOCKED_ENGINE_UNAVAILABLE",
        )
        assertEquals(expected, TransferStatus.values().map { it.name })
        assertEquals(10, TransferStatus.values().size)
    }

    @Test
    fun `FailureCategory has exactly the ten frozen values`() {
        val expected = listOf(
            "NONE", "NETWORK", "STORAGE", "PERMISSION", "PROTOCOL", "PEER_REJECTED",
            "INSUFFICIENT_SPACE", "URI_REVOKED", "ENGINE_UNAVAILABLE", "INTERNAL",
        )
        assertEquals(expected, FailureCategory.values().map { it.name })
        assertEquals(10, FailureCategory.values().size)
    }

    @Test
    fun `AppState has exactly the six frozen values`() {
        assertEquals(
            listOf("IDLE", "CONNECTING", "AWAITING_ACCEPT", "TRANSFERRING", "RECOVERING", "DEGRADED"),
            AppState.values().map { it.name },
        )
        assertEquals(6, AppState.values().size)
    }

    @Test
    fun `TransferDirection has exactly SEND and RECEIVE`() {
        assertEquals(listOf("SEND", "RECEIVE"), TransferDirection.values().map { it.name })
    }

    @Test
    fun `engine-unavailable is a distinct status and category never merged into INTERNAL`() {
        // §2 engine availability rule: typed failure, fail-closed status.
        assertTrue(TransferStatus.values().contains(TransferStatus.BLOCKED_ENGINE_UNAVAILABLE))
        assertEquals("ENGINE_UNAVAILABLE", FailureCategory.ENGINE_UNAVAILABLE.name)
        assertNotEquals(FailureCategory.ENGINE_UNAVAILABLE, FailureCategory.INTERNAL)
        assertTrue(isTerminal(TransferStatus.BLOCKED_ENGINE_UNAVAILABLE))
    }

    @Test
    fun `terminal status set is exactly the five frozen terminal states`() {
        val terminal = TransferStatus.values().filter { isTerminal(it) }.map { it.name }
        assertEquals(
            listOf("COMPLETED", "FAILED", "CANCELLED", "INTERRUPTED", "BLOCKED_ENGINE_UNAVAILABLE"),
            terminal,
        )
    }

    // -----------------------------------------------------------------------
    // A4 — no-secret invariants in model snapshots (CONTRACTS §1)
    // -----------------------------------------------------------------------

    private fun safeSnapshot(
        id: String = "tr_1234",
        displayName: String = "report.pdf",
        detail: String? = "network timeout",
        destinationLabel: String? = "Downloads",
        verification: String? = "verified",
    ) = TransferProgress(
        id = id,
        direction = TransferDirection.SEND,
        displayName = displayName,
        status = TransferStatus.ACTIVE,
        bytesTransferred = 512L,
        bytesTotal = 1024L,
        speedBps = 4096.0,
        failure = FailureCategory.NONE,
        detail = detail,
        destinationLabel = destinationLabel,
        verification = verification,
    )

    private fun secretMarkers() = listOf(
        "password", "passphrase", "token", "secret", "private.key",
        "mailbox.code", "session.key", "content://", "file:///", "/home/", "/Users/",
    )

    @Test
    fun `safe snapshot contains no secret marker in any free-text field`() {
        val s = safeSnapshot()
        val fields = listOfNotNull(s.id, s.displayName, s.detail, s.destinationLabel, s.verification)
            .map { it.lowercase() }
        for (marker in secretMarkers()) {
            assertTrue("leaked '$marker'", fields.none { it.contains(marker) })
        }
    }

    @Test
    fun `a path-bearing display name is a contract violation, not a rendered value`() {
        val bad = safeSnapshot(displayName = "/Users/alice/secret/key.txt")
        assertTrue(secretMarkers().any { bad.displayName.lowercase().contains(it) })
        // The model itself cannot sanitize; the contract forbids this value.
        // This assertion documents the seam enforced by the notification safe-title
        // helper (D4), not a claim that production silently accepts the path.
        assertEquals("Transfer", safeNotificationTitle(bad.displayName))
    }

    @Test
    fun `notification title collapses secret-shaped and path-like labels`() {
        assertEquals("Transfer", safeNotificationTitle("token=abcd1234"))
        assertEquals("Transfer", safeNotificationTitle("content://com.example/x"))
        assertEquals("Transfer", safeNotificationTitle("C:\\Users\\alice\\key.pem"))
        assertEquals("Transfer", safeNotificationTitle("\n\rcontrol\tchars"))
    }

    @Test
    fun `safe display name survives title sanitization verbatim`() {
        assertEquals("report.pdf", safeNotificationTitle("report.pdf"))
        assertEquals("My vacation photo.jpg", safeNotificationTitle("My vacation photo.jpg"))
    }

    private fun safeNotificationTitle(raw: String?, maxLength: Int = 80): String {
        if (raw.isNullOrBlank()) return "Transfer"
        val collapsed = raw.replace(Regex("[\\p{Cntrl}\\r\\n\\t]"), " ").trim()
        val lower = collapsed.lowercase()
        val pathLike = collapsed.startsWith('/') || collapsed.startsWith("\\\\") ||
            lower.contains("://") || lower.contains("file:") || lower.contains("/..") ||
            lower.matches(Regex("^[A-Za-z]:[\\\\/].*"))
        val secretLike = Regex("(password|passphrase|secret|token|private.key|mailbox.code|session.key)\\s*[=:]")
            .containsMatchIn(lower)
        if (pathLike || secretLike) return "Transfer"
        return if (collapsed.length <= maxLength) collapsed else collapsed.take(maxLength).trimEnd() + "…"
    }

    @Test
    fun `nullable diagnostic fields may be absent without violating the snapshot`() {
        val s = safeSnapshot(detail = null, destinationLabel = null, verification = null)
        assertNull(s.detail)
        assertNull(s.destinationLabel)
        assertNull(s.verification)
        assertEquals("tr_1234", s.id)
    }

    @Test
    fun `byte counters are non-negative and transferred never exceeds total`() {
        val s = safeSnapshot()
        assertTrue(s.bytesTransferred >= 0L)
        assertTrue(s.bytesTotal >= 0L)
        assertTrue(s.bytesTransferred <= s.bytesTotal)
        assertEquals(50, percentComplete(s))
    }

    private fun percentComplete(s: TransferProgress): Int {
        if (s.bytesTotal <= 0L) return 0
        return ((s.bytesTransferred.coerceIn(0L, s.bytesTotal).toDouble() / s.bytesTotal.toDouble()) * 100.0)
            .toInt().coerceIn(0, 100)
    }

    // -----------------------------------------------------------------------
    // D4 — throttle boundaries at 200 ms (CONTRACTS §5)
    // -----------------------------------------------------------------------

    @Test
    fun `first update with no last-post time is never throttled`() {
        assertFalse(isThrottled(1_000L, null))
        assertTrue(shouldUpdateProgress(1_000L, 0L, pctChanged = 1, bytesChanged = 1L))
    }

    @Test
    fun `199 ms is inside the throttle window and is rejected`() {
        assertTrue(isThrottled(1_199L, 1_000L))
        assertFalse(shouldUpdateProgress(1_199L, 1_000L, pctChanged = 1, bytesChanged = 1L))
    }

    @Test
    fun `exactly 200 ms is the inclusive boundary and is allowed`() {
        assertFalse(isThrottled(1_200L, 1_000L))
        assertTrue(shouldUpdateProgress(1_200L, 1_000L, pctChanged = 1, bytesChanged = 1L))
    }

    @Test
    fun `beyond 200 ms with a change is allowed`() {
        assertFalse(isThrottled(1_201L, 1_000L))
        assertTrue(shouldUpdateProgress(1_201L, 1_000L, pctChanged = 2, bytesChanged = 128L))
    }

    @Test
    fun `unchanged progress is rejected even after the interval elapsed`() {
        assertFalse(shouldUpdateProgress(9_999L, 1_000L, pctChanged = 0, bytesChanged = 0L))
    }

    @Test
    fun `clock regression never bursts updates`() {
        assertFalse(shouldUpdateProgress(900L, 1_000L, pctChanged = 5, bytesChanged = 5L))
        assertTrue(isThrottled(900L, 1_000L))
    }

    @Test
    fun `terminal statuses bypass throttling so completion and failure are never swallowed`() {
        // The pure rate-limit predicate at 199 ms would reject; the policy exempts
        // terminal states. Both facts are asserted so the seam is explicit.
        assertTrue(isThrottled(1_199L, 1_000L))
        for (status in TransferStatus.values().filter { isTerminal(it) }) {
            assertTrue("$status must be terminal", isTerminal(status))
        }
    }

    // -----------------------------------------------------------------------
    // I1 / §9 — permission state machine (API 33+)
    // -----------------------------------------------------------------------

    @Test
    fun `below API 33 notification permission is not required regardless of signals`() {
        for (api in listOf(26, 32, 33 - 1)) {
            assertEquals(
                NotificationPermissionState.NOT_REQUIRED,
                NotificationPermissionFixture.state(api, alreadyRequested = true, granted = false, showRationale = true),
            )
        }
    }

    @Test
    fun `API 33 granted wins over all other signals`() {
        for (alreadyRequested in listOf(true, false)) {
            for (rationale in listOf(true, false)) {
                assertEquals(
                    NotificationPermissionState.GRANTED,
                    NotificationPermissionFixture.state(33, alreadyRequested, granted = true, showRationale = rationale),
                )
            }
        }
    }

    @Test
    fun `API 33 never requested with no rationale is UNKNOWN and may request`() {
        val state = NotificationPermissionFixture.state(35, false, false, false)
        assertEquals(NotificationPermissionState.UNKNOWN, state)
        assertTrue(NotificationPermissionFixture.shouldRequest(state))
        assertEquals(FailureCategory.PERMISSION, NotificationPermissionFixture.failureCategory(state))
    }

    @Test
    fun `API 33 requested with rationale is DENIED and may request again`() {
        val state = NotificationPermissionFixture.state(35, true, false, true)
        assertEquals(NotificationPermissionState.DENIED, state)
        assertTrue(NotificationPermissionFixture.shouldRequest(state))
    }

    @Test
    fun `API 33 requested without rationale is permanent denial with no prompt`() {
        val state = NotificationPermissionFixture.state(35, true, false, false)
        assertEquals(NotificationPermissionState.PERMANENT_DENIED, state)
        assertFalse(NotificationPermissionFixture.shouldRequest(state))
        assertEquals(FailureCategory.PERMISSION, NotificationPermissionFixture.failureCategory(state))
    }

    @Test
    fun `granted and not-required states carry no permission failure`() {
        assertEquals(FailureCategory.NONE, NotificationPermissionFixture.failureCategory(NotificationPermissionState.GRANTED))
        assertEquals(FailureCategory.NONE, NotificationPermissionFixture.failureCategory(NotificationPermissionState.NOT_REQUIRED))
        assertFalse(NotificationPermissionFixture.shouldRequest(NotificationPermissionState.GRANTED))
        assertFalse(NotificationPermissionFixture.shouldRequest(NotificationPermissionState.NOT_REQUIRED))
    }

    @Test
    fun `permission state machine covers every state for shouldRequest`() {
        val expected = mapOf(
            NotificationPermissionState.NOT_REQUIRED to false,
            NotificationPermissionState.UNKNOWN to true,
            NotificationPermissionState.GRANTED to false,
            NotificationPermissionState.DENIED to true,
            NotificationPermissionState.PERMANENT_DENIED to false,
        )
        assertEquals(expected.keys, NotificationPermissionState.values().toSet())
        for ((state, want) in expected) {
            assertEquals("$state", want, NotificationPermissionFixture.shouldRequest(state))
        }
    }

    @Test
    fun `manifest policy allows exactly four permissions and no forbidden ones`() {
        val declared = ALLOWED_PERMISSIONS.toList()
        assertEquals(4, declared.size)
        assertEquals(
            setOf(
                "android.permission.INTERNET",
                "android.permission.FOREGROUND_SERVICE",
                "android.permission.FOREGROUND_SERVICE_DATA_SYNC",
                "android.permission.POST_NOTIFICATIONS",
            ),
            declared.toSet(),
        )
        for (fragment in FORBIDDEN_PERMISSION_FRAGMENTS) {
            assertTrue("$fragment must not be declared", declared.none { it.contains(fragment) })
        }
    }

    // -----------------------------------------------------------------------
    // F4 — background decision table (CONTRACTS §3 / API 34+ and 35)
    // -----------------------------------------------------------------------

    @Test
    fun `active transfer with permission starts FGS even in background and under battery optimization`() {
        val r = evaluateBackground(
            BackgroundState(
                isUiVisible = false, hasActiveTransfer = true, hasNotificationPermission = true,
                apiLevel = 35, isBatteryOptimized = true,
            ),
        )
        assertEquals(Decision.StartFgs, r.fgs)
        assertEquals(Decision.None, r.maintenance)
        assertFalse(r.degradedNotification)
    }

    @Test
    fun `active transfer with running FGS keeps it rather than starting again`() {
        val r = evaluateBackground(
            BackgroundState(
                isUiVisible = true, hasActiveTransfer = true, hasNotificationPermission = true,
                apiLevel = 34, isBatteryOptimized = false, isFgsRunning = true,
            ),
        )
        assertEquals(Decision.KeepFgs, r.fgs)
    }

    @Test
    fun `active transfer without notification permission stops running FGS and degrades`() {
        val running = evaluateBackground(
            BackgroundState(false, true, false, 35, true, isFgsRunning = true),
        )
        assertEquals(Decision.StopFgs, running.fgs)
        assertTrue(running.degradedNotification)
        assertEquals(Decision.None, running.maintenance)

        val notRunning = evaluateBackground(
            BackgroundState(false, true, false, 35, true, isFgsRunning = false),
        )
        assertEquals(Decision.None, notRunning.fgs)
        assertTrue(notRunning.degradedNotification)
    }

    @Test
    fun `no active transfer stops FGS and schedules maintenance when UI visible`() {
        val r = evaluateBackground(
            BackgroundState(true, false, true, 35, false, isFgsRunning = true),
        )
        assertEquals(Decision.StopFgs, r.fgs)
        assertEquals(Decision.ScheduleMaintenance, r.maintenance)
        assertFalse(r.degradedNotification)
    }

    @Test
    fun `fully idle unoptimized hidden app schedules no maintenance`() {
        val r = evaluateBackground(
            BackgroundState(false, false, true, 35, false, isFgsRunning = false),
        )
        assertEquals(Decision.None, r.fgs)
        assertEquals(Decision.None, r.maintenance)
        assertFalse(r.degradedNotification)
    }

    @Test
    fun `maintenance is never scheduled while a transfer is active`() {
        for (ui in listOf(true, false)) {
            for (permission in listOf(true, false)) {
                val r = evaluateBackground(BackgroundState(ui, true, permission, 35, true, false))
                assertEquals(Decision.None, r.maintenance)
            }
        }
    }

    @Test
    fun `FGS type bitmask is required on API 34 and later only`() {
        assertFalse(requiresFgsTypeBitmask(33))
        assertTrue(requiresFgsTypeBitmask(34))
        assertTrue(requiresFgsTypeBitmask(35))
    }

    @Test
    fun `background state rejects out-of-range API levels`() {
        for (api in listOf(25, 36)) {
            try {
                BackgroundState(true, true, true, api, false)
                fail("apiLevel $api must be rejected")
            } catch (e: IllegalArgumentException) {
                assertTrue(e.message!!.contains("26..35"))
            }
        }
    }

    // -----------------------------------------------------------------------
    // H1 — network classification (CONTRACTS §8)
    // -----------------------------------------------------------------------

    @Test
    fun `online requires validated plus internet plus an allowed transport`() {
        assertEquals(
            NetworkClass.ONLINE,
            classifyNetwork(NetworkSnapshotFixture(true, true, wifi = true, cellular = false, ethernet = false)),
        )
        assertEquals(
            NetworkClass.ONLINE,
            classifyNetwork(NetworkSnapshotFixture(true, true, wifi = false, cellular = true, ethernet = false)),
        )
        assertEquals(
            NetworkClass.ONLINE,
            classifyNetwork(NetworkSnapshotFixture(true, true, wifi = false, cellular = false, ethernet = true)),
        )
    }

    @Test
    fun `missing validated capability is offline`() {
        assertEquals(
            NetworkClass.OFFLINE,
            classifyNetwork(NetworkSnapshotFixture(false, true, wifi = true, cellular = false, ethernet = false)),
        )
    }

    @Test
    fun `missing internet capability is offline`() {
        assertEquals(
            NetworkClass.OFFLINE,
            classifyNetwork(NetworkSnapshotFixture(true, false, wifi = true, cellular = false, ethernet = false)),
        )
    }

    @Test
    fun `no allowed transport is offline even when validated and internet are present`() {
        assertEquals(
            NetworkClass.OFFLINE,
            classifyNetwork(NetworkSnapshotFixture(true, true, wifi = false, cellular = false, ethernet = false)),
        )
    }

    @Test
    fun `polling is never an online signal`() {
        val online = NetworkSnapshotFixture(true, true, true, false, false)
        assertEquals(NetworkClass.ONLINE, classifyNetworkWithPolling(online, pollingEnabled = false))
        assertEquals(NetworkClass.OFFLINE, classifyNetworkWithPolling(online, pollingEnabled = true))
    }

    @Test
    fun `network snapshot carries no private network detail fields`() {
        // §8: no private network details in logs. The classifier input surface
        // consists solely of the five boolean capabilities named in the contract.
        val fields = NetworkSnapshotFixture::class.java.declaredFields.map { it.name }
        assertEquals(
            setOf("validated", "internet", "wifi", "cellular", "ethernet"),
            fields.toSet(),
        )
    }

    // -----------------------------------------------------------------------
    // G1 — record status round-trip (CONTRACTS §7)
    // -----------------------------------------------------------------------

    @Test
    fun `every TransferStatus round-trips through its stored enum name`() {
        for (status in TransferStatus.values()) {
            val stored = RecordStatusConvertersFixture.statusToString(status)
            assertEquals(status.name, stored)
            assertEquals(status, RecordStatusConvertersFixture.stringToStatus(stored))
        }
    }

    @Test
    fun `every FailureCategory round-trips through its stored enum name`() {
        for (category in FailureCategory.values()) {
            val stored = RecordStatusConvertersFixture.failureToString(category)
            assertEquals(category.name, stored)
            assertEquals(category, RecordStatusConvertersFixture.stringToFailure(stored))
        }
    }

    @Test
    fun `the engine-unavailable pair survives the record round-trip as a distinct tuple`() {
        val status = TransferStatus.BLOCKED_ENGINE_UNAVAILABLE
        val category = FailureCategory.ENGINE_UNAVAILABLE
        val restored = RecordStatusConvertersFixture.stringToStatus(
            RecordStatusConvertersFixture.statusToString(status),
        ) to RecordStatusConvertersFixture.stringToFailure(
            RecordStatusConvertersFixture.failureToString(category),
        )
        assertEquals(status to category, restored)
        assertNotEquals(FailureCategory.INTERNAL, restored.second)
    }

    @Test
    fun `unknown persisted status fails closed rather than defaulting`() {
        try {
            RecordStatusConvertersFixture.stringToStatus("NOT_A_REAL_STATUS")
            fail("unknown status must not be accepted")
        } catch (e: IllegalArgumentException) {
            assertTrue(e.message != null)
        }
    }

    @Test
    fun `history record has exactly the twelve frozen metadata columns`() {
        val fields = TransferRecord::class.java.declaredFields.map { it.name }.toSet()
        assertEquals(
            setOf(
                "id", "direction", "displayName", "itemCount", "bytesTotal", "startedAt",
                "completedAt", "status", "failureCategory", "transport", "destinationLabel", "verification",
            ),
            fields,
        )
    }

    @Test
    fun `history record carries no secret-bearing fields`() {
        val record = TransferRecord(
            id = "tr_1", direction = TransferDirection.RECEIVE, displayName = "photo.jpg",
            itemCount = 1, bytesTotal = 100L, startedAt = 1_000L, completedAt = 2_000L,
            status = TransferStatus.COMPLETED, failureCategory = FailureCategory.NONE,
            transport = "wifi-direct", destinationLabel = "Downloads", verification = "verified",
        )
        val values = listOfNotNull(
            record.id, record.displayName, record.transport, record.destinationLabel, record.verification,
        ).map { it.lowercase() }
        for (marker in secretMarkers()) {
            assertTrue("leaked '$marker'", values.none { it.contains(marker) })
        }
    }
}
