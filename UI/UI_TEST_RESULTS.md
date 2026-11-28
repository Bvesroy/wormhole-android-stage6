# Stage 7 — UI Test Results

Owner: J5 (Team J). Workspace: `/Users/bves/Developer/Projects/wormhole-android-stage6/`.
Date: 2026-11-27 (J5 authoring); updated 2026-11-28 (integration lead, §0).

## 0. Integration-lead update — tests EXECUTED (2026-11-28)

After the integration lead wired `local.properties`, pinned build-tools 35.0.0, and fixed cross-team compile defects, the JVM test task ran successfully:

```
$ ./gradlew :ui:testDebugUnitTest --no-daemon --console=plain
> Task :ui:testDebugUnitTest
72 tests completed, 13 failed
BUILD FAILED in 5m 10s
```

| Suite | Tests | Passed | Failed | Evidence |
|---|---:|---:|---:|---|
| J3 `IntegrationContractTests` (pure JVM) | 23 | **23** | 0 | `ui/build/test-results/testDebugUnitTest/TEST-com.wormhole.android.ui.IntegrationContractTests.xml` |
| J2 `ViewModelTests` | 49 | **49** | **0** | `.../TEST-com.wormhole.android.ui.ViewModelTests.xml` — after J2 repair |

**Final verified run (2026-11-28, integration lead):** `./gradlew :ui:testDebugUnitTest :app:compileDebugKotlin --no-daemon` → BUILD SUCCESSFUL; XML reports show 23/23 + 49/49, zero failures/errors/skips. `./gradlew :app:assembleDebug` → BUILD SUCCESSFUL (real APK).

Initial J2 failures (13): 5 coroutine-scope leaks (`UncompletedCoroutinesError`), 2 stale state-shape expectations (real parser accepts uppercase/3-word codes; real VM stays `Starting` until events), 6 effect-count assertions mismatched to real ViewModel behavior. Repair delegated to J2 (owner). No production mock data was found; these are test-harness/expectation defects, not production defects. Instrumented (androidTest) tests remain **BLOCKED — no device**.

Status below (J5, 2026-11-27) is retained as the original honest pre-build baseline; §0 supersedes it for JVM tests only.

---

> **Honesty statement.** No test in this repository has been executed successfully.
> `./gradlew :ui:test` failed during build configuration (exact output in §1), so
> **every test case below is recorded as `NOT-YET-RUN`** unless it is a pure static
> observation. Runtime/Compose/instrumented cases additionally require a device
> (`adb devices` is empty; exact output in §1) and are marked `BLOCKED — no device`.
> There are **zero PASS claims** in this document. A test that merely *exists* on
> disk is not a PASS. No number in this document is a fabricated test result.

Grounding: `UI/STAGE7_CONTRACT.md` (binding), `AUDIT/STAGE6_EXECUTION_LEDGER.md` §0,
`AUDIT/STAGE7_EXECUTION_LEDGER.md` §0, `.agents/skills/android-ui-testing/SKILL.md`.

---

## 1. Preflight evidence (exact commands and output)

### 1.1 Device / emulator — none

```
$ adb devices
List of devices attached

$ which adb
/opt/homebrew/bin/adb

$ ls -la ~/.android/avd/
total 8
drwxr-xr-x   3 bves  staff    96 20 Nov 20:51 .
drwxr-x---  12 bves  staff   384 21 Oct 12:52 ..
-rw-r--r--   1 bves  staff   110 21 Oct 12:52 kitkat19.ini

$ which emulator
emulator not found

$ echo "ANDROID_HOME=${ANDROID_HOME:-<unset>} ANDROID_SDK_ROOT=${ANDROID_SDK_ROOT:-<unset>}"
ANDROID_HOME=<unset> ANDROID_SDK_ROOT=<unset>
```

No line in `adb devices` has a second field of `device`; no runtime Android case
may be claimed. The SDK exists at `~/.rentledger-toolchain/android-sdk/` but is
not exported into the environment.

### 1.2 Build / test command — failed before any test ran

```
$ cd /Users/bves/Developer/Projects/wormhole-android-stage6
$ export ANDROID_HOME="$HOME/.rentledger-toolchain/android-sdk"
$ export ANDROID_SDK_ROOT="$ANDROID_HOME"
$ ./gradlew :ui:test --offline --console=plain
FAILURE: Build failed with an exception.
* What went wrong:
Plugin [id: 'org.jetbrains.kotlin.plugin.compose', version: '2.0.21', apply: false]
was not found in any of the following sources:
  - Gradle Core Plugins ...
  - Included Builds ...
  - Plugin Repositories (could not resolve plugin artifact
    'org.jetbrains.kotlin.plugin.compose:org.jetbrains.kotlin.plugin.compose.gradle.plugin:2.0.21')
BUILD FAILED in 1s
```

