# Native Android Architecture — Stage 6 Platform Integration

Workspace: `/Users/bves/Developer/Projects/wormhole-android-stage6/`
Verified upstream (frozen engines): `/Users/bves/Developer/Projects/wormhole-android-beta/`
Status of this document: **DESIGNED, NOT BUILT**. Every path below is a declared boundary, not a claim that the file exists yet. No Android runtime behavior is asserted as measured: `adb devices` is empty and no AVD image exists (`AUDIT/STAGE6_EXECUTION_LEDGER.md` §0, lines 17–19). This document is the architecture contract that teams A–J implement against; it is not a post-implementation report.

Author: integration lead, swarm Stage 6 agent A2. Ownership: this file only (`AUDIT/STAGE6_EXECUTION_LEDGER.md` §3, line 56, line 60).

---

## 1. What this architecture is for

It places a native Kotlin/Jetpack Compose UI over protocol engines that were **already verified in earlier stages** and supplies the Android platform services those engines need (foreground execution, storage access, notifications, sharing, network signal, persistence, permissions). The central design constraint is that the engines must be consumed **unchanged**: the verified Stage 2 crypto core and the Stage 3 mailbox engine are kept free of Android imports and are reached only through adapters. The engines that would actually move bytes — Stage 4 transit and Stage 5 file transfer — **do not exist on disk**, so the architecture declares a seam and fails closed (§6).

Design sources and hard constraints:

- `ANDROID/CONTRACTS.md` (frozen interface lock; no agent may change it), especially §1 observable model, §2 capability interfaces and the engine-availability rule (line 61), §3 FGS contract (lines 63–74), §4 SAF, §5 notifications, §6 share sheet, §7 persistence, §8 network, §9 permissions, §10 build.
- `AUDIT/STAGE6_EXECUTION_LEDGER.md` §0 (lines 7–24) — honest baseline and the two blockers: missing engines, no device.
- `.agents/skills/android-native-architecture/SKILL.md` §2 lines 14–18 and §3 lines 20–25 — dependency direction, fakeable capabilities, no Android imports in engines, immutable UI model, ADRs with alternatives/consequences, evidence-and-fail-closed discipline.

---

## 2. Module graph and dependency direction

```mermaid
graph TD
    APP["app/ : application shell<br/>MainApplication.kt, MainActivity.kt,<br/>DI graph, navigation, lifecycle"]
    FEAT["feature/** : transfer UI<br/>@Composable screens, TransferViewModel,<br/>UiState mapping (CONTRACTS §1)"]
    DATA["data/** : Room history<br/>wormhole_history.db, TransferRecord DAO<br/>(metadata only, CONTRACTS §7)"]
    PLAT["platform/** : Android capability adapters<br/>foreground/, storage/, notifications/,<br/>sharing/, networking/, permissions/"]
    CORE["core/** : pure Kotlin engines (upstream, unchanged)<br/>crypto/api, mailbox/api, transit/api<br/>NO Android imports"]
    SEAM["MissingEngineAdapter<br/>(TransferEngineGateway impl)"]

    APP --> FEAT
    APP --> PLAT
    APP --> DATA
    APP --> CORE
    FEAT --> CORE
    FEAT --> PLAT
    PLAT --> DATA
    PLAT --> CORE
    DATA --> CORE
    SEAM -. implements .-> CORE
    CORE -. "NO edge back to app/feature/platform/data" .-> APP
```

### 2.1 The rule, stated precisely

**Dependencies point downward only: `app → feature → platform/data → core`.** A lower layer never imports a higher one:

- `core/**` has **zero** Android/Kotlin-extension imports. It is the frozen upstream boundary (`core/crypto/api/CryptoApi.kt` 125 lines; `core/mailbox/api/MailboxApi.kt` 156 lines; `core/transit/api/TransitApi.kt` 84 lines, all in the beta repo). Nothing in core references `Context`, `Intent`, `Activity`, `Service`, `Uri`, `ContentResolver`, or Jetpack.
- `platform/**` and `data/**` may depend on `core/**` (to translate engine results) and on Android/Jetpack. They do **not** depend on `feature/**` or `app/**`. A platform adapter publishes its state via `Flow`/`StateFlow` and never calls a Composable.
- `feature/**` depends on `core/**` for the immutable UI model (`ANDROID/CONTRACTS.md` §1) and on `platform/**` only through the capability interfaces of §2 (constructor-injected, fakeable on JVM). It does not reach into an adapter's concrete class.
- `app/**` is the only composition root: it builds the object graph, owns `MainApplication.kt` (`app/src/main/kotlin/application/MainApplication.kt`, team A ownership per ledger line 60) and wires the DI module (`app/src/main/kotlin/application/dependency/`). `MainActivity.kt`, navigation and lifecycle ownership belong to team F (`app/src/main/kotlin/application/lifecycle/**`, `.../MainActivity.kt`, `.../navigation/**`; ledger line 65) — the app shell is the seam between the teams, not a place for business logic.

