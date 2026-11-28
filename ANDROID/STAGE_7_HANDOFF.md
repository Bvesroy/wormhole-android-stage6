# Stage 7 Handoff — What Is Stable, What Is Observable, and What Remains Outstanding

Workspace: `/Users/bves/Developer/Projects/wormhole-android-stage6/`
Audience: Stage 7 UI/Compose team and the integration lead.
Author: swarm Stage 6, agent J4 (Team J). Ownership: this file only.
Date: 2026-11-27.

**Honest framing.** This handoff describes the **stable seams** Stage 7 may bind to and the exact states/events those seams expose. It is **not** a claim that a transfer can run. Stage 6's baseline is recorded in `AUDIT/STAGE6_EXECUTION_LEDGER.md` §0 and in `ANDROID/KNOWN_LIMITATIONS.md`: Stage 4/5 engines are absent from the verified baseline, the Stage 3 gate is DRAFT with open REJECT verdicts, there is no device/emulator, and no compile/test run has been demonstrated. Stage 7 must build against these types and expect `BLOCKED_ENGINE_UNAVAILABLE` / `DEGRADED` until a real engine is bound. **No result below is invented; signatures are copied verbatim from `ANDROID/CONTRACTS.md` and `ANDROID/API_SURFACE.md`.**

---

## 1. Stable UI-facing interfaces (source of truth: `ANDROID/API_SURFACE.md`)

Every signature in this section is quoted from the frozen `ANDROID/CONTRACTS.md` (Interface Lock, lines 5–59) and mirrored for UI consumers in `ANDROID/API_SURFACE.md` §1–§2. Stage 7 may depend on these names; no agent may change `CONTRACTS.md`.

### 1.1 The single entry point

```kotlin
interface TransferCoordinator {
    val transfers: StateFlow<List<TransferProgress>>
    val events: Flow<PlatformEvent>
    fun createSend(params: SendRequest): String                 // returns transfer id
    fun createReceive(params: ReceiveRequest): String
    fun acceptIncoming(id: String): Boolean
    fun rejectIncoming(id: String): Boolean
    fun cancel(id: String): Boolean
    fun begin(id: String): Boolean                             // starts/attaches FGS
    fun history(query: HistoryQuery): Flow<List<TransferRecord>>
    fun deleteHistory(id: String): Boolean                     // never deletes user files
}
```

Semantics Stage 7 must respect (`API_SURFACE.md` §2, lines 157–158):

- `transfers` is a `StateFlow` — always has a current value; collect with `collectAsStateWithLifecycle()`.
- `events` is a `Flow<PlatformEvent>` — treat as one-shot (consume via channel/`LaunchedEffect`), never as durable state.
- `String` returns are opaque transfer IDs; never parse them.
- `Boolean` returns mean "command accepted by the coordinator", **not** "operation completed". Observe the resulting `TransferStatus` via `transfers` for the real outcome.

### 1.2 Engine gateway (the seam Stage 7 must NOT call directly)

```kotlin
interface TransferEngineGateway {                              // wraps Stage 4/5 engines
    suspend fun openSession(offer: EngineOffer): EngineSession
    suspend fun sendFiles(session: EngineSession, items: List<StreamSource>, onProgress: (Long, Long) -> Unit)
    suspend fun receiveFiles(session: EngineSession, sink: StreamSink, onProgress: (Long, Long) -> Unit)
}
```

`CONTRACTS.md` line 61 (verbatim rule):

> the Stage 4 transit engine and Stage 5 transfer engine are NOT implemented on disk … `TransferEngineGateway` MUST throw a typed `EngineUnavailableException` and the coordinator MUST publish `TransferStatus.BLOCKED_ENGINE_UNAVAILABLE` with `FailureCategory.ENGINE_UNAVAILABLE`. No fake success; no simulated transfer is allowed.

Stage 7 does **not** obtain or call a `TransferEngineGateway`. It receives only a `TransferCoordinator` (via `app/src/main/kotlin/application/navigation/CoordinatorProvider.kt` / `AppContainer.kt`). The Stage 6 default is `NotWiredTransferCoordinator` in `app/src/main/kotlin/application/dependency/UnavailableImplementations.kt`, which publishes only the blocked snapshot and `DEGRADED` state.

### 1.3 Request / payload types (`ContractTypes.kt`, ASSUMPTION-marked)

These are on disk with fields derived from the contract families; `ContractTypes.kt` lines 8–10 and 49–52 explicitly label them as ASSUMPTION pending refinement by Teams A3/A4/G. Names are stable; exact field sets may be extended without changing interface method names.

