# Process Death and Recovery — Stage 6 Implemented Behavior

Workspace: `/Users/bves/Developer/Projects/wormhole-android-stage6/`
Author: Stage 6 swarm, Team F / agent F5. Ownership: this file plus `tests/lifecycle/**` and `tests/process-death/**` only.
Sources: `ANDROID/CONTRACTS.md` (frozen interface lock, no agent may change it), `AUDIT/STAGE6_EXECUTION_LEDGER.md` §0, `.agents/skills/android-lifecycle-management/SKILL.md`, `.agents/skills/android-background-execution/SKILL.md`, official FGS docs cited in `ANDROID/ANDROID_ARCHITECTURE.md` ADR-001.

> **Evidence rule (CONTRACTS.md line 117; ledger §0 lines 18, 24):** no Android runtime claim is made here. `adb devices` was empty and no AVD exists. Every case below is labelled `IMPLEMENTED` (pure/Kotlin logic on disk), `PARTIAL` (seam or design present, wiring/runtime unverified), or `BLOCKED — no device` (OS behavior that cannot be measured in this environment). No device result is invented.

---

## 0. Ground truth: what actually survives process death

A socket, TLS/transit session, stream, wake lock, `Service` instance, `Activity`, and `ViewModel` all die with the Android process. There is no mechanism to reattach to them. Therefore this codebase **never claims a resume-in-place**: a transfer that was mid-flight is reclassified as `INTERRUPTED`, and the user must start a new transfer explicitly. This is implemented in `app/src/main/kotlin/application/lifecycle/ProcessDeathRecovery.kt` lines 5–44 (class kdoc) and lines 123–135 (`recoverStatus` + `isTerminal`), and restated in `ANDROID/ANDROID_ARCHITECTURE.md` §3.3 lines 79–87.

Stage 6 additionally has the stronger limitation recorded in `AUDIT/STAGE6_EXECUTION_LEDGER.md` lines 15–16 and 22: the Stage 4 transit engine and Stage 5 file-transfer engine are **not on disk**. `platform/foreground/TransferCoordinatorImpl.kt` lines 297–317 enforces the engine-availability rule — `begin(id)` returns `false`, publishes `TransferStatus.BLOCKED_ENGINE_UNAVAILABLE` + `FailureCategory.ENGINE_UNAVAILABLE`, emits a typed `EngineUnavailableException` error and `AppState.DEGRADED`, regardless of whether the service-start callback succeeded. No `ACTIVE`/`COMPLETED` state can be fabricated. Consequently no real bytes have ever been in flight in Stage 6; the recovery logic is correct by construction but is exercised against metadata, not against a live socket.

---

## 1. Runtime case status table

