# Stage 7 — Send QR/code, receive progress + animated success, engine reliability (2026-11-28)

## Request

"After selecting files I click Send, and it shows the QR and code; when received it shows
progress and when successful ends with an animated tick mark; make sure the engine runs
perfectly."

## What was already true

- Send already showed the real wormhole code + QR (`SendFlowHost` → `ConnectionScreen` →
  `WormholeCodeDisplay`), and this was re-verified on the emulator after the changes:
  "Your wormhole code", a QR semantics node, and "Waiting for the recipient to enter this
  code…" were present; PID stable, crash buffer empty.
- Receive already rendered truthful bytes/progress via `TransferProgress`, but had no
  animated success tick and navigated away from the completed state in the same frame,
  so any completion animation would be unmounted immediately.

## Changes

1. **Animated, truthful progress** — `components/Progress.kt` gained an `animated` flag;
   when true it uses `AnimatedTransferProgress` (`motion/AnimatedProgress.kt`), which now
   carries the same contentDescription/stateDescription semantics as the static indicator.
   `ReceiveFlowHost.ReceiveProgressContent` requests the animated variant; bytes, speed and
   ETA still come only from `UiTransfer` (no interpolation or simulated values).
2. **One-shot animated success tick** — `AnimatedSuccessTick` in
   `motion/AnimatedProgress.kt` draws a two-segment check path with a `transferId`-keyed
   `Animatable`, wrapped in the existing `CompletionCelebration` (alpha/scale). No repeat
   policy; reduced motion snaps to the final tick. The icon is decorative to TalkBack — the
   visible "Transfer complete" heading remains the sole completion cue.
3. **Visible completion before navigation** — `ReceiveFlowHost`'s Completed branch now
   delays `SUCCESS_TICK_VISIBLE_MS = 1400` (0 under reduced motion) before `onCancel()` and
   `onNavigate("transfers")`. Also corrected a mismatched `contentDescription = "Status"`.
4. **Code restoration** — `SendViewModel.restorePending` no longer discards a real
   coordinator-supplied code, so a restored WAITING_FOR_ACCEPT session still shows QR/code.
5. **Reliability (coordinator, not engine internals)** —
   `TransferCoordinatorImpl`: unexpected `CancellationException` now publishes FAILED +
   Error instead of silently leaving CONNECTING/NEGOTIATING; send/receive job keys are
   removed in `finally`; `awaitGate` accepts an optional `offerGateTimeoutMs`
   (300,000 ms wired in production via `Stage7Wiring`, `null` in deterministic tests);
   coroutine `TimeoutCancellationException` maps to `NETWORK`.
6. **Receive VM correctness** — non-engine `Error` events now move the main state to
   `Failed` (previously only the offer sub-state changed, leaving "Connecting…" stuck);
   `onDestinationChosen` no longer calls `acceptIncoming` a second time; `onRetry` clears
   `activeTransferId`; rejected `begin()` no longer claims the engine is unavailable.

## Verification

- `./gradlew :app:assembleDebug :app:testDebugUnitTest :ui:testDebugUnitTest` →
  **98 JVM tests, 0 failures / 0 errors** (19 coordinator/engine, 79 UI).
- Swarm quality gate → `VERDICT: PASS` (tests 98/98, build, artifact).
- Emulator (clean-built APK): Send flow shows real code + QR, PID `5462 → 5462`, no
  `FATAL EXCEPTION`.
- A concurrent session was already running the Python↔Android engine interop on the same
  emulator; no cross-client interop PASS is claimed here. Engine-side correctness is backed
  by the 19 deterministic coordinator/engine tests plus the verification rule
  (`WormholeEngineRunner.requireVerifiedComplete`: COMPLETED only with a verified protocol
  hash).

Artifact: `app/build/outputs/apk/debug/app-debug.apk` (22,046,413 bytes,
SHA-256 `9459862557b397fc2ec866cd11489422473461d3290fa8d8d209ae1017f5ceb1`).

Post-review hardening: `cancel()`/`rejectIncoming()` now publish `CANCELLED` before
completing the gate/cancelling jobs, so a racing `CancellationException` cannot emit a
spurious `FAILED` + Error; `ReceiveViewModel.onAcceptOffer` is idempotent per offer id
and guarded to the `OfferPending` state only; failure messages are deduped by
`(transferId, failure)` across snapshot and event paths. Final emulator re-check: PID
`5603 → 5603`, no crash, code + QR + waiting state present.

Changed files (SHA-256):

| File | SHA-256 |
|---|---|
| `app/.../Stage7Wiring.kt` | `b6a0a5a0867c6849b67b934dbfeb8c8b2b8129e6164a08d0abe94f543590b404` |
| `platform/foreground/TransferCoordinatorImpl.kt` | `44ec848df86f0c760f136d8f2f370a7d9fac07f2e59aab404bb6837a60575854` |
| `ui/.../components/Progress.kt` | `0bd4f866a01f42b019a137d79f4d5efdd12672464f0c5cbbd0cf7cbbea001304` |
| `ui/.../motion/AnimatedProgress.kt` | `f7f7dd2eb2022568468b83770a0acd8f9772dd0caa6e09f956f4359e61b3cdea` |
| `ui/.../integration/ReceiveFlowHost.kt` | `d9a88e90404e43a3cd8fcc3fb580ffcc581b18b492b2b695f3167da72ea2f164` |
| `ui/.../receive/ReceiveViewModel.kt` | `08be8568fefbb4852672db8a6115de7419249d875fe8e5a6ae22d37c34095bde` |
| `ui/.../send/SendViewModel.kt` | `20d0e9bbfc212939afec1536faf12c8174e0686091bee07e5500113db899ac26` |
| `UI/src/test/.../ViewModelTests.kt` | `d5ef04d6e66be4d19fa86c97090cdd1ddca2495e91972fe0688f5bb4ea900746` |
| `app/src/test/.../TransferCoordinatorEngineTest.kt` | `1d23ca35689f48e183355c6b7b27b5e4678ce3345cf33229ea5cf41546307c75` |

Note: `platform/engine/WormholeEngineRunner.kt` and `WormholeMailbox.kt` were being edited
by a concurrent session; this work deliberately did not touch them.

## Tracked follow-ups

- Run the full Python↔Android interop (`tools/run_engine_interop.sh`) once the emulator is
  free, to confirm received bytes and SHA-256 match end-to-end.
- Device-check the tick visually with TalkBack and with "Remove animations" enabled.
- Send completion still returns to the file-selection screen with only a snackbar; a
  persistent sent/success surface would mirror the receive experience.
