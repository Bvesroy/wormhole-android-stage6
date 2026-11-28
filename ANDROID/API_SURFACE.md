# Stage 7 UI-Facing API Surface

**Audience:** Stage 7 UI/Compose developers.
**Scope:** The stable, public surface the UI may observe and call. Every signature below is copied verbatim from the frozen `ANDROID/CONTRACTS.md` (Interface Lock, owned by the integration lead). This document does not modify those contracts; it is the UI's map of them.
**Status legend:** `DECLARED SEAM` = defined in contract, no on-disk implementation yet. `IMPLEMENTED` = verified on-disk. Stage 6 honest baseline (`AUDIT/STAGE6_EXECUTION_LEDGER.md` §0) applies: the Stage 4 transit engine and Stage 5 transfer engine are **not implemented**, so no transfer can actually succeed.

---

## 0. Boundary rule (non-negotiable)

> **The UI must not import socket, crypto, or database internals.**

The UI layer depends **only** on the types and methods in this document, exposed through a single `TransferCoordinator` capability interface. Concretely:

- **Do not import** `core/transit/**`, `core/crypto/**`, `core/mailbox/**`, `core/transfer/**`, `platform/foreground/**`, `platform/storage/**`, `platform/networking/**`, `platform/sharing/**`, `platform/permissions/**`, or Room/`androidx.room.*` DAO/entity internals from UI code.
- **Do not** construct sockets, touch `ContentResolver` streams directly, derive keys, or open the Room database from a Composable, ViewModel, or UI module.
- **Do not** pass `content://` paths, filesystem paths, secrets, keys, or raw file contents into the UI. Names are safe display names only; destinations are opaque labels.
- **Do** observe `coordinator.transfers` / `coordinator.events` and call the `TransferCoordinator` methods. All I/O, engine access, and persistence stay behind that one interface and are fakeable on JVM for previews/tests.

This boundary is why the model below carries explicit "safe" fields (`displayName`, `destinationLabel`, `detail`, `verification`) — the UI receives labels, never raw resources.

---

## 1. Observable model

All types below are `DECLARED SEAM` (frozen contract types; implementations are written against them). They are the only state types the UI should render.

### 1.1 `TransferDirection`

```kotlin
enum class TransferDirection { SEND, RECEIVE }
```

Two directions only. Drives iconography/labeling ("Sending" vs "Receiving").

### 1.2 `TransferStatus`

```kotlin
enum class TransferStatus {
    QUEUED, CONNECTING, NEGOTIATING, WAITING_FOR_ACCEPT, ACTIVE,
    COMPLETED, FAILED, CANCELLED, INTERRUPTED, BLOCKED_ENGINE_UNAVAILABLE
}
```

| Value | UI meaning | Terminal? |
|---|---|---|
| `QUEUED` | Accepted by coordinator, not yet started; UI should offer `begin(id)` | No |
| `CONNECTING` | Establishing the peer session | No |
| `NEGOTIATING` | Exchanging offer/answer metadata | No |
| `WAITING_FOR_ACCEPT` | Remote peer must accept; show pending state | No |
| `ACTIVE` | Bytes moving; render progress/speed | No |
| `COMPLETED` | Finished successfully; enable "Open" | Yes |
| `FAILED` | Terminal error; read `failure` + `detail` (see §1.3) | Yes |
| `CANCELLED` | User cancelled | Yes |
| `INTERRUPTED` | Backgrounded/killed/network loss; offer `RECOVERING` UI affordance via `begin(id)` | Yes (for that run) |
| `BLOCKED_ENGINE_UNAVAILABLE` | **Current Stage 6 reality.** Stage 4/5 engines absent; no transfer can run. Never fake success. | Yes (until engine exists) |

### 1.3 `FailureCategory`

```kotlin
enum class FailureCategory {
    NONE, NETWORK, STORAGE, PERMISSION, PROTOCOL, PEER_REJECTED,
    INSUFFICIENT_SPACE, URI_REVOKED, ENGINE_UNAVAILABLE, INTERNAL
}
```

