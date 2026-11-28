# Send Workflow — Stage 7 UI Contract Companion

**Owner:** C5 (Team C — Send workflow documentation). **Exclusive path:** `UI/SEND_WORKFLOW.md` only.
**Status:** DESIGN / STATIC ONLY. This document describes the intended UI send flow against the frozen
interfaces. It is not a claim that a transfer can run, that any Composable compiles, or that any
device behavior was measured. See **§11 Honest status** at the end.

**Binding inputs (do not modify):** `UI/STAGE7_CONTRACT.md` (§0 boundary, §2 tokens, §3 routes,
§4 canonical UI model + progress rule, §5 ViewModel contract), `ANDROID/API_SURFACE.md` (§0 boundary,
§1 observable model, §2 coordinator, §4 flows), `ANDROID/CONTRACTS.md` §2 (engine-availability rule,
line 61). On-disk evidence: `platform/foreground/TransferCoordinatorImpl.kt`, `core/api/*.kt`,
`platform/storage/**`, `platform/sharing/OutboundShare.kt`, and the canonical
`ui/src/main/kotlin/com/wormhole/android/ui/model/UiModels.kt` / `UiMappers.kt`.

---

## 1. What the send screen is (and is not)

The send route is `send` (`UI/STAGE7_CONTRACT.md:38`): *file selection → code/connection →
confirmation*. It is a pure **observer + command dispatcher** over one injected
`TransferCoordinator` (`API_SURFACE.md:140-157`, contract §0 at `STAGE7_CONTRACT.md:7`). The screen
owns no sockets, no crypto, no file bytes, no paths, no database, and no foreground-service start
of its own (`STAGE7_CONTRACT.md:7-11`; `API_SURFACE.md:9-20`).

The send screen is **not** a transfer engine and **not** a code generator. With Stage 4 transit and
Stage 5 transfer engines absent (`AUDIT/STAGE7_EXECUTION_LEDGER.md:12-14`; `API_SURFACE.md:203-205`),
the coordinator deterministically publishes `BLOCKED_ENGINE_UNAVAILABLE` +
`ENGINE_UNAVAILABLE` and `begin(id)` returns `false` (`TransferCoordinatorImpl.kt:298-317`,
`CONTRACTS.md:61`). No session code can be generated yet, so no QR representation can be produced
yet (`STAGE7_CONTRACT.md:13`). The UI must say this plainly and must never fabricate a code, a
progress value, a speed, an ETA, or a completed state (`STAGE7_CONTRACT.md:9`, `:78`;
`API_SURFACE.md:209`).

### 1.1 Roles

| Role | Responsibility | May import |
|---|---|---|
| `SendScreen` (Composable) | Render state, collect flows lifecycle-aware, dispatch intents | `ui/.../model/**`, `designsystem/**`, `theme/**`, Activity Result contracts |
| `SendViewModel` (Team C4) | Own `StateFlow<SendUiState>` + `SharedFlow<UiEffect>`; call coordinator; map snapshots via `UiMappers` | coordinator interface + UI model only (`STAGE7_CONTRACT.md:80-86`) |
| SAF/share adapters (Stage 6, not UI) | Validate URIs, take/release grants, stream bytes, enforce limits | `platform/storage/**`, `platform/sharing/**` — **never UI** |
| `TransferCoordinator` | Sole entry point for state and commands (`API_SURFACE.md:140-157`) | injected into UI; UI depends on interface only |

The ViewModel receives a **validated, safe selection** from the Activity Result / share-intent
plumbing (owned by Stage 6 SAF + sharing adapters, `API_SURFACE.md:231-232`). It converts each item
to `UiSelectedItem(displayName, mimeType, sizeBytes, isDirectory)` plus an **opaque URI string kept
outside the rendered UI model** — `UiSelectedItem` deliberately has no `uri` field
(`UiModels.kt:36-42`). The URI string is passed into the coordinator request only; it is never
shown, logged, or used as a list key in Compose (opaque `key` is used instead).

---

## 2. File selection: types, limits, and boundaries

### 2.1 Entry points (UI triggers)