### 2.2 Enforced check (not just a diagram)

The dependency-direction check is a static gate: for every Kotlin source under `core/**`, assert no import from `android.*`, `androidx.*`, or the app's `application.*`/`feature.*`/`platform.*`/`data.*` packages; for `platform/**` and `data/**`, assert no import of `feature.*` or `application.*`. Violations fail the gate. Evidence of this check belongs in `ANDROID/QUALITY_GATE_REPORT.md` (ledger line 51) with the command and exit code; until that gate runs with output, the architecture is declared UNVERIFIED, not PASS. A dependency inversion that would let core call back into Android is forbidden — engines report results as sealed errors (`CryptoError`, `MailboxError`, `TransitError`) and ordinary values, never as Android callbacks.

---

## 3. MVVM with Jetpack Compose: who owns which state

### 3.1 One immutable UI-facing model

Composablesrender only `TransferProgress`, `PlatformEvent`, `AppState` and `TransferRecord` from `ANDROID/CONTRACTS.md` §1 (lines 5–37) and §7 (lines 97–101). Notably `displayName` is a safe display name, `destinationLabel` is opaque, `detail` is secret-free, `verification` is a result label; no path, key, plaintext, or `Uri` crosses into UI. The UI model is frozen before any Composable is written (`.agents/skills/android-native-architecture/SKILL.md` §2 line 17).

### 3.2 ViewModel contract

`TransferViewModel` (feature layer) is the only subscriber to `TransferCoordinator.transfers: StateFlow<List<TransferProgress>>` and `TransferCoordinator.events: Flow<PlatformEvent>` (`CONTRACTS.md` §2, lines 42–53). It:

1. converts `StateFlow` into Compose state via `collectAsStateWithLifecycle()` so collection follows the Activity/lifecycle and stops when the UI is backgrounded — no manual `LaunchedEffect` subscription that outlives the screen;
2. maps each `TransferProgress.status` to a renderable row and each `PlatformEvent` to an one-shot UI effect (e.g. an incoming offer triggers ACCEPT/REJECT affordances; errors surface as a secret-free snackbar with `FailureCategory`);
3. issues user intents through `TransferCoordinator` only: `createSend`, `createReceive`, `acceptIncoming`, `rejectIncoming`, `cancel`, `begin`, `history`, `deleteHistory` — it never opens a socket or a `ContentResolver` itself;
4. exposes a single `UiState` (immutable data class: list, app state, selected id, transient error). No `MutableStateFlow` is written from a Composable.

Composables are stateless with respect to transfer data: they render `UiState` and forward callbacks. Recomposition never triggers I/O. The UI observes; it does not own transport.

### 3.3 Lifecycle ownership — the decisive split

The UI's lifecycle is short; a transfer's lifecycle is not. Therefore:

- **UI owns observation** only: `MainActivity`/Compose observe state; losing or recreating the Activity must not disturb a running transfer because the coordinator's `StateFlow` lives outside the Activity (in the app-scope graph built in `MainApplication.kt`).
- **The foreground service owns sockets and streams** (`platform/foreground/**`, team B ownership per ledger line 61). All `TransferEngineGateway` session I/O (`openSession`, `sendFiles`, `receiveFiles` — `CONTRACTS.md` §2 lines 54–58) executes in the FGS scope, which is also the only place that may call `ServiceCompat.startForeground`. `begin(id)` is the sole UI-to-transport start handle (line 50). The service promotes to foreground with an ongoing notification **before** any network I/O, and removes it on stop (§3 line 74 of contracts).
- Consequently, process/activity death, configuration change and Doze are handled by the service plus the coordinator, never by a ViewModel. On reconnect the UI simply re-collects the coordinator's `StateFlow` and sees the current truth. No transport state is stored in `savedInstanceState`.

**Honest limitation:** because there is no device/emulator (`STAGE6_EXECUTION_LEDGER.md` line 18), the above lifecycle behavior is a design decision, not a measured result. `ANDROID/DEVICE_TEST_RESULTS.md` must record `BLOCKED — no device` for every runtime claim (contracts line 117; ledger line 24).

