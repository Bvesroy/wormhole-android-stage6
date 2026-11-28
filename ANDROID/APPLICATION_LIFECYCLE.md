# APPLICATION_LIFECYCLE.md — Real Behavior Across App/Process Lifecycle Events

Scope: Stage 6 Android platform layer in `/Users/bves/Developer/Projects/wormhole-android-stage6/`.
Owner: swarm stage 6, agent B5 (exclusive ownership of this file and
`platform/foreground/TransferServiceResources.kt`).

Status vocabulary (used strictly):

- **IMPLEMENTED** — code exists on disk in this workspace, with a file/line
  citation, and its behavior is established by that code (static reasoning).
- **PARTIAL** — some behavior is on disk, but a needed collaborator is missing
  or unverified (e.g. the service class or persistence layer is owned by a
  different agent and not yet present).
- **BLOCKED** — cannot be implemented or measured in this workspace. Reasons
  are recorded verbatim; no runtime claim is made.

Evidence baseline (verbatim from `AUDIT/STAGE6_EXECUTION_LEDGER.md` §0):

- "Stage 4 transit networking NOT IMPLEMENTED" — no sockets, no relay, no
  negotiation; `core/transit/` contains only the frozen API contract.
- "Stage 5 file transfer NOT IMPLEMENTED" — no `core/transfer/`, no sender or
  receiver; `TRANSIT_PREREQUISITE.md` absent.
- "No device, no emulator/AVD image" — `adb devices` empty; no `emulator`
  binary; therefore **no Android runtime behavior in this document is
  measured**. Every runtime row is BLOCKED or explicitly labelled as static
  reasoning only.
- Contract §1 engine rule: `TransferEngineGateway` must throw
  `EngineUnavailableException`; coordinator must publish
  `TransferStatus.BLOCKED_ENGINE_UNAVAILABLE` with
  `FailureCategory.ENGINE_UNAVAILABLE`. No fake success and no simulated
  transfer are permitted.

Contract sources for FGS behavior: `ANDROID/CONTRACTS.md` §3 and §5; official
Android doc `https://developer.android.com/develop/background-work/services/fgs/service-types.md.txt`
fetched 2026-11-27 (dataSync section: target SDK 35 may not launch a dataSync
FGS from a `BOOT_COMPLETED` receiver; dataSync has no runtime prerequisite
permission beyond the declared type permission).

## 1. What actually exists on disk for B5

| Artifact | Purpose |
|---|---|
| `platform/foreground/TransferServiceResources.kt` | Owns a `SupervisorJob`, a `CoroutineScope`, an id→`Job` map, an optionally acquired wake lock, a count-only `ResourceSnapshot`, and idempotent `cancel(id)` / `cancelAll()` / `onTerminal(id, outcome)` / `close()`. |
| `ANDROID/APPLICATION_LIFECYCLE.md` | This status matrix. |

`TransferServiceResources` is deliberately free of Android SDK imports: the
wake lock is an injectable `WakeLockHandle` (`acquire(timeoutMs)`, `release()`,
`isHeld()`), so the owner can be unit-tested on the JVM while the real
`PowerManager.WakeLock` adapter lives in the service layer (owned by B1–B4,
not by this agent). The wake lock is acquired **only** by an explicit
`acquireWakeLock()` call; construction never acquires it. Every
`onTerminal(...)` call and `close()` releases it. Terminal outcomes are
`COMPLETED`, `FAILED`, `CANCELLED`, `INTERRUPTED`, and
`BLOCKED_ENGINE_UNAVAILABLE`; no non-terminal state releases it.

`register(id, job)` refuses a second live job under the same transfer id, which
is the mechanism preventing duplicate work across service recreation or
configuration changes. `close()` cancels all jobs and the scope exactly once
and is idempotent via an atomic flag.

The `TransferService` class itself, the notification channels, the manifest,
and persistence are **not** in this agent's ownership and are **not** present
in this workspace snapshot. Where the matrix below depends on them, the row is
marked PARTIAL with the missing collaborator named rather than claiming an
end-to-end behavior.

## 2. Lifecycle status matrix