| User action | Platform mechanism (outside UI) | UI receives |
|---|---|---|
| "Add files" | `ACTION_OPEN_DOCUMENT` via Activity Result API (`API_SURFACE.md:228-232`) | opaque `content://` URIs + safe display names |
| "Choose folder" | `ACTION_OPEN_DOCUMENT_TREE` (`STORAGE_ACCESS_FRAMEWORK.md:31-34`) | tree URI; children enumerated by the adapter, never by UI |
| Share-sheet send | `ACTION_SEND` / `ACTION_SEND_MULTIPLE` intent (`API_SURFACE.md:230`) | validated `IncomingShare.Items` / `Text` (`OutboundShare.kt:305-351`) |

Registration of launchers must happen **before STARTED**; getter helpers otherwise throw
(`STORAGE_ACCESS_FRAMEWORK.md:26`). Missing launchers surface as a provider-unavailable failure, not
a crash. UI uses `rememberLauncherForActivityResult`-style plumbing, never raw `startActivityForResult`.

### 2.2 Hard limits (enforced by the adapter, surfaced by UI as guidance)

These are Stage 6 `SharePolicy` constants, not UI policy to re-implement
(`FILE_SELECTION_AND_DESTINATIONS.md:44-46`; `CONTRACTS.md` §6):

- `MAX_ITEM_COUNT = 100` — 1..100 items per batch; empty or >100 is rejected
  (`OutboundShare.kt:195-232`, `:347-354`).
- `MAX_ITEM_BYTES = 4 GiB` per item; oversized size hint rejected (`OutboundShare.kt:129-158`).
- `MAX_NAME_LENGTH = 128`; names sanitized (`OutboundShare.kt:160-186`,
  `DocumentManager.kt:82-109`).
- `REQUIRED_SCHEME = "content"` — non-`content://` URIs rejected; **no** `file://`, no paths
  (`DocumentManager.kt:458-462`, `FILE_SELECTION_AND_DESTINATIONS.md:58`).
- Text payloads: small `EXTRA_TEXT` only, fixed safe name `shared-text.txt`, `text/plain`
  (`StreamSources.kt:522-540`). UI must not offer text as a "large file" path.

UI responsibility: **display** these limits in the selection helper text, and show a **non-fatal
rejection message** when the adapter rejects a batch. UI must **not** recount URIs, re-check sizes
from the filesystem, or resolve paths to enforce limits itself — duplication risks divergence.
When rejection reason labels arrive (`OutboundShare.kt:86-99`, fixed labels that never echo input),
render them verbatim as secret-free guidance.

### 2.3 URI opacity — non-negotiable

- Never call `.path`, never open a stream, never read bytes, never log a URI from a Composable or
  ViewModel (`API_SURFACE.md:15-18`, `:173`; `STAGE7_CONTRACT.md:7`).
- The only outbound payload is a **`SendRequest`** built from safe display name(s) + opaque URI
  string(s); the frozen `SendRequest` carries `itemUris: List<String>` (`TransferCoordinator.kt:64-68`).
  Note two shapes exist on disk: the frozen core seam has `itemUris`; the local mirror in the
  coordinator implementation has a single `displayName` + `bytesTotal` (`TransferCoordinatorImpl.kt:95-100`).
  The send UI builds the **frozen** shape; the integration lead reconciles the mirror at wiring time.
  Either way: no path, no secret, no bytes cross into UI.
- `UiSelectedItem.key` is an opaque, locally generated key for Compose `lazyItems`; it is not a URI
  and not a path.
- Display names are safe to render directly; destination labels are opaque and never paths
  (`API_SURFACE.md:95-102`).

### 2.4 Selection UX states

- `Loading` — initial/resolving selection metadata (contract example state,
  `STAGE7_CONTRACT.md:85`).
- `Selecting(items)` — list with per-row name, MIME, human-readable size, directory badge; Add files,
  Choose folder, Remove, Clear all.
- Empty selection → the Add files affordance is the primary action; Confirm is disabled with a
  reason ("Choose at least one item"), never a dead clickable button.