Online retry (without `--offline`) also failed, after 4m27s, on Google Maven TLS
handshake while resolving AGP 8.7.3 artifacts (`apksig`, `manifest-merger`,
`apkzlib`, `javawriter`): `Remote host terminated the handshake`. `BUILD FAILED`.

**Consequence:** no `:ui:test` task executed; no local JVM test emitted a result.
Gradle wrapper is pinned to 8.9 (`gradle/wrapper/gradle-wrapper.properties`);
the online failure log references Gradle 9.9.2 docs from the plugin resolver,
another integration inconsistency tracked by the integration lead. Until the
build is fixed, all test statuses below remain `NOT-YET-RUN` / `BLOCKED`.

### 1.3 Test files present on disk (presence, not execution)

| File | Author | `@Test` count | Run status |
|---|---|---:|---|
| `UI/src/test/kotlin/com/wormhole/android/ui/ViewModelTests.kt:1-898` | J2 | 49 (`grep -c '@Test'`) | NOT-YET-RUN (build blocked) |
| `UI/src/test/kotlin/com/wormhole/android/ui/IntegrationContractTests.kt:1-528` | J3 | 23 (`grep -c '@Test'`) | NOT-YET-RUN (build blocked) |
| `UI/src/androidTest/kotlin/com/wormhole/android/ui/VisualRegressionTests.kt:1-325` | J4 | 4 (`grep -c '@Test'`) | BLOCKED — no device (instrumented) |
| J1 Compose UI/navigation screen tests | J1 | 0 files found | NOT-YET-RUN — no test file on disk |

J2's own header declares the honest scope limitation: only `SendViewModel` and
`TransfersViewModel` exist on disk at write time; ReceiveViewModel /
HistoryViewModel / SettingsViewModel are contract-type tests with in-memory
fakes (`ViewModelTests.kt:62-85`). J3 explicitly mirrors the coordinator seam
locally because no compiled implementation is available in `:ui`
(`IntegrationContractTests.kt:37-51`). J4 explicitly records `BLOCKED — no device`
(`VisualRegressionTests.kt:57-60`).

---

## 2. Required test category matrix

Legend: `PASS` = observed successful command output (none here); `FAIL` = observed
failure (none claimed as test failure — build config failure is recorded in §1);
`BLOCKED — no device` = requires Android runtime; `NOT-YET-RUN` = test exists or is
specified but has not executed; `NO TEST FILE` = no test covers it on disk.