```kotlin
data class SendRequest(
    val items: List<StreamSource>,
    val displayName: String? = null,
    val destinationLabel: String? = null
)
data class ReceiveRequest(
    val displayName: String? = null,
    val destinationLabel: String? = null
)
data class HistoryQuery(
    val limit: Int = 100,
    val statusFilter: TransferStatus? = null
)
data class EngineOffer(val id: String, val summary: String, val senderLabel: String? = null)
interface EngineSession { val id: String }
interface StreamSource { val displayName: String; val sizeBytes: Long }
interface StreamSink { val destinationLabel: String }
data class TransferRecord(
    val id: String,
    val direction: TransferDirection,
    val displayName: String,
    val itemCount: Int,
    val bytesTotal: Long,
    val startedAt: Long,
    val completedAt: Long?,
    val status: TransferStatus,
    val failureCategory: FailureCategory,
    val transport: String,
    val destinationLabel: String?,
    val verification: String?
)
```

`TransferRecord` mirrors the Room columns in `CONTRACTS.md` §7 (line 100): `id, direction, displayName, itemCount, bytesTotal, startedAt, completedAt, status, failureCategory, transport, destinationLabel, verification`. Guarantee: no secrets/keys/plaintext/file contents; deleting history never touches user files.

### 1.4 Boundary rule (non-negotiable, `API_SURFACE.md` §0 lines 9–20)

The UI must **not** import `core/transit/**`, `core/crypto/**`, `core/mailbox/**`, `core/transfer/**`, `platform/foreground/**`, `platform/storage/**`, `platform/networking/**`, `platform/sharing/**`, `platform/permissions/**`, or Room DAO/entity internals. Do not construct sockets, touch `ContentResolver` streams, derive keys, or open the database from a Composable/ViewModel. Do not pass `content://` paths, filesystem paths, secrets, keys, or raw file contents into UI code. Names are safe display names; destinations are opaque labels. Build a JVM fake of `TransferCoordinator` for Compose previews/tests.

---

## 2. Observable states and events (exact contract values)

### 2.1 `TransferDirection` and `TransferStatus`

```kotlin
enum class TransferDirection { SEND, RECEIVE }
enum class TransferStatus {
    QUEUED, CONNECTING, NEGOTIATING, WAITING_FOR_ACCEPT, ACTIVE,
    COMPLETED, FAILED, CANCELLED, INTERRUPTED, BLOCKED_ENGINE_UNAVAILABLE
}
```

Status semantics for UI (`API_SURFACE.md` §1.2 lines 45–56): `QUEUED` (offer `begin(id)`), `CONNECTING`, `NEGOTIATING`, `WAITING_FOR_ACCEPT`, `ACTIVE` (bytes moving), `COMPLETED` (terminal success; enable Open), `FAILED` (read `failure` + `detail`), `CANCELLED` (user cancelled), `INTERRUPTED` (background/kill/network loss; offer recovery via `begin(id)`), `BLOCKED_ENGINE_UNAVAILABLE` (**current Stage 6 reality**, terminal until engine exists).

### 2.2 `FailureCategory`

```kotlin
enum class FailureCategory {
    NONE, NETWORK, STORAGE, PERMISSION, PROTOCOL, PEER_REJECTED,
    INSUFFICIENT_SPACE, URI_REVOKED, ENGINE_UNAVAILABLE, INTERNAL
}
```

Mapping to UI guidance is in `API_SURFACE.md` §1.3 lines 67–75. Of note: `URI_REVOKED` → prompt re-selection; `ENGINE_UNAVAILABLE` → show engine-blocked banner (Stage 6 default); `PERMISSION` → guidance for denied `POST_NOTIFICATIONS`; `PEER_REJECTED` → remote declined an offer.

### 2.3 `TransferProgress` (the snapshot the UI renders)

```kotlin
data class TransferProgress(
    val id: String,
    val direction: TransferDirection,
    val displayName: String,          // safe display name only, never a path/secret
    val status: TransferStatus,
    val bytesTransferred: Long,
    val bytesTotal: Long,
    val speedBps: Double,
    val failure: FailureCategory,
    val detail: String?,              // secret-free, diagnostics only
    val destinationLabel: String?,    // opaque, never a filesystem path
    val verification: String?         // result label, no secrets
)
```