---

## 4. Consuming verified Stage 2 / Stage 3 engines unchanged via adapters

The upstream engines are treated as immutable dependencies. Stage 2 is COMPLETE/VERIFIED with byte-exact KATs (`wormhole-android-beta/artifacts/stage2_gate_report.md`: 293/293 KATs, 46/46 SecretBox, 64/64 transit, 331/331 KDF, 70/70 differential; no Android runtime tests — recorded as an external blocker). Stage 3 is implemented and compiles clean but its final gate is **DRAFT**, with J1/J2 reject verdicts and Kotlin↔Python interop still BLOCKED (`wormhole-android-beta/artifacts/stage3_gate_report.md` header; `STAGE6_EXECUTION_LEDGER.md` line 14). The architecture therefore **does not declare Stage 3 fully verified**; it consumes the Stage 3 API surface but carries the DRAFT status forward into limitations.

### 4.1 Pure-engine boundary (no Android imports)

| Upstream frozen API | What it provides | Android adapter that consumes it | Adapter's job |
|---|---|---|---|
| `wormhole-android-beta/core/crypto/api/CryptoApi.kt` | `Password`, `AppId`, `SessionKey`, `Side`, `Spake2Factory`, `CodeCodec`, `KeyDeriver`, `SecretBox`, `MessageCodec`, `TransitCrypto`, `TransitCryptoFactory`; sealed `CryptoError` | `platform/crypto/CryptoAdapter.kt` (declared) | Map engine objects/errors into coordinator-facing results; keep secret `toString()` redaction intact (Stage 2 gate Gate D); perform no crypto itself. |
| `wormhole-android-beta/core/mailbox/api/MailboxApi.kt` | `MailboxTransport`, `MessageDispatcher`, `EstablishedSession`, `PhaseTransport`, sealed `MailboxError`, `SessionState`/`StateEvent` | `platform/mailbox/MailboxAdapter.kt` (declared) | Bind the WebSocket transport's `StateFlow<TransportState>` into the platform event stream; translate `MailboxError` to `FailureCategory`; no engine edits. |
| `wormhole-android-beta/core/transit/api/TransitApi.kt` | `TransitEngine`, `TransitConnection`, `TransitHints`, `TransitConfig`, sealed `TransitError` | **declared seam only** — `platform/engine/MissingEngineAdapter.kt` (see §6) | Would host sockets; since no implementation exists, returns typed unavailability. |

Adapters are the only code allowed to hold an engine instance and an Android `Context` in the same file, and even there the `Context` is used only for platform services (notification, URI permission), never passed into an engine call. An adapter must not re-implement, patch, or wrap a crypto primitive to "fix" an Android-side concern; the engine is called as-is. If an integration defect is found, the rule in `AUDIT/STAGE4_EXECUTION_LEDGER.md` line 7 applies: do not modify verified files without a specific identified defect and integration-lead approval.

### 4.2 Fakeability for JVM tests

Every capability interface in `ANDROID/CONTRACTS.md` §2 (`TransferCoordinator`, `TransferEngineGateway`) is fakeable on JVM — `FakeTransferCoordinator`, `FakeTransferEngineGateway` in `tests/**` (team J). This is possible precisely because the UI-facing model contains no Android types. Unit tests exercise ViewModel mapping and coordinator transitions without an emulator; the only untestable parts remain OS-behavior gates, which are recorded BLOCKED.

---

## 5. Explicit missing-engine seam and fail-closed behavior

### 5.1 Evidence that the engines are absent

- `wormhole-android-beta/AUDIT/STAGE4_EXECUTION_LEDGER.md` line 15: Stage 4 tasks B1–J5 are PENDING; `core/transit/` has exactly one file, the frozen API contract; there are no sockets, no relay, no negotiation. The registry at lines 22–34 shows every implementation and gate row PENDING. Nothing was built.
- `wormhole-android-beta/AUDIT/STAGE5_EXECUTION_LEDGER.md` lines 11–12: Stage 4 transit is explicitly **NOT IMPLEMENTED** on disk (no `core/transit/**` at Stage 5 start), so Stage 5 declared transit as PREREQ-1, still PENDING at line 43; `core/transfer/**`, sender/receiver, and `TRANSIT_PREREQUISITE.md` do not exist. The registry at lines 33–47 shows B1–F5 and GATE-A..F PENDING.
- `wormhole-android-stage6/AUDIT/STAGE6_EXECUTION_LEDGER.md` lines 15–16 and 22 restate both facts for this stage and mandate a `MissingEngineAdapter` that fails fast with an explicit `ENGINE_UNAVAILABLE` state and **no fake or simulated success**.