| # | Runtime case | Status | Implemented behavior / file reference |
|---|---|---|---|
| 1 | Reconstruct UI state from Room metadata at cold start | **PARTIAL** | `ProcessDeathRecovery.recover()` (`ProcessDeathRecovery.kt` lines 56–77) reads all persisted records through the `TransferRecordRepository` seam (lines 98–101) and reports counts. Room entity with the exact 12 frozen columns and three indexes exists at `data/database/TransferRecordEntity.kt` lines 33–90. The concrete DAO/repository implementing `readAll()`/`markInterrupted()` is **not wired** (Team G seam; `AUDIT/STAGE6_EXECUTION_LEDGER.md` line 66). Pure classification (`recoverStatus`) is IMPLEMENTED; the Room round trip is unverified without a device build. |
| 2 | `INTERRUPTED` classification of non-terminal records | **IMPLEMENTED (pure)** | `ProcessDeathRecovery.kt` lines 123–135: `recoverStatus(lastStatus, wasProcessAlive)` returns `lastStatus` unchanged when the process is alive or the status is terminal; otherwise returns `INTERRUPTED`. Terminal set is `COMPLETED`, `FAILED`, `CANCELLED`, `INTERRUPTED`, `BLOCKED_ENGINE_UNAVAILABLE` (lines 126–135). `recover()` uses `wasProcessAlive = false` (line 58). Matrix tests: `tests/process-death/ProcessDeathRecoveryTest.kt`. |
| 3 | Idempotent repeated recovery on every app start | **IMPLEMENTED (pure) / PARTIAL (persistence)** | Second pass sees now-`INTERRUPTED` rows, classifies zero as non-terminal, emits a report with `interruptedCount = 0` (`ProcessDeathRecovery.kt` lines 42–44, 56–77). `markInterrupted` is only called when the id list is non-empty (lines 61–63). Verified by pure JVM tests; the atomic Room write promised by the seam (line 96) remains a Team G implementation obligation. |
| 4 | Terminal records preserved (no completed→interrupted downgrade) | **IMPLEMENTED (pure)** | `ProcessDeathRecovery.kt` lines 126–135 and 58–63: only records whose `recoverStatus(...) == INTERRUPTED` are passed to `markInterrupted`; terminal rows are untouched, `untouchedTerminalCount = records.size - interruptedIds.size` (line 70). |
| 5 | Temporary file cleanup after interrupted transfers | **PARTIAL** | `ProcessDeathRecovery.kt` lines 37–40 and 74–76 calls `cleanupAbandonedTempFiles(interruptedIds.size)` exactly once per recovery pass — a callback, not filesystem access. The real owner exists: `platform/sharing/ShareTempStore.kt` lines 263–329 (`release`, `releaseForTransfer`, `cleanupAll`, `close`, all idempotent, all restricted to `cacheDir/share-tmp` per lines 142–157 and 396–410). Wiring the callback to `ShareTempStore.close()`/`cleanupAll()` is **not on disk**; no deletion is claimed. Never deletes user/SAF files (CONTRACTS §7). |
| 6 | Activity recreation / device configuration change | **PARTIAL** | Design: the coordinator's `StateFlow` lives in the app-scope container (`MainApplication.kt` lines 18–22; `ANDROID/ANDROID_ARCHITECTURE.md` §3.3 lines 79–87), so an Activity/Compose recreation only re-collects state; no transport state is stored in `savedInstanceState`. `TransferCoordinatorImpl.kt` lines 200–204 holds the `StateFlow` outside any Activity. The `MainActivity.kt` / lifecycle ownership file is owned by team F1–F2 and is **not on disk** at the time of writing; `repeatOnLifecycle` collection is therefore a declared seam, not a compiled behavior. |
| 7 | Foreground service recreation after process death | **PARTIAL** | `TransferServiceResources` (`platform/foreground/TransferServiceResources.kt` lines 63–92, 106–126, 172–177) gives each Service instance a `SupervisorJob` scope, refuses duplicate jobs per live id, and makes `close()` idempotent. `ForegroundServiceController` (`platform/foreground/ForegroundServiceController.kt` lines 73–120) is the only start path and rejects boot-originated starts (line 80). `BackgroundPolicy.evaluate` (`app/src/main/kotlin/application/lifecycle/BackgroundPolicy.kt` lines 160–194) maps state to `KeepFgs`/`StartFgs`/`StopFgs`/`ScheduleMaintenance`/`None`. Actual `TransferService` class referenced by the manifest (`app/src/main/AndroidManifest.xml` lines 30–33) is **not on disk**; no service has been observed being recreated. |
| 8 | Notification permission revoked while a transfer is live | **IMPLEMENTED (pure policy) / BLOCKED (runtime)** | `BackgroundPolicy.kt` lines 164–173: with `hasActiveTransfer == true` and `hasNotificationPermission == false`, the decision is `StopFgs` when a FGS is running (otherwise `None`), `maintenance = None`, and `degradedNotification = true`. `ForegroundServiceController.start()` lines 87–89 rejects a start on API 33+ without `POST_NOTIFICATIONS` (`FailureReason.NOTIFICATION_PERMISSION_REQUIRED`). `platform/notifications/NotificationPermission.kt` lines 1–60 distinguishes UNKNOWN/DENIED/PERMANENT_DENIED using the persisted "already requested" flag. OS revocation callbacks and real notification posting are `BLOCKED — no device`. |
| 9 | Reboot / `BOOT_COMPLETED` | **IMPLEMENTED (static policy) / BLOCKED (runtime)** | No boot receiver exists: `AndroidManifest.xml` lines 13–16 and 62 explicitly declare none; only INTERNET/FOREGROUND_SERVICE/FOREGROUND_SERVICE_DATA_SYNC/POST_NOTIFICATIONS are declared (lines 7–11). `ForegroundServiceController.kt` lines 68–80 rejects `fromBoot = true` with `FailureReason.BOOT_SOURCE_FORBIDDEN`. Android 15 forbids launching a `dataSync` FGS from `BOOT_COMPLETED` (`ANDROID/ANDROID_ARCHITECTURE.md` ADR-001 lines 147–152). On reboot, persisted terminal/non-terminal rows remain; the next **user-initiated** app start runs case 1–4 recovery. Actual boot behavior is unmeasurable here → `BLOCKED — no device`. |
| 10 | Doze / battery optimization while a transfer is live | **IMPLEMENTED (pure policy) / BLOCKED (runtime)** | `BackgroundPolicy.kt` lines 164–183: `isBatteryOptimized` does not cancel an active, permission-granted transfer (`KeepFgs`/`StartFgs`, no degraded notice). With no active transfer, an optimized or UI-visible app schedules `ScheduleMaintenance` (lines 188–193). WorkManager is never the transport owner (CONTRACTS §3 line 73; ADR-004 lines 166–170). OS Doze behavior is `BLOCKED — no device`. |
| 11 | Task removal (swipe away) | **PARTIAL / BLOCKED** | Intended policy: an active transfer is not cancelled by task removal; recovery is handled by the coordinator (see `tests/foreground-service/ForegroundServicePolicyTest.java` lines 190–197, 430–443). No Activity/task-removal callback implementation is on disk; OS behavior is `BLOCKED — no device`. |
| 12 | Wake lock / socket / stream release on terminal state | **IMPLEMENTED (pure) / BLOCKED (runtime)** | `TransferServiceResources.kt` lines 154–177: `onTerminal(id, outcome)` cancels the job and releases the wake lock for every terminal outcome, `close()` cancels all jobs + scope and releases; `ServiceTransferTerminal` lists `INTERRUPTED` (lines 23–29). `ShareTempStore.kt` lines 310–329 provides the temp-file equivalent. No real wake lock was ever acquired on a device → runtime effect `BLOCKED — no device`. |

