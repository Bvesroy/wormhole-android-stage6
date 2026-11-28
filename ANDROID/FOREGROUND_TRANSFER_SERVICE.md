# Foreground Transfer Service — Stage 6 (B3)

Owner: stage 6 swarm agent B3. Scope: policy tests in `tests/foreground-service/` and this document.
Ownership excludes `platform/foreground/**` (Team B implementation) and `ANDROID/CONTRACTS.md`
(integration lead). Verify the actual shipped implementation in `platform/foreground/**` before
using this document as a description of running code.

## 0. Status: what is actually on disk (verified 2026-11-27)

| Item | Real status | Evidence |
|---|---|---|
| Frozen FGS contract | Present | `ANDROID/CONTRACTS.md` §3 lines 63–74, §9 lines 107–111 |
| JVM policy tests (this agent) | Present, **30/30 pass** | `tests/foreground-service/ForegroundServicePolicyTest.java`; `javac` + JUnit 5.11.0 Launcher run, output: `TESTS_FOUND=30 TESTS_SUCCEEDED=30 TESTS_FAILED=0` |
| `platform/foreground/**` implementation | **NOT PRESENT** at time of writing | `find . -maxdepth 5 -type f` shows no `platform/` directory in this workspace; Team B (B1–B5) owns that path per `AUDIT/STAGE6_EXECUTION_LEDGER.md` §3 line 61 |
| Manifest with `<service android:foregroundServiceType="dataSync">` | **NOT PRESENT** at time of writing | no `app/src/main/AndroidManifest.xml` on disk; owned by agent A2 per ledger line 60 |
| Runtime FGS behavior on a device | **NOT VERIFIED — BLOCKED** | ledger §0 lines 18, 24: `adb devices` empty, no emulator/AVD |

Therefore this document describes the **contract-mandated configuration and policy**, validated as
pure data on the JVM. It does **not** claim that a foreground service was started, promoted, timed
out, or cancelled on a device. The lifecycle diagram below is the specified state machine, not an
observed trace.

## 1. Exact service type choice and why

**Chosen type: `dataSync`** (`android:foregroundServiceType="dataSync"`).

Official service-types doc
(`https://developer.android.com/develop/background-work/services/fgs/service-types.md.txt`,
fetched 2026-11-27) defines `dataSync` as covering "Data transfer operations", explicitly:

- data upload or download;
- backup-and-restore;
- import or export;
- fetch data;
- local file processing;
- transfer data between a device and the cloud over a network.

Wormhole sends and receives user files over a network and processes local file streams (SAF
`content://` URIs, bounded buffers). That is a direct match. `dataSync` has **no runtime
prerequisites**, which matters because the permission contract (CONTRACTS §9) forbids contacts,
location, microphone, camera, accessibility, and broad storage permissions.

Types deliberately rejected:

| Type | Why rejected |
|---|---|
| `specialUse` | Reserved for use cases not covered by other types; would require a Play Console justification. Not needed here. |
| `mediaProcessing` | For time-consuming media asset conversion; not file transfer. Also carries its own 6h limit and timeout. |
| `shortService` | ~3-minute limit, no sticky FGS; file transfers can run much longer. |
| `connectedDevice` | For Bluetooth/NFC/IR/USB device interaction; would require extra permissions. |
| `camera`, `microphone`, `location`, `health`, `phoneCall`, `mediaPlayback`, `mediaProjection`, `remoteMessaging`, `systemExempted` | Wrong purpose; several require forbidden or while-in-use runtime permissions; `systemExempted` is restricted to system/device-owner apps. |

Per CONTRACTS §3: no WorkManager as transport owner; WorkManager is not an FGS type and cannot own
a user-visible long-lived transfer.

### 1.1 Manifest and permissions (contract-specified)

```xml
<uses-permission android:name="android.permission.FOREGROUND_SERVICE" />
<uses-permission android:name="android.permission.FOREGROUND_SERVICE_DATA_SYNC" />
<uses-permission android:name="android.permission.POST_NOTIFICATIONS" />
<uses-permission android:name="android.permission.INTERNET" />

<service
    android:name="...ForegroundTransferService"
    android:exported="false"
    android:foregroundServiceType="dataSync" />
```