- Rejected batch → snackbar via `UiEffect.Message` (`UiModels.kt:120-126`); selection stays intact.

---

## 3. Review step

After selection, the user sees a review summary before any coordinator call:

- Item count and total displayed size. Size is the **adapter-supplied** `sizeBytes`; when unknown,
  show "Size unknown" rather than `0 B` (`StreamSources.kt:406` uses `UNKNOWN_SIZE = -1`;
  `DocumentManager.kt:331-351` returns `-1` when provider exposes no size).
- Per-item safe names only; directory items annotated "Folder".
- Destination/peer context is described in **opaque labels only** — e.g. "to Downloads" from
  `DOWNLOADS_DISPLAY_LABEL` (`DownloadsDestination.kt:31-32`), never a URI or path.
- A concise engine-status notice: "Transfers are unavailable in this build" is already true here;
  show it as an informational banner rather than waiting for the user to hit Begin and be surprised
  (honest behavior per §7).
- Primary action **Continue** → transition to connection/code step; secondary **Back** → selection.
- No confirmation of a real send is implied at this step — no code, no bytes, no network touched.

If `UiSettings.confirmBeforeSend == true` (`UiModels.kt:113`), the final "Begin send" step in §6 is
preceded by an explicit confirmation dialog; if false, Begin is a direct single-tap action but the
engine-unavailable banner stays visible either way.

---

## 4. Code generation / display / copy / QR (alternate representation only)

### 4.1 What is allowed

The Wormhole session code is a product of the **engine**, not the UI. The UI never invents, derives,
guesses, or formats a code. The canonical UI model carries a `UiWormholeCode(raw, nameplate, rest)`
(`UiModels.kt:50-55`) and `ConnectionPhase` includes `GENERATING_CODE`, `CODE_READY`,
`WAITING_FOR_PEER`, `CONNECTING`, `NEGOTIATING`, `CONNECTED`, `BLOCKED`, `ERROR` (`UiModels.kt:44-48`).
The send screen renders these **only** when the coordinator/engine actually supplies a real code;
there is no coordinator method that returns a code in the frozen surface (`API_SURFACE.md:143-154`),
so in the current baseline the code area must show the honest unavailable state, not a placeholder.

### 4.2 Honest unavailable behavior (the current reality)

- On entry to the code step, phase begins `GENERATING_CODE`; with the engine absent the coordinator
  publishes `BLOCKED_ENGINE_UNAVAILABLE` / `ENGINE_UNAVAILABLE` (via `begin`, §6) and never a code.
  The ViewModel maps this to `ConnectionPhase.BLOCKED` and `SendUiState.Blocked(reason)` with
  `UiFailure.ENGINE_UNAVAILABLE` guidance from `UiMappers.failureGuidance`
  (`UiMappers.kt:65-66`: "The transfer engine is not available in this build. Transfers are disabled.").
- Render: a clear blocked card — "Code unavailable — transfer engine not installed in this build."
  **No** fake `nameplate-rest` string, **no** "copy" button enabled, **no** QR image, **no** spinner
  that implies a code is coming. A spinner with no possible success is a misleading progress signal
  and is forbidden by the no-fake-progress rule (`STAGE7_CONTRACT.md:9`).
- `AppState.DEGRADED` arrives alongside blocked (`TransferCoordinatorImpl.kt:316`;
  `API_SURFACE.md:117`): show it as a non-fatal banner, not as a transient retry loop.

### 4.3 When a real code exists (future engine)

- Display the raw code as `nameplate rest` from `UiWormholeCode`, in a selectable, monospaced-styled
  text using `WormholeTheme.typography` tokens (`STAGE7_CONTRACT.md:24`).
- **Copy** action writes the raw code to clipboard and emits `UiEffect.Copied` for a "Copied"
  snackbar (`UiModels.kt:124`); copy is enabled **only** when a real code is present.
- **Share** action uses a plain text share intent (no file URI, no secrets beyond the code the user
  already sees); it must not be confused with the file send path.
