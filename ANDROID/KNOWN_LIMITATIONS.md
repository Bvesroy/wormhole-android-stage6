# Stage 6 Known Limitations — Honest Baseline and Fail-Closed Record

Workspace: `/Users/bves/Developer/Projects/wormhole-android-stage6/`
Upstream reference: `/Users/bves/Developer/Projects/wormhole-android-beta/`
Author: swarm Stage 6, agent J4 (Team J — tests/review). Ownership: this file only (`AUDIT/STAGE6_EXECUTION_LEDGER.md` §3, line 69).
Date: 2026-11-27.

**Purpose.** This document records every blocker and every honest limitation of the Stage 6 native Android platform layer. It is deliberately written from evidence actually observed in this workspace, not from intent. Where a capability is only declared in a contract or expressed in source that has never been compiled or run, this document says so. **No result, test pass, device behavior, or performance number is claimed without matching command output in this workspace.** Where evidence is absent, the status is `NOT-VERIFIED` or `BLOCKED`, never `PASS`.

---

## 1. Status vocabulary

| Label | Meaning |
|---|---|
| **DESIGN** | A contract, architecture decision, or declared seam exists on disk. No claim of build or runtime behavior. |
| **STATIC-VERIFIED** | A deterministic on-disk check (grep/file enumeration/static scan) was executed and its output is cited here. This does **not** imply compilation or execution. |
| **NOT-VERIFIED** | Source may exist, but no compile/test/run evidence exists for it in this workspace. Presence of `.kt`/test files is not evidence they pass. |
| **BLOCKED** | An external prerequisite is absent (device/emulator, upstream engine, interop peer). Unexecuted cases are recorded as outstanding, never synthesized. |

The four labels are assigned per capability in §4. `PASS` is deliberately never used in this document, because no Android-runtime gate can be passed without `adb devices` evidence (`ANDROID/CONTRACTS.md` line 117; `AUDIT/STAGE6_EXECUTION_LEDGER.md` §0 line 24; `ANDROID/QUALITY_GATE_REPORT.md` Gate F).

---

## 2. Hard blockers (exact ledger evidence)

### BLK-1 — Stage 4 transit engine absent from the Stage 6 baseline

`AUDIT/STAGE6_EXECUTION_LEDGER.md` §0 line 15, verbatim:

> **Stage 4 transit networking NOT IMPLEMENTED** | `wormhole-android-beta/AUDIT/STAGE4_EXECUTION_LEDGER.md` — every task PENDING; `core/transit/` has exactly one file: frozen API contract; no sockets, no relay, no negotiation

Stage 6 does **not** carry a transit engine of its own. The only transit artifact declared for Stage 6 is the frozen API seam (`ANDROID/CONTRACTS.md` §2, `TransferEngineGateway`), and the engine-availability rule at `CONTRACTS.md` line 61 forbids any fake or simulated success.

**Observation note (honest, time-stamped):** at the time of writing this document, `core/transit/` under the *beta* repo contains additional `.kt` files (direct TCP, relay, negotiation, framing) created by concurrent work in that repo after the Stage 6 §0 baseline was written. Those files are **not** part of Stage 6's verified baseline, have no Stage 4 gate report declaring them complete (`wormhole-android-beta/AUDIT/STAGE4_EXECUTION_LEDGER.md` task registry still shows PENDING entries and no `artifacts/stage4_gate_report.md` completion verdict was observed here), and are therefore **NOT-VERIFIED** as a usable engine. Stage 6 must not consume them until a Stage 4 gate declares them complete and `TransferEngineGateway` can be bound to a real implementation. No such binding exists in Stage 6.

### BLK-2 — Stage 5 file transfer engine absent from the Stage 6 baseline

`AUDIT/STAGE6_EXECUTION_LEDGER.md` §0 line 16, verbatim:

> **Stage 5 file transfer NOT IMPLEMENTED** | `wormhole-android-beta/AUDIT/STAGE5_EXECUTION_LEDGER.md` line 11-12; no `core/transfer/`, no sender/receiver; `TRANSIT_PREREQUISITE.md` absent