### 5.2 The seam

The architecture declares `platform/engine/MissingEngineAdapter.kt` as the only `TransferEngineGateway` implementation available at this stage. It implements:

```kotlin
suspend fun openSession(offer: EngineOffer): EngineSession =
    throw EngineUnavailableException(
        "Stage 4 transit / Stage 5 transfer engines absent on disk; see " +
        "AUDIT/STAGE4_EXECUTION_LEDGER.md line 15 and " +
        "AUDIT/STAGE5_EXECUTION_LEDGER.md lines 11-12"
    )
```

(signature per `ANDROID/CONTRACTS.md` §2 lines 54–58; rule at line 61). `sendFiles`/`receiveFiles` are unreachable because no session can be opened.

### 5.3 Observable fail-closed contract

- The coordinator MUST publish `TransferStatus.BLOCKED_ENGINE_UNAVAILABLE` with `FailureCategory.ENGINE_UNAVAILABLE` for any attempted send or receive (`CONTRACTS.md` line 61). No `ACTIVE`/`COMPLETED` state may be emitted by a transfer whose bytes were not actually transferred through a real engine.
- The ViewModel renders this as an explicit, honest screen state ("engine unavailable — transfer blocked"), not a retry loop. There must be no silent downgrade to a simulated or partial transfer.
- The FGS still owns the (absent) session lifecycle: because `begin(id)` cannot produce a session, it must not start a foreground service for a fake transfer. `begin(id)` returns `false` in this state; no notification claiming progress is posted.
- The gate `GATE-A..F` may verify presence of this behavior statically (typed exception, status constant, no fake-success code path) but must not claim runtime transfer PASS. Any claim of a successful transfer without the Stage 4/5 engines is a false claim and fails review.

When the engines eventually land, the only change to this architecture is swapping `MissingEngineAdapter` for a real `TransferEngineGateway` implementation built on `core/transit/api/TransitApi.kt` (and the then-defined `core/transfer/api/`). No UI, ViewModel, coordinator-facing model, or platform capability interface changes. That is the point of the seam.

---

## 6. Architecture Decision Records (4)

### ADR-001 — Foreground service type `dataSync`; no boot receiver on Android 15

- **Decision:** The transfer service is declared with `android:foregroundServiceType="dataSync"`, `android:exported="false"`; permissions `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_DATA_SYNC`, `POST_NOTIFICATIONS`, `INTERNET`; promotion uses `ServiceCompat.startForeground(id, notification, FOREGROUND_SERVICE_TYPE_DATA_SYNC)`; no `mediaProcessing`/`shortService`/`specialUse`; **no `BOOT_COMPLETED` receiver is registered**. Target SDK 35, minSdk 26, compileSdk 35.
- **Source:** `ANDROID/CONTRACTS.md` §3 lines 63–74; official docs `https://developer.android.com/develop/background-work/services/fgs/service-types.md.txt` (fetched 2026-11-27), "Data sync" section: type `dataSync`, permission `FOREGROUND_SERVICE_DATA_SYNC`, constant `FOREGROUND_SERVICE_TYPE_DATA_SYNC`, runtime prerequisites "None", description includes "Data upload or download", "Import or export", "Local file processing", and the note "Apps that target Android 15 or higher are not allowed to launch a data sync foreground service from a `BOOT_COMPLETED` broadcast receiver" (links to Android 15 behavior changes / `fgs-boot-completed`). The same document confirms `shortService` has a ~3-minute timeout and ANR on overrun, and `mediaProcessing` has a 6h/24h quota with `onTimeout` — neither fits a potentially long file transfer.
- **Alternatives rejected:** `mediaProcessing` (wrong workload, system timeout, would cache/ANR mid-transfer); `shortService` (~3 min cap, ANR); `specialUse` (Play Console justification required, wrong use case); boot-triggered FGS (disallowed on target 35).
- **Consequences:** Transfers can only be started from a user-initiated action (share sheet / UI), never at boot. That is acceptable because an incoming offer also requires a user ACCEPT decision (`CONTRACTS.md` §2 `acceptIncoming`). Runtime behavior (FGS start from background, Doze) remains unverified without a device — recorded BLOCKED, never PASS.