- **QR** is strictly an **alternate rendering of that same code** (`STAGE7_CONTRACT.md:13`), not a
  new protocol and not a new secret. Render a QR bitmap from `UiWormholeCode.raw` only; if there is
  no real code, render the blocked card instead — never a placeholder/sample QR. QR generation is
  a pure encoding step in UI; it does not touch the engine.
- Camera permission is **never** requested from the send screen. QR **scanning** belongs to the
  receive flow and only on an explicit user scan request (`STAGE7_CONTRACT.md:12`).

### 4.4 Code state table

| Phase (`ConnectionPhase`) | UI | Coordinator observation |
|---|---|---|
| `IDLE` | No code area yet | — |
| `GENERATING_CODE` | Non-committal "Preparing session…" text, **no** fake code, short timeout to blocked if nothing arrives | `StateChanged(CONNECTING)` may arrive (`API_SURFACE.md:220`) |
| `CODE_READY` | Real code + Copy/Share/QR | Requires real engine-supplied code; absent in baseline |
| `WAITING_FOR_PEER` | "Waiting for recipient to connect" | `TransferStatus.WAITING_FOR_ACCEPT`, `AppState.AWAITING_ACCEPT` (`API_SURFACE.md:225`, `:237`) |
| `CONNECTING` / `NEGOTIATING` | "Connecting…" | `Progress(CONNECTING → NEGOTIATING)` (`API_SURFACE.md:220`) |
| `CONNECTED` | "Connected — review and begin" | `ACTIVE` would follow in a real engine |
| `BLOCKED` | Honest engine-unavailable card | `BLOCKED_ENGINE_UNAVAILABLE` / `ENGINE_UNAVAILABLE` / `StateChanged(DEGRADED)` |
| `ERROR` | Category-specific guidance, Retry/Done | `PlatformEvent.Error` (`API_SURFACE.md:134`) |

---

## 5. Connection states, confirmation, and begin

### 5.1 Exact coordinator calls

1. **Create** — `coordinator.createSend(SendRequest(...)) : String` returns an **opaque id**;
   store it, never parse it (`API_SURFACE.md:219`, `:96`). Safe construction only: display name(s)
   + opaque URI strings; no paths, no secrets (`API_SURFACE.md:161-173`,
   `TransferCoordinator.kt:54-68`). On the current implementation `createSend` yields
   `TransferStatus.QUEUED` (`TransferCoordinatorImpl.kt:211-217`, `:239-243`).
2. **Observe** — collect `coordinator.transfers` via `collectAsStateWithLifecycle()` and map each
   snapshot with `UiMappers` into `UiTransfer` (`STAGE7_CONTRACT.md:82`; `UiMappers.kt:14-26`).
   `transfers` is a `StateFlow` with an immediate current value (`API_SURFACE.md:157`), so it is safe
   as render source of truth.
3. **Events** — collect `coordinator.events` **one-shot** (channel + `LaunchedEffect`); never persist
   events as durable state (`API_SURFACE.md:136`). Handle `Progress` as transient highlight,
   `StateChanged` for app bar/banner, `Error` for snackbars/dialogs (`API_SURFACE.md:130-135`).
4. **Begin** — `coordinator.begin(id): Boolean` is the **only** trigger for foreground-service
   start/attach (`API_SURFACE.md:236`, `:238`; `STAGE7_CONTRACT.md:4`). In baseline it returns `false`
   and publishes blocked (`TransferCoordinatorImpl.kt:298-317`).
5. **Cancel** — `coordinator.cancel(id): Boolean`; observe `CANCELLED` (`API_SURFACE.md:258-260`).
6. **Recover** — for `INTERRUPTED`, offer Resume → `begin(id)` again (`API_SURFACE.md:255`).

**Boolean semantics:** every Boolean return means "command accepted", **not** "operation completed"
(`API_SURFACE.md:157`, `:249`). A `true` from `cancel`/`begin` is not a success signal. Always drive
the UI from `TransferStatus` in `transfers`. A `false` from `begin` is non-fatal: show a message and
re-read status (likely `INTERRUPTED` or `BLOCKED_ENGINE_UNAVAILABLE`) (`API_SURFACE.md:238`).