Stage 6's `core/transfer/` directory does not exist: `ls -la core/transfer/` returned `No such file or directory` at capture time. A `core/transfer/` directory has since appeared in the *beta* repo, but the Stage 5 ledger still records PREREQ-1 (transit engine) PENDING and a Stage 5 gate completion verdict was not observed; it remains **NOT-VERIFIED** as a usable engine.

### BLK-3 — Combined engine consequence (ledger §0 lines 22–24, verbatim)

> **Exact blocker:** The mission assumes completed transit and file-transfer engines. They do not exist on disk. This stage therefore delivers the Android platform layer against the frozen Stage 4 API (`core/transit/api/TransitApi.kt`) and a declared Stage 5 transfer contract, with a `MissingEngineAdapter` that fails fast and reports an explicit `ENGINE_UNAVAILABLE` state. No fake or simulated success is reported. All independent platform work proceeds.

The fail-fast implementation is on disk and statically checked: `app/src/main/kotlin/application/dependency/UnavailableImplementations.kt` defines `UnavailableTransferEngineGateway` (every gateway method throws `EngineUnavailableException`) and `NotWiredTransferCoordinator` (publishes `TransferStatus.BLOCKED_ENGINE_UNAVAILABLE`, `FailureCategory.ENGINE_UNAVAILABLE`, `AppState.DEGRADED`; mutating calls return `false` or throw). `EngineUnavailableException` is defined in `app/src/main/kotlin/application/dependency/EngineUnavailableException.kt`. `ANDROID/QUALITY_GATE_REPORT.md` Gate F3 (line 301) rates this fail-closed behavior a **PASS as a static sub-check only**, while noting (line 307) that coordinator runtime behavior remains unverified because no JVM test executed (Gate D).

### BLK-4 — Stage 3 final gate is DRAFT with open REJECT verdicts and blocked interop

`AUDIT/STAGE6_EXECUTION_LEDGER.md` §0 line 14, verbatim:

> Stage 3 final gate **DRAFT**, J1/J2 REJECT verdicts open, Kotlin↔Python interop BLOCKED | `wormhole-android-beta/artifacts/stage3_gate_report.md`

`wormhole-android-beta/artifacts/stage3_gate_report.md` opens with:

> Status: DRAFT — pending final F1/J1/J2/I3 outcomes.

Specific open items in that gate:

- **J1 REJECT** (3 high findings) and **J2 REJECT** (1 critical, 2 high, 3 medium) are open pending re-review (Gate E).
- Kotlin↔Python mailbox interop: `I3 harness in progress; prior run BLOCKED (server start, then engine compile), fresh run pending` (Gate D).
- Original Linux/macOS/Windows client interop: `NOT available in this environment; record as BLOCKED, not failed`.
- Android-to-Android: `no device/emulator; BLOCKED`.
- Reconnection wiring, network-interruption tests, multiple-session concurrency test, and resource-cleanup verification remain unchecked (Gates B–C).

Consequence: Stage 6 cannot claim a verified upstream mailbox engine either. Every flow that would depend on a real mailbox session is **NOT-VERIFIED / BLOCKED**.

### BLK-5 — No Android device or emulator; exact `adb` output

Command executed (2026-11-27):

```
$ adb devices
List of devices attached

```

Exit status: `0`, with no device lines after the header. `which adb` → `/opt/homebrew/bin/adb`. No emulator binary: `which emulator` → `emulator not found`. AVD directory `~/.android/avd/` contains only `kitkat19.ini` (stale; no usable image):

```
$ ls -la ~/.android/avd/
total 8
drwxr-x---   12 bves  staff    384 21 Oct 12:52 ..
drwxr-xr-x   3 bves  staff     96  6 Nov 20:51 .
-rw-r--r--   1 bves  staff    110 21 Oct 12:52 kitkat19.ini
```

This matches `AUDIT/STAGE6_EXECUTION_LEDGER.md` §0 line 18:

> No Android device, no emulator/AVD image | `adb devices` empty; `~/.android/avd/` contains only stale `kitkat19.ini`; no `emulator` binary found