Legend: **IMPLEMENTED** = deterministic logic exists on disk and is covered by JVM tests; **PARTIAL** = seam/design present but a collaborator or Activity/Service class is not wired; **BLOCKED — no device** = requires an OS runtime observation that cannot be made in this environment (`adb devices` empty per ledger line 18).

---

## 2. Reconstruction walk-through (exact order, cold start)

1. The process starts through `MainApplication` (`app/src/main/kotlin/application/MainApplication.kt` lines 18–22). The app container is the only process-wide service locator; no heavy work in `onCreate()`.
2. Startup code calls `ProcessDeathRecovery.recover()` (`ProcessDeathRecovery.kt` lines 56–77). It must run off the main thread when the repository is Room-backed (lines 52–54).
3. `repository.readAll()` returns `PersistedTransfer(id, status)` views (lines 86–101). The Room row shape is `data/database/TransferRecordEntity.kt` lines 41–90; only `id` and `status` are needed by recovery — no name, path, URI or content is read.
4. Each record is classified with `recoverStatus(it.status, wasProcessAlive = false)` (line 58). Non-terminal (`QUEUED`, `CONNECTING`, `NEGOTIATING`, `WAITING_FOR_ACCEPT`, `ACTIVE`) → `INTERRUPTED`; terminal → unchanged (lines 123–135).
5. `repository.markInterrupted(ids)` is called only for non-empty id lists (lines 61–63). The interface contract requires an atomic write (line 96).
6. A count-only `RecoveryReport(totalRecords, interruptedCount, untouchedTerminalCount)` is emitted (lines 65–72, 79–84). No id, name, path, URI or secret appears in the report.
7. `cleanupAbandonedTempFiles(interruptedCount)` is invoked exactly once, even for zero interruptions (lines 74–76). The callback owner (not this class) deletes app-internal staging files; the available implementation is `ShareTempStore.close()` / `cleanupAll()` (`platform/sharing/ShareTempStore.kt` lines 310–329). Wiring is a declared seam.
8. On subsequent starts the now-`INTERRUPTED` rows are terminal, so step 5 is skipped and the report shows zero interruptions (lines 42–44) — idempotent.

The UI then re-collects `TransferCoordinator.transfers` / `events`; `INTERRUPTED` rows are offered a recovery affordance (`ANDROID/API_SURFACE.md` §1.2 lines 55 and §4.7 line 255). In Stage 6, calling `begin(id)` on such a row deterministically yields `BLOCKED_ENGINE_UNAVAILABLE` (`TransferCoordinatorImpl.kt` lines 297–317), never a fake resume.

---

## 3. Pure decision surfaces covered by JVM tests

| Surface | Production file | Tests |
|---|---|---|
| `ProcessDeathRecovery.recoverStatus` matrix (10 statuses × 2 liveness values) | `app/src/main/kotlin/application/lifecycle/ProcessDeathRecovery.kt` lines 103–136 | `tests/process-death/ProcessDeathRecoveryTest.kt` |
| `ProcessDeathRecovery.recover` orchestration via fake repository (counts, idempotence, terminal preservation, cleanup-called-once) | same file, lines 46–101 | `tests/process-death/ProcessDeathRecoveryTest.kt` |
| `BackgroundPolicy.evaluate` decision table (12 rows + API/battery/notification/FGS-running branches, bitmask gating) | `app/src/main/kotlin/application/lifecycle/BackgroundPolicy.kt` lines 62–206 | `tests/lifecycle/BackgroundPolicyTest.kt` |

Both production files are pure Kotlin with **no Android imports**, so the tests import the real classes from `io.wormhole.android.application.lifecycle` — there are no local reimplementations. Test source files live under `tests/**`, outside the `app` module's default `src/test/kotlin` source set; the integration lead must add a source set (and the JUnit 5 dependency used by the existing `tests/storage/**` / `tests/foreground-service/**` tests) for `./gradlew test` to see them. This is an honest wiring note, not a claimed green run.

---

## 4. Explicit non-claims

- No socket, stream, crypto session, or foreground service is claimed to have survived process death.
- No transfer is claimed to have completed in Stage 6 (Stage 4/5 engines absent; ledger §0 lines 15–16, 22).
- No `adb` result, API level, or device model is reported — none was observed.
- No boot receiver, deep link, or broad storage permission is registered (`AndroidManifest.xml` lines 7–16, 62).
- No user file is deleted by recovery or history pruning (`CONTRACTS.md` §7; `ShareTempStore.kt` lines 26–44, 396–410; `HistoryPruner.kt` lines 99–117).
