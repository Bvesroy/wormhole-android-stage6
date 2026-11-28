# Stage 7 — UI Performance Results

Owner: J5 (Team J). Workspace: `/Users/bves/Developer/Projects/wormhole-android-stage6/`.
Date: 2026-11-27. Status: **NO MEASUREMENTS EXECUTED — every metric NOT MEASURED / BLOCKED**.

> **Honesty statement.** No profiling trace, no benchmark, no frame-time sample,
> no allocation sample and no startup timing was captured. There is **no device**
> (`adb devices` empty), **no emulator/AVD** (only a stale `kitkat19.ini`, no
> `emulator` binary), **no built APK/AAB** (`find . -name '*.apk' -o -name '*.aab'`
> returned nothing), and **no profiler session** (no Perfetto trace, no Android
> Studio Profiler capture, no `dumpsys` output). Additionally, `./gradlew :ui:test`
> fails during build configuration before benchmarks could compile
> (`UI/UI_TEST_RESULTS.md` §1.2). Every metric below is therefore `NOT MEASURED`;
> any numeric constant shown is a **source-level design constant**, never an
> observed value. There are **zero PASS claims** in this document.
>
> Engine caveat: `BLOCKED_ENGINE_UNAVAILABLE` means no bytes ever move
> (`AUDIT/STAGE7_EXECUTION_LEDGER.md` §0). Even with a device, sustained
> transfer-time UI performance cannot be exercised — only the fail-closed path
> can be measured. That is an additional, independent blocker for any
> "large active transfer" metric.

Grounding: `UI/STAGE7_CONTRACT.md`, `AUDIT/STAGE6_EXECUTION_LEDGER.md` §0,
`ANDROID/PERFORMANCE_RESULTS.md` (Stage 6 precedent, same honest approach).

---

## 1. Preflight evidence (exact commands)

```
$ adb devices
List of devices attached

$ which emulator
emulator not found

$ ls ~/.android/avd/
kitkat19.ini        # stale; no runnable AVD image

$ find . -name '*.apk' -o -name '*.aab'
# (no output)

$ echo "ANDROID_HOME=${ANDROID_HOME:-<unset>} ANDROID_SDK_ROOT=${ANDROID_SDK_ROOT:-<unset>}"
ANDROID_HOME=<unset> ANDROID_SDK_ROOT=<unset>

$ ./gradlew :ui:test --console=plain
# BUILD FAILED — see UI/UI_TEST_RESULTS.md §1.2 for verbatim output
```

---

## 2. Measurement plan (defined, not executed)

These are the exact procedures that would produce real numbers once the
prerequisites are met. **None has been run.**

### 2.1 Prerequisites (currently unmet)
1. Fix Gradle/plugin resolution (see `UI/UI_TEST_RESULTS.md` §3).
2. Physical device or AVD with API 26–35, USB debugging authorized; confirm with
   `adb devices` showing a `device` row.
3. Build an APK:
   ```sh
   export ANDROID_HOME="$HOME/.rentledger-toolchain/android-sdk"
   export ANDROID_SDK_ROOT="$ANDROID_HOME"
   ./gradlew :app:assembleDebug
   ```
4. Capture connectivity proof and install:
   ```sh
   adb devices | tee UI/perf-device-proof.txt
   adb install -r app/build/outputs/apk/debug/app-debug.apk
   ```

### 2.2 Startup / cold start
- `adb shell am force-stop com.wormhole.android`
- `adb shell am start -W -n com.wormhole.android/.application.MainActivity`
- Record `ThisTime` / `TotalTime`; repeat ≥10 launches and report median/p95.
- Trace with `adb shell perfetto ...` or Android Studio Profiler → System Trace;
  inspect `Activity.onCreate` → first `WormholeApp` composition.
- **Current result: NOT MEASURED** (no APK, no device).

### 2.3 Navigation (screen-to-screen transition)
- Espresso/Compose test: time from click on each top-level destination until
  target screen's root node is displayed (`WormholeNavHost`, `AppShell`).
- Also measure back-stack pop and `transfers/{id}` / `settings/{section}` arg
  screens; verify no recomposition storm via `onRoot().printToString()` counts.
- **Current result: NOT MEASURED** (no test executed, no device).

### 2.4 Recomposition count
- Use `androidx.compose.ui.test` semantics dumps or a `Modifier`普查 count with
  `Recomposer` info logging in a debug build; count recompositions per state
  emission (e.g. one coordinator snapshot → expected bounded recomposition).
- Relevant source: `SendViewModel.kt:30-48` (StateFlow + effects),
  `TransfersViewModel.kt`, `motion/AnimatedProgress.kt`.
- **Current result: NOT MEASURED** (no build, no device).

### 2.5 Memory / allocations
- Android Studio Profiler → Memory: record Java/Kotlin allocations during a
  scripted navigation loop over all six top-level screens and 20 state emissions.