- `exported="false"`: internal service; no external components may bind/start it.
- Permission set is exactly the four above. No `READ/WRITE_EXTERNAL_STORAGE`, no
  `MANAGE_EXTERNAL_STORAGE`, no location/camera/microphone/contacts.
- Since API 34 (Android 14) a type must be declared in the manifest **and** the matching
  type-specific permission requested, in addition to `FOREGROUND_SERVICE` (official doc, opening
  paragraph).

### 1.2 Promotion call (contract-specified)

`ServiceCompat.startForeground(id, notification, FOREGROUND_SERVICE_TYPE_DATA_SYNC)`.

The type bitmask is only passed on API 34+:

| API level | Bitmask passed |
|---|---|
| ≤ 33 | `0` (no type argument; `dataSync` type did not exist yet) |
| ≥ 34 | `ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC` = `0x00000040` (single flag; no mixed mask) |

Tested by `bitmaskOnApi33`, `bitmaskOnApi34`, `bitmaskOnApi35`, `bitmaskIsSingleFlag`,
`bitmaskGateMonotone` (API 26–35 sweep).

## 2. Android 15 (API 35) BOOT_COMPLETED restriction

Official doc (`service-types.md.txt`, Data sync section) note: "Apps that target Android 15 or
higher are not allowed to launch a data sync foreground service from a `BOOT_COMPLETED` broadcast
receiver."

Android 15 behavior changes
(`https://developer.android.com/about/versions/15/behavior-changes-15.md.txt`, section
"Restrictions on `BOOT_COMPLETED` broadcast receivers launching foreground services") lists
`dataSync`, `camera`, `mediaPlayback`, `phoneCall`, `mediaProjection`, and `microphone` as
forbidden from `BOOT_COMPLETED`; attempting it throws
`ForegroundServiceStartNotAllowedException`.

**Policy decision:** targetSdk is 35 (CONTRACTS §3), and **no `BOOT_COMPLETED` receiver is
registered at all**, on any API level. This is intentionally stricter than the OS rule, which only
forbids it from API 35: there is no code path that could later be exercised by a boot broadcast.
Transfers only start from a user-visible action (CONTRACTS §3; skill §2 procedure 3).

Tested by `bootAllowedOnApi34`, `bootForbiddenOnApi35`, `noBootReceiverEver`,
`onlyDataSyncIsRestrictedByThisHelper`.

Related Android 15 rule (recorded for completeness, not exercised by this app because it declares
no `SYSTEM_ALERT_WINDOW`): the background-start exemption via `SYSTEM_ALERT_WINDOW` now also
requires a visible overlay window.

## 3. Lifecycle — specified state machine (not an observed runtime trace)

```text
                    user-visible action (Begin / Accept)
                                  │
                                  ▼
                    ┌─────────────────────────────┐
                    │ notification posted FIRST   │  ongoing channel transfer_progress
                    │ (channel: transfer_progress)│  IMPORTANCE_LOW, no secrets/extras
                    └──────────────┬──────────────┘
                                   │  promote: ServiceCompat.startForeground(
                                   │    id, notification, DATA_SYNC bitmask if API>=34)
                                   ▼
                    ┌─────────────────────────────┐
                    │ FOREGROUND / TRANSFER_ACTIVE│◄──── progress updates (≤5 Hz, on change)
                    └───┬──────┬──────┬──────┬────┘
                        │      │      │      │
        user CANCEL ────┘      │      │      └──── task removed (swipe away)
        engine failure         │      │             → KEEP_TRANSFER_RUNNING (policy)
        URI revoked            │      │             → service stays; notification persists
                        ┌──────▼──────┐
                        │ TRANSFER_TERMINAL
                        │ COMPLETED / FAILED / CANCELLED /
                        │ INTERRUPTED / BLOCKED_ENGINE_UNAVAILABLE
                        └──────┬──────┘
                               │ cancel notification + stopSelf()
                               ▼
                        ┌─────────────┐
                        │ STOPPED     │  (idempotent)
                        └─────────────┘

  Android 15+ timeout branch (6h/24h shared dataSync budget):
    TRANSFER_ACTIVE ── budget exhausted / onTimeout(int,int) ──►
      must call stopSelf() within a few seconds (app is no longer foreground);
      on failure: RemoteServiceException and ANR.
    User brings app to foreground ──► budget counter resets to 0.
```