| # | Event | Status | Real behavior / evidence | Runtime verification |
|---|---|---|---|---|
| 1 | Activity recreation (rotation / process-retained Activity) | ** PARTIAL** | `TransferServiceResources` lives in the Service, not the Activity (`TransferServiceResources.kt`: class declaration and `scope` owner). Re-creating the Activity does not touch the job map. The actual Activity (`app/src/main/kotlin/application/MainActivity.kt`, owned by Team F) and its `repeatOnLifecycle(STARTED)` collection are absent from this workspace, so UI reattachment is unverified. | BLOCKED — no device/emulator; static reasoning only. |
| 2 | Configuration change | ** PARTIAL** | Same as row 1: no config-change handler in this agent's file; Service-owned state is not configuration-scoped. `register()` duplicate guard (`TransferServiceResources.kt`, `register`) prevents double registration if a caller retries after a config change. Activity-level collection is Team F's file and is absent. | BLOCKED — no device/emulator. |
| 3 | Backgrounding (app sent to background while transfer active) | ** PARTIAL** | FGS transfer continues because work is owned by the Service scope (`scope` in `TransferServiceResources.kt`), not by an Activity/ViewModel; this is static reasoning only. No measurement of Doze, FGS start restrictions, or notification timing is possible here. No WorkManager is used as transport owner (contract §3). | BLOCKED — no device/emulator; see `ANDROID/DEVICE_TEST_RESULTS.md` (Team J) for any later device evidence. |
| 4 | Screen lock / device locked | ** PARTIAL** | No lock-specific hook exists in `TransferServiceResources`; the wake lock is available via explicit `acquireWakeLock()` with a 10-minute safety cap (`DEFAULT_WAKE_LOCK_TIMEOUT_MS`) and is released on all terminal states and on `close()`. Whether the Service actually calls `acquireWakeLock()` under a measured need is a decision in the Service layer (B1–B4), not in this file, so no claim is made that a wake lock is held while locked. | BLOCKED — no device/emulator. |
| 5 | Process death (system kills the app process) | **IMPLEMENTED (declaration) / BLOCKED (runtime)** | The owner class declares `INTERRUPTED` as a terminal state and documents that sockets, streams, and crypto sessions do not survive process death; on restart, live transfers must be reported `INTERRUPTED`, never "resumed in place" (`ServiceTransferTerminal` KDoc in `TransferServiceResources.kt`). Actual detection of process death and persistence of transfer metadata for reconstruction belong to Team F/Team G and are not present here. There is no `savedInstanceState`/`onSaveInstanceState` code in this agent's file, and none is claimed. | BLOCKED — no device/emulator; cannot kill and observe a process on this host. |
| 6 | Service recreation (`onCreate` after the system restarts the Service) | ** PARTIAL** | A fresh `TransferServiceResources` instance would own a fresh `SupervisorJob` and empty job map; `register()` rejects duplicate ids across instances only if the coordinator enforces a single instance. No service class, no `onStartCommand` implementation, and no singleton/owner wiring are present in this workspace (Team B1–B4 / Team A2 ownership). The idempotent `close()` and `cancelAll()` are implemented and available for `onDestroy()`. | BLOCKED — no device/emulator; static review only. |
| 7 | Reboot | **IMPLEMENTED (by design: no boot receiver)** | Per contract §3 and the official dataSync doc, apps targeting Android 15 (API 35) may not launch a dataSync FGS from `BOOT_COMPLETED`. **No boot receiver is registered, by design.** Nothing in this workspace registers one; `platform/foreground/TransferServiceResources.kt` contains no receiver, manifest, or `BOOT_COMPLETED` reference. After reboot, transfers are not auto-resumed; any restored history rows are presented as `INTERRUPTED` by the coordinator (Team G/F responsibility, not present here). | BLOCKED — no device/emulator/ADB reboot. |
| 8 | Permission revocation (notification permission, SAF URI grant, or FGS type permission removed) | ** PARTIAL** | `TransferServiceResources` has no permission checks and does not acquire/start anything on its own; it only manages jobs and the injected wake lock. Handling `POST_NOTIFICATIONS` revocation and revoked SAF URI grants is Team D / Team C / Team I code, absent here. Contract §9 forbids broad storage permissions; contract §4 requires catching `SecurityException` on revoked grants — neither can be verified from this file. | BLOCKED — no device/emulator and no collaborator code present. |
| 9 | Wake-lock lifecycle (terminal states) | **IMPLEMENTED (class-level)** | `WakeLockHandle` injected; `acquireWakeLock()` is the only acquisition path and is explicit; `onTerminal(...)` and `close()` call `releaseWakeLock()`; repeated acquire/release calls are guarded by an `AtomicBoolean` so they are no-ops on repeat (`TransferServiceResources.kt`, `acquireWakeLock`, `onTerminal`, `close`, `releaseWakeLock`). The real `PowerManager.WakeLock` adapter is not in this file. | BLOCKED — JVM unit test possible but not executed in this workspace snapshot (no coroutines dependency resolved here yet); no on-device wake-lock measurement. |
| 10 | Duplicate-job / concurrent-transfer protection | **IMPLEMENTED (class-level)** | `register()` uses `ConcurrentHashMap.putIfAbsent` and cancels a rejected job; live jobs are never silently replaced (`TransferServiceResources.kt`, `register`). `cancel(id)` and `cancelAll()` remove then cancel. | BLOCKED — same test-dependency caveat as row 9. |
| 11 | Resource diagnostics (no secrets) | **IMPLEMENTED (class-level)** | `ResourceSnapshot(activeTransferCount, wakeLockHeld, closed)` exposes counts/flags only; no ids, names, paths, URIs, tokens, or file content. `snapshot()` is side-effect free (`TransferServiceResources.kt`, `ResourceSnapshot` and `snapshot`). | Static review only; no logging sink in this file. |

