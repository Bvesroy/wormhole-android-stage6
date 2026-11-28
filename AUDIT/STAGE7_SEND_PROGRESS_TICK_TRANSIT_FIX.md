# Stage 7 — Send progress + success tick, immediate QR, and the transit-key double-derivation fix

Date: 2026-11-28
Scope: `:ui` send flow, `:app` send bindings, `engine/transit`

## Request

"After selecting files I click send, and it shows the QR and code; when received it shows
progress and when successful ending with an animated tick mark; make sure the engine runs
perfectly."

Follow-up from `STAGE7_SEND_QR_RECEIVE_SUCCESS.md`:
"Send completion still returns to the file-selection screen with only a snackbar; a
persistent sent/success surface would mirror the receive experience."

## What was wrong before this pass

1. **Send success was a snackbar.** `SendViewModel.applySnapshot(COMPLETED)` immediately
   reset to `Selecting` and emitted one message, so no completion surface and no tick could
   ever render. This was already a tracked follow-up.
2. **Send had no progress surface.** `SendSnapshot` carried no byte counters, so
   `SendStatus.ACTIVE` mapped to `ConnectionPhase.CONNECTED` ("will begin shortly") and the
   sender never saw bytes, speed or ETA even though the coordinator published them.
3. **The QR/code could lag one status behind.** `PlatformEvent.CodeReady` was collapsed to
   `StateChanged(degraded = false)` in `ProductionBindings`, and `CODE_READY` was never
   emitted by the ViewModel. The code only appeared once the coordinator published
   `WAITING_FOR_ACCEPT`, although the mailboxes had already allocated it.
4. **`formatSpeed` was off by one band.** B/s divided by KiB, KiB/s by MiB, MiB/s by GiB.
   A real 6.6 MiB/s transfer rendered `0.0 MiB/s` next to a correct ETA (observed on device
   during a 114 MiB send).
5. **Engine bug — the transit key was derived twice.** `TransferEngineImpl` derives the
   transit key (`HKDF(sessionKey, "…/transit-key")`) and passes it to
   `TransitEngine.openSender/openReceiver` as the contract's `transitKey`;
   `engine/transit/TransitEngineImpl.open()` then derived it *again*. Both Android peers
   were wrong in the same way, so the on-device loopback test passed, but every relay token
   and handshake id was wrong for a Python peer:
   `wormhole.transit.BadHandshake: timeout` on the Python side and
   `TransitEngineImpl.open … Timed out waiting for 120000 ms` on Android.

## Changes

| Area | File | Change |
|---|---|---|
| Model | `UI/.../model/UiModels.kt` | `ConnectionPhase.TRANSFERRING`, `ConnectionPhase.COMPLETED` (send-side presentation phases, only reachable from a real snapshot). |
| Send contract | `UI/.../send/SendUiState.kt` | `SendSnapshot` now carries `bytesTransferred`, `bytesTotal`, `speedBps`, `destinationLabel`, `verification`. New `SendEvent.CodeReady(id, code)`. New states `SendUiState.Transferring(id, code, transfer)` and `SendUiState.Succeeded(transfer)`. |
| Send VM | `UI/.../send/SendViewModel.kt` | `QUEUED`/`CONNECTING` + a real code → `CODE_READY` (QR + code at once). `CodeReady` event handled. `ACTIVE` → `Transferring` with a mapped `UiTransfer` (clamped, non-finite speed → 0). `COMPLETED` → persistent `Succeeded`. `appendPhase` refuses to regress a transferring/succeeded state. `finish()` dismisses success without cancelling. `restorePending` restores active sends and never drops a real code. |
| Send screen | `UI/.../send/ConnectionScreen.kt` | New `transfer: UiTransfer?` and `onDone` parameters. `TRANSFERRING` renders `TransferProgress(animated = true)` + "Cancel transfer"; `COMPLETED` renders `AnimatedSuccessTick` + "Transfer complete" + "‹bytes› sent and verified" + **Done**. The top-bar Cancel is hidden on a completed transfer. Title becomes "Sending"/"Sent". |
| Send host | `UI/.../integration/SendFlowHost.kt` | Renders the two new states; no other behaviour changed. |
| Receive/confirmation copy | `UI/.../receive/CodeEntryScreen.kt`, `UI/.../send/ConfirmationScreen.kt` | Exhaustive `when`s cover the two new phases (compile-time exhaustiveness preserved). |
| Binding | `app/.../integration/ProductionBindings.kt` | `PlatformEvent.CodeReady` → `SendEvent.CodeReady` (was a generic `StateChanged`). |
| Binding | `app/.../integration/SendContractMappers.kt` | Projects real counters/speed/verification/destination; negative values clamp to 0, non-finite speed to 0. |
| Formatting | `UI/.../components/Formatting.kt` | `formatSpeed` unit ladder fixed so each band divides by the unit it prints. |
| **Engine** | `engine/transit/TransitEngineImpl.kt` | Uses the caller-supplied (already derived) transit key. The unused `appId` constructor parameter is documented and ignored; `LEGACY_TRANSIT_APP_ID` stays for the factory signature. |

