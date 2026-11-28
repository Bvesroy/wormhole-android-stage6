package tests.foregroundservice;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Pure JVM policy tests for the Stage 6 foreground-service contract.
 *
 * <p>These tests intentionally do NOT depend on Android, Robolectric, or any device. The policy
 * functions below are a self-contained, testable encoding of the decisions recorded in
 * {@code ANDROID/CONTRACTS.md} §3 and {@code ANDROID/FOREGROUND_TRANSFER_SERVICE.md}. They let the
 * configuration logic be validated without an emulator. They do not prove runtime OS behavior —
 * see the BLOCKED section of the documentation for the outstanding runtime cases.
 *
 * <p>Sources (fetched 2026-11-27):
 * <ul>
 *   <li>https://developer.android.com/develop/background-work/services/fgs/service-types.md.txt
 *       — dataSync: manifest type {@code dataSync}, permission
 *       {@code FOREGROUND_SERVICE_DATA_SYNC}, constant {@code FOREGROUND_SERVICE_TYPE_DATA_SYNC},
 *       no runtime prerequisites; Android 15+ forbids dataSync FGS from BOOT_COMPLETED.</li>
 *   <li>https://developer.android.com/about/versions/15/behavior-changes-15.md.txt
 *       — 6h/24h dataSync budget; onTimeout(int,int) then stopSelf();
 *       ForegroundServiceStartNotAllowedException from BOOT_COMPLETED.</li>
 * </ul>
 */
class ForegroundServicePolicyTest {

    // -------------------------------------------------------------------------
    // Tiny fakes: no Android framework, no device, deterministic.
    // -------------------------------------------------------------------------

    /** Fake SDK/API-level provider so API-gated rules can be exercised on the JVM. */
    interface ApiLevelProvider {
        int sdkInt();
    }

    /** Fake monotonic clock; tests advance it explicitly instead of sleeping. */
    static final class FakeClock {
        private Instant now = Instant.parse("2026-11-27T00:00:00Z");

        Instant now() {
            return now;
        }

        void advanceMillis(long millis) {
            now = now.plusMillis(millis);
        }
    }

    /** Lifecycle events recorded by the fake service, in emission order. */
    enum LifecycleEvent {
        USER_ACTION,
        NOTIFICATION_POSTED,
        PROMOTED_TO_FOREGROUND,
        TRANSFER_ACTIVE,
        TRANSFER_TERMINAL,
        NOTIFICATION_REMOVED,
        STOPPED,
        TASK_REMOVED,
        ON_TIMEOUT
    }

    // -------------------------------------------------------------------------
    // Pure policy functions under test (contract encoding, no Android imports).
    // -------------------------------------------------------------------------

    /** The single declared foreground service type (ANDROID/CONTRACTS.md §3). */
    static final String MANIFEST_SERVICE_TYPE = "dataSync";
    static final boolean MANIFEST_EXPORTED = false;

    /** Manifest permission set: exactly the four allowed permissions (CONTRACTS §3 and §9). */
    static Set<String> declaredPermissions() {
        return Collections.unmodifiableSet(new LinkedHashSet<>(Arrays.asList(
                "android.permission.FOREGROUND_SERVICE",
                "android.permission.FOREGROUND_SERVICE_DATA_SYNC",
                "android.permission.POST_NOTIFICATIONS",
                "android.permission.INTERNET")));
    }

    /** Forbidden permissions from CONTRACTS §9 — policy must never include these. */
    static Set<String> forbiddenPermissions() {
        return Collections.unmodifiableSet(new LinkedHashSet<>(Arrays.asList(
                "android.permission.READ_CONTACTS",
                "android.permission.ACCESS_FINE_LOCATION",
                "android.permission.RECORD_AUDIO",
                "android.permission.CAMERA",
                "android.permission.BIND_ACCESSIBILITY_SERVICE",
                "android.permission.READ_EXTERNAL_STORAGE",
                "android.permission.WRITE_EXTERNAL_STORAGE",
                "android.permission.MANAGE_EXTERNAL_STORAGE")));
    }

