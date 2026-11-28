# Stage 6 — Performance & Battery Results

Workspace: `/Users/bves/Developer/Projects/wormhole-android-stage6/`
Owner: Team J, agent J2 (exclusive ownership of this file only).
Date: 2026-11-27.

## 0. Status: NO MEASUREMENTS WERE EXECUTED — ALL METRICS NOT MEASURED

> **Explicit statement:** No performance or battery measurement was executed in the
> production of this document. There was **no Android device** (`adb devices`
> returned an empty device list), **no emulator/AVD** (ledger §0: only a stale
> `kitkat19.ini`, no `emulator` binary), **no APK/AAB was built** (search for
> `*.apk` / `*.aab` under the workspace returned nothing), and **no profiler
> trace was captured** (no Perfetto trace, no Android Studio Profiler session,
> no `dumpsys batterystats` output, no systrace).
>
> Consequently **every metric in §3 is marked `NOT MEASURED`**. No number in this
> document is an observed value. Where a numeric bound appears (e.g. 64 KiB,
> 5 Hz, 200 ms, 10 min) it is a **design-level constant from source code or from
> `ANDROID/CONTRACTS.md`**, never a measured result. This file does not claim any
> gate is `PASS`; the runtime gates remain `BLOCKED — no device` per ledger §0
> and `ANDROID/CONTRACTS.md` §10 ("No Android runtime test may be claimed without
> `adb devices` evidence in `ANDROID/DEVICE_TEST_RESULTS.md`").

Grounding:
- `AUDIT/STAGE6_EXECUTION_LEDGER.md` §0 — honest baseline (no device, no engine).
- `ANDROID/CONTRACTS.md` §§3–5, 7–8, 10 — frozen notification, persistence,
  network, and evidence rules.

---

## 1. Measurement methodology that WOULD be used (defined, not executed)

The procedures below are the exact methodology and commands to run **once a
device and a built APK are available**. They are recorded now so that a later
measurement is reproducible and so that the absence of evidence is unambiguous.
Nothing in this section has been run.

### 1.1 Prerequisites (both currently unmet)

1. A physical device or AVD with API 26–35, USB debugging authorized.
2. A built, signed debug APK:
   ```sh
   cd /Users/bves/Developer/Projects/wormhole-android-stage6
   export ANDROID_HOME="$HOME/.rentledger-toolchain/android-sdk"
   export ANDROID_SDK_ROOT="$ANDROID_HOME"
   ./gradlew :app:assembleDebug
   ```
   (Toolchain path from ledger §0. `ANDROID_HOME`/`ANDROID_SDK_ROOT` are unset
   in the current environment.)
3. Device connectivity proof (must be captured into
   `ANDROID/DEVICE_TEST_RESULTS.md` before any runtime claim):
   ```sh
   adb devices
   adb install -r app/build/outputs/apk/debug/app-debug.apk
   ```
4. **Engine caveat:** per ledger §0 and `ANDROID/CONTRACTS.md` §2 the Stage 4
   transit and Stage 5 transfer engines are not implemented; the app publishes
   `BLOCKED_ENGINE_UNAVAILABLE` and transfers no bytes. Real streaming
   throughput, DB write-count under an active transfer, and sustained wake-lock
   behaviour therefore **cannot be exercised end to end** even with a device.
   The commands below are valid once an engine exists; until then they will
   only capture the fail-closed path (no bytes, one terminal state update).

### 1.2 Android Studio Profiler — CPU / memory / energy overview

- Open Android Studio → Profiler → select the running app process.
- Record a CPU profile during an ATTEMPTED active transfer (currently the
  fail-closed `ENGINE_UNAVAILABLE` path) and export the capture.
- Equivalent CLI capture (Perfetto, §1.3) is preferred for reproducibility.
- What would be read: total CPU time, main-thread jank, allocation rate, and
  the Energy profiler's coarse "power" estimate over the capture window.
- **Current evidence:** no Profiler session exists; these readings are
  `NOT MEASURED`.

### 1.3 Perfetto traces — scheduling, CPU, wakelocks, notifications

Start a trace with the categories needed for the metrics in §3:

```sh
adb shell perfetto \
  -c - --txt \
  -o /data/misc/perfetto-traces/stage6.perfetto-trace <<'EOF'
buffers { size_kb: 63488 fill_policy: RING_BUFFER }
data_sources {
  config {
    name: "linux.ftrace"
    ftrace_config {
      ftrace_events: "sched/sched_switch"
      ftrace_events: "power/wake_lock"
      ftrace_events: "power/wake_unlock"
      ftrace_events: "power/suspend_resume"
      ftrace_events: "dmabuf/dmabuf_total_status"
    }
  }
}
data_sources { config { name: "linux.process_stats" } }
duration_ms: 120000
EOF
adb pull /data/misc/perfetto-traces/stage6.perfetto-trace ./stage6.perfetto-trace
```

Derived queries (run in the Perfetto UI SQL console, or via `trace_processor`):

```sh
# Wake-lock total held time from the ftrace power events.
trace_processor_shell ./stage6.perfetto-trace \
  --query "SELECT SUM(dur)/1e6 AS wakelock_ms FROM instant WHERE name IN ('wake_lock','wake_unlock');"

# Main-thread scheduling / CPU time per thread for the app process.
trace_processor_shell ./stage6.perfetto-trace \
  --query "SELECT tid, SUM(dur)/1e6 AS cpu_ms FROM sched_slice GROUP BY tid ORDER BY cpu_ms DESC LIMIT 20;"
```

A simpler UI path: `adb shell am start -a android.intent.action.MAIN ...`, then
Android Studio → Profiler → **Energy** + **CPU** while exercising the app.

**Current evidence:** no Perfetto trace file exists in the workspace; every
Perfetto-derived metric in §3 is `NOT MEASURED`.

### 1.4 Battery stats & power profile — battery drain attribution

Reset stats, charge to a known level, unplug, run a fixed scenario, then dump:

```sh
adb shell dumpsys batterystats --reset
# ... exercise scenario (do NOT charge) for a fixed interval, e.g. 30 min ...
adb shell dumpsys batterystats --charged   # or --uncharged for an unplugged run
adb shell dumpsys batterystats --checkin > batterystats-checkin.txt

# Per-app power estimate; "Estimated power use (mAh)" block, UID <app-uid>.
adb shell dumpsys batterystats | grep -A 30 "Estimated power use"
adb shell dumpsys package io.wormhole.android | grep -i "userId="

# Device power profile constants (CPU/clocks, Wi-Fi/cellular, screen buckets).
adb shell dumpsys power | grep -i "mWakefulness\|Wake Locks\|wakefulness"
adb pull /system/framework/framework-res.apk /tmp/framework-res.apk
aapt dump xmltree /tmp/framework-res.apk res/xml/power_profile.xml > power_profile.xml
```

`dumpsys batterystats` reports **estimated** drain from the device
`power_profile.xml` model; it is not a direct current measurement. For direct
measurement a Monsoon power monitor (or equivalent) on a rooted device with the
battery removed would be required — none was available.

**Current evidence:** no `batterystats` output and no `power_profile.xml` were
captured; battery drain is `NOT MEASURED`.

### 1.5 64 KiB streaming throughput (design bound, not measured)

The stream adapters use a single fixed 64 KiB buffer (`BUFFER_SIZE = 64 * 1024`
in `platform/storage/StreamSources.kt`, CONTRACTS §4 line 81). Once an engine
exists, throughput would be measured by instrumenting the `onProgress`
callback or by reading Perfetto CPU time for the streaming threads:

```sh
# Count progress callbacks by injecting a counting onProgress in a JVM test
# (no device needed) — this measures CALL COUNT, not wall-clock throughput:
#   ./gradlew :app:testDebugUnitTest --tests '*BoundedStream*'

# On-device elapsed-time + bytes for a known file:
adb shell am broadcast -a io.wormhole.android.MEASURE_STREAM --ei size_bytes 134217728
adb logcat -d -s WormholePerf:I | grep -E "bytes=|elapsed_ms="
# throughput_bps = bytes / (elapsed_ms / 1000)
```

**Current evidence:** no engine, no on-device run — throughput is
`NOT MEASURED`. The only defensible statements about the 64 KiB buffer are
static (§2).

### 1.6 Database write count

Room writes are NOT emitted per progress tick in this design: the coordinator
calls `repository.updateStatus(id, status, failure)` only on state transitions
(`platform/foreground/TransferCoordinatorImpl.kt`, `update(...)`), so a transfer
should produce a small, bounded number of writes (create + terminal + explicit
user actions), NOT one per 64 KiB chunk. Methodology once a device exists:

```sh
# Enable SQLite statement tracing in a debuggable build (Room setQueryCallback)
# or use Perfetto's sqlite data source:
adb shell perfetto -c - --txt -o /data/misc/perfetto-traces/db.perfetto-trace <<'EOF'
data_sources { config { name: "android.sqlite" } }
duration_ms: 120000
EOF
adb pull /data/misc/perfetto-traces/db.perfetto-trace ./db.perfetto-trace
trace_processor_shell ./db.perfetto-trace \
  --query "SELECT sql, COUNT(*) AS n FROM sqlite_statement WHERE sql LIKE '%transfer_records%' GROUP BY sql;"

# Direct DB side check after a scenario:
adb shell sqlite3 /data/data/io.wormhole.android/databases/wormhole_history.db \
  "SELECT COUNT(*) FROM transfer_records;"
```

**Current evidence:** no trace, no on-device DB observation — DB write count is
`NOT MEASURED`. §2 states only the design-level write policy.

### 1.7 Notification update count and rate (<= 5 Hz contract)

`NotificationPolicy.MIN_INTERVAL_MS = 200L` and `decide(...)` dedupes +
throttles; terminal states bypass the throttle but are deduped. Methodology:

```sh
# Instrument the injected NotificationSink fake in a JVM test to count posts:
./gradlew :app:testDebugUnitTest --tests '*NotificationUpdateManager*'

# On-device: count posts to the channel during a timed window via dumpsys:
adb shell dumpsys notification --noredact | \
  grep -A 40 "io.wormhole.android" > notification-dump.txt
# Or hook NotificationManagerService via Perfetto/Manifestate and count
# enqueueNotification calls with timestamps; rate = count / window_seconds.
```

Acceptance predicate (defined, not evaluated): posts to `transfer_progress`
during an active transfer <= 5 per second, averaged over any 1 s window,
excluding one terminal alert.

**Current evidence:** no device, no notification dump — notification rate is
`NOT MEASURED`. The 5 Hz / 200 ms values are design constants, not observations.

### 1.8 Wake-lock duration

Wake locks are **not acquired on transfer start**; they are acquired only via an
explicit `acquireWakeLock()` call on `TransferServiceResources`, capped at
`DEFAULT_WAKE_LOCK_TIMEOUT_MS = 10 * 60 * 1000L` (10 min), and released on every
terminal state and on `close()`. Methodology:

```sh
# Current held locks (note: dump shows system + app locks):
adb shell dumpsys power | grep -i -A 20 "Wake Locks"
# Kernel-side wake-lock timeline (source "power/wake_lock" in §1.3 trace):
trace_processor_shell ./stage6.perfetto-trace \
  --query "SELECT name, ts/1e9 AS start_s, dur/1e6 AS dur_ms FROM instant \
           WHERE name IN ('wake_lock','wake_unlock') ORDER BY ts;"
# Expected result for this design: zero app wake-lock acquisitions unless an
# explicit call is made; any acquisition is bounded to <= 600000 ms.
```

**Current evidence:** no `dumpsys power` capture and no trace — wake-lock
duration is `NOT MEASURED`. The 10-min cap is a design constant.

### 1.9 Coroutine overhead

The app uses a `SupervisorJob`-backed `CoroutineScope` in
`TransferServiceResources` (one per Service instance) and a separate coordinator
scope on `Dispatchers.Default` with `MutableStateFlow` + `MutableSharedFlow`
(`extraBufferCapacity = 64`) in `TransferCoordinatorImpl`. `emit(...)` uses
`tryEmit` first and falls back to a `scope.launch` only on failure. Overhead
would be measured as: dispatcher thread count, number of coroutines created per
transfer, and allocation rate attributable to coroutine machinery.

```sh
# Thread count / dispatcher parallelism while app is running:
adb shell ps -T -p $(adb shell pidof io.wormhole.android)
# Allocation rate from Android Studio Profiler "Allocations" record, or Perfetto:
adb shell perfetto -c - --txt -o /data/misc/perfetto-traces/alloc.perfetto-trace <<'EOF'
data_sources { config { name: "android.heap" } }
duration_ms: 60000
EOF
```

**Current evidence:** no Profiler allocation capture — coroutine overhead is
`NOT MEASURED`.

---

## 2. Design-level mitigations actually implemented (static, verifiable in source)

These are **code-level facts** that reduce performance/battery risk. They are
not measurements. Each is cited to a file path in this workspace.

| # | Mitigation | Implemented in (path) | Static evidence | Runtime verification |
|---|---|---|---|---|
| M1 | **Notification throttle <= 5 Hz, dedupe on change, terminal states exempt from throttle but deduped.** `MIN_INTERVAL_MS = 200L`; `isMaterialChange`, `isThrottled`, `decide`; posted-state keyed by transfer id in `ConcurrentHashMap`; no logging in the manager. | `platform/notifications/NotificationUpdateManager.kt` (lines 77–186, 215–295); channel policy in `platform/notifications/TransferNotificationBuilder.kt`; action extras in `platform/notifications/NotificationActionReceiver.kt` | §5 contract honored in source; JVM-fakeable `NotificationSink`. | NOT MEASURED (no device / no dump). |
| M2 | **Bounded 64 KiB streaming buffers, one reusable `ByteArray` per stream, no whole-file accumulation.** `BUFFER_SIZE = 64 * 1024`; `BoundedInputStream`/`BoundedOutputStream` cap caller lengths to the buffer and split large writes; tree entries streamed one at a time. | `platform/storage/StreamSources.kt` (lines 35–36, 267–355, 403–533); SAF grant handling in `platform/storage/DocumentManager.kt` and `platform/storage/DownloadsDestination.kt` | CONTRACTS §4 line 81; static read confirms single allocation reused. | NOT MEASURED (no engine / no trace). |
| M3 | **No polling for connectivity.** Exactly one `registerDefaultNetworkCallback`; `NetworkMonitor` documents zero `Timer`/`Handler`/`delay`/`while` loops; publishes only DISTINCT snapshots so a chatty platform cannot flood consumers. | `platform/networking/NetworkMonitor.kt` (lines 13–52, 221–355); contract §8 in `ANDROID/CONTRACTS.md` | Callback-driven only, idempotent `start`/`stop`; no log statements. | NOT MEASURED (no device). |
| M4 | **No unnecessary wake locks.** Wake lock is optional/injected, acquired ONLY by explicit `acquireWakeLock()`, double-acquire guarded by `AtomicBoolean`, 10-min timeout cap, released on every terminal state, on unexpected job failure, and on `close()`. | `platform/foreground/TransferServiceResources.kt` (lines 75–96, 141–191); `WakeLockHandle` seam lines 33–45 | Static: no unconditional acquisition path exists. | NOT MEASURED (no `dumpsys power`). |
| M5 | **Deferred maintenance via WorkManager only — no WorkManager as transport owner.** `BackgroundPolicy.evaluate` emits `ScheduleMaintenance` only when no transfer is active; transport is owned solely by the `dataSync` FGS. No WorkManager dependency in build contract. Retention plan is pure and produces only ids. | `app/src/main/kotlin/application/lifecycle/BackgroundPolicy.kt` (lines 43–49, 73–76, 160–194); `data/history/HistoryPruner.kt` (lines 5–18, 123–189); `ANDROID/ANDROID_ARCHITECTURE.md` ADR-004; `ANDROID/CONTRACTS.md` §3 | Static: WorkManager never carries a socket/session; maintenance gated on `hasActiveTransfer == false`. | NOT MEASURED (no device). |
| M6 | **Bounded concurrency / no duplicate jobs.** `SupervisorJob` isolates sibling failures; `register()` refuses a second live job per transfer id; `close()` is the single idempotent teardown; `MutableSharedFlow(extraBufferCapacity = 64)` bounds event buffering; `tryEmit` avoids an extra launch on the common path. | `platform/foreground/TransferServiceResources.kt` (lines 62–133); `platform/foreground/TransferCoordinatorImpl.kt` (lines 196–205, 398–416) | Static: idempotency guards and bounded buffer present in source. | NOT MEASURED. |
| M7 | **Bounded, deferred DB writes (metadata only).** History writes occur on state transitions via `repository.updateStatus` — not per progress chunk — and the entity carries only 12 metadata columns with three indexes (`status`, `startedAt`, `direction`). Pruning is a pure, bounded plan over history ids only; deleting history never touches user files. | `platform/foreground/TransferCoordinatorImpl.kt` (lines 151–165, 360–383); `data/database/TransferRecordEntity.kt` (lines 11–40); `data/history/HistoryPruner.kt` (lines 53–68, 123–189); `ANDROID/CONTRACTS.md` §7 | Static write-policy fact; not a count. | NOT MEASURED (no trace). |
| M8 | **No unnecessary foreground work.** FGS is kept only while a transfer is active; idle/battery-optimized states stop FGS and prefer deferred maintenance; no `BOOT_COMPLETED` receiver (Android 15 restriction); no `shortService`/`specialUse` misuse. | `app/src/main/kotlin/application/lifecycle/BackgroundPolicy.kt` (lines 11–60, 160–194); `app/src/main/AndroidManifest.xml`; `ANDROID/APPLICATION_LIFECYCLE.md` | Static decision table (12 rows) with `StopFgs` on idle. | NOT MEASURED (no device). |
| M9 | **Fail-closed engine path avoids wasted work.** With no Stage 4/5 engine, `begin(id)` publishes `BLOCKED_ENGINE_UNAVAILABLE` and no bytes/sockets are created; no fake progress stream that would drive CPU/notification load. | `platform/foreground/TransferCoordinatorImpl.kt` (lines 19–38, 300–316); `app/src/main/kotlin/application/dependency/EngineUnavailableException.kt`; `ANDROID/CONTRACTS.md` §2 | Static; ledger §0. | NOT MEASURED. |

---

## 3. Metric table — all NOT MEASURED

| Metric | Method (§1) | Result |
|---|---|---|
| CPU time / main-thread jank during transfer | §1.2 / §1.3 | **NOT MEASURED** — no APK built, no Profiler/Perfetto capture; only fail-closed path exists |
| Allocation rate / coroutine overhead | §1.9 | **NOT MEASURED** — no Profiler allocation capture |
| 64 KiB streaming throughput (bytes/s) | §1.5 | **NOT MEASURED** — no engine, no on-device run; 64 KiB is a design buffer size, not a result |
| Room DB write count per transfer | §1.6 | **NOT MEASURED** — no sqlite/perfetto trace; design writes only on state change |
| Notification updates per second (<= 5 Hz) | §1.7 | **NOT MEASURED** — no device dump; 200 ms / 5 Hz are design constants |
| Wake-lock held duration (ms) | §1.4 / §1.8 | **NOT MEASURED** — no `dumpsys power` / trace; 10-min cap is a design constant |
| Battery drain (mAh) / power attribution | §1.4 | **NOT MEASURED** — no `dumpsys batterystats` or `power_profile.xml`; no Monsoon |
| Network-callback wakeups / polling count | §1.3 / M3 | **NOT MEASURED** — static: no polling exists in `NetworkMonitor.kt` |

---

## 4. What would unblock these measurements

1. Build an APK and attach a device/emulator; record `adb devices` evidence in
   `ANDROID/DEVICE_TEST_RESULTS.md` (required by CONTRACTS §10).
2. Implement/attach the Stage 4 transit and Stage 5 transfer engines (ledger §0)
   so a real streaming path exists; otherwise measurements capture only the
   fail-closed `ENGINE_UNAVAILABLE` state.
3. Run §1.2–§1.9 and write observed values **with timestamps, device model,
   APK hash, and command output** into this file, replacing each `NOT MEASURED`
   cell. Until then this file deliberately contains no invented numbers.

## 5. Change log

- 2026-11-27 (J2): Created. Methodology defined; no execution possible (no
  device, no APK, no traces); all metrics marked `NOT MEASURED`; design-level
  mitigations cited to source paths.
