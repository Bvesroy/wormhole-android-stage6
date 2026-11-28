# Stage 8 Handoff — Cross-Platform Interoperability Testing

Prepared by: integration lead. Date: 2026-11-28. Scope: native Android UI/UX (Stage 7) built on the Stage 6 platform layer.

## 1. Implemented user workflows (all wired to real coordinator, no fake data)

| Workflow | Entry | Real calls / observations |
|---|---|---|
| Home → Send | Home quick action (1 tap) | Navigates to `send`; SendViewModel holds selected items, constructs `SendRequest`, calls `createSend` + `begin` |
| Home → Receive | Home quick action (1 tap) | Navigates to `receive`; ReceiveViewModel validates code, calls `createReceive` + `begin` |
| File selection | Send screen | SAF `ACTION_OPEN_DOCUMENT` / `ACTION_OPEN_DOCUMENT_TREE`, share-text intake via callbacks; only safe display labels reach UI |
| Send code / connection | Send screen | Code display/copy/QR from real coordinator code only (absent → honest unavailable); waiting/connecting/connected states from `TransferStatus` |
| Send confirmation | Send screen | Explicit start dialog; total size/recipient/connection shown before `createSend` |
| Receive code entry/paste/QR | Receive screen | Grammar validation; paste/scan via callbacks; camera permission only on explicit scan tap; QR unavailable honestly |
| Incoming offer | Receive screen | `PlatformEvent.IncomingOffer` → Accept/Reject/Review/Choose-destination; explicit accept only, reject confirmation |
| Active transfers | Transfers screen | `transfers: StateFlow` via `collectAsStateWithLifecycle`; truthful progress/ETA/speed; cancel/retry/open/detail |
| Transfer detail | `transfers/{id}` | Opaque id, timestamps, status, failure guidance, verification label, transport; delete-history confirmation (files untouched) |
| History | History screen | `coordinator.history(HistoryQuery)` → search/filter/sort/date groups; record-only delete with confirmation |
| Settings | Settings screen | Theme/accent (persisted), destination label, incoming policy, notifications, confirmations, concurrency; network/storage/privacy/about sections; diagnostics export seam |

## 2. Protocol operations triggered by the UI

All operations flow through the single `TransferCoordinator` capability interface (no sockets/crypto in Compose):

- `createSend(SendRequest)` — creates outgoing session (safe display name + opaque item refs).
- `createReceive(ReceiveRequest)` — prepares incoming session (opaque destination label).
- `begin(id)` — starts/attaches the dataSync foreground service; only recovery/re-attach affordance.
- `acceptIncoming(id)` / `rejectIncoming(id)` — explicit user decision on offers.
- `cancel(id)` — user cancellation.
- `history(HistoryQuery)` / `deleteHistory(id)` — persisted-history reads and record-only deletion.

Observed: `transfers: StateFlow<List<TransferProgress>>` (authoritative rendering state) and `events: Flow<PlatformEvent>` (one-shot Progress / IncomingOffer / StateChanged / Error). Mapping via `UiMappers` only.

**Protocol compatibility warning:** Stage 4 transit and Stage 5 transfer engines are NOT implemented. No real Wormhole session, mailbox handshake, transit relay negotiation, or file transfer can occur yet. The UI cannot validate protocol interoperability — this is the primary Stage 8 blocker.

## 3. Transfer states surfaced in the UI

`UiTransferStatus`: PREPARING, WAITING, CONNECTING, TRANSFERRING, COMPLETED, FAILED, CANCELLED, INTERRUPTED, BLOCKED.
`UiAppState`: IDLE, CONNECTING, AWAITING_ACCEPT, TRANSFERRING, RECOVERING, DEGRADED.
`UiFailure`: NONE, NETWORK, STORAGE, PERMISSION, PROTOCOL, PEER_REJECTED, INSUFFICIENT_SPACE, URI_REVOKED, ENGINE_UNAVAILABLE, INTERNAL.

Truth rules: progress bar only when `bytesTotal > 0` and status ∈ {TRANSFERRING, COMPLETED}; ETA only when `speedBps > 0` and TRANSFERRING; BLOCKED never rendered as success; no pause/resume (engine lacks support).

## 4. Error states rendered

Invalid code, expired session (mapped to PROTOCOL guidance), peer rejected, connection failure, ENGINE_UNAVAILABLE (honest banner), URI_REVOKED (re-selection prompt), network degraded/recovery banner, permission (notifications) guidance, internal error one-shot message. All strings secret-free; no paths, keys, codes, or raw exception text in UI.

## 5. Device / OS coverage

- JVM host: macOS (darwin), Gradle 9.9.2, AGP 8.7.3, Kotlin 2.0.21, Compose BOM 2024.10.01, SDK platform 35 + build-tools 35.0.0.
- Android device: **none** (`adb devices` empty); no AVD/emulator image. minSdk 26 / targetSdk 35 coverage is code-level only.
- Compose previews cover light/dark and compact/expanded widths in source, not rendered on device.

## 6. Outstanding integration defects

See `UI/KNOWN_LIMITATIONS.md §4`: D4 incoming-offer state rebuild, D4 destination writability probe, Stage 4/5 engines absent. Resolved during integration: Stage 6 `:app` compile errors and J2 ViewModel test failures (all 72 JVM tests now pass; full APK builds).

## 7. Reproducible test procedures (for Stage 8)

```bash
cd /Users/bves/Developer/Projects/wormhole-android-stage6
# UI module compile (PASSES)
./gradlew :ui:compileDebugKotlin --no-daemon
# JVM tests (J3 contract suite passes; J2 suite under repair)
./gradlew :ui:testDebugUnitTest --no-daemon
# 72/72 JVM tests PASS; full APK builds:
./gradlew :app:assembleDebug --no-daemon
# APK: app/build/outputs/apk/debug/app-debug.apk (SHA-256 ccd31415...94dfe)
# Instrumented tests (requires a device/emulator — currently BLOCKED)
adb devices
./gradlew :ui:connectedDebugAndroidTest --no-daemon
```

Manual device procedure once engines + device exist:
1. Launch app → Home shows identity, Send/Receive, honest engine banner if absent.
2. Send: select files/directory/text → review → code/copy/QR → confirm → observe real progress/ETA → cancel/complete.
3. Receive: enter/paste/scan code → connect → incoming offer → accept/reject/choose destination → observe progress → complete.
4. Transfers: multiple concurrent rows, details, cancel, retry, open completed.
5. History: search/filter/sort/group, detail, delete record (verify files untouched).
6. Settings: change theme/accent, destination, notifications; restart app and verify persistence.
7. Cross-platform: pair with original Linux/macOS/Windows Magic Wormhole clients; verify code compatibility, file integrity verification labels, and error mapping. **This is the Stage 8 objective — Android-to-Android is NOT sufficient.**

## 8. Final status declaration

Stage 7 UI is a complete, distinctive, token-driven Compose implementation with real coordinator bindings and no production mock data. The full application builds: `:app:assembleDebug` produced an 18.2 MB APK; all 72 JVM tests pass. Honest blockers: absent Stage 4/5 engines (no end-to-end transfer possible) and no Android device (no runtime/visual verification). All are documented, not hidden.