| # | Category | Status | Evidence command / file | Notes (honest scope) |
|---|---|---|---|---|
| 1 | Navigation (routes, back stack, deep link, unknown args) | **NOT-YET-RUN / NO TEST FILE** | `Routes.kt:47-85`, `WormholeNavHost.kt`, `AppShell.kt`; J1 file absent | Route strings and deep-link template exist, but no Compose navigation test executed. Deep-link secret never logged is a code-level rule (`Routes.kt:31-32,65-68`), not a verified runtime result. |
| 2 | ViewModel state/effect contracts | **NOT-YET-RUN** | `UI/src/test/.../ViewModelTests.kt:96-433` (49 `@Test`); `./gradlew :ui:test` failed §1.2 | Tests cover SendViewModel + TransfersViewModel directly; Receive/History/Settings via declared contract types + fakes (`ViewModelTests.kt:62-85`). No executed result. |
| 3 | Send workflow (selection → confirming → starting) | **NOT-YET-RUN** | `ViewModelTests.kt:96-172` (5 tests), `SendViewModel.kt:1-322` | Selection validation, dedup, 4 GiB limit, confirm/back transitions asserted in source but not executed. |
| 4 | Send code / connection state (no fabricated code) | **NOT-YET-RUN** | `ViewModelTests.kt:174-189`, `ConnectionScreen.kt`, `WormholeCodeDisplay.kt` | Test asserts `code == null` on begin acceptance; no live code because engine absent (contract §0.3). |
| 5 | Receive code entry / validation | **NOT-YET-RUN** | `ViewModelTests.kt:439-497` (4 tests), `IntegrationContractTests.kt:473-483`, `CodeEntryScreen.kt:1-440` | Grammar accepts canonical codes, rejects malformed, never echoes input. Expired session is a declared error type, not an engine outcome. |
| 6 | QR encode/scan (alternate representation only) | **NOT-YET-RUN** | `IntegrationContractTests.kt:459-527` (4 tests), `QrEncoder` referenced at `:12` | Tests assert deterministic matrix from raw code bytes and `null` for overlong input. Camera/scan runtime is `BLOCKED — no device`; contract §0.12/§0.13. |
| 7 | File selection (SAF, limits, duplicate keys) | **NOT-YET-RUN** | `ViewModelTests.kt:112-141`, `FileSelectionScreen.kt:1-520` | Validation constants `SEND_MAX_ITEMS`/`SEND_MAX_ITEM_BYTES` at `SendViewModel.kt:19-20`. SAF picker requires device → `BLOCKED — no device` for real URIs. |
| 8 | Incoming offers (accept/reject) | **NOT-YET-RUN / NO TEST FILE** | `IntegrationContractTests.kt:151-152` (fake methods only); no dedicated offer test | Fake coordinator returns `false` for accept/reject honestly; no real offer path test. |
| 9 | Progress (bar/ETA gating, no fake bytes) | **NOT-YET-RUN** | `ViewModelTests.kt:503-558` (6 tests), `IntegrationContractTests.kt:391-424`, `UiMappers.kt` | Rules: bar only when `bytesTotal > 0` and status TRANSFERRING/COMPLETED; ETA only with positive speed + remaining. Contract §4. |
| 10 | Completion / verification state | **NOT-YET-RUN** | `ViewModelTests.kt:371-405` (open guard), `IntegrationContractTests.kt:391-453` | Completion is a declared mapped state only; engine absent means no real COMPLETED event (`BLOCKED_ENGINE_UNAVAILABLE`, ledger §0). |
| 11 | Cancellation | **NOT-YET-RUN** | `ViewModelTests.kt:262-273` (`send_cancel_calls_coordinator_and_resets_selection`), `:336-346` (`transfers_begin_and_cancel_delegate_to_coordinator`) | Delegation asserted in test source; not executed. |
| 12 | Failure mapping / one-shot effects | **NOT-YET-RUN** | `IntegrationContractTests.kt:289-368`, `ViewModelTests.kt:230-260,407-420,734-749` | Mapping totality and non-replay semantics specified; not executed. |
| 13 | History (list/search/filter/sort/detail) | **NOT-YET-RUN** | `ViewModelTests.kt:583-667` (5 tests), `HistoryDetailScreen.kt:1-489`, `HISTORY_INTERFACE.md` | Tests derive over local fake rows, not a real repository/DB. |
| 14 | Settings (persistence, diagnostics, banner) | **NOT-YET-RUN** | `ViewModelTests.kt:673-728` (4 tests), `SettingsStore`/`SettingsUiState` referenced | Fake repository round-trip; no real DataStore test executed. |
| 15 | Theme (light/dark/system, accent) | **NOT-YET-RUN** | `ViewModelTests.kt:673-699,725-728`, `VisualRegressionTests.kt:188-207`, `theme/Color.kt`, `theme/Type.kt` | State round-trip asserted in test source; rendered theme screenshots require device → `BLOCKED — no device`. |
| 16 | Accessibility (semantics, contrast, targets, TalkBack) | **NOT-YET-RUN / NO TEST FILE** | `AccessibilityTokens.kt:1-298`, `.agents/skills/android-accessibility/SKILL.md` | Static tokens exist; no Compose semantics/contrast assertions executed; TalkBack manual = `BLOCKED — no device`. |
| 17 | Resizing / WindowSize classes / config change | **NOT-YET-RUN** | `VisualRegressionTests.kt:209-220`, `AppShell.kt`, `navigation/Arguments.kt`, `.agents/skills/android-responsive-design/SKILL.md` | Instrumented test at both widths exists but cannot run; config-change state restoration not tested by any executed case. |
| 18 | Configuration changes (rotation, process death) | **NOT-YET-RUN / NO TEST FILE** | `Arguments.kt:1-142`, `ViewModelTests.kt:275-285` (restore-from-coordinator, not config change) | Restore-on-init is covered in source; rotation/process-death behavior = `BLOCKED — no device`. |

---

## 3. What would make these PASS

1. Integration lead fixes build configuration so `./gradlew :ui:test` configures:
   resolve `org.jetbrains.kotlin.plugin.compose:2.0.21` and AGP 8.7.3 artifacts
   (or vendor them / pin a compatible Gradle + plugin combination).
2. Execute and capture output:
   ```sh
   export ANDROID_HOME="$HOME/.rentledger-toolchain/android-sdk"
   export ANDROID_SDK_ROOT="$ANDROID_HOME"
   ./gradlew :ui:test --console=plain | tee UI/UI_TEST_RESULTS.local-run.log
   ```
3. Provide a device/AVD, verify `adb devices` lists `device`, then run:
   ```sh
   ./gradlew :ui:connectedAndroidTest --console=plain
   ```
   and update this document with verbatim output and per-case statuses.
4. J1 must add the missing Compose UI tests for navigation/categories 1, 8, 15–18;
   J2/J3 tests must be upgraded to construct real ViewModels once D4/F4/G5 land.

No status in this document may be changed to PASS without the corresponding
command output captured under §1 or a new, dated evidence section.
