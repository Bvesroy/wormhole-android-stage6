# Stage 7 Engine Repair Ledger — "transfer engine is not available in this build"

Started: 2026-11-28. Coordinator: integration lead. Trigger: the app honestly reported
`BLOCKED_ENGINE_UNAVAILABLE` because the Stage 4/5 engines were absent from the Stage 6
app build.

## 0. Ground truth discovered

| Fact | Evidence |
|---|---|
| Stage 4 transit engine **is implemented and interop-verified** in `/Users/bves/Developer/Projects/wormhole-android-beta` | `TRANSIT/INTEROPERABILITY_RESULTS.md`: 5/5 Kotlin↔Python and Kotlin↔Kotlin TESTED_PASS, byte-identical (2026-11-28) |
| Stage 5 transfer engine **is implemented and interop-verified** (text, single file, directory, both directions) | `artifacts/stage5_gate_report.md`: E1/E2 PASS with SHA-256 equality; 34 tests 0 failures |
| The Stage 6 app did not include those engines | `core/` had only 3 API files; `UnavailableTransferEngineGateway` always threw |
| Public servers reachable | `relay.magic-wormhole.io:443` HTTP 200; `transit.magic-wormhole.io:4001` open |
| Python client available (pinned) | `.../wormhole-android-beta/experiments/e1/venv/bin/wormhole` 0.25.0+3.ge2c3f35 |

## 1. Interface lock (lead)

| Artifact | Status |
|---|---|
| `platform/engine/EngineTypes.kt` — EngineSource/Sink/Destination, EngineRunner, UnavailableEngineRunner | DONE |
| Contract additions: `TransferProgress.code`, `PlatformEvent.CodeReady`, `SendRequest.items`, `ReceiveRequest.code` (all optional, non-breaking) | DONE — `ANDROID/ENGINE_INTEGRATION_CONTRACT.md` |
| `platform/foreground/TransferCoordinatorImpl.kt` rewired to drive `EngineRunner` (send: allocate → offer → stream; receive: join → offer → accept → stream); fail-closed legacy path kept | DONE, compiles |
| Engine sources copied to `engine/{crypto,mailbox,transit,transfer}` (51 files / 10.5k lines) and included in `:app` source set; OkHttp + BouncyCastle deps added | DONE — `:app:compileDebugKotlin` BUILD SUCCESSFUL |

## 2. Task registry

| ID | Task | Owner | Status | Evidence |
|---|---|---|---|---|
| ENG-1 | SAF content-URI → EngineSource resolver + staging | agent | IN_PROGRESS | `platform/engine/AndroidSources.kt` |
| ENG-2 | Receive destinations (app-private + SAF tree) | agent | IN_PROGRESS | `platform/engine/AndroidDestinations.kt` |
| ENG-3 | Mailbox session driver (allocate / join / close) | agent | IN_PROGRESS | `platform/engine/WormholeMailbox.kt` |
| ENG-4 | Real engine runner (offer/answer/send/receive, verification) | agent | IN_PROGRESS | `platform/engine/WormholeEngineRunner.kt` |
| UI-1 | Send flow host (picker → confirm → code → progress) | agent | IN_PROGRESS | `ui/.../integration/SendFlowHost.kt` |
| UI-2 | Receive flow host (code → offer → accept → progress) + offer-state fix | agent | IN_PROGRESS | `ui/.../integration/ReceiveFlowHost.kt` |
| TEST-1 | JVM coordinator engine-state tests | agent | IN_PROGRESS | `app/src/test/.../TransferCoordinatorEngineTest.kt` |
| TEST-2 | On-device loopback + Python interop instrumentation | agent | IN_PROGRESS | `app/src/androidTest/.../EngineInteropTest.kt` |
| WIRE | Production wiring (`Stage7Wiring`) with real runner/adapters | lead | DONE (uncompiled) | `app/.../Stage7Wiring.kt` |
| HARNESS | Host interop harness (Python ↔ emulator) | lead | DONE | `tools/run_engine_interop.sh` |
| VERIFY | Build + JVM tests + instrumentation + device UI + interop log | lead | IN_PROGRESS | see §5 |
| TEST-1 | JVM coordinator engine-state tests (9 cases) | lead (agent lost) | DONE — 9/9 PASS | `app/src/test/.../TransferCoordinatorEngineTest.kt` |
| FIX-1 | Phase-transport adapter (`sendPhase`/`receivePhase`) — real stall found and fixed | ENG-3 | DONE | `platform/engine/WormholeMailbox.kt:326-338`; JVM harness PASS |
| FIX-2 | Accept ordering (gate released after status) + no fabricated completion bytes | lead | DONE | tests 1-9 PASS |
| DOC | Update API surface / limitations / device results | lead | PENDING | — |