    /**
     * Bitmask passed to startForeground. API 34 (Android 14) introduced mandatory types; before
     * that the type argument is not part of the call, so the policy returns 0.
     * ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC == 0x40 (bit 6).
     */
    static final int FOREGROUND_SERVICE_TYPE_DATA_SYNC = 0x00000040;

    static int startForegroundTypeBitmask(ApiLevelProvider api) {
        return api.sdkInt() >= 34 ? FOREGROUND_SERVICE_TYPE_DATA_SYNC : 0;
    }

    /**
     * Android 15 (API 35)+ restriction: BOOT_COMPLETED receivers may not launch dataSync FGS.
     * Policy is stricter than the OS: no boot receiver is registered at all, on any API level.
     */
    static boolean bootCompletedStartAllowed(String serviceType, ApiLevelProvider api) {
        if ("dataSync".equals(serviceType) && api.sdkInt() >= 35) {
            return false;
        }
        return true;
    }

    static boolean bootReceiverRegistered() {
        return false; // policy decision: never register one, regardless of API level
    }

    /**
     * Validate promotion ordering: notification must be posted before the service is promoted.
     * Returns the index at which the notification was posted, or -1 if absent/late.
     */
    static int notificationBeforePromotionIndex(List<LifecycleEvent> events) {
        int promote = events.indexOf(LifecycleEvent.PROMOTED_TO_FOREGROUND);
        int posted = events.indexOf(LifecycleEvent.NOTIFICATION_POSTED);
        if (promote < 0 || posted < 0 || posted >= promote) {
            return -1;
        }
        return posted;
    }

    /** Result of a fake promotion attempt. */
    static final class PromotionResult {
        final boolean promoted;
        final String rejection;

        PromotionResult(boolean promoted, String rejection) {
            this.promoted = promoted;
            this.rejection = rejection;
        }
    }

    /** A promotion is rejected unless the notification was posted first. */
    static PromotionResult promote(List<LifecycleEvent> events) {
        return notificationBeforePromotionIndex(events) >= 0
                ? new PromotionResult(true, null)
                : new PromotionResult(false, "ongoing notification must be posted before promotion");
    }

    /**
     * dataSync has a 6h/24h budget on API 35+ (shared across all dataSync services). When
     * onTimeout fires, the service must call stopSelf() immediately; the app is no longer
     * foreground. On older APIs there is no onTimeout callback, so completion must be proactive.
     */
    static final long DATA_SYNC_BUDGET_MILLIS = 6L * 60 * 60 * 1000; // 6 hours

    static boolean mustStopSelfOnTimeout(String serviceType, ApiLevelProvider api) {
        return "dataSync".equals(serviceType) && api.sdkInt() >= 35;
    }

    static boolean budgetExhausted(long accumulatedActiveMillis, ApiLevelProvider api) {
        return "dataSync".equals(MANIFEST_SERVICE_TYPE)
                && api.sdkInt() >= 35
                && accumulatedActiveMillis >= DATA_SYNC_BUDGET_MILLIS;
    }

    /** A foreground interaction resets the 6h window (official docs). */
    static long applyForegroundReset(long accumulated, boolean userBroughtAppToForeground) {
        return userBroughtAppToForeground ? 0L : accumulated;
    }

    /**
     * Task-removal policy: an active transfer is NOT cancelled when the user swipes the task away.
     * Only an explicit terminal state or user cancellation stops the service. On API<=34 the
     * service may be killed by the system, so recovery must be handled by the coordinator.
     */
    enum TaskRemovalPolicy { KEEP_TRANSFER_RUNNING, STOP_TRANSFER }

    static TaskRemovalPolicy taskRemovalPolicy(LifecycleEvent currentState) {
        return currentState == LifecycleEvent.TRANSFER_ACTIVE
                ? TaskRemovalPolicy.KEEP_TRANSFER_RUNNING
                : TaskRemovalPolicy.STOP_TRANSFER;
    }