- `NONE` — no failure; normal states.
- `NETWORK` — transport/network unavailable; pair with connectivity UI.
- `STORAGE` / `INSUFFICIENT_SPACE` — destination write problem / out of space.
- `PERMISSION` — missing user-granted permission (e.g. notifications, URI grant).
- `PROTOCOL` — peer protocol mismatch/malformed exchange.
- `PEER_REJECTED` — remote user declined an incoming offer.
- `URI_REVOKED` — a previously granted `content://` URI is no longer valid; UI should prompt re-selection.
- `ENGINE_UNAVAILABLE` — Stage 4/5 engines absent; coordinator publishes `BLOCKED_ENGINE_UNAVAILABLE` with this category (CONTRACTS §2 engine-availability rule).
- `INTERNAL` — fallback; show generic message, surface diagnostics only via non-secret `detail`.

### 1.4 `TransferProgress` (the snapshot the UI renders)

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

Field contract for UI:
- `id` — opaque transfer identifier; use for all coordinator calls and list keys. Never parse it.
- `displayName` — safe to render directly; never a path or secret.
- `status` — authoritative state; drive UI from this value (not from events alone).
- `bytesTransferred` / `bytesTotal` — progress numerator/denominator; guard `bytesTotal == 0` before dividing.
- `speedBps` — bytes/second; format for display, do not recompute in UI.
- `failure` — paired with `status`; meaningful when status is `FAILED`/`BLOCKED_ENGINE_UNAVAILABLE`.
- `detail`, `destinationLabel`, `verification` — nullable, secret-free labels. Render as-is; never treat as paths or secrets.

### 1.5 `AppState` (global UI state)

```kotlin
enum class AppState { IDLE, CONNECTING, AWAITING_ACCEPT, TRANSFERRING, RECOVERING, DEGRADED }
```

| Value | UI meaning |
|---|---|
| `IDLE` | No active transfer. |
| `CONNECTING` | A session is being created/joined. |
| `AWAITING_ACCEPT` | Waiting on remote accept (send side) — mirror of `WAITING_FOR_ACCEPT`. |
| `TRANSFERRING` | At least one transfer `ACTIVE`. |
| `RECOVERING` | Re-attaching after interruption/process death; restore pending UI. |
| `DEGRADED` | Connectivity lost or engine blocked; show non-fatal banner. With Stage 4/5 absent, expect `DEGRADED` alongside `ENGINE_UNAVAILABLE`. |

### 1.6 `PlatformEvent` (one-shot UI events)

```kotlin
sealed interface PlatformEvent {
    data class Progress(val snapshot: TransferProgress) : PlatformEvent
    data class IncomingOffer(val id: String, val summary: String, val senderLabel: String?) : PlatformEvent
    data class StateChanged(val state: AppState) : PlatformEvent
    data class Error(val category: FailureCategory, val message: String) : PlatformEvent
}
```

UI handling rules:
- **Progress** — carries a full `TransferProgress` snapshot. Use for animations/toasts; the list state (`transfers`) remains the source of truth for rendering.
- **IncomingOffer** — the receive-side signal that a peer offered data. Present Accept/Reject affordances using `id`, `summary`, `senderLabel`. Trigger the accept/reject flow (§2.8).
- **StateChanged** — publish to the top-level app bar/status banner (`AppState`).
- **Error** — non-terminal or terminal error notice; render `message` (contract guarantees no secrets) and map `category` to user guidance. Do not attempt socket/engine interpretation.

Events are a `Flow<PlatformEvent>`; treat them as **one-shot** (consume once, e.g. via `LaunchedEffect` + channel), never as durable state.

---

## 2. Coordinator capability interface — the only entry point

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

All members are `DECLARED SEAM`. `transfers` is a `StateFlow` (always has a current value — safe to collect in Compose via `collectAsState`). `events` is a hot/cold `Flow` for one-shot signals. Boolean returns mean "the command was accepted by the coordinator"; UI must not assume the operation completed — observe the resulting `TransferStatus` via `transfers`.

### 2.1 `SendRequest` and `ReceiveRequest`