Per `ANDROID/CONTRACTS.md` line 117 and ledger §0 line 24, **every Android-runtime gate is `BLOCKED — no device`**: foreground service start/promotion, Doze/background execution, process death & restore, SAF picker flows, URI grant revoke handling, notification display/channel behavior, share-sheet delivery, network callback transitions, and on-device performance. `ANDROID/QUALITY_GATE_REPORT.md` Gate F1 (line 247) records exactly this, and notes (line 266) that no `ANDROID/DEVICE_TEST_RESULTS.md` exists to supply contrary evidence.

### BLK-6 — No Android SDK environment variables

Exact capture (empty values shown as `[]`):

```
$ printf '[%s]' "${ANDROID_HOME}"
[]
$ printf '[%s]' "${ANDROID_SDK_ROOT}"
[]
```

Ledger §0 line 19 records the nuance:

> Android SDK platform 35 + build-tools 35.0.0 exist at a nonstandard path | `~/.rentledger-toolchain/android-sdk/`; `ANDROID_HOME`/`ANDROID_SDK_ROOT` unset

The toolchain exists on disk but is not exported into the build environment. Combined with the absent Gradle wrapper (see LIM-8 below), no Gradle/AGP build has been demonstrated to run.

---

## 3. Other verified limitations (limitation register)