Ordering invariant: **notification posted before promotion**. `promote()` rejects any sequence
where the notification is missing or comes after `PROMOTED_TO_FOREGROUND`
(tests: `correctOrderingAccepted`, `wrongOrderingRejected`, `missingNotificationRejected`).

## 4. Cancellation, stop, and task-removal semantics

- **User cancellation / terminal transfer state:** the coordinator publishes the terminal
  `TransferStatus` from CONTRACTS §1, then the service cancels the ongoing notification and calls
  `stopSelf()`. Tested by `stopSequenceIsIdempotent`: notification removal precedes stop, and
  repeated stop calls add nothing.
- **Engine unavailable:** CONTRACTS §1 line 61 requires a typed `EngineUnavailableException` and
  `TransferStatus.BLOCKED_ENGINE_UNAVAILABLE` / `FailureCategory.ENGINE_UNAVAILABLE`. No fake
  success is allowed. This is a terminal state → service stops cleanly.
- **Task removal (swipe away):** explicit policy `KEEP_TRANSFER_RUNNING` while
  `TRANSFER_ACTIVE`; the transfer is **not** cancelled and the service is **not** stopped. Once the
  transfer reaches a terminal state, the normal stop sequence applies. On API ≤ 34 the OS may kill
  the service despite the policy; recovery belongs to the coordinator, not to this test suite.
  Tested by `activeTransferSurvivesTaskRemoval`, `terminatedTransferStopsOnTaskRemoval`.
- **PendingIntents:** all use `FLAG_IMMUTABLE or FLAG_UPDATE_CURRENT`, explicit component,
  validated action extras (CONTRACTS §5). Offer actions: ACCEPT / REJECT; active: CANCEL / OPEN.
  No secrets or file content in notification text/extras.
- **Progress throttling:** ≤ 5 Hz and only on change; channels `transfer_progress`
  (IMPORTANCE_LOW) and `transfer_alerts` (IMPORTANCE_DEFAULT) — CONTRACTS §5.

## 5. onTimeout behavior (Android 15 / API 35+)