UI rules (`API_SURFACE.md` §1.4 lines 95–102): use `id` as list key and for all calls; render `displayName` directly; drive from `status` (not events alone); guard `bytesTotal == 0` before dividing; `speedBps` is preformatted bytes/sec (do not recompute); `failure` is meaningful when status is `FAILED`/`BLOCKED_ENGINE_UNAVAILABLE`; `detail`/`destinationLabel`/`verification` are nullable secret-free labels, never paths.

### 2.4 `AppState` and `PlatformEvent`

```kotlin
enum class AppState { IDLE, CONNECTING, AWAITING_ACCEPT, TRANSFERRING, RECOVERING, DEGRADED }

sealed interface PlatformEvent {
    data class Progress(val snapshot: TransferProgress) : PlatformEvent
    data class IncomingOffer(val id: String, val summary: String, val senderLabel: String?) : PlatformEvent
    data class StateChanged(val state: AppState) : PlatformEvent
    data class Error(val category: FailureCategory, val message: String) : PlatformEvent
}
```

`AppState` meanings (`API_SURFACE.md` §1.5): `IDLE`, `CONNECTING`, `AWAITING_ACCEPT`, `TRANSFERRING`, `RECOVERING` (re-attach after interruption), `DEGRADED` (connectivity lost or engine blocked). With Stage 4/5 absent, expect `DEGRADED` alongside `ENGINE_UNAVAILABLE`.

Event handling (`API_SURFACE.md` §1.6): `Progress` carries a full snapshot for transient effects — `transfers` remains the source of truth; `IncomingOffer` drives Accept/Reject affordances; `StateChanged` drives the top-level banner; `Error` is a secret-free notice mapped by `FailureCategory`. Events are one-shot; never persist them as state.

### 2.5 Interaction flows Stage 7 must support

From `API_SURFACE.md` §4 (lines 213–281), each flow names the coordinator call and state/event to observe:

1. **Create/join session** — `createSend` / `createReceive`; observe `StateChanged(CONNECTING)` and `Progress` transitions.
2. **Display connection status** — collect `StateChanged(AppState)`; no `ConnectivityManager` in UI.
3. **Select files** — UI launches SAF/share intents via Activity Result APIs and passes opaque URIs into requests; no `.path`, no stream opening; revoked grant → `URI_REVOKED`.
4. **Send** — `createSend(...)` → `begin(id)`; observe `ACTIVE → COMPLETED`; false from `begin` → re-check status.
5. **Incoming offer** — `IncomingOffer` → card with Accept/Reject; call `acceptIncoming`/`rejectIncoming`.
6. **Accept/reject** — observe `ACTIVE/COMPLETED` or `CANCELLED/FAILED(PEER_REJECTED)`.
7. **Monitor** — collect `transfers`; render progress/speed; notifications throttled ≤5 Hz; `RECOVERING`/`DEGRADED` → restore banner.
8. **Cancel** — `cancel(id)` → `CANCELLED`.
9. **History** — `history(query)` → rows; `deleteHistory(id)` removes the record only.
10. **Notifications** — mirror `PlatformEvent` + `TransferStatus`; channels `transfer_progress` (LOW), `transfer_alerts` (DEFAULT); actions ACCEPT/REJECT/CANCEL/OPEN call the same coordinator methods.
11. **Open completed file** — only when `COMPLETED` and `verification` non-null; open via SAF viewer; never construct a filesystem path.
12. **Settings** — display app state, allowed-permission status, and engine-availability banner; never expose forbidden permissions or toggles.

---

## 3. The 12 required capabilities (Stage 7 dependency checklist)

These are the twelve platform capabilities Stage 6 declares for the Android layer, derived one-to-one from the twelve Stage 6 skill areas in `.agents/skills/` and the section structure of `ANDROID/CONTRACTS.md` §3–§9. Stage 7 consumes each **only** through `TransferCoordinator` state/events; it never implements or reaches into the adapter internals.