### 5.2 Confirmation step

`SendUiState.Confirming(...)` (`STAGE7_CONTRACT.md:85`): show item summary, destination label,
and the engine notice; actions **Begin send** and **Back**. When engine is already known blocked,
Begin may be disabled with an explanatory label ("Unavailable in this build") rather than allowing a
click that only produces an error — but the blocked state must still be reachable/explainable (e.g.
an info row) so the user is not left guessing.

### 5.3 Starting

`SendUiState.Starting` while `begin(id)` is dispatched. Since the coordinator call is synchronous,
this is a brief transitional state; do not animate a fake indefinite "starting" spinner into a
success. Observe the resulting snapshot immediately:

- Engine present (future): `QUEUED → CONNECTING → NEGOTIATING → WAITING_FOR_ACCEPT → ACTIVE → COMPLETED`.
- Engine absent (now): `QUEUED → BLOCKED_ENGINE_UNAVAILABLE` + `Error(ENGINE_UNAVAILABLE)` +
  `StateChanged(DEGRADED)`; `begin` returns `false`.

### 5.4 Mapping to UI states (one-way, via `UiMappers` only)

| `TransferStatus` | `UiTransferStatus` | Send UI |
|---|---|---|
| `QUEUED` | `PREPARING` | Review/ready; offer Begin |
| `CONNECTING`, `NEGOTIATING` | `CONNECTING` | Connecting indicator |
| `WAITING_FOR_ACCEPT` | `WAITING` | "Waiting for recipient" |
| `ACTIVE` | `TRANSFERRING` | Progress + speed + ETA (rules §6) |
| `COMPLETED` | `COMPLETED` | Done; progress may render |
| `FAILED` | `FAILED` | Error guidance by `UiFailure` |
| `CANCELLED` | `CANCELLED` | Cancelled state |
| `INTERRUPTED` | `INTERRUPTED` | Recover banner → `begin(id)` |
| `BLOCKED_ENGINE_UNAVAILABLE` | `BLOCKED` | Engine-unavailable card, `DEGRADED` banner |

Mapping lives **only** in `model/UiMappers.kt` (`STAGE7_CONTRACT.md:76`; `UiMappers.kt:14-26`);
feature code must not write its own `when`.

---

## 6. Progress observation, cancel, retry

### 6.1 Progress rendering rules (binding)

From `STAGE7_CONTRACT.md:78` and `UiModels.kt:75-95`:

- Progress bar **only** when `bytesTotal > 0` **and** status is `TRANSFERRING` or `COMPLETED`
  (`canShowProgress`). For `PREPARING`, `CONNECTING`, `WAITING`, `BLOCKED`, `FAILED`, `CANCELLED`,
  `INTERRUPTED`: **no** determinate bar.
- ETA **only** when status `TRANSFERRING`, `speedBps > 0`, and bytes remain (`canShowEta`);
  otherwise show "—". Speed is the coordinator's `speedBps` formatted for display — **do not
  recompute** it (`API_SURFACE.md:100`).
- `progressFraction` clamps to `[0,1]` and uses `bytesTransferred / bytesTotal` only when
  `bytesTotal > 0` (`UiModels.kt:80-81`). Guard against division by zero.
- Notifications/progress snapshots are throttled to ≤5 Hz and only on change (`API_SURFACE.md:254`);
  UI must not depend on higher frequency. `events.Progress` is a full snapshot for transient
  effects; `transfers` is the source of truth (`API_SURFACE.md:131`).
- Never show completed/success, byte counts, speed, or ETA in the baseline — the engine cannot
  produce them, and fabricating them is a contract violation (`STAGE7_CONTRACT.md:9`).

### 6.2 Cancel

- Affordance on non-terminal states: **Cancel** → `coordinator.cancel(id): Boolean`
  (`API_SURFACE.md:258-260`; `TransferCoordinatorImpl.kt:339-342` sets `CANCELLED` with detail
  "Cancelled by user"). No direct engine/socket cancellation from UI.