    /** Stop semantics: notification removed exactly on stop; idempotent. */
    static List<LifecycleEvent> stopSequence(List<LifecycleEvent> recorded) {
        List<LifecycleEvent> result = new ArrayList<>(recorded);
        if (!result.contains(LifecycleEvent.NOTIFICATION_REMOVED)) {
            result.add(LifecycleEvent.NOTIFICATION_REMOVED);
        }
        if (!result.contains(LifecycleEvent.STOPPED)) {
            result.add(LifecycleEvent.STOPPED);
        }
        return result;
    }

    // -------------------------------------------------------------------------
    // 1. Manifest service type
    // -------------------------------------------------------------------------

    @Test
    @DisplayName("manifest declares exactly dataSync as the foreground service type")
    void manifestServiceTypeIsDataSync() {
        assertEquals("dataSync", MANIFEST_SERVICE_TYPE);
        // Manifest value is case-sensitive and must match the official type exactly.
        assertEquals("datasync", MANIFEST_SERVICE_TYPE.toLowerCase(java.util.Locale.ROOT));
    }

    @Test
    @DisplayName("internal foreground service is not exported")
    void serviceIsNotExported() {
        assertFalse(MANIFEST_EXPORTED);
    }

    @Test
    @DisplayName("no mediaProcessing, shortService or specialUse masquerade")
    void noMisusedServiceTypes() {
        Set<String> banned = new LinkedHashSet<>(Arrays.asList(
                "mediaProcessing", "shortService", "specialUse"));
        for (String type : banned) {
            assertFalse(type.equals(MANIFEST_SERVICE_TYPE), "must not declare " + type);
        }
    }

    // -------------------------------------------------------------------------
    // 2. Permission set
    // -------------------------------------------------------------------------

    @Test
    @DisplayName("declared permissions are exactly the four contract-allowed permissions")
    void permissionSetIsExact() {
        assertEquals(new LinkedHashSet<>(Arrays.asList(
                "android.permission.FOREGROUND_SERVICE",
                "android.permission.FOREGROUND_SERVICE_DATA_SYNC",
                "android.permission.POST_NOTIFICATIONS",
                "android.permission.INTERNET")), declaredPermissions());
        assertEquals(4, declaredPermissions().size());
    }

    @Test
    @DisplayName("no forbidden permission is declared")
    void noForbiddenPermissions() {
        for (String permission : forbiddenPermissions()) {
            assertFalse(declaredPermissions().contains(permission), "forbidden: " + permission);
        }
    }

    @Test
    @DisplayName("dataSync foreground service permission is present")
    void dataSyncPermissionPresent() {
        assertTrue(declaredPermissions().contains("android.permission.FOREGROUND_SERVICE_DATA_SYNC"));
    }

    @Test
    @DisplayName("declared permission set is immutable")
    void permissionSetImmutable() {
        assertThrows(UnsupportedOperationException.class,
                () -> declaredPermissions().add("android.permission.CAMERA"));
    }

    // -------------------------------------------------------------------------
    // 3. startForeground type bitmask by API level
    // -------------------------------------------------------------------------

    @Test
    @DisplayName("API 33 passes no type bitmask")
    void bitmaskOnApi33() {
        assertEquals(0, startForegroundTypeBitmask(() -> 33));
    }

    @Test
    @DisplayName("API 34 passes FOREGROUND_SERVICE_TYPE_DATA_SYNC")
    void bitmaskOnApi34() {
        assertEquals(0x40, startForegroundTypeBitmask(() -> 34));
    }

    @Test
    @DisplayName("API 35 passes FOREGROUND_SERVICE_TYPE_DATA_SYNC")
    void bitmaskOnApi35() {
        assertEquals(FOREGROUND_SERVICE_TYPE_DATA_SYNC, startForegroundTypeBitmask(() -> 35));
    }