| # | Required capability | Contract anchor | Stage 6 status (see `KNOWN_LIMITATIONS.md` §4) | Stage 7 usage |
|---|---|---|---|---|
| 1 | Native architecture & module boundaries (downward deps, no Android in `core`) | `ANDROID_ARCHITECTURE.md` §2; `CONTRACTS.md` §1 | DESIGN / gate outstanding | Import only UI-facing types. |
| 2 | DI seam: one injectable `TransferCoordinator`, fakeable on JVM | `CONTRACTS.md` §2 | DESIGN + source, NOT-VERIFIED compile | Inject one instance; build a JVM fake for previews/tests. |
| 3 | Engine-unavailable fail-closed behavior (`EngineUnavailableException`, blocked state) | `CONTRACTS.md` line 61 | STATIC-VERIFIED (source + grep) | Render `BLOCKED_ENGINE_UNAVAILABLE`/`DEGRADED`; never fake success. |
| 4 | Foreground transfer service (`dataSync`, notification-first, no boot launch) | `CONTRACTS.md` §3 | DESIGN + static policy PASS; runtime BLOCKED | `begin(id)` is the only trigger; never start a service from UI. |
| 5 | Storage Access Framework (opaque URIs, persistable grants, bounded buffers) | `CONTRACTS.md` §4 | DESIGN + source; runtime BLOCKED | Receive validated selections; handle `URI_REVOKED` by re-prompting. |
| 6 | Notifications (2 channels, ≤5 Hz throttle, immutable PendingIntents, secret-free) | `CONTRACTS.md` §5 | DESIGN + source; runtime BLOCKED | Mirror events; notification actions call coordinator. |
| 7 | Share-sheet ingestion (`SEND`/`SEND_MULTIPLE`, validation, temp store) | `CONTRACTS.md` §6 | DESIGN + source; receiver defect at gate snapshot | Consume validated intents; observe resulting transfer state. |
| 8 | Lifecycle & background execution (FGS ownership, no WorkManager transport) | `CONTRACTS.md` §3; `APPLICATION_LIFECYCLE.md` | DESIGN + source; runtime BLOCKED | Use `collectAsStateWithLifecycle`; show recovery banner on `RECOVERING`. |
| 9 | Persistence / Room history (metadata only, history-only delete) | `CONTRACTS.md` §7 | DESIGN + source; no compiled DAO test | Render `TransferRecord` rows; `deleteHistory` removes record only. |
| 10 | Network monitoring (`registerDefaultNetworkCallback`, no polling) | `CONTRACTS.md` §8 | DESIGN + source; runtime BLOCKED | Show `DEGRADED` banner; no `ConnectivityManager` in UI. |
| 11 | Permissions & security (exact allowed set, no secrets in logs/UI) | `CONTRACTS.md` §9 | STATIC-VERIFIED (Gate B1/C PASS); runtime BLOCKED | Settings lists allowed permissions only; map `PERMISSION` errors. |
| 12 | Device-test harnesses (lifecycle, storage, notification, sharing, network matrices) | `.agents/skills/android-device-testing/SKILL.md` §2–§4 | Files enumerated, zero executed → NOT-VERIFIED / BLOCKED | Consume results when a device exists; do not synthesize. |

Capabilities 1–11 are the platform services; capability 12 is the verification discipline that currently records them as unexecuted. None of the twelve is labelled `PASS` for runtime behavior.

---

## 4. Outstanding before Stage 7 can bind a real engine

Stage 7 can begin UI work immediately against §1–§3. The following must be resolved before any real engine is bound or any runtime result is claimed. Each item states its blocker and the evidence that will close it.

### OUT-1 — Complete and gate Stage 4 transit engine
Stage 6's §0 baseline records transit as NOT IMPLEMENTED (`AUDIT/STAGE6_EXECUTION_LEDGER.md` line 15). Concurrent beta files exist but have no completion gate. **Close condition:** `wormhole-android-beta/artifacts/stage4_gate_report.md` with a non-DRAFT verdict and a task registry showing VERIFIED for the transit tasks. Until then `TransferEngineGateway` must remain unavailable.

### OUT-2 — Complete and gate Stage 5 transfer engine
Baseline line 16 records no `core/transfer/`, no sender/receiver, PREREQ-1 PENDING. **Close condition:** Stage 5 gate report declaring the transfer engine VERIFIED and `TRANSIT_PREREQUISITE.md` present/resolved.

### OUT-3 — Resolve Stage 3 gate DRAFT and open REJECT verdicts
J1/J2 REJECT outcomes are open; Kotlin↔Python interop previously BLOCKED (`stage3_gate_report.md`). **Close condition:** non-DRAFT Stage 3 gate with J1/J2 re-reviews accepted and I3 interop result recorded. Stage 7 should expect a potentially unstable mailbox surface until then.