### ADR-002 — SAF-only storage; no broad storage permissions

- **Decision:** All file access goes through `ACTION_OPEN_DOCUMENT`, `ACTION_OPEN_DOCUMENT_TREE`, `ACTION_CREATE_DOCUMENT` via Activity Result APIs. `content://` URIs are opaque: never `.path`, never URI→file path conversion. `takePersistableUriPermission` is called only on user-granted grants, released on revoke, and `SecurityException` is caught as a typed `URI_REVOKED` condition. Streaming uses `ContentResolver.openInputStream/openOutputStream` with 64 KiB bounded buffers (`CONTRACTS.md` §4 lines 76–81). Share-sheet receives persistable URI grants with the intent and does **not** declare `READ_EXTERNAL_STORAGE` (§6 line 92). The allowed permission set is only `INTERNET`, `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_DATA_SYNC`, `POST_NOTIFICATIONS`; `READ/WRITE_EXTERNAL_STORAGE`, `MANAGE_EXTERNAL_STORAGE`, contacts, location, microphone, camera, accessibility are forbidden (§9 lines 107–111).
- **Alternatives rejected:** direct filesystem paths + broad storage permissions (privacy violation, scoped-storage incompatible, violates the frozen permission contract); `MANAGE_EXTERNAL_STORAGE` (Play policy risk and explicitly forbidden).
- **Consequences:** The app can only touch documents the user explicitly grants; grant revocation must be surfaced as `FailureCategory.URI_REVOKED` and must abort the transfer cleanly. Adapters must be fakeable on JVM so URI-safety tests run without a device (compile + static URI-safety gate only; runtime SAF behavior BLOCKED — no device).

### ADR-003 — Room history is metadata-only; deletion is non-destructive

- **Decision:** One Room database `wormhole_history.db`, one entity `TransferRecord` with columns `id, direction, displayName, itemCount, bytesTotal, startedAt, completedAt, status, failureCategory, transport, destinationLabel, verification`; indexes on `status`, `startedAt`, `direction` (`CONTRACTS.md` §7 lines 97–101). No secrets, keys, plaintext, or file contents are stored. `deleteHistory(id)` deletes only the row; it never touches user files (§2 line 52). Persistence lives in `data/**` (ledger line 66) and is observed by `TransferCoordinator.history(query): Flow<List<TransferRecord>>`.
- **Alternatives rejected:** storing file payloads or content URIs as paths in the DB (leaks user data; breaks SAF opacity); hard-delete cascades that could be mistaken for file deletion; a second "archive" table with raw engine logs (would reintroduce secrets).
- **Consequences:** History survives UI recreation and process death as a truthful record, but it can only report metadata. A row saying `COMPLETED` is meaningful only when produced by a real engine — with the missing-engine seam (§5), no such row can be created by Stage 6 code. DB tests are JVM DAO unit tests; no device claim.

### ADR-004 — No WorkManager as transport owner