These are referenced by the frozen `TransferCoordinator` signatures above. They are part of the Stage 6 declared seam; their canonical field-level definitions are owned by the integration lead's `CONTRACTS.md` family and referenced by the capability implementations. The UI's responsibility is to construct them from **user-selected, safe inputs only**:

```kotlin
// send-side construction — UI supplies safe display name(s) and opaque URI(s),
// never resolved file paths. Engine-availability rule applies (see §3).
val id = coordinator.createSend(SendRequest(/* user-selected items + safe display name */))

// receive-side construction — UI supplies an opaque destination label,
// never a filesystem path.
val id = coordinator.createReceive(ReceiveRequest(/* opaque destination label */))
```

> **UI constraint:** The UI must never resolve a `content://` URI to a path, never read bytes, and never supply secrets when building these requests. Any storage/URI handling is owned by the SAF adapter (`platform/storage/**`), which the UI must not import. If a URI grant is revoked, the coordinator surfaces `FailureCategory.URI_REVOKED` via `Progress`/`Error`; the UI then prompts the user to re-select.

### 2.2 `HistoryQuery`

```kotlin
fun history(query: HistoryQuery): Flow<List<TransferRecord>>
```

`HistoryQuery` selects the history view (e.g. by direction/status/time range). The UI collects the returned `Flow` and renders `TransferRecord` rows; no direct Room access. `HistoryQuery`'s canonical definition is owned by the persistence contract (`ANDROID/TRANSFER_PERSISTENCE.md`, Team G); the UI consumes it opaquely.

### 2.3 `TransferRecord` (history row)

Persisted via Room (`wormhole_history.db`) with columns:

```
id, direction, displayName, itemCount, bytesTotal, startedAt, completedAt,
status, failureCategory, transport, destinationLabel, verification
```

Contract guarantees (CONTRACTS §7): **no secrets/keys/plaintext/file contents**; deleting history never touches user files; indexes on `status`, `startedAt`, `direction`. The UI renders `displayName`, `status`, `failureCategory`, timestamps and sizes, and may offer a per-row delete that calls `coordinator.deleteHistory(id)` — explicitly *history only*, never user files.

---

## 3. Declared seam vs implemented (honest status)

| Surface | Status | Evidence / note |
|---|---|---|
| All model types (§1) | `DECLARED SEAM` | Frozen in `CONTRACTS.md`; no compiled implementation yet at time of writing. |
| `TransferCoordinator` interface + methods (§2) | `DECLARED SEAM` | Contract-defined; platform adapters implement against it. |
| `SendRequest` / `ReceiveRequest` / `HistoryQuery` / `TransferRecord` | `DECLARED SEAM` | Types/fields defined by frozen contracts; persistence/engine adapters pending (Teams A/G/B/C). |
| Stage 4 transit engine | **NOT IMPLEMENTED** | `AUDIT/STAGE6_EXECUTION_LEDGER.md` §0; `core/transit/` frozen API only. |
| Stage 5 transfer engine | **NOT IMPLEMENTED** | `AUDIT/STAGE6_EXECUTION_LEDGER.md` §0; no `core/transfer/`. |
| Engine availability behavior | `DECLARED SEAM` (must be enforced) | `TransferEngineGateway` MUST throw typed `EngineUnavailableException`; coordinator MUST publish `TransferStatus.BLOCKED_ENGINE_UNAVAILABLE` + `FailureCategory.ENGINE_UNAVAILABLE`. **No fake success, no simulated transfer.** |
| Android runtime behavior (FGS/SAF/notifications/network/Doze/process death) | **BLOCKED — no device** | `adb devices` empty; no AVD. Gates recorded `BLOCKED — no device`, never `PASS`. |
| JVM-fakeable coordinator for Compose previews/tests | `DECLARED SEAM` (intended) | Capability interface is fakeable by design; UI should build a fake `TransferCoordinator` for previews rather than depending on real internals. |

**Implication for Stage 7 UI:** Build against these types and the interface. Expect early runs to report `BLOCKED_ENGINE_UNAVAILABLE` / `DEGRADED` — do not treat that as a UI bug. Do not "work around" the missing engine by simulating transfers; the contract forbids it.