### OUT-4 — Bind a real `TransferEngineGateway` implementation
Stage 6 ships `NotWiredTransferCoordinator` and `UnavailableTransferEngineGateway` only. **Close condition:** a real adapter that implements `openSession`/`sendFiles`/`receiveFiles` against the gated engines, plus a coordinator that publishes real `Progress` snapshots instead of the single blocked snapshot. The binding point is the DI composition root (`app/src/main/kotlin/application/dependency/AppContainer.kt` and `CoordinatorProvider.kt`). No fake or simulated success may be introduced.

### OUT-5 — Produce build and test evidence
`ANDROID/QUALITY_GATE_REPORT.md` Gate D is OUTSTANDING: no Gradle wrapper, no compiled class, no test report, no build log. **Close condition:** Gradle wrapper + `./gradlew assembleDebug` and a unit-test log with real PASS/FAIL output; then re-run Gate D.

### OUT-6 — Fix static FAILs recorded at gate snapshot
Gate A (manifest references nonexistent components) and Gate B (2 exported components, missing receiver declaration) are FAIL; Gate E found 5 of 17 required docs missing at snapshot time. **Close condition:** manifest/class consistency verified, exported surface reduced to the contract's allowed set, all 17 docs present, and gates re-run with output. `KNOWN_LIMITATIONS.md` LIM-12/LIM-13 record these as outstanding; later files may have appeared but were not re-audited by this agent.

### OUT-7 — Reconcile ledger statuses
Gate F2 line 299: ledger tasks still `PENDING`/`IN_PROGRESS` despite files on disk. **Close condition:** integration lead updates `AUDIT/STAGE6_EXECUTION_LEDGER.md` to evidence-backed `VERIFIED`/`BLOCKED` values. This handoff does not claim those tasks VERIFIED.

### OUT-8 — Attach a device/emulator and execute runtime matrices
`adb devices` is empty; no AVD; no emulator binary; no physical device. **Close condition:** `adb devices` lists a real device, `ANDROID/DEVICE_TEST_RESULTS.md` exists with a per-case PASS/FAIL/BLOCKED table for: FGS start/promotion, Doze/background, process death/restore, SAF picker + grant revoke, notification display/actions/throttle, share-sheet delivery, network callback transitions. Every unexecuted case stays BLOCKED until executed.

### OUT-9 — Physical-device cellular verification
Emulators cannot establish cellular behavior (`android-device-testing/SKILL.md` §2 item 2). **Close condition:** measurements on a physical device covering Wi-Fi↔cellular transitions and the network `DEGRADED`/recovery path.

### OUT-10 — Interop verification
No Kotlin↔Python mailbox interop result; original desktop clients and Android-to-Android unavailable (`stage3_gate_report.md` Gate D). **Close condition:** interop matrix with recorded outcomes, including original client versions and another Android device.

### OUT-11 — Measured performance
No `speedBps`/battery/memory/startup/throughput measurement exists. **Close condition:** `ANDROID/PERFORMANCE_RESULTS.md` populated with device-measured values and methodology, not contract-field placeholders.

### OUT-12 — Field-level ratification of request/payload types
`ContractTypes.kt` lines 8–10 and 49–52 flag ASSUMPTION field sets for `SendRequest`/`ReceiveRequest`/`HistoryQuery`/`TransferRecord`. **Close condition:** Teams A3/A4/G ratify exact fields; Stage 7 then locks its constructors. Method names in `TransferCoordinator` are already frozen and will not change.

### OUT-13 — Production release hygiene
Both git repos have no commits (`git log` → `fatal: your current branch 'master' does not have any commits yet`). **Close condition:** at least one commit capturing the Stage 6 source and docs, with a traceable SHA for the Stage 7 baseline.

---

## 5. What Stage 7 can safely do now

1. Inject one `TransferCoordinator`; depend on nothing else from `core/` or `platform/`.
2. Collect `transfers` for rendering and `events` one-shot for toasts, incoming offers, banners, and errors.
3. Drive UI from `TransferStatus` / `AppState`; render only the safe fields in `TransferProgress`.
4. Implement all 11 interaction flows in §2.5 using only coordinator calls.
5. Build a JVM fake `TransferCoordinator` for Compose previews/tests.
6. Render the engine-availability banner honestly: with Stage 4/5 absent, show `ENGINE_UNAVAILABLE` / `BLOCKED_ENGINE_UNAVAILABLE` / `DEGRADED`. **Never simulate transfers to make the UI look functional.**

Anything beyond this — claiming a real transfer, a runtime OS behavior, a measured performance figure, or an interop result — requires the outstanding items above to be closed with evidence first. See `ANDROID/KNOWN_LIMITATIONS.md` for the complete fail-closed record.