## Verification

### JVM gate (offline)

```
./gradlew :ui:testDebugUnitTest :app:testDebugUnitTest :app:assembleDebug --offline
```

`108 tests, 0 failures / 0 errors` — 86 UI (60 ViewModel, 23 contract, 3 formatting) and
22 app (12 coordinator/engine, 9 send mappers, 1 mailbox driver). New tests pin:
`CodeReady` → `CODE_READY`; `QUEUED` + code → `CODE_READY`; `ACTIVE` → truthful
`Transferring` (40/100, `canShowProgress`); `COMPLETED` → persistent `Succeeded` until
`finish()`; `toSendSnapshot` counters/speed/verification and negative/NaN normalisation;
`formatSpeed` band/divisor pairs.

### Real device (Pixel AVD, Android 15, `wormhole_avd`)

- **Send:** pick file → Continue → Start transfer → the code card and QR appear
  immediately ("Your wormhole code / 3-hurricane-minnow / QR code of the wormhole code"),
  before any peer joined.
- **Send progress:** 114 MiB to the Python client — UI showed
  `Sending · huge.bin · 8.6 MiB / 114 MiB … 52 MiB … 98 MiB … 114 MiB / 114 MiB`.
- **Send success:** `Transfer complete`, `huge.bin`, `114 MiB sent and verified`, `Done`;
  the surface persisted until Done was tapped (screenshot evidence in
  `artifacts/ui-verify/`).
- **Receive progress + tick:** Python → app, 95.4 MiB. Live bytes on screen, then the
  completion surface (`artifacts/ui-verify/receive-success.png`) shows the teal circle with
  a white animated check, "Transfer complete", `95 MiB / 95 MiB`, `Saved to …`.

### Engine interop (post-fix, same device)

| Test | Result |
|---|---|
| A. on-device loopback (`EngineInteropTest#loopbackTransferCompletesAndVerifiesHash`) | **OK (1 test), 7.9 s** |
| B. Android send → Python receive (public servers) | **OK (1 test)**; Python received 262 144 B |
| C. Python send → Android receive (public servers) | **OK (1 test)**; `RECEIVE_RESULT=OK SHA256=24d4feff…69fb` equals the sender's payload hash, progress `262144/262144` |

Before the transit-key fix, B and C failed with `BadHandshake: timeout` / 120 s open
timeout while A passed — the exact asymmetry that localised the double derivation.

Changed-file SHA-256:

```
b437c16a46e2698745c583608a3e573f8ce9b6d0e5f05a158a4ff8075201a482  UI/.../model/UiModels.kt
3bfbbc571f9f07d14aacc14629bc777cf8c268fbe35abdce461eb473b5bd75c4  UI/.../send/SendUiState.kt
7ad8571b18fbe65f898e9ea6cae82fc82b26def6ec1dead27a0ea05a79d49d8e  UI/.../send/SendViewModel.kt
f5ece48f3506311ef4a97d3e074764e797d2e7c8bd2404712f6548d7cf2b189d  UI/.../send/ConnectionScreen.kt
5eff28306c6f50d2f5fe6b7cc66d45a3ec481f3abca12808064a651680e1a64b  UI/.../send/ConfirmationScreen.kt
8669b0157d330f116392579104b8bebb442b7cd163c94f24f7e4018b339327d8  UI/.../receive/CodeEntryScreen.kt
b72afe1eb0aea54f1e0653d7a9830e9eaf99f40b322f9261517c42a2a3f11e22  UI/.../integration/SendFlowHost.kt
bf57e63cc2db42289978b8fd973859ad3f2b40728ee99571ab5a3a471f66e0ec  UI/.../components/Formatting.kt
f671f38245d1bdb570173b87d822d1e5a682fc41e652f5ea109f5e7395dcf6c5  UI/src/test/.../FormattingTests.kt (new)
0c6de03dac73d455981627ec7b7060009028e166b4ae300802ee09d92c7b427f  app/.../integration/SendContractMappers.kt
0fc61a846bea1bc81af259f6a043d452de7a31f9280b66f09cab09e23415a5d6  app/.../integration/ProductionBindings.kt
756a092a1f26b54449527f0ff055623b7ddbcb95dd52fc046a5b97cb6a8c334a  engine/transit/TransitEngineImpl.kt
```

## Not claimed / follow-ups

- `UI/src/androidTest` does not compile in this tree (pre-existing mismatches in
  `ComposeUiTests.kt` settings blocks and `VisualRegressionTests.kt`), so the new send
  states have JVM coverage only; instrumented Compose assertions could not be added
  without repairing unrelated tests owned by another agent.
- The full `tools/run_engine_interop.sh` run (A+B+C in one pass) was exercised as three
  separate runs; the public-network legs depend on the mailbox/transit relays and were
  flaky earlier in the day.
- TalkBack and "Remove animations" were not device-checked for the new send tick; the
  implementation is the same `AnimatedSuccessTick` already used by receive, and reduced
  motion snaps to the final frame.