- **Decision:** WorkManager is not a dependency and owns no transfer, no socket, and no session. `ANDROID/CONTRACTS.md` §3 line 73 states "No WorkManager as transport owner"; the build contract (§10 lines 113–116) lists Gradle/AGP/Kotlin, Compose BOM, Room, lifecycle, activity-compose, core-ktx and coroutines — WorkManager is absent. The foreground service is the sole owner of transport lifecycle (§3.3).
- **Alternatives rejected:** `Worker` doing the transfer (background execution limits, no reliable long-lived socket, would duplicate FGS ownership, obscures which component holds the session); periodic work as a polling transport (also forbidden by the network contract's "no polling" rule, §8 line 104).
- **Consequences:** Recovery is explicit: the coordinator observes network callbacks (`ConnectivityManager.registerDefaultNetworkCallback`, VALIDATED + INTERNET, Wi-Fi/cellular/Ethernet, §8 lines 103–105) and publishes `AppState.RECOVERING`/`DEGRADED` (`AppState`, contracts §1 line 36). There is no deferred/retried background job that could resurrect a transfer after the user cancelled it. This keeps cancellation authoritative and auditable.

---

## 7. Cross-cutting invariants

1. **No secret crosses the UI boundary.** `TransferProgress`/`PlatformEvent`/`TransferRecord` fields are constrained by contracts §1/§7; notification text and extras are secret-free (§5 lines 83–88). Stage 2's secret redaction (`CryptoApi.kt` `Password.toString()`, `SessionKey.toString()`) is preserved unchanged.
2. **No polling.** Network state arrives via `ConnectivityManager` callbacks (§8), not timers.
3. **No fake success.** Any path that cannot reach a real Stage 4/5 engine terminates in `BLOCKED_ENGINE_UNAVAILABLE`/`ENGINE_UNAVAILABLE` (§5, contracts line 61).
4. **Fail-closed gates.** Static checks and compile are the only verifications available now. Runtime gates are `BLOCKED — no device` by contract line 117 and ledger line 24; an empty `adb devices` is the evidence.
5. **Dirichlet ownership.** Teams write only their paths (ledger §3 lines 58–70). This document is the single source for module boundaries; changes require integration-lead approval, as with the frozen contracts.

---

## 8. Explicit contradictions / risks found in the contracts (honest section)

These are not resolved here (this agent cannot edit `CONTRACTS.md` — line 3 freezes it). They are flagged for the integration lead:

1. **"Stage 3 mailbox implemented, compiles clean" vs "final gate DRAFT / Kotlin↔Python interop BLOCKED."** `STAGE6_EXECUTION_LEDGER.md` line 13 cites a clean compile as a verified fact, while line 14 records the DRAFT gate and open rejects. The architecture treats Stage 3 as *implemented but not fully verified* (§4) and does not claim interop. This is a status tension, not a code contradiction.
2. **"No device" vs "no runtime claim."** Contracts line 117 forbids claiming an Android runtime test without `adb devices` evidence, yet §3–§5 of this document describe FGS/SAF/lifecycle behavior. They are declared design/intent, not PASS. Any gate report that marks them PASS would contradict the contract.
3. **FGS dependency note.** Contracts §3 line 74 says "Ongoing notification posted before service promotion; removed on stop"; contracts §5 line 85 says channels `transfer_progress` (IMPORTANCE_LOW) and `transfer_alerts` (IMPORTANCE_DEFAULT). Consistent, but the notification channel creation must happen in `MainApplication.kt` (team A) while notification content is team D — a cross-team seam not explicit in the contracts; flagged so it is not silently dropped.
4. **Share-sheet storage permission wording.** Contracts §6 line 92 phrases the negative as a question (`"READ_EXTERNAL_STORAGE"? **No**`) while §9 line 110 lists it as forbidden. §9 governs; flagged as editorial ambiguity only.
5. **Missing Stage 5 contract details.** Contracts §2 references `EngineOffer`, `EngineSession`, `StreamSource`, `StreamSink`, and `EngineUnavailableException` without defining their shapes, and no `core/transfer/api/` exists (`STAGE5_EXECUTION_LEDGER.md` line 11). This document treats those names as opaque placeholders behind the seam; the integration lead must either define them in a follow-up contract amendment or keep the seam closed as specified in §5.

---

## 9. Evidence index (all cited paths are real on disk as of 2026-11-27)

- `/Users/bves/Developer/Projects/wormhole-android-stage6/AUDIT/STAGE6_EXECUTION_LEDGER.md` — §0 lines 7–24, §3 lines 54–70, §4 line 74.
- `/Users/bves/Developer/Projects/wormhole-android-stage6/ANDROID/CONTRACTS.md` — §§1–10 (lines 1–117).
- `/Users/bves/Developer/Projects/wormhole-android-stage6/.agents/skills/android-native-architecture/SKILL.md` — §§2–4 (lines 12–39).
- `/Users/bves/Developer/Projects/wormhole-android-beta/AUDIT/STAGE4_EXECUTION_LEDGER.md` — lines 6–15, 21–34.
- `/Users/bves/Developer/Projects/wormhole-android-beta/AUDIT/STAGE5_EXECUTION_LEDGER.md` — lines 8–14, 27–47.
- `/Users/bves/Developer/Projects/wormhole-android-beta/core/crypto/api/CryptoApi.kt` (125 lines), `core/mailbox/api/MailboxApi.kt` (156 lines), `core/transit/api/TransitApi.kt` (84 lines) — frozen upstream APIs.
- `/Users/bves/Developer/Projects/wormhole-android-beta/artifacts/stage2_gate_report.md` — Gate B/C/D evidence; `/Users/bves/Developer/Projects/wormhole-android-beta/artifacts/stage3_gate_report.md` — DRAFT status.
- `https://developer.android.com/develop/background-work/services/fgs/service-types.md.txt` — "Data sync" section (fetched 2026-11-27), ADR-001.