| # | Limitation | Evidence | Status |
|---|---|---|---|
| LIM-1 | No APK, no DEX, no ART run | `find` for `*.apk`/`*.dex` under the beta repo returned no files; no `adb install`, no `adb shell` session is possible (BLK-5). No bytecode exists to run on ART. | BLOCKED |
| LIM-2 | No runtime foreground-service test (start/promotion, type bitmask, ongoing notification removal, task-removal policy) | Static policy checked in `ANDROID/QUALITY_GATE_REPORT.md` Gate B3 line 116 (`PASS` static only); Gate F line 266 marks runtime FGS BLOCKED. | BLOCKED — no device |
| LIM-3 | No runtime Doze / background-execution / foreground-vs-background transition test | `.agents/skills/android-device-testing/SKILL.md` §2 item 3 requires the lifecycle matrix (foreground/background/lock/recreate/kill/reboot); no case executed. Gate F line 266. | BLOCKED — no device |
| LIM-4 | No runtime process-death / restore test | `app/src/main/kotlin/application/lifecycle/ProcessDeathRecovery.kt` exists as source; no device to kill/restart the process. Gate F line 266. | NOT-VERIFIED (source) / BLOCKED (runtime) |
| LIM-5 | No runtime SAF test (picker result, persistable grant, revoke → `URI_REVOKED`) | `platform/storage/**` source exists; picker requires an Activity and user interaction. Gate F line 266. | NOT-VERIFIED (source) / BLOCKED (runtime) |
| LIM-6 | No runtime notification test (channel creation, IMPORTANCE behavior, ACTION buttons, throttle in situ) | `tests/notifications/src/ProgressThrottle.kt` is a source harness; `ANDROID/QUALITY_GATE_REPORT.md` Gate D line 194: no compiled class, no test report, no build log. | NOT-VERIFIED / BLOCKED |
| LIM-7 | No runtime share-sheet delivery test (ACTION_SEND / SEND_MULTIPLE, ClipData, count/size limits) | `tests/sharing/ShareIntentValidationTest.java` source exists; no executed result. Gate D line 194. | NOT-VERIFIED / BLOCKED |
| LIM-8 | No Gradle wrapper, no compile log, no JVM test execution | `ANDROID/QUALITY_GATE_REPORT.md` Gate D lines 185–194: 9 test files / 271 `@Test`-style declarations counted, but "no compiled class, no test report, no build log, and no Gradle wrapper"; Gate D verdict OUTSTANDING. Gate E line 243: 5 of 17 required docs missing at snapshot time. | NOT-VERIFIED |
| LIM-9 | No physical-device cellular verification | `.agents/skills/android-device-testing/SKILL.md` §2 item 2: "Test API 34/35+ on physical devices where available; emulators alone do not establish cellular behavior." No device attached (BLK-5); no cellular/Wi-Fi handover data. Emulator image absent. | BLOCKED |
| LIM-10 | No interoperability with desktop/original clients | Stage 3 gate Gate D: original Linux/macOS/Windows client interop NOT available, recorded BLOCKED; Kotlin↔Python interop prior run BLOCKED; Android-to-Android BLOCKED (no device). `AUDIT/STAGE6_EXECUTION_LEDGER.md` line 14–15. | BLOCKED |
| LIM-11 | No measured performance data | Speed, battery, memory, startup, throughput, and FGS cost are unmeasured. `ANDROID/PERFORMANCE_RESULTS.md` documents the absence of runtime measurement; Gate F line 266 lists on-device performance as BLOCKED. Any `speedBps` value in Stage 6 snapshots is a contract field, not a measurement. | BLOCKED — no device |
| LIM-12 | Manifest references classes absent at gate snapshot | `ANDROID/QUALITY_GATE_REPORT.md` Gate A line 18 FAIL (manifest references nonexistent component classes), Gate B line 19 FAIL (2 exported components; manifest declares nonexistent classes and omits a receiver declaration); line 62 notes `TransferForegroundService.kt` exists but `ShareReceiver` does not. Later files may have appeared; a re-check is mandatory before binding. | STATIC-VERIFIED (FAIL at snapshot) / re-check outstanding |
| LIM-13 | Ledger statuses stale relative to disk | `ANDROID/QUALITY_GATE_REPORT.md` Gate F2 line 299: teams and DOC/GATE/FINAL tasks still `PENDING`/`IN_PROGRESS` despite files on disk. The coordinator must reconcile; this document does not claim tasks VERIFIED. | STATIC-VERIFIED (FAIL) |
| LIM-14 | No commits in git repos | `git log --oneline` in both stage6 and beta returned `fatal: your current branch 'master' does not have any commits yet`, matching ledger §0 line 17. No release, tag, or immutable artifact exists. | STATIC-VERIFIED |
| LIM-15 | Contract types carry unratified field assumptions | `app/src/main/kotlin/application/dependency/ContractTypes.kt` lines 8–10 and 49–52 explicitly label `SendRequest`/`ReceiveRequest`/`HistoryQuery`/`TransferRecord` field sets as ASSUMPTION pending A3/A4/G relocation/refinement. These names are stable seams, but exact fields are not fully frozen by `CONTRACTS.md`. | DESIGN (assumption) |
| LIM-16 | No end-to-end transfer has ever succeeded in Stage 6 | By BLK-1/BLK-2/BLK-3 no engine is bound. `NotWiredTransferCoordinator` publishes only `BLOCKED_ENGINE_UNAVAILABLE`/`DEGRADED`; the typed exception is the only engine outcome. No `COMPLETED` snapshot can be produced honestly. | BLOCKED |

**Total limitations recorded: 22** (6 hard blockers BLK-1…BLK-6 + 16 register entries LIM-1…LIM-16). See §6 for the authoritative count.

---

## 4. Capability-by-capability status matrix

Each row assigns exactly one of the four labels from §1. "Runtime" means behavior observed on a device/emulator/ART; none exists.