## 3. Verification gates (fail-closed)

| Gate | Condition |
|---|---|
| G1 | `:app:assembleDebug` succeeds |
| G2 | `:ui:testDebugUnitTest` still 72/72 and new coordinator tests pass |
| G3 | No code string appears in `detail`, history, notifications, or logs |
| G4 | On-device loopback transfer completes with SHA-256 equality |
| G5 | Python ↔ Android transfer passes in at least one direction with SHA-256 equality |
| G6 | With the engine removed, `begin()` still returns false + BLOCKED (honesty regression) |
| G7 | App launches with no engine-unavailable banner when the engine is wired |

## 4. Known constraints

- Transit for device↔host uses the public relay (emulator NAT prevents inbound direct TCP); loopback on-device uses direct TCP.
- Foreground-service attachment is not yet wired to the engine; long background transfers rely on the app process (documented limitation).
- Pause/resume is not part of the original protocol and remains unsupported.

## 5. Verified results (2026-11-28)

| Check | Result | Evidence |
|---|---|---|
| Engine compiles inside `:app` (BC + OkHttp) | PASS | `:app:compileDebugKotlin` BUILD SUCCESSFUL |
| Full transfer in this repo's engine copy, JVM, local mailbox+relay | **PASS** | `tools/engine_jvm_check/Check.kt`: sessions, offer/answer, 256 KiB, both states COMPLETED, hash verified, bytes identical |
| Same harness against public mailbox + public relay | **PASS** | same output with `ws://relay.magic-wormhole.io/v1`, `transit.magic-wormhole.io:4001` (on host) |
| On-device loopback (emulator, public mailbox, direct transit) | **PASS** | `am instrument ...#loopbackTransferCompletesAndVerifiesHash` → `OK (1 test)` in 7.6 s |
| App launches with engine wired, no engine-unavailable banner | **PASS** | uiautomator dump: banner text absent; "Idle — no active session" |
| Public transit relay from this network | **UNUSABLE** | Python↔Python relay-only (`--no-listen` both sides) times out; host and emulator can TCP-connect to :4001 but no peer meeting |
| Local relay + `adb reverse tcp:4300/4301` for device interop | IN PROGRESS | app runtime override via intent extras + network-security config |
| Python → emulator receive (UI) | IN PROGRESS | UI automation driven by uiautomator |
| Android → Python send | PENDING | UI send requires file-picker automation |

## 6. Engine correctness findings (2026-11-28)

- `MailboxSession.phaseTransport()` returns `EncryptedPhaseTransport`, which only
  *enqueues* outbound frames; inbound peer phases go into the session's own queue.
  The runner must use the driver adapter that calls `session.sendPhase` /
  `session.receivePhase`. Fixed in `WormholeMailbox.kt` (`SessionPhaseTransport`).
- Sender allocation must return the code immediately: waiting for `awaitSession()`
  before the peer can enter the code deadlocks the handshake. Sender now establishes
  concurrently (`DeferredSessionPhaseTransport`) and delivers `onCode` immediately.
- `acceptIncoming` must publish QUEUED before releasing the offer gate, else the
  engine's synchronous resume overwrites the status (found by JVM tests).
- Completion must not fabricate `bytesTransferred = bytesTotal`; the engine's
  progress callback may not emit a final 100% sample (found by JVM tests).
- Python→Android transit over the public relay is UNUSABLE from this network:
  Python↔Python `--no-listen` relay-only also times out. Local mailbox+relay work
  for JVM-to-JVM and on-device loopback. Do not claim public cross-platform success.

## 7. Last verified state

- App launches with the real engine; no "engine unavailable" banner (uiautomator check).
- Python sender → Android receiver: session established and REAL offer received
  (1 file, 262144 bytes) and accepted; transit relay pairing times out ("lonely"
  rows in relay usage DB). NO SHA-256 result is claimed.
- Raw engine JVM harness Kotlin↔Kotlin over the same local relay: PASS (hash equal).
- On-device loopback instrumentation test: PASS.
- All 94 JVM tests pass; `:app:assembleDebug` succeeds.
- This is an honest partial: the UI no longer says "transfers disabled", and real
  mailbox + offer + accept work; final cross-platform byte transfer remains open.