- Confirm dialog for active transfers to avoid accidental loss; queued/waiting can cancel directly.
- After cancel, render `UiTransferStatus.CANCELLED` as terminal; offer **Done** and **Send again**
  (which starts a fresh selection, not a reuse of stale URI grants).

### 6.3 Retry / recovery

- `INTERRUPTED` (backgrounded/killed/network loss): show restore banner; **Resume** → `begin(id)`
  (`API_SURFACE.md:255`). This is "re-attach", not a new transfer.
- `FAILED` with a category: **Retry** is allowed only when the cause is plausibly transient
  (`NETWORK`, `STORAGE`, `PERMISSION`, `ENGINE_UNAVAILABLE` after engine becomes available). For
  `URI_REVOKED` the correct action is **re-select**, not blind retry (§7).
- Retry always goes through the coordinator; never restart streams or touch URIs from UI.

---

## 7. Errors — exact categories and UI behavior

`UiFailure` mirrors `FailureCategory` (`UiModels.kt:28-31`; `UiMappers.kt:28-39`). Guidance strings
come from `UiMappers.failureGuidance` (`UiMappers.kt:56-68`), which are secret-free.

| Category | When it appears on send | UI behavior |
|---|---|---|
| `ENGINE_UNAVAILABLE` | **Baseline default**: paired with `BLOCKED_ENGINE_UNAVAILABLE` after `begin(id)` (`TransferCoordinatorImpl.kt:314-317`; `CONTRACTS.md:61`) | Honest blocked card + `DEGRADED` banner. No retry loop, no fake success. Message: "The transfer engine is not available in this build. Transfers are disabled." |
| `URI_REVOKED` | Previously granted `content://` URI invalid (`API_SURFACE.md:73`, `:173`, `:231`; `FILE_SELECTION_AND_DESTINATIONS.md:85-93`) | Prompt **re-selection** of the affected document through the picker; clear only that item; never reconstruct a path or silently re-take the grant. Detail from `PlatformEvent.Error` is secret-free. |
| `NETWORK` | Transport/network unavailable (`API_SURFACE.md:69`) | Offline guidance + Retry when connectivity returns. UI does **not** poll `ConnectivityManager`; connectivity is surfaced as `DEGRADED` state by platform networking (`API_SURFACE.md:226`). |
| `PERMISSION` | Missing user-granted permission (e.g. denied `POST_NOTIFICATIONS`, URI grant) (`API_SURFACE.md:71`, `:271`) | Guidance to enable in Settings; allowed permissions only (`STAGE7_CONTRACT.md:12`). Never request forbidden permissions (contacts/location/mic/camera-at-startup/storage). |
| `STORAGE` / `INSUFFICIENT_SPACE` | Destination write problem / out of space on receive-side mostly; can appear if adapter validation fails on send metadata (`API_SURFACE.md:70`) | Guidance to choose another location / free space; no path shown. |
| `PROTOCOL` | Peer protocol mismatch/malformed exchange (`API_SURFACE.md:72`) | "Confirm both clients use a compatible version" (`UiMappers.kt:61`). |
| `PEER_REJECTED` | Remote declined an offer (receive-side primarily; send may see it if peer rejects) | "The recipient declined the transfer." No retry spam. |
| `INTERNAL` | Fallback only (`API_SURFACE.md:75`) | Generic message; show `detail` only if secret-free; never dump exception text. |

**Error handling mechanics:** `PlatformEvent.Error` is one-shot; map `category` through
`UiMappers.failure`, render `message` verbatim (contract guarantees no secrets, `API_SURFACE.md:134`),
emit `UiEffect.Message` for snackbars or set `SendUiState.Error(UiFailure, String)` for blocking
errors (`STAGE7_CONTRACT.md:85`). Do **not** elide `ENGINE_UNAVAILABLE` into `INTERNAL` — callers must
distinguish it (`ContractModels.kt:48-51`).

**`begin(id) == false` specifically:** non-fatal; show a short message, then re-read status from
`transfers` (`API_SURFACE.md:238`). In baseline it is always false with blocked state — do not treat
that as a UI bug (`API_SURFACE.md:209`).

---

## 8. Boundary rules (no paths / secrets / bytes in UI) — recap