Official Android 15 behavior changes doc states: the system permits `dataSync` FGS to run for a
total of **6 hours in a 24-hour period** (shared across all of the app's dataSync services); after
that the system calls `Service.onTimeout(int, int)`. The service has **a few seconds** to call
`stopSelf()`. While the callback is active the service is no longer considered foreground. Failure
to stop produces:

```text
Fatal Exception: android.app.RemoteServiceException: "A foreground service of
type dataSync did not stop within its timeout: [component name]"
```

If the budget is exhausted, starting another `dataSync` FGS throws
`ForegroundServiceStartNotAllowedException` ("Time limit already exhausted...") unless the user
has brought the app to the foreground, which resets the timer.

Policy encoding (tests with `FakeClock`):

- `mustStopSelfOnTimeout("dataSync", api>=35)` → `true`: implement `onTimeout` and call
  `stopSelf()` immediately.
- `mustStopSelfOnTimeout("dataSync", api<35)` → `false`: no callback exists; stop proactively on
  transfer completion instead of waiting for a timeout.
- `budgetExhausted(accumulated, api>=35)` → true at `>= 6h`; just under 6h remains valid; the rule
  does not apply below API 35.
- `applyForegroundReset(...)` → foreground interaction resets the accumulated time to 0.
- `timeoutStopsAndCleansUp` verifies the timeout branch still removes the notification and stops
  exactly once.

Runtime testing hooks documented by Android (not executed — see BLOCKED):

```sh
adb shell am compat enable FGS_INTRODUCE_TIME_LIMITS <package>
adb shell device_config put activity_manager data_sync_fgs_timeout_duration <ms>
```

## 6. Test evidence (what was actually run)

```text
$ javac -cp <junit-jupiter-api:platform-commons:opentest4j:apiguardian> \
    -d /tmp/fgs-test-classes tests/foreground-service/ForegroundServicePolicyTest.java
COMPILE_OK

$ java -cp <junit-jupiter-api:engine:platform-commons:platform-engine:launcher:opentest4j:apiguardian:/tmp/fgs-test-classes> \
    RunFgsTests
Test run finished after 56 ms
[        30 tests found           ]
[         0 tests skipped         ]
[        30 tests started         ]
[        30 tests successful      ]
[         0 tests failed          ]
TESTS_FOUND=30
TESTS_SUCCEEDED=30
TESTS_FAILED=0
```

Versions: javac 21.0.13; JUnit Jupiter 5.11.0 / JUnit Platform 1.11.0 (jars from the local Gradle
cache). The test file imports only `org.junit.jupiter.api.*` and JDK classes — **no Android
framework, no Robolectric, no device**.

The tests validate the policy *as data*. They do not read or validate a real manifest or real
Kotlin service source: neither exists on disk in this workspace at the time of writing. When
`platform/foreground/**` and the manifest land, a static audit must cross-check the implementation
against the constants in the test file; that is a separate gate.

## 7. BLOCKED — runtime cases NOT executed

**No device and no emulator are available.** `adb devices` is empty and no AVD/emulator binary is
present (`AUDIT/STAGE6_EXECUTION_LEDGER.md` §0 lines 18, 24). No Android runtime test was executed;
no result may be claimed in `ANDROID/DEVICE_TEST_RESULTS.md` without `adb devices` evidence
(CONTRACTS §2 line 117).

Outstanding runtime cases, exactly:

1. **Manifest/service audit against real source** — once `app/src/main/AndroidManifest.xml` and
   `platform/foreground/**` exist: verify `foregroundServiceType="dataSync"`, `exported="false"`,
   and the four-permission set; verify no boot receiver is registered. (Static, blocked only by
   missing implementation, not by device.)
2. **Promotion on API 34 and 35** — verify `ServiceCompat.startForeground` accepts the type
   bitmask `0x40` and that the ongoing notification is visible *before* promotion.
3. **Notification lifecycle** — ongoing notification visible during transfer; removed on stop;
   no remaining notification after task removal with `KEEP_TRANSFER_RUNNING`.
4. **User cancellation** — CANCEL PendingIntent terminates transfer, publishes `CANCELLED`, removes
   notification, stops service; repeated stop is harmless.
5. **Task removal (swipe away)** — transfer continues running on a real device; observe behavior
   when the OS nevertheless kills the process on API ≤ 34 and verify coordinator recovery.
6. **BOOT_COMPLETED restriction** — with
   `adb shell am compat enable FGS_BOOT_COMPLETED_RESTRICTIONS <package>` and
   `adb shell am broadcast -a android.intent.action.BOOT_COMPLETED <package>`, verify no service
   start and no `ForegroundServiceStartNotAllowedException` (no receiver exists).
7. **dataSync 6h/24h timeout and onTimeout** — with
   `adb shell am compat enable FGS_INTRODUCE_TIME_LIMITS <package>` and a shortened
   `data_sync_fgs_timeout_duration`, verify `onTimeout(int,int)` fires, `stopSelf()` happens in
   time, and no `RemoteServiceException`/ANR occurs.
8. **Budget exhaustion restart guard** — after the budget is exhausted, attempt another dataSync
   start from background and observe `ForegroundServiceStartNotAllowedException`; verify foreground
   interaction resets the budget.
9. **POST_NOTIFICATIONS denied** — verify behavior when the user denies the notification
   permission (notification not shown / service policy decision), on API 33+.
10. **Doze / process death during active transfer** — verify transfer state recovery and that no
    FGS is restarted from a forbidden context.

Cases 2–10 require a physical device or emulator with API 34/35 and are recorded `BLOCKED — no
device`, never `PASS`.
