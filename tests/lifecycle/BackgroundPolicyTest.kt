package tests.lifecycle

import io.wormhole.android.application.lifecycle.BackgroundState
import io.wormhole.android.application.lifecycle.Decision
import io.wormhole.android.application.lifecycle.PolicyResult
import io.wormhole.android.application.lifecycle.evaluate
import io.wormhole.android.application.lifecycle.fgsTypeLabel
import io.wormhole.android.application.lifecycle.requiresFgsTypeBitmask
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

/**
 * Pure JVM tests for Team F4's background decision table
 * (`app/src/main/kotlin/application/lifecycle/BackgroundPolicy.kt` lines 62–206,
 * `ANDROID/PROCESS_DEATH_AND_RECOVERY.md`, `ANDROID/CONTRACTS.md` §3/§5/§9).
 *
 * The production file is imported directly — it contains no Android imports and every
 * branch is a function of six plain values. No emulator, no device, no runtime claim:
 * these tests verify decision logic only (`AUDIT/STAGE6_EXECUTION_LEDGER.md` §0 lines 18, 24).
 *
 * INTEGRATION NOTE: `tests/**` is outside the app module's default `src/test/kotlin`
 * source set and JUnit 5 must be wired into the test classpath (same convention as
 * `tests/storage/**` and `tests/foreground-service/**`). No wiring is assumed here.
 */
class BackgroundPolicyTest {

    private fun state(
        ui: Boolean,
        transfer: Boolean,
        notif: Boolean,
        api: Int = 35,
        battery: Boolean = false,
        fgsRunning: Boolean = false,
    ) = BackgroundState(
        isUiVisible = ui,
        hasActiveTransfer = transfer,
        hasNotificationPermission = notif,
        apiLevel = api,
        isBatteryOptimized = battery,
        isFgsRunning = fgsRunning,
    )

    // ---------------------------------------------------------------------
    // Active transfer + notification granted (decision-table rows 1–4)
    // ---------------------------------------------------------------------

    @Test
    @DisplayName("row 1: API 34+, UI visible, FGS already running -> KeepFgs, no maintenance, no notice")
    fun activeApi34FgsRunningKeepsFgs() {
        assertEquals(
            PolicyResult(Decision.KeepFgs, Decision.None, degradedNotification = false),
            evaluate(state(ui = true, transfer = true, notif = true, api = 34, fgsRunning = true)),
        )
    }

    @Test
    @DisplayName("row 2: API 34+, UI visible, FGS not running -> StartFgs")
    fun activeApi34StartsFgs() {
        assertEquals(
            PolicyResult(Decision.StartFgs, Decision.None, degradedNotification = false),
            evaluate(state(ui = true, transfer = true, notif = true, api = 34)),
        )
    }

    @Test
    @DisplayName("row 3: API 26-33 with FGS running -> KeepFgs (type bitmask is legacy)")
    fun activeLegacyApiKeepsFgs() {
        assertEquals(
            PolicyResult(Decision.KeepFgs, Decision.None, degradedNotification = false),
            evaluate(state(ui = true, transfer = true, notif = true, api = 26, fgsRunning = true)),
        )
    }

    @Test
    @DisplayName("row 4: API 26-33 without FGS -> StartFgs")
    fun activeLegacyApiStartsFgs() {
        assertEquals(
            PolicyResult(Decision.StartFgs, Decision.None, degradedNotification = false),
            evaluate(state(ui = true, transfer = true, notif = true, api = 33)),
        )
    }

    @Test
    @DisplayName("UI visibility does not gate an active dataSync transfer; battery optimization does not cancel it")
    fun activeTransferIgnoresUiAndBatteryOptimization() {
        for (ui in listOf(true, false)) {
            for (battery in listOf(true, false)) {
                for (api in 26..35) {
                    val result = evaluate(
                        state(ui = ui, transfer = true, notif = true, api = api, battery = battery),
                    )
                    assertEquals(Decision.StartFgs, result.fgs, "ui=$ui battery=$battery api=$api")
                    assertEquals(Decision.None, result.maintenance)
                    assertFalse(result.degradedNotification)
                }
            }
        }
    }

    // ---------------------------------------------------------------------
    // Active transfer + notification revoked (rows 5–6)
    // ---------------------------------------------------------------------

    @Test
    @DisplayName("row 5: active transfer, notification revoked, FGS running -> StopFgs + degraded notice")
    fun revokedNotificationStopsRunningFgs() {
        assertEquals(
            PolicyResult(Decision.StopFgs, Decision.None, degradedNotification = true),
            evaluate(state(ui = false, transfer = true, notif = false, fgsRunning = true)),
        )
    }

    @Test
    @DisplayName("row 6: active transfer, notification revoked, no FGS -> None + degraded notice")
    fun revokedNotificationDoesNotStartFgs() {
        val result = evaluate(state(ui = true, transfer = true, notif = false))
        assertEquals(Decision.None, result.fgs)
        assertEquals(Decision.None, result.maintenance)
        assertTrue(result.degradedNotification)
    }