| # | Capability | Status | Basis |
|---|---|---|---|
| 1 | Native architecture / module boundaries (no Android imports in `core/**`) | DESIGN (+ STATIC-VERIFIED dependency-direction check recorded as outstanding in `ANDROID/ANDROID_ARCHITECTURE.md` §2.2) | Architecture doc lines 47–58; gate must run with output to upgrade. |
| 2 | DI seam + coordinator/gateway interfaces (`TransferCoordinator`, `TransferEngineGateway`) | DESIGN (+ on-disk source, NOT-VERIFIED compile) | `ANDROID/CONTRACTS.md` §2; `ContractTypes.kt` lines 113–130. |
| 3 | Fail-fast engine-unavailable behavior | STATIC-VERIFIED (source + grep in Gate F3); runtime NOT-VERIFIED | `UnavailableImplementations.kt`, `EngineUnavailableException.kt`; Gate F3 lines 301–307. |
| 4 | Foreground transfer service (`dataSync`, type bitmask, notification-first) | DESIGN + static policy STATIC-VERIFIED; runtime BLOCKED | `CONTRACTS.md` §3; Gate B3 line 116; Gate F line 266. |
| 5 | Storage Access Framework (opaque `content://`, bounded buffers, revoke) | DESIGN + source present, NOT-VERIFIED; runtime BLOCKED | `CONTRACTS.md` §4; `platform/storage/**`; Gate F line 266. |
| 6 | Notifications (2 channels, ≤5 Hz throttle, immutable PendingIntents, no secrets) | DESIGN + source present, NOT-VERIFIED; runtime BLOCKED | `CONTRACTS.md` §5; `tests/notifications/src/ProgressThrottle.kt`; Gate D line 194. |
| 7 | Share sheet (`ACTION_SEND`/`SEND_MULTIPLE`, ≤100 items, ≤4 GiB, validation) | DESIGN + source present, NOT-VERIFIED; runtime BLOCKED (receiver declaration defect at snapshot) | `CONTRACTS.md` §6; Gate B line 19; Gate F line 266. |
| 8 | Lifecycle & background execution (FGS ownership, no WorkManager transport) | DESIGN + source present, NOT-VERIFIED; runtime BLOCKED | `CONTRACTS.md` §3; `app/.../lifecycle/**`; Gate F line 266. |
| 9 | Persistence / Room history (metadata only, secret-free, history-only delete) | DESIGN + source present, NOT-VERIFIED | `CONTRACTS.md` §7; `data/database/**`; no compiled DAO test evidence (Gate D). |
| 10 | Network monitoring (`registerDefaultNetworkCallback`, no polling) | DESIGN + source present, NOT-VERIFIED; runtime BLOCKED | `CONTRACTS.md` §8; `platform/networking/**`; Gate F line 266. |
| 11 | Permissions & security (allowed set exact; forbidden set absent; no secret logging) | STATIC-VERIFIED (Gate B1 line 66 `PASS`, Gate C line 131 `PASS` — static only); runtime BLOCKED | `CONTRACTS.md` §9; Gate B/C; Gate F line 266. |
| 12 | Device test harnesses (`tests/**`) | STATIC-VERIFIED (files enumerated) with zero executed cases → NOT-VERIFIED overall | `ANDROID/QUALITY_GATE_REPORT.md` Gate D lines 185–194. |
| 13 | Physical-device / cellular verification | BLOCKED | BLK-5, LIM-9. |
| 14 | Desktop / original-client interoperability | BLOCKED | BLK-4, LIM-10. |
| 15 | Measured performance (speedBps/battery/memory/startup) | BLOCKED | LIM-11. |
| 16 | End-to-end successful transfer | BLOCKED | BLK-3, LIM-16. |

---

## 5. What is explicitly NOT claimed

To remove any ambiguity for downstream readers:

- **No** Stage 6 transfer has been executed, observed, or completed.
- **No** Android component has been installed, launched, or foreground-promoted.
- **No** notification has been displayed, no SAF picker shown, no share intent delivered, no network callback transition observed.
- **No** process has been killed and restored; no Doze/low-power behavior measured.
- **No** JVM/Gradle compile or test has produced a passing report in this workspace.
- **No** APK, DEX, or ART execution exists.
- **No** real Stage 4/5 engine is bound to `TransferEngineGateway`.
- **No** interop with Python, original desktop clients, or another Android device has been demonstrated.
- **No** performance number is a measurement; contract fields such as `speedBps` are declared shapes only.

---

## 6. Authoritative count

- Hard blockers: **6** (BLK-1 … BLK-6).
- Register entries: **16** (LIM-1 … LIM-16).
- **Total distinct limitations recorded in this document: 22.**
- Capability rows in §4: **16**, none labelled `PASS`; runtime capabilities are all `BLOCKED — no device`, static ones are `DESIGN` / `STATIC-VERIFIED` / `NOT-VERIFIED` as shown.