- CLI alternative: `adb shell dumpsys meminfo com.wormhole.android` sampled at
  intervals; capture PSS and heap growth after GC.
- Watch for: repeated `UiTransfer` list copies, leaked `SharedFlow` collectors,
  `Channel` growth (`SendViewModel.kt:37-38`).
- **Current result: NOT MEASURED** (no profiler, no device).

### 2.6 Frame time / jank
- `adb shell dumpsys gfxinfo com.wormhole.android framestats` after a scripted
  scroll of history/transfers lists and animated progress
  (`motion/AnimatedProgress.kt:1-259`).
- Report frames >16.7 ms (60 Hz) and >8.3 ms (120 Hz); count janky frames.
- **Current result: NOT MEASURED** (no device).

### 2.7 Large-list behavior
- Seed the fake coordinator with 1k / 10k `UiTransfer` rows and assert lazy-list
  usage (`LazyColumn`) plus scroll frame stats. Contract §3 requires lazy lists
  for large collections; no executed evidence exists.
- **Current result: NOT MEASURED** (harness not built; engine absent means no
  real large history can be produced through production paths).

### 2.8 Search responsiveness (history)
- Drive text input into the history search field; measure time from keystroke to
  updated result list (test dispatcher in local unit tests, `System.nanoTime()`
  instrumentation on device). Test bodies exist in `ViewModelTests.kt:583-616`
  but assert correctness only, not latency, and were **not executed**.
- **Current result: NOT MEASURED**.

### 2.9 State-sync / coordinator propagation latency
- With a real device, emit a coordinator snapshot and measure time until the
  UI renders the corresponding status (progress gating per contract §4).
- Source constants: `WormholeTheme.motion` durations `fast=150ms`,
  `medium=250ms`, `slow=400ms` (contract §2) are **design values, not measured**.
- **Current result: NOT MEASURED** (engine absent; only fail-closed state exists).

---

## 3. Result matrix

| Metric | Method | Result | Evidence / blocker |
|---|---|---|---|
| Cold startup time | §2.2 | **NOT MEASURED** | no APK / no device; gradle config failure |
| Warm startup time | §2.2 | **NOT MEASURED** | same |
| Navigation transition latency per route | §2.3 | **NOT MEASURED** | no instrumented test executed |
| Back-stack pop latency | §2.3 | **NOT MEASURED** | same |
| Recomposition count per state emission | §2.4 | **NOT MEASURED** | no build |
| Heap / PSS growth after navigation loop | §2.5 | **NOT MEASURED** | no profiler |
| Allocation rate during state updates | §2.5 | **NOT MEASURED** | no profiler |
| Frame time / janky-frame count | §2.6 | **NOT MEASURED** | no device |
| Large-list scroll performance (1k/10k rows) | §2.7 | **NOT MEASURED** | no harness run; engine absent |
| History search latency | §2.8 | **NOT MEASURED** | tests not executed; no device |
| Coordinator → UI state-sync latency | §2.9 | **NOT MEASURED** | engine absent (`BLOCKED_ENGINE_UNAVAILABLE`) |
| Battery / energy impact | Stage 6 precedent `ANDROID/PERFORMANCE_RESULTS.md` | **NOT MEASURED** | no device, no `batterystats` capture |

No cell above is `PASS`. No cell contains an observed numeric value.

---

## 4. Source-level constants that are NOT measurements

These exist in code/contract and could be misread as results; they are listed
here explicitly to prevent that:

- Motion durations 150/250/400 ms — `UI/STAGE7_CONTRACT.md` §2; `motion/AnimatedProgress.kt`.
- Spacing 4/8/16/24/32/48 dp, shapes 8/12/20/pill, elevation 0/1/3/6 dp —
  `UI/STAGE7_CONTRACT.md` §2, `UI/DESIGN_SYSTEM.md`.
- Send limits: `SEND_MAX_ITEMS = 100`, `SEND_MAX_ITEM_BYTES = 4 GiB` —
  `send/SendViewModel.kt:19-20`.
- Progress/ETA gating rules — `UI/STAGE7_CONTRACT.md` §4, `model/UiMappers.kt`.
- Test assertions in `ViewModelTests.kt` / `IntegrationContractTests.kt` —
  specified expectations, not executed outcomes (`UI_TEST_RESULTS.md` §1.2).

---

## 5. What would make this PASS

1. Complete §2.1 prerequisites (build fix + device proof).
2. Execute each §2 procedure and write verbatim command output plus timestamps,
   device model and API level into a new dated section of this file.
3. Replace each §3 `NOT MEASURED` with the observed median/p95/count and attach
   trace/artifact paths. Keep the engine caveat: transfer-time metrics remain
   blocked until Stage 4/5 engines compile and publish real progress.
4. Until then, this document is the honest record: **no performance results were
   measured in Stage 7**.