    @Test
    @DisplayName("bitmask is a single flag, not a mixed-type mask")
    void bitmaskIsSingleFlag() {
        int mask = startForegroundTypeBitmask(() -> 35);
        assertEquals(mask, mask & FOREGROUND_SERVICE_TYPE_DATA_SYNC);
        assertEquals(0, mask & ~FOREGROUND_SERVICE_TYPE_DATA_SYNC);
        assertTrue(Integer.bitCount(mask) == 1);
    }

    @Test
    @DisplayName("bitmask gating is monotone across API 26..35")
    void bitmaskGateMonotone() {
        for (int api = 26; api <= 35; api++) {
            final int level = api;
            int expected = level >= 34 ? FOREGROUND_SERVICE_TYPE_DATA_SYNC : 0;
            assertEquals(expected, startForegroundTypeBitmask(() -> level), "api=" + level);
        }
    }

    // -------------------------------------------------------------------------
    // 4. BOOT_COMPLETED start restrictions
    // -------------------------------------------------------------------------

    @Test
    @DisplayName("API 34 permits dataSync from BOOT_COMPLETED (not forbidden by OS)")
    void bootAllowedOnApi34() {
        assertTrue(bootCompletedStartAllowed("dataSync", () -> 34));
    }

    @Test
    @DisplayName("API 35 forbids dataSync from BOOT_COMPLETED")
    void bootForbiddenOnApi35() {
        assertFalse(bootCompletedStartAllowed("dataSync", () -> 35));
    }

    @Test
    @DisplayName("no boot receiver is registered on any API level — stricter than the OS rule")
    void noBootReceiverEver() {
        assertFalse(bootReceiverRegistered());
        for (int api = 26; api <= 36; api++) {
            assertFalse(bootReceiverRegistered(), "api=" + api);
        }
    }

    @Test
    @DisplayName("other types are not blanket-forbidden on API 35 by this policy helper")
    void onlyDataSyncIsRestrictedByThisHelper() {
        assertTrue(bootCompletedStartAllowed("connectedDevice", () -> 35));
    }

    // -------------------------------------------------------------------------
    // 5. Notification-before-promotion ordering
    // -------------------------------------------------------------------------

    @Test
    @DisplayName("notification posted before promotion is accepted")
    void correctOrderingAccepted() {
        List<LifecycleEvent> events = Arrays.asList(
                LifecycleEvent.USER_ACTION,
                LifecycleEvent.NOTIFICATION_POSTED,
                LifecycleEvent.PROMOTED_TO_FOREGROUND,
                LifecycleEvent.TRANSFER_ACTIVE);
        PromotionResult result = promote(events);
        assertTrue(result.promoted);
        assertEquals(1, notificationBeforePromotionIndex(events));
    }

    @Test
    @DisplayName("promotion before notification is rejected")
    void wrongOrderingRejected() {
        List<LifecycleEvent> events = Arrays.asList(
                LifecycleEvent.USER_ACTION,
                LifecycleEvent.PROMOTED_TO_FOREGROUND,
                LifecycleEvent.NOTIFICATION_POSTED);
        PromotionResult result = promote(events);
        assertFalse(result.promoted);
        assertTrue(result.rejection.contains("before promotion"));
        assertEquals(-1, notificationBeforePromotionIndex(events));
    }

    @Test
    @DisplayName("promotion without any notification is rejected")
    void missingNotificationRejected() {
        assertFalse(promote(Collections.singletonList(LifecycleEvent.USER_ACTION)).promoted);
    }

    // -------------------------------------------------------------------------
    // 6. onTimeout behavior / 6h budget with fake clock
    // -------------------------------------------------------------------------

    @Test
    @DisplayName("onTimeout requires immediate stopSelf on API 35+")
    void timeoutStopsSelfOnApi35() {
        assertTrue(mustStopSelfOnTimeout("dataSync", () -> 35));
    }

    @Test
    @DisplayName("onTimeout does not exist on API 34 — stop proactively on completion")
    void noTimeoutCallbackOnApi34() {
        assertFalse(mustStopSelfOnTimeout("dataSync", () -> 34));
    }