## 3. Explicit statements required by the contracts

1. **Sockets do not survive process death.** No socket, stream, TLS session,
   crypto session, or engine object is preserved across process death. Every
   transfer still live when the process dies must be reported with
   `TransferStatus.INTERRUPTED` (`FailureCategory.NONE` unless a specific cause
   is known). `ServiceTransferTerminal.INTERRUPTED` in
   `TransferServiceResources.kt` exists for this purpose. No code in this
   workspace claims to resume a live socket after process death.
2. **No boot receiver by design.** Target SDK 35 + `dataSync` FGS forbids
   launching from `BOOT_COMPLETED` (contract §3; official doc cited above).
   No `BOOT_COMPLETED` receiver, manifest entry, or auto-resume path is
   implemented. This is an intentional policy, not an oversight.
3. **No fake transfer success.** Stages 4 and 5 engines are absent on disk.
   Until a real engine exists, the coordinator must publish
   `BLOCKED_ENGINE_UNAVAILABLE` / `ENGINE_UNAVAILABLE` per contract §1 and
   ledger §0. `TransferServiceResources` is only a resource owner; it never
   fabricates progress or completion.
4. **Runtime claims are not made here.** `adb devices` is empty; no emulator
   image or binary is present. Every "IMPLEMENTED" row above means source code
   exists and its behavior is established by reading it, **not** that it was
   observed on an Android device. Device evidence, when available, must be
   recorded in `ANDROID/DEVICE_TEST_RESULTS.md` (Team J) before any such gate
   may be upgraded.

## 4. Summary status table

| Case | Status |
|---|---|
| Activity recreation | PARTIAL |
| Configuration change | PARTIAL |
| Backgrounding | PARTIAL |
| Screen lock | PARTIAL |
| Process death (INTERRUPTED reporting contract) | IMPLEMENTED (declaration) / runtime BLOCKED |
| Service recreation | PARTIAL |
| Reboot — no boot receiver by design | IMPLEMENTED (policy) |
| Permission revocation | PARTIAL |
| Wake-lock release on every terminal state | IMPLEMENTED (class-level) |
| Duplicate-job prevention | IMPLEMENTED (class-level) |
| Secret-free resource snapshot | IMPLEMENTED (class-level) |
| Any on-device measurement | BLOCKED — no device/emulator |

## 5. What would upgrade PARTIAL rows to IMPLEMENTED / VERIFIED

1. Land the Service class and manifest from Team B1–B4 / Team A (`Service.startForeground`
   with `FOREGROUND_SERVICE_TYPE_DATA_SYNC`, ongoing notification first, type bitmask
   on API 34+), then cross-reference exact file/line citations here.
2. Land Activity/lifecycle collection from Team F and persistence from Team G
   (`repeatOnLifecycle(STARTED)`, minimal metadata persisted often enough to
   reconstruct UI, INTERRUPTED on restore), then cross-reference here.
3. Land SAF/notification/permission handling from Teams C/D/I
   (`SecurityException` on revoked grants, notification channel behavior,
   permission checks).
4. Execute JVM unit tests for `TransferServiceResources` (needs a coroutines
   dependency on the test classpath) and record results.
5. Connect a device/emulator, run `adb devices`, execute the device harnesses,
   and record verbatim output in `ANDROID/DEVICE_TEST_RESULTS.md`. Only then
   may runtime rows be upgraded from BLOCKED.