---

## 4. Interaction flows (Stage 7 must support)

Each flow names the UI trigger, the exact coordinator call(s), and the state/event to observe. All calls are on the single `TransferCoordinator` instance injected into the UI (no internals).

### 4.1 Create / join session
- **Trigger:** user taps "Send" or "Receive", or enters a peer code / session link.
- **Calls:** `coordinator.createSend(params: SendRequest): String` or `coordinator.createReceive(params: ReceiveRequest): String`; store returned `id`.
- **Observe:** `events` → `StateChanged(CONNECTING)` and `Progress(CONNECTING → NEGOTIATING → WAITING_FOR_ACCEPT/ACTIVE)`; global `AppState`.
- **Failure:** `TransferStatus.FAILED` / `BLOCKED_ENGINE_UNAVAILABLE` with `FailureCategory` (e.g. `NETWORK`, `ENGINE_UNAVAILABLE`); surface via `Error` event.

### 4.2 Display connection status
- **Trigger:** app foregrounded / collection of state flows.
- **Observe:** `events` → `StateChanged(AppState)` for the banner (IDLE/CONNECTING/AWAITING_ACCEPT/TRANSFERRING/RECOVERING/DEGRADED); per-transfer `TransferStatus` from `transfers` for detail rows.
- **No network polling or `ConnectivityManager` in UI** — connectivity is owned by `platform/networking/**` (Team H) and surfaced as state/events only.

### 4.3 Select files
- **Trigger:** user taps "Add files" / "Choose folder".
- **UI action:** launch SAF via Activity Result APIs (`ACTION_OPEN_DOCUMENT`, `ACTION_OPEN_DOCUMENT_TREE`, `ACTION_CREATE_DOCUMENT`) **or** receive share-sheet intents (`ACTION_SEND`, `ACTION_SEND_MULTIPLE`).
- **Boundary:** UI passes returned opaque `content://` URIs + safe display names into `SendRequest`/`ReceiveRequest`; it must not call `.path`, open streams, or resolve paths. SAF/validation (≤100 items, ≤4 GiB/item, revoked grants) is the adapter's job. A revoked grant arrives as `FailureCategory.URI_REVOKED` → prompt re-selection.
- **Note:** Activity Result / intent plumbing is owned by Teams C (SAF) and E (sharing); the UI consumes a validated selection.

### 4.4 Send
- **Trigger:** user confirms selected files.
- **Calls:** `createSend(...)` → returns `id`; then `begin(id): Boolean` to start/attach the foreground service.
- **Observe:** `Progress` snapshots for `bytesTransferred`/`bytesTotal`/`speedBps`; `ACTIVE` → `COMPLETED`. For send side, `AppState.AWAITING_ACCEPT` while peer has not accepted.
- **If `begin(id)` returns false:** show a non-fatal message; re-check status via `transfers` (may be `INTERRUPTED`/`BLOCKED_ENGINE_UNAVAILABLE`).

### 4.5 Receive offer (incoming)
- **Trigger:** `events` → `PlatformEvent.IncomingOffer(id, summary, senderLabel)`.
- **UI action:** show an incoming-offer card / notification with `summary` and optional `senderLabel`, plus Accept and Reject actions. Do not read file contents; `summary` is already safe.
- **Calls on user choice:** `acceptIncoming(id): Boolean` or `rejectIncoming(id): Boolean`.
- **Observe:** resulting `Progress` status (`ACTIVE`, `COMPLETED`, or `FAILED` with `PEER_REJECTED` on the remote side).

### 4.6 Accept / reject
- **Trigger:** user taps Accept or Reject on the incoming-offer UI (or the notification actions ACCEPT / REJECT; CONTRACTS §5).
- **Calls:** `coordinator.acceptIncoming(id): Boolean` / `coordinator.rejectIncoming(id): Boolean`.
- **Observe:** `Progress` → `ACTIVE`/`COMPLETED` (accept) or `CANCELLED`/`FAILED(PEER_REJECTED)` (reject). Boolean return is command acceptance only.

