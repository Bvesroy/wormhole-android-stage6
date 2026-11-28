# Stage 7 — False "transfer engine is not available" message (2026-11-28)

## Report

User: "it says transfer engine is not available in this build".

Observed on the emulator before the fix, in the Send connection screen:

```
Transfers unavailable                    (content-desc: engine not available in this build)
The transfer engine is not available in this build. Transfers are disabled.
The transfer could not be resumed.
Status: blocked — no code, no transfer, no simulated progress.
Retry
```

This is false: `WormholeEngineRunner.available == true`
(`platform/engine/WormholeEngineRunner.kt:77`), it is wired by `Stage7Runtime.bridge`
(`app/.../Stage7Wiring.kt:72-86`), and real wormhole codes are allocated on device.

## Root cause

1. `SendViewModel.resume` (`ui/.../send/SendViewModel.kt`, formerly `:156-160`) mapped
   **any** `coordinator.begin(id) == false` to
   `SendUiState.Blocked(failure = UiFailure.ENGINE_UNAVAILABLE)`. The same mapping
   existed in `confirmAndStart`. `begin()` is only a command-acceptance boolean: it
   returns `false` for a duplicate send job (`TransferCoordinatorImpl.kt:359` — the job
   key is never removed), a stale id, a receive with no code, or a caught exception.
   None of those means the engine is absent.
2. `ConnectionScreen.BlockedState` hardcoded "Transfers unavailable" and
   `UiMappers.failureGuidance(ENGINE_UNAVAILABLE)` for every block, ignoring the
   supplied `failure`.
3. `WormholeCodeDisplay` claimed a missing engine for **every** null code, including
   the legitimate "code not generated yet" window.
4. Stale unconditional copy: `AboutSettings.protocolCompatibility` said the engine is
   not available in this build, and `SettingsViewModel` left
   `SettingsUiState.engineUnavailable = true` by default with no injected flag.
   (Production `WormholeAppRoot` currently routes Settings to `AppearanceSettings`
   only, so this banner is not reachable today, but it was still wrong state/data.)

## Fix

- `SendViewModel`: rejected `begin()` → `UiFailure.INTERNAL` with truthful reasons
  ("The transfer could not be started/resumed. Start a new transfer."). Genuine
  `ENGINE_UNAVAILABLE` snapshots/events still map to that category.
- `ConnectionScreen.BlockedState`: takes the real `failure`; engine copy appears only
  for `ENGINE_UNAVAILABLE`, other blocks show "Transfer blocked" + the actual reason,
  TalkBack contentDescription matches the visible copy, and the action becomes
  "Start a new transfer" (wired to `onCancel`) instead of a misleading Retry.
- `WormholeCodeDisplay`: null-code copy is now "A secure code has not been generated
  yet. No placeholder code is shown."
- `SettingsViewModel`: new `engineAvailable` parameter injected from `UiBridge` in
  `WormholeAppRoot`; banner/detail reflect the real flag. Docs and About copy
  corrected.

## Tests

`UI/src/test/kotlin/com/wormhole/android/ui/ViewModelTests.kt`:

- `send_begin_rejected_blocks_without_blaming_the_engine`
- `send_resume_begin_false_does_not_blame_the_engine`
- `settings_viewmodel_with_wired_engine_hides_unavailable_banner`
- `settings_viewmodel_without_engine_shows_honest_banner`

The old test asserting `ENGINE_UNAVAILABLE` for a rejected `begin()` was replaced.

## Verification

- Clean build `./gradlew clean :app:assembleDebug :app:testDebugUnitTest :ui:testDebugUnitTest`
  → `BUILD SUCCESSFUL`; **94 JVM tests, 0 failures / 0 errors**.
- Swarm quality gate → `VERDICT: PASS` (tests 94/94, build, artifact).
- Emulator, clean-built APK installed: Home → Send → Files → select
  `send_crash_test.txt` → Continue → Start transfer → confirm;
  PID unchanged (4749), `logcat -b crash` empty, zero occurrences of
  "engine is not available" in the UI dump, real code shown and
  "Waiting for the recipient to enter this code…".

Artifact: `app/build/outputs/apk/debug/app-debug.apk` (22,046,413 bytes,
SHA-256 `e16512728e24031ae22bb55e129f966583a97691b369c35edb6293c48d5f40c2`).

Additional honesty cleanup from review: `UiMappers.failureGuidance(ENGINE_UNAVAILABLE)` no
longer says "in this build"; `AccessibilitySemantics` BLOCKED labels no longer blame the
engine (instrumented test updated); duplicate TalkBack copy on the blocked headline
removed; stale comments in `SettingsViewModel`, `WormholeCodeDisplay`, `AboutSettings`
and `WormholeAppRoot` corrected.

Changed files (SHA-256):

| File | SHA-256 |
|---|---|
| `ui/.../send/SendViewModel.kt` | `5b02a3cfea7f0fa2ce651a279a4bd8d3e95be2e79ca249c15903a0093535e57e` |
| `ui/.../send/ConnectionScreen.kt` | `774a24fb823f5519939288e3dd66f844b09c7bfb9a4362fb6ad74629f2692208` |
| `ui/.../send/WormholeCodeDisplay.kt` | `6d0370e8c4e609af8290c1201e0ddd1849cfc2ba4be186c04bcc577099e4d571` |
| `ui/.../settings/SettingsViewModel.kt` | `5b88ca1478f8cbbd1ecf07bf90b445bb751a3a593e47b7bf996fd36ef74926ec` |
| `ui/.../settings/SettingsUiState.kt` | `2c0930ba1c23396ed6326e0877afe9c4f22aa4d8514c08841dbeb359db816624` |
| `ui/.../settings/AboutSettings.kt` | `93cfdd46e88a980f65a9683dc823fcf65f2b96db19caeb1c98d76d0b809514f3` |
| `ui/.../integration/WormholeAppRoot.kt` | `f159a29d0029b8e55caec535dba656ffca0ef588976c4476c28990cf1b939cc5` |
| `ui/.../model/UiMappers.kt` | `21d1300ae0842646367b01df848a5e462786f27b148e4c99ea0d91a620d74657` |
| `ui/.../components/a11y/AccessibilitySemantics.kt` | `cfbe5d0c8928b1f78579d70a5c5214b085faec8d0ccf9630cfbb20998784197e` |
| `UI/src/test/.../ViewModelTests.kt` | `a155c5b1340948dbe38c2a542e44f069f7a9eb535dad1113db9b148bd79c3d0b` |
| `UI/src/androidTest/.../ComposeUiTests.kt` | `fee623b22e06f20ccd9044ac2f77e112c24cc4592bd74b9fef5d6eb688aed5cb` |

## Tracked follow-up

Retry still calls `begin(id)` on the same transfer id. `TransferCoordinatorImpl` leaves
`jobs["send:$id"]` registered after completion/cancel, so a second `begin` returns
`false`. The UI now reports this honestly and offers a new transfer, but a true
"restart this transfer" path would require the coordinator to remove terminal job keys
and re-prepare a fresh session. Also, production Settings still exposes only
`AppearanceSettings`; the other sections (Transfer Preferences, About, Network) are
not routed and should be wired or removed.