1. UI imports only `TransferCoordinator` + UI model + design system; **no** `core/**`, `platform/**`,
   `data/**`, Room, sockets, crypto, `ContentResolver` streams (`STAGE7_CONTRACT.md:7`;
   `API_SURFACE.md:15-18`).
2. UI never resolves `content://` to a path, never reads bytes, never derives keys/codes
   (`API_SURFACE.md:173`).
3. Safe fields only: `displayName`, `destinationLabel`, `detail`, `verification` — render as-is,
   never as paths/secrets (`API_SURFACE.md:95-102`). `detail` is clipped to 200 chars and newline-
   stripped by the coordinator (`TransferCoordinatorImpl.kt:419-425`).
4. Opaque id used as list key and for all calls; never parsed (`API_SURFACE.md:96`).
5. Previews/tests use a JVM fake coordinator; production observes the injected real coordinator
   (`STAGE7_CONTRACT.md:8`; `API_SURFACE.md:207`).
6. No production mock data, no fabricated progress/success (`STAGE7_CONTRACT.md:8-9`).
7. QR encodes a real code only; no placeholders (`STAGE7_CONTRACT.md:13`).
8. Deep links: only validated `wormhole://receive?code=...`; no secret logged (`STAGE7_CONTRACT.md:48`).
   The send screen does not create such links.

---

## 9. Accessibility and responsive notes

These align with Team I's audits (`UI/ACCESSIBILITY_AUDIT.md`, `UI/RESPONSIVE_LAYOUT_AUDIT.md`,
ledger `AUDIT/STAGE7_EXECUTION_LEDGER.md:45`). Send-specific requirements:

- **Semantics:** every status change (`Connecting`, `Waiting for recipient`, `Blocked`, `Cancelled`,
  error guidance) is announced via `Modifier.semantics { liveRegion = LiveRegionMode.Polite }` or a
  snackbar; blocked state uses an assertive announcement once. Item rows expose name, size, and
  folder badge as merged semantics; Remove buttons have explicit labels ("Remove report.pdf").
- **Focus & keyboard:** selection list, Add files, Confirm, and Cancel are keyboard reachable in
  logical order; focus moves to the blocked card / error dialog when it appears; dialogs trap focus
  and restore on dismiss. Copy action announces "Copied" via `UiEffect.Copied`.
- **Touch targets:** all actions ≥48 dp using design-system components (Team A/I), not local dp values.
- **Contrast:** blocked/danger and muted/success semantic colors come from `WormholeTheme.colorScheme`
  extended tokens (`STAGE7_CONTRACT.md:23`); never hardcode `Color(...)` in feature code
  (`STAGE7_CONTRACT.md:30`). Status is never conveyed by color alone — pair with text/icon.
- **Text scaling:** all text in `sp` via `WormholeTheme.typography`; fluid/responsive to font scale
  (`STAGE7_CONTRACT.md:24`). Long display names wrap/truncate gracefully.
- **Reduced motion:** transitions and any progress animation gated on `WormholeTheme.motion` and
  reduced-motion setting (`STAGE7_CONTRACT.md:28`); Team H owns implementation.
- **Responsive (WindowSizeClass, Team I/B):** compact → single column with bottom nav; medium → rail
  with two-pane review (selection summary beside code step); expanded → permanent drawer + wider
  review summary. Selection list adapts column count; blocked card remains prominent, never hidden
  behind a drawer. State restoration across configuration changes via ViewModel/SavedStateHandle
  (`STAGE7_CONTRACT.md:47-48`).
- **Loading/empty/error/content:** every send sub-state has all four (`STAGE7_CONTRACT.md:49`):
  Loading (metadata resolve), Empty (no items), Error (rejection/blocked), Content (selection/code).

---

## 10. Test cases (for Team J; described, not executed here)

ViewModel tests with a **fake coordinator** (`STAGE7_CONTRACT.md:8`) should cover:

1. `createSend` called once with safe display name + opaque URI list; returned opaque id stored and
   never parsed; no path/secret in captured request.
