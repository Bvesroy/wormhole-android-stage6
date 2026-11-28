# `tests/android-unit/` — consolidated JVM cross-cutting contract suite

**Owner:** stage 6 swarm, agent H5. **Exclusive ownership:** `tests/android-unit/**` only.

This directory contains a **plain Kotlin / JUnit 4 JVM unit-test suite** covering
the cross-cutting *pure* contracts contributed by teams A4, D4, F4, G1 and H1.
It requires **no Android device, no emulator and no Robolectric** and makes **no
runtime claims**. Every expectation is grounded in the frozen interface-lock
document `ANDROID/CONTRACTS.md` (2026-11-27), sections 1, 3, 5, 7, 8 and 9.

## Files

| Path | Lines | Purpose |
|---|---|---|
| `src/CrossCuttingFixtures.kt` | 278 | Local, self-contained fixture copies of the frozen contract values + pure decision logic (no Android imports) |
| `src/CrossCuttingContractsTest.kt` | 549 | **47 `@Test` methods** spanning all requested cross-cutting areas |
| `README.md` | this file | Seams, run instructions, honesty notes |

## Coverage map

| Area | Contract | Tests |
|---|---|---|
| Enum completeness | §1 | `TransferStatus` (10 values), `FailureCategory` (10), `AppState` (6), `TransferDirection` (2), terminal set (5), engine-unavailable distinctness |
| No-secret invariants in snapshots | §1, §5 | safe snapshot marker scan, nullable diagnostics, byte-counter bounds, path-bearing label rejected by safe-title helper, secret-shaped title collapse, safe label preserved, record marker scan |
| Throttle boundaries at 200 ms | §5 | first post allowed, 199 ms rejected, **exactly 200 ms allowed (inclusive)**, >200 ms allowed, unchanged rejected, clock regression, terminal bypass |
| Permission state machine (API 33+) | §9 | <33 not-required, 33+ granted dominance, UNKNOWN / DENIED / PERMANENT_DENIED, shouldRequest table, failure-category mapping, exactly four allowed permissions + forbidden families |
| Background decision table | §3 | active transfer starts/keeps FGS (background + battery-opt), missing permission stops/degrades, no-transfer stops + maintenance, fully-idle no maintenance, maintenance never overlaps transport, API 34 bitmask, API range guard |
| Network classification | §8 | validated + internet + Wi-Fi/cellular/Ethernet, missing validated / internet / transport, polling is never online, no private-detail fields in classifier input |
| Record status round-trip | §7 | all `TransferStatus` names, all `FailureCategory` names, engine-unavailable pair, unknown value fails closed, exactly twelve metadata columns |

## Seams (local fixture copies → production classes)

The production declarations are owned by other teams and live in modules that
are **not** on this standalone suite's plain JVM classpath. Each fixture below
is a faithful, import-free copy of the frozen declaration and pure algorithm.
When the integration lead wires a single JVM test source set, replace the
fixture reference with the production import; assertions are written against
contract values, so no assertion needs to change.

| Fixture here | Production declaration to swap in | Owner | File |
|---|---|---|---|
| `TransferDirection`, `TransferStatus`, `FailureCategory`, `AppState`, `TransferProgress` | same names | A4 / A | `core/api/ContractModels.kt` (also mirrored in `app/src/main/kotlin/application/dependency/ContractTypes.kt`) |
| `TransferRecord` | `TransferRecord` / `TransferRecordEntity` | G1 | `app/.../dependency/ContractTypes.kt`, `data/database/TransferRecordEntity.kt` |
| `PROGRESS_THROTTLE_INTERVAL_MS`, `shouldUpdateProgress`, safe title helper | `PROGRESS_THROTTLE_INTERVAL_MS`, `shouldUpdateProgress`, `safeNotificationTitle` | D4 | `platform/notifications/TransferNotificationBuilder.kt` |
| `isThrottled`, `isTerminal`, `percentComplete` logic | `NotificationPolicy.isThrottled`, `.isTerminal`, `.percentComplete` | D4 | `platform/notifications/NotificationUpdateManager.kt` |
| `NotificationPermissionState`, `NotificationPermissionFixture` | `NotificationPermissionState`, `NotificationPermission` | I1 (state machine consumed by D4/F4) | `platform/notifications/NotificationPermission.kt` |
| `ALLOWED_PERMISSIONS`, `FORBIDDEN_PERMISSION_FRAGMENTS` | `PermissionManager` allow/forbid sets | I1 | `platform/permissions/PermissionManager.kt` |
| `Decision`, `BackgroundState`, `PolicyResult`, `evaluateBackground`, `requiresFgsTypeBitmask` | `Decision`, `BackgroundState`, `PolicyResult`, `evaluate`, `requiresFgsTypeBitmask` | F4 | `app/src/main/kotlin/application/lifecycle/BackgroundPolicy.kt` |
| `NetworkSnapshotFixture`, `classifyNetwork`, `classifyNetworkWithPolling` | network classifier (not yet on disk at authoring time) | H1 | `platform/networking/**`, `ANDROID/NETWORK_MONITORING.md` |
| `RecordStatusConvertersFixture` | `TransferConverters` (`internal object`) | G1 | `data/database/TransferDatabase.kt` |

**H1 network seam is the widest:** at authoring time `platform/networking/**`
did not exist on disk. The fixture models only the five frozen §8 inputs
(`VALIDATED`, `INTERNET`, Wi-Fi/cellular/Ethernet) and one polling flag that the
contract forbids as an online signal. No SSID, BSSID, IP address or private
network detail is represented. When H1 lands, map the fixture inputs onto the
real `NetworkCapabilities` adapter output and keep the five-boolean surface.

## Running

The repository currently declares JUnit only on the `:app` module
(`app/build.gradle.kts`: `testImplementation("junit:junit:4.13.2")`), and this
`tests/` tree is not yet attached to a Gradle source set (integration lead
owned). Two supported paths:

1. **Wired into `:app`** (recommended once integration lead registers it):
   add `src/<...>/tests/android-unit/src` to `app` unit-test source dirs, then
   `./gradlew :app:testDebugUnitTest --tests 'tests.androidunit.*'`.
2. **Standalone `kotlinc` + JUnit 4** (no Android SDK): compile the two `src/*.kt`
   files with `kotlinc -cp junit-4.13.2.jar` and run
   `org.junit.runner.JUnitCore tests.androidunit.CrossCuttingContractsTest`.

No test result is asserted in this README: running the suite is the
integration lead's gate, and no device evidence is claimed here. Per CONTRACTS
§10, Android runtime claims would require `adb devices` evidence in
`ANDROID/DEVICE_TEST_RESULTS.md`; this suite is explicitly a JVM-only suite
and makes no such claim.

## Honesty notes

- All fixtures are **copies of frozen contract values and pure algorithms**,
  not measured behaviour and not invented transfer outcomes.
- The engine-unavailable path is asserted as a *distinct classification*; no
  fake successful transfer or simulated engine is introduced (CONTRACTS §2).
- Throttle assertions test the boundary at exactly 200 ms as documented in
  CONTRACTS §5 (`<=5 Hz`) and in the D4 production helpers; they do not
  claim a measured posting frequency.