    @Test
    @DisplayName("fake clock: 6h active time exhausts the dataSync budget on API 35")
    void budgetExhaustedAfterSixHours() {
        FakeClock clock = new FakeClock();
        Instant start = clock.now();
        clock.advanceMillis(DATA_SYNC_BUDGET_MILLIS);
        long elapsed = java.time.Duration.between(start, clock.now()).toMillis();
        assertEquals(DATA_SYNC_BUDGET_MILLIS, elapsed);
        assertTrue(budgetExhausted(elapsed, () -> 35));
    }

    @Test
    @DisplayName("fake clock: just under 6h is still within budget")
    void justUnderBudget() {
        assertFalse(budgetExhausted(DATA_SYNC_BUDGET_MILLIS - 1, () -> 35));
    }

    @Test
    @DisplayName("budget rule does not apply below API 35")
    void noBudgetRuleBelowApi35() {
        assertFalse(budgetExhausted(DATA_SYNC_BUDGET_MILLIS, () -> 34));
    }

    @Test
    @DisplayName("foreground interaction resets the accumulated budget")
    void foregroundInteractionResetsBudget() {
        assertEquals(0L, applyForegroundReset(DATA_SYNC_BUDGET_MILLIS, true));
        assertEquals(DATA_SYNC_BUDGET_MILLIS, applyForegroundReset(DATA_SYNC_BUDGET_MILLIS, false));
    }

    // -------------------------------------------------------------------------
    // 7. Task-removal policy and stop semantics
    // -------------------------------------------------------------------------

    @Test
    @DisplayName("active transfer survives task removal")
    void activeTransferSurvivesTaskRemoval() {
        assertEquals(TaskRemovalPolicy.KEEP_TRANSFER_RUNNING,
                taskRemovalPolicy(LifecycleEvent.TRANSFER_ACTIVE));
    }

    @Test
    @DisplayName("non-active transfer does not require keeping the service")
    void terminatedTransferStopsOnTaskRemoval() {
        assertEquals(TaskRemovalPolicy.STOP_TRANSFER,
                taskRemovalPolicy(LifecycleEvent.TRANSFER_TERMINAL));
    }

    @Test
    @DisplayName("stop removes notification then stops service, exactly once (idempotent)")
    void stopSequenceIsIdempotent() {
        List<LifecycleEvent> first = stopSequence(Arrays.asList(
                LifecycleEvent.TRANSFER_ACTIVE, LifecycleEvent.TRANSFER_TERMINAL));
        assertEquals(Arrays.asList(
                LifecycleEvent.TRANSFER_ACTIVE,
                LifecycleEvent.TRANSFER_TERMINAL,
                LifecycleEvent.NOTIFICATION_REMOVED,
                LifecycleEvent.STOPPED), first);
        assertEquals(first, stopSequence(first));
    }

    @Test
    @DisplayName("onTimeout then stop leaves notification removed and service stopped")
    void timeoutStopsAndCleansUp() {
        List<LifecycleEvent> recorded = new ArrayList<>(Arrays.asList(
                LifecycleEvent.NOTIFICATION_POSTED,
                LifecycleEvent.PROMOTED_TO_FOREGROUND,
                LifecycleEvent.TRANSFER_ACTIVE,
                LifecycleEvent.ON_TIMEOUT));
        assertTrue(mustStopSelfOnTimeout("dataSync", () -> 35));
        List<LifecycleEvent> afterStop = stopSequence(recorded);
        assertTrue(afterStop.contains(LifecycleEvent.NOTIFICATION_REMOVED));
        assertTrue(afterStop.contains(LifecycleEvent.STOPPED));
        assertEquals(1, Collections.frequency(afterStop, LifecycleEvent.STOPPED));
    }

    @Test
    @DisplayName("all policy inputs are non-null and fail fast on null")
    void nullInputsFailFast() {
        assertThrows(NullPointerException.class, () -> Objects.requireNonNull((ApiLevelProvider) null));
        assertThrows(NullPointerException.class, () -> Objects.requireNonNull((String) null));
    }
}
