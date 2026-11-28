# Stage 7 — Send Crash Fix (2026-11-28)

## Incident

Reported: "when I click send after selecting file, app quits".

Captured crash on the arm64 emulator (`com.wormhole.android`, PID 2226):

```
FATAL EXCEPTION: DefaultDispatcher-worker-1
java.lang.IllegalArgumentException: No enum constant
    com.wormhole.android.ui.send.SendStatus.PREPARING
  at java.lang.Enum.valueOf(Enum.java:300)
  at com.wormhole.android.ui.send.SendStatus.valueOf(Unknown Source:2)
  at io.wormhole.android.application.integration.ProductionBindings.toSendSnapshot(ProductionBindings.kt:204)
  at io.wormhole.android.application.integration.ProductionBindings$send$1$special$$inlined$map$1$2.emit
  at kotlinx.coroutines.flow.StateFlowImpl.collect
  at kotlinx.coroutines.DispatchedTask.run
  at kotlinx.coroutines.scheduling.CoroutineScheduler$Worker.runWorker
```

## Reproduction path (source)

1. `SendFlowHost` → `SendViewModel.confirmAndStart` (`ui/.../send/SendViewModel.kt:97`) calls `createSend`.
2. `ProductionBindings.send().createSend` delegates to `TransferCoordinatorImpl.createSend`
   (`platform/foreground/TransferCoordinatorImpl.kt:236`).
3. `create()` publishes the first snapshot with `TransferStatus.QUEUED` synchronously
   (`TransferCoordinatorImpl.kt:289-312`).
4. The send adapter collects `coordinator.transfers` and maps every snapshot through
   `toSendSnapshot` on `Dispatchers.Default` (`ProductionBindings.kt:65-69`, `:51`).

## Root cause

`toSendSnapshot` round-tripped an already-collapsed presentation enum back into the send contract:

```kotlin
SendStatus.valueOf(UiMappers.transferStatus(p.status.name).name)
```

`UiMappers.transferStatus` folds several engine states onto `UiTransferStatus`
(`QUEUED → PREPARING`, `NEGOTIATING → CONNECTING`, ...; `ui/.../model/UiMappers.kt:14-26`).
`PREPARING` does not exist on `SendStatus`, so the first `QUEUED` snapshot threw
`IllegalArgumentException` inside the Flow collector and killed the process.

## Fix

New `app/src/main/kotlin/application/integration/SendContractMappers.kt`:

- Exhaustive `TransferStatus → SendStatus` and `FailureCategory → SendFailure` `when`
  mappings (1:1 mirrors of the frozen coordinator enums). A new enum constant on either
  side is now a compile error — the runtime `valueOf` path is gone.
- `TransferProgress → SendSnapshot` now also carries `failure`, `detail` and `code`
  (previously dropped), so FAILED transfers show the real reason instead of defaults.
- `ProductionBindings.toSendEvent` uses the same exhaustive error mapping instead of
  `SendFailure.valueOf(...)`.

Secondary correctness fix in `ui/.../send/SendViewModel.kt:218`: engine `QUEUED` now maps to
`ConnectionPhase.GENERATING_CODE` ("Preparing a secure code…") instead of
`WAITING_FOR_PEER`. QUEUED means "transfer created, code not allocated yet"; the old
mapping could render the code card with `code = null`, whose fallback copy incorrectly
claims the engine is unavailable. `WAITING_FOR_PEER` remains for `WAITING_FOR_ACCEPT`.

## Regression tests

- `app/src/test/kotlin/io/wormhole/android/application/integration/SendContractMappersTest.kt`
  (7 tests): enum mirror equality, same-name mapping for every status and failure
  category, `QUEUED` stays `QUEUED` (the exact pre-fix crash), snapshot construction for
  every status, and failure/detail/code pass-through.
- `UI/src/test/kotlin/com/wormhole/android/ui/ViewModelTests.kt`: new
  `send_queued_snapshot_shows_code_preparing_not_waiting`.

## Verification evidence

- Clean build: `./gradlew clean :app:assembleDebug :app:testDebugUnitTest :ui:testDebugUnitTest`
  → `BUILD SUCCESSFUL`, 91 JVM tests, 0 failures / 0 errors.
- Swarm deterministic quality gate
  (`SWARM_ROOT/tools/quality_gate.py --test-report … --build-metrics … --artifact …`)
  → `VERDICT: PASS` (tests PASS 91/91, build PASS, artifact PASS).
- Emulator end-to-end (cold start after reinstall): Home → Send → Files → select
  `send_crash_test.txt` → Continue → Start transfer → confirm.
  - Process PID stayed alive (`pid_before == pid_after`); `topResumedActivity` remained
    `MainActivity`.
  - `logcat -b crash` empty; zero `FATAL EXCEPTION` / `IllegalArgumentException` matches.
  - Real state reached: wormhole code `9-eskimo-chairlift`, "Waiting for the recipient to
    enter this code…".
  - Cancel from the connection screen returned to the (empty) file-selection screen with
    the process still alive.
- Artifact: `app/build/outputs/apk/debug/app-debug.apk`
  (22,046,413 bytes,
  SHA-256 `8ce285c2df42a888f566338ed48e7de0624c7c5cf68ec729f60aa07c6d2de440`).

Changed files (SHA-256):

| File | SHA-256 |
|---|---|
| `app/src/main/kotlin/application/integration/SendContractMappers.kt` | `6e4b85f5a04886158af190eb74854aac1cc2de87092e6b82fc115e18c7eb65ba` |
| `app/src/main/kotlin/application/integration/ProductionBindings.kt` | `f5d9909dfad309d802da628a021481742f78df1ee5e6d0c0adf1c748a7f5cacb` |
| `app/src/test/kotlin/io/wormhole/android/application/integration/SendContractMappersTest.kt` | `0db81ea1af937ec27bb7d60a0d23e3b006f6651740b717152140cd2bf09cb544` |
| `ui/src/main/kotlin/com/wormhole/android/ui/send/SendViewModel.kt` | `c66f711be746ecdb51876322b136f1478ae3a7818a92efcef660c188e4518c71` |
| `UI/src/test/kotlin/com/wormhole/android/ui/ViewModelTests.kt` | `78a84f2b5ed5ee19fb38ec125e70d595c5682cd30525654134635b79f086cebc` |

## Outstanding (not part of this crash, tracked for follow-up)

1. Two same-class unguarded `Enum.valueOf` conversions remain:
   `data/database/TransferDatabase.kt:29,37,45` (Room converters) and
   `ui/.../history/HistoryViewModel.kt:308` (`UiDirection.valueOf` on restored state).
   Both only fail on corrupt/legacy persisted values; harden with `runCatching`/`entries`
   lookups in a dedicated change.
2. Send completion is a transient snackbar and the screen returns to empty selection;
   there is no persistent "Sent" surface, and INTERRUPTED has no visible Resume action
   (`SendViewModel.kt:239` only emits a message).
3. Legacy Stage 6 navigation (`app/src/main/kotlin/application/navigation/`) is unused by
   the production `MainActivity` → `WormholeAppRoot` path. Consider deleting it to remove
   the second, unreachable send entry point.