This section is authoritative.

---

## 7. Evidence index

1. `AUDIT/STAGE6_EXECUTION_LEDGER.md` §0 lines 7–24 — baseline, two blockers, exact wording.
2. `ANDROID/CONTRACTS.md` lines 5–117 — frozen interface lock; engine-availability rule line 61; device-evidence rule line 117.
3. `wormhole-android-beta/artifacts/stage3_gate_report.md` — DRAFT verdict, open J1/J2 REJECTs, blocked I3/Android interop.
4. `wormhole-android-beta/AUDIT/STAGE4_EXECUTION_LEDGER.md` and `STAGE5_EXECUTION_LEDGER.md` — PENDING task registries, PREREQ-1 PENDING.
5. `adb devices` output captured 2026-11-27 (reproduced verbatim in BLK-5); `which adb` → `/opt/homebrew/bin/adb`; `which emulator` → `emulator not found`; `ls -la ~/.android/avd/` → `kitkat19.ini` only.
6. `printf` of `ANDROID_HOME` and `ANDROID_SDK_ROOT` → both empty; SDK present at `~/.rentledger-toolchain/android-sdk/` per ledger line 19.
7. `app/src/main/kotlin/application/dependency/UnavailableImplementations.kt`, `EngineUnavailableException.kt`, `ContractTypes.kt` — fail-fast seam and ASSUMPTION markers.
8. `ANDROID/QUALITY_GATE_REPORT.md` Gates A–F — static FAILs, OUTSTANDING compile/test gate, all runtime gates BLOCKED.
9. `.agents/skills/android-device-testing/SKILL.md` §2–§4 — required matrices and no-synthesis rule.
10. `git log --oneline` in stage6 and beta — no commits yet.

---

## 12. Integration-lead addendum (2026-11-28)

- **Parallel-ownership type mirrors:** `TransferProgress`, `TransferCoordinator`, `TransferStatus`, `FailureCategory`, `SendRequest`, `ReceiveRequest`, `HistoryQuery`, `TransferRecord`, `EngineOffer`, `EngineSession`, `StreamSource`, `StreamSink`, `PlatformEvent` and `EngineUnavailableException` are declared in up to four packages: canonical `io.wormhole.android.core.api` (A4), app-local `com.wormhole.android.application.dependency` (A1), foreground-local `io.wormhole.android.platform.foreground` (B4), and test fixtures. They do not collide at compile time (different packages) but are semantically divergent. A single canonical source must be chosen in Stage 7; `tools/integrate.py` lists every duplicate with paths. No runtime behavior depends on this divergence in Stage 6 because all transfers fail closed with `ENGINE_UNAVAILABLE`.
- **Gradle toolchain deviation:** CONTRACTS §10 pins Gradle 9.9.2, but AGP 8.7.3 pairs with Gradle 8.x; the wrapper was set to Gradle 8.9. A first full-compile attempt (2026-11-28) failed with a Gradle daemon disappearance (likely memory pressure from concurrent builds by other sessions); a retry with `--max-workers=2 -Xmx1024m` is recorded in the ledger.
- **Concurrent beta Stage 4/5 sources:** source files appeared during Stage 6, but their own build logs report `compile exit=1` (`artifacts/stage4_logs/build4.log`, `artifacts/stage5_logs/baseline_build_final.log`). Stage 6 does not consume them; the fail-closed `ENGINE_UNAVAILABLE` seam is the honest integration behavior.
- **Device/runtime gates remain BLOCKED** — `adb devices` empty; 61 device cases outstanding; no APK/dex/ART run; no physical-device cellular verification.

- **Full static compile NOT GREEN:** `:app:compileDebugKotlin` (Gradle 8.9, AGP 8.7.3, SDK 35) failed in 10m 28s with ~325 diagnostics across 18 files, dominated by a concurrently landed `ProductionBindings.kt` importing an unwired `ui` package (185 errors) and four-package contract-model divergence. No APK/dex/ART run. Fix requires a canonical-package integration-cleanup pass in Stage 7.