### 4.7 Monitor
- **Trigger:** while any transfer is non-terminal.
- **Observe:** `coordinator.transfers: StateFlow<List<TransferProgress>>` via `collectAsState`; render per-row status, progress bar (`bytesTransferred`/`bytesTotal`), `speedBps`; react to `events.Progress` for transient highlights.
- **Throttling:** progress notifications are throttled to ≤5 Hz and only on change (CONTRACTS §5); UI should not depend on higher frequency.
- **Degraded/recovery:** `AppState.RECOVERING`/`DEGRADED` or `TransferStatus.INTERRUPTED` → show restore banner; user may resume via `begin(id)`.

### 4.8 Cancel
- **Trigger:** user taps Cancel on an active/queued transfer (or notification CANCEL action).
- **Calls:** `coordinator.cancel(id): Boolean`.
- **Observe:** `Progress` status → `CANCELLED`. Do not attempt direct engine/socket cancellation.

### 4.9 History
- **Trigger:** user opens History screen / applies a filter.
- **Calls:** `coordinator.history(query: HistoryQuery): Flow<List<TransferRecord>>`; collect and render rows.
- **Row action:** `coordinator.deleteHistory(id): Boolean` (history entry only — **never** user files; CONTRACTS §7). Confirm with the user that only the record is removed.
- **Boundary:** no Room/DAO import; no direct DB reads.

### 4.10 Notifications
- **Observe:** notification-driven UI is the mirror of `PlatformEvent` + `TransferStatus`. Channels: `transfer_progress` (IMPORTANCE_LOW) and `transfer_alerts` (IMPORTANCE_DEFAULT).
- **Actions:** incoming offer → ACCEPT / REJECT; active transfer → CANCEL / OPEN. notification text/extras are secret-free (CONTRACTS §5).
- **UI responsibility:** the notification actions must call the same coordinator methods (§4.5/§4.6/§4.8/§4.11) — never reimplement transport logic. If `POST_NOTIFICATIONS` is denied, surface `FailureCategory.PERMISSION` guidance; UI must not request forbidden permissions (CONTRACTS §9).

### 4.11 Open completed file
- **Trigger:** user taps "Open" on a `COMPLETED` receive row or notification OPEN action.
- **UI action:** open the opaque `destinationLabel` through SAF (`ACTION_OPEN_DOCUMENT`-style viewer intent) — the UI never knows or constructs a filesystem path. `destinationLabel` is a label, not a path.
- **Guard:** only offer this affordance when status is `COMPLETED` and `verification` is non-null/successful label (verification is secret-free). Do not read file bytes in UI.

### 4.12 Settings
- **Trigger:** user opens Settings.
- **UI scope:** display app state (§1.5), permission status for allowed permissions (`INTERNET`, `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_DATA_SYNC`, `POST_NOTIFICATIONS`), and an engine-availability banner. Must **not** expose or request forbidden permissions (contacts, location, microphone, camera, accessibility, `READ/WRITE_EXTERNAL_STORAGE`, `MANAGE_EXTERNAL_STORAGE`), and must not toggle internals.
- **Engine banner:** with Stage 4/5 absent, show that transfers are blocked (`ENGINE_UNAVAILABLE` / `BLOCKED_ENGINE_UNAVAILABLE`); settings cannot enable the engine — that is platform work, not UI.

---

## 5. Quick reference for Stage 7 implementers

1. Inject one `TransferCoordinator`; depend on nothing else from `core/` or `platform/`.
2. Collect `transfers` (StateFlow) for list/detail rendering; collect `events` (Flow) one-shot for toasts, incoming offers, banners, errors.
3. Drive UI from `TransferStatus` / `AppState`, not from ad-hoc flags. Render only safe fields.
4. Every mutating action is a coordinator call returning `String` (id) or `Boolean` (accepted) — observe state for the real outcome.
5. Expect `BLOCKED_ENGINE_UNAVAILABLE` / `DEGRADED` in Stage 6; never simulate success.
6. Build a JVM fake of `TransferCoordinator` for Compose previews/tests; device-runtime behavior remains `BLOCKED — no device` per the ledger.