2. Initial snapshot `QUEUED` → `UiTransferStatus.PREPARING`; Begin affordance enabled (or explicitly
   disabled with engine notice when blocked known).
3. `begin(id)` returns `false` + snapshot `BLOCKED_ENGINE_UNAVAILABLE` + `Error(ENGINE_UNAVAILABLE)` +
   `StateChanged(DEGRADED)` → state is `Blocked`, guidance is engine-unavailable text, **no** code,
   **no** QR, **no** progress/success.
4. No fabricated fields: in blocked/preparing/waiting states `canShowProgress == false`,
   `canShowEta == false`, `etaSeconds == null`, speed/ETA render "—".
5. `WAITING_FOR_ACCEPT` → `WAITING` with "Waiting for recipient"; `AppState.AWAITING_ACCEPT`
   reflected in banner.
6. `ACTIVE` snapshot with `bytesTotal > 0`, `speedBps > 0` → `canShowProgress == true`, fraction
   clamped to `[0,1]`, ETA computed from coordinator speed only. (Requires a fake engine snapshot;
   production baseline never reaches this.)
7. `bytesTotal == 0` → no division by zero; no determinate bar.
8. `URI_REVOKED` error → re-selection prompt emitted; affected item cleared; no path logged.
9. `NETWORK` / `PERMISSION` / `PROTOCOL` / `STORAGE` / `INTERNAL` errors map to exact guidance
   strings from `UiMappers.failureGuidance`; `ENGINE_UNAVAILABLE` never mapped to `INTERNAL`.
10. `cancel(id)` → observe `CANCELLED`; `false` return treated as command-not-accepted, not an
    operation result; no direct engine call.
11. `INTERRUPTED` → recovery banner; Resume calls `begin(id)` again with same opaque id.
12. Share-sheet batch of 101 items / >4 GiB / `file://` URI → adapter rejection label shown as
    non-fatal snackbar; no URI echoed in UI/log.
13. Real `UiWormholeCode` supplied by fake engine → Copy emits `UiEffect.Copied`; QR encodes the
    same raw string; blocked state disables both.
14. Events consumed one-shot: duplicate collected `Error` does not duplicate snackbar; `transfers`
    remains render source after events channel drains.
15. Config change / process recreation restores selection step and transfer id from ViewModel state.
16. Compose semantics tests: blocked card announced; Cancel/Confirm buttons have labels; progress
    absent in blocked state; touch-target/contrast handled by design system.
17. Deep link `wormhole://receive?code=...` validated and not logged — belongs to receive team; send
    must not create it.

**Compile/test status:** none run for this document. See §11.

---

## 11. Honest status

- **Written against:** frozen contracts and on-disk sources cited above, read on 2026-11-27.
  File:line references are to the current workspace; the integration lead may reconcile the
  namespace/field-shape mirrors noted in §2.3 and §1 without changing any method name.
- **Compile:** `BLOCKED — no SDK/wiring verified for this document`. No `./gradlew` command was run;
  no compile result is claimed.
- **Tests:** none executed; the cases in §10 are specifications for Team J, not results.
- **Runtime / device:** `BLOCKED — no device` (`adb devices` empty, no AVD —
  `AUDIT/STAGE7_EXECUTION_LEDGER.md:15`, `API_SURFACE.md:206`). SAF picker, grants, notifications,
  FGS start, and network behavior cannot be measured here.
- **Engine:** Stage 4 transit and Stage 5 transfer engines are **NOT IMPLEMENTED**
  (`AUDIT/STAGE7_EXECUTION_LEDGER.md:12-14`); `begin(id)` always blocks. Therefore the real send
  flow in this build ends at the honest engine-unavailable state. Everything describing code display,
  progress, or completion is conditional on a future real engine and is explicitly marked as such.
- **Known deviations from contract:** none by this document. This doc does not modify any bound
  file; it only references them. The two `SendRequest` shapes on disk (frozen core seam with
  `itemUris` vs local coordinator mirror with `displayName`/`bytesTotal`) are an existing integration
  discrepancy reported for the lead, not a deviation introduced here (`§2.3`).