    @Test
    @DisplayName("revoked-notification rule holds on every API level 26..35 and ignores battery/UI")
    fun revokedNotificationRuleIsApiIndependent() {
        for (api in 26..35) {
            for (ui in listOf(true, false)) {
                for (battery in listOf(true, false)) {
                    val result = evaluate(
                        state(ui = ui, transfer = true, notif = false, api = api, battery = battery),
                    )
                    assertTrue(result.degradedNotification, "api=$api ui=$ui battery=$battery")
                    assertEquals(Decision.None, result.maintenance)
                    assertTrue(result.fgs == Decision.None || result.fgs == Decision.StopFgs)
                }
            }
        }
    }

    // ---------------------------------------------------------------------
    // No active transfer (rows 7–12)
    // ---------------------------------------------------------------------

    @Test
    @DisplayName("row 7: UI visible, no transfer, FGS running -> StopFgs + ScheduleMaintenance")
    fun idleUiVisibleStopsFgsAndSchedulesMaintenance() {
        assertEquals(
            PolicyResult(Decision.StopFgs, Decision.ScheduleMaintenance, degradedNotification = false),
            evaluate(state(ui = true, transfer = false, notif = true, fgsRunning = true)),
        )
    }

    @Test
    @DisplayName("row 8: UI visible, no transfer, no FGS -> None + ScheduleMaintenance")
    fun idleUiVisibleSchedulesMaintenance() {
        assertEquals(
            PolicyResult(Decision.None, Decision.ScheduleMaintenance, degradedNotification = false),
            evaluate(state(ui = true, transfer = false, notif = false)),
        )
    }

    @Test
    @DisplayName("row 9: UI hidden + battery optimized + FGS running -> StopFgs + ScheduleMaintenance")
    fun optimizedHiddenStopsFgsAndSchedulesMaintenance() {
        assertEquals(
            PolicyResult(Decision.StopFgs, Decision.ScheduleMaintenance, degradedNotification = false),
            evaluate(state(ui = false, transfer = false, notif = true, battery = true, fgsRunning = true)),
        )
    }

    @Test
    @DisplayName("row 10: UI hidden + battery optimized, no FGS -> None + ScheduleMaintenance")
    fun optimizedHiddenSchedulesMaintenance() {
        assertEquals(
            PolicyResult(Decision.None, Decision.ScheduleMaintenance, degradedNotification = false),
            evaluate(state(ui = false, transfer = false, notif = false, battery = true)),
        )
    }

    @Test
    @DisplayName("rows 11-12: fully idle (UI hidden, not optimized) -> no FGS action, no maintenance")
    fun fullyIdleDoesNothing() {
        assertEquals(
            PolicyResult(Decision.None, Decision.None, degradedNotification = false),
            evaluate(state(ui = false, transfer = false, notif = false, battery = false)),
        )
        assertEquals(
            PolicyResult(Decision.StopFgs, Decision.None, degradedNotification = false),
            evaluate(state(ui = false, transfer = false, notif = true, battery = false, fgsRunning = true)),
        )
    }

    @Test
    @DisplayName("maintenance is never scheduled while a transfer is active (WorkManager never owns transport)")
    fun maintenanceNeverOverlapsTransport() {
        for (ui in listOf(true, false)) {
            for (notif in listOf(true, false)) {
                for (battery in listOf(true, false)) {
                    for (fgs in listOf(true, false)) {
                        val result = evaluate(
                            state(ui = ui, transfer = true, notif = notif, battery = battery, fgsRunning = fgs),
                        )
                        assertEquals(Decision.None, result.maintenance)
                    }
                }
            }
        }
    }

    // ---------------------------------------------------------------------
    // FGS type bitmask / API gating and input validation
    // ---------------------------------------------------------------------

    @Test
    @DisplayName("FGS type bitmask is required on API 34+, legacy below, monotone across 26..35")
    fun bitmaskGating() {
        for (api in 26..35) {
            assertEquals(api >= 34, requiresFgsTypeBitmask(api), "api=$api")
            assertEquals(if (api >= 34) "dataSync" else "none (legacy)", fgsTypeLabel(api))
        }
    }

    @Test
    @DisplayName("BackgroundState rejects API levels outside minSdk 26..compileSdk 35")
    fun backgroundStateValidatesApiLevel() {
        assertThrows(IllegalArgumentException::class.java) { state(ui = true, transfer = false, notif = true, api = 25) }
        assertThrows(IllegalArgumentException::class.java) { state(ui = true, transfer = false, notif = true, api = 36) }
        assertEquals(26, state(ui = true, transfer = false, notif = true, api = 26).apiLevel)
        assertEquals(35, state(ui = true, transfer = false, notif = true, api = 35).apiLevel)
    }

    @Test
    @DisplayName("evaluate result is immutable data and decisions are distinct types")
    fun decisionsAreDistinct() {
        val decisions = setOf(Decision.StartFgs, Decision.KeepFgs, Decision.StopFgs, Decision.ScheduleMaintenance, Decision.None)
        assertEquals(5, decisions.size)
        assertEquals(decisions, decisions.toSet())
        val result = evaluate(state(ui = true, transfer = false, notif = true))
        assertEquals(result, result.copy())
    }
}
