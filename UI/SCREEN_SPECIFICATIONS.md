# Stage 7 Screen Specifications (Team B — B5)

**Owner:** B5 (docs only). **Status:** SPECIFIED; runtime **BLOCKED — no SDK/device** (no compile or device evidence; contract `UI/STAGE7_CONTRACT.md §7` line 95). Audience: screen owners B2–G4, integration lead, Team J test authors.

**Sources of truth:** `UI/STAGE7_CONTRACT.md` (§0 boundary/honesty rules; §2 design tokens; §3 routes; §4 canonical `UiTransfer`/`UiMappers`; §5 ViewModel contract), `ANDROID/CONTRACTS.md §2` (`TransferCoordinator` methods, lines 42–53), `UI/.../model/UiModels.kt` (integration-lead types), `UI/.../model/UiMappers.kt` (only mapping), and the on-disk teammates' state shapes (`ui/.../send/SendUiState.kt`, `ui/.../receive/CodeEntryScreen.kt:90–149`, `ui/.../transfers/TransfersUiState.kt`). Route names come from `ui/.../navigation/Routes.kt:47–85`. Navigation semantics are detailed in `UI/NAVIGATION_ARCHITECTURE.md` (B5, same ownership batch).

---

## 0. Cross-screen rules (apply to every screen below)

1. **Boundary (contract §0.1):** composables and ViewModels depend only on `TransferCoordinator` and UI model types. No `core/**`, `platform/**`, `data/**`, Room, sockets, crypto, or `ContentResolver` stream access in feature packages. SAF URIs are opaque (`ANDROID/CONTRACTS.md §4` lines 78–81); destinations are opaque labels, never paths.
2. **Honest engine state (contract §0.3, §4):** engines absent (`AUDIT/STAGE7_EXECUTION_LEDGER.md §0` lines 12–13). `begin()` publishes `BLOCKED_ENGINE_UNAVAILABLE` + `ENGINE_UNAVAILABLE` and `AppState.DEGRADED` (`platform/foreground/TransferCoordinatorImpl.kt:298–317`). Every action that would start a transfer ends in the truthful `BLOCKED` state. **No fabricated bytes, speed, ETA, code, or success.**
3. **Progress rule (contract §4 lines 78–79; `UiModels.kt:75–89`):** progress bar only when `bytesTotal > 0` AND status ∈ {`TRANSFERRING`, `COMPLETED`} (`UiTransfer.canShowProgress`); ETA only when `speedBps > 0` AND status == `TRANSFERRING` (`canShowEta`, `etaSeconds`); otherwise "—".
4. **ViewModel contract (§5 line 82):** `StateFlow<UiState>` + `SharedFlow<UiEffect>`; collect with `collectAsStateWithLifecycle()`; one-shot effects consumed once (snackbar/navigation/copy). No mock data in production; fakes only in previews/tests (§0.2).
5. **Design tokens (§2):** all colors/typography/spacing/shape/elevation/motion from `WormholeTheme.*`; no hardcoded `dp`/`sp`/`Color(...)` in feature composables. Icons from Team A set (shell currently uses text fallback, `AppShell.kt:223–228`).
6. **States (§3 line 49):** every screen renders loading / empty / error / content. Global top banner + snackbar (`AppShell.kt:161–172`) are shared. Banner text derives only from `UiAppState` via `statusBannerText` (`AppShell.kt:119–126`); `DEGRADED` uses `UiMappers.failureGuidance(ENGINE_UNAVAILABLE)`.
7. **A11y baseline (Teams I; contract §2 font scaling):** semantics on interactive rows and status text (content descriptions), ≥48dp touch targets (token spacing), keyboard focus order matching visual order, text scaling via `sp`, reduced-motion gating. Each screen below lists screen-specific notes; the canonical audit is `UI/ACCESSIBILITY_AUDIT.md`.
8. **Responsive (contract §3 line 47):** compact = bottom bar + single pane; medium = rail + optional two-pane; expanded = permanent drawer (B4 currently renders rail for both medium/expanded — see `NAVIGATION_ARCHITECTURE.md §8` deviation). Each screen lists its responsive behavior.

---

## 1. Home (`home`)

- **Purpose:** orientation hub — app state at a glance, quick actions into Send/Receive/Transfers, a short preview of active transfers, and a clear, honest engine-unavailable notice.
- **Entry points:** app start (`startDestination = home`, Stage 6 precedent `WormholeNavHost.kt:81`); bottom bar/rail/drawer "Home"; Back from any top-level screen (single-top restore-state pattern, `NAVIGATION_ARCHITECTURE.md §4.2`); "Go home" fallback.
- **State machine:** `Loading` (await first `coordinator.transfers` snapshot) → `Content(active: List<UiTransfer>, appState: UiAppState)`; overlays `Empty` (no active rows) and `Error` (from `PlatformEvent.Error` snackbar); when `appState == DEGRADED` the content still renders but the banner discloses engine absence. No independent "success" state exists.
- **Data source:** collects `coordinator.transfers: StateFlow<List<TransferProgress>>` (`CONTRACTS.md:20`) mapped through `UiMappers` (`UiMappers.kt:14–51`); collects `coordinator.events` one-shot for errors/offers; app state from `PlatformEvent.StateChanged(AppState)` (`CONTRACTS.md:34`). Own ViewModel (B3) follows §0.4. Stage 6 precedent `HomeScreen.kt:23–57` already renders honest blocked copy and ≤3 active rows.
- **Actions:** quick actions navigate to `send`, `receive`, `transfers` (`HomeScreen.kt:60–72`); row tap → `transfers/{id}`; offer Accept/Reject → `coordinator.acceptIncoming(id)` / `rejectIncoming(id)` (`CONTRACTS.md:47–48`); error acknowledged via snackbar dismissal (one-shot).
- **A11y notes:** banner must be announced (`liveRegion`) when it appears because `DEGRADED` changes the meaning of the screen; quick-action buttons have distinct labels and icon content descriptions; active rows expose direction + status + safe display name in one content description; no color-only status encoding.
- **Responsive:** compact stacks banner → actions → preview in one vertical column; medium places preview beside actions; expanded adds a wider recent-activity panel. Preview limit stays 3 (Stage 6 precedent `HomeScreen.kt:52`).
- **Empty / error / loading:** no active transfers → "Nothing in progress" plus actions; engine banner from `UiMappers` guidance (not a success message); loading skeleton only until first StateFlow emission, which is immediate by contract (`HANDOFF.md:35`).

---

## 2. Send (`send`) — selection → code/connection → confirmation

- **Purpose:** let the user pick items, establish/observe a connection code, confirm the transfer, and start it — surfacing engine unavailability honestly at the point of starting.
- **Entry points:** Home quick action ("Send files"); bottom bar/rail/drawer "Send"; Android share sheet (`ACTION_SEND`/`SEND_MULTIPLE`) may deep-link into selection via the share-intake activity (`AndroidManifest.xml:53–64`, `ANDROID/CONTRACTS.md §6` lines 90–95) — validate action/type/item count ≤100/size ≤4 GiB before showing items.
- **State machine:** `Loading` → `Selecting(items: List<UiSelectedItem>)` → `Connecting(code: String?, phase: ConnectionPhase)` → `Confirming(...)` → `Starting` → terminal `Blocked(reason)` today; alternate `Error(UiFailure, String)` (`SendUiState` contract example, `STAGE7_CONTRACT.md:85`; on-disk shape `ui/.../send/SendUiState.kt`). `ConnectionPhase` values from `UiModels.kt:45–48` (`IDLE`, `GENERATING_CODE`, `CODE_READY`, `WAITING_FOR_PEER`, `CONNECTING`, `NEGOTIATING`, `CONNECTED`, `BLOCKED`, `ERROR`). Steps are ViewModel state, not back-stack entries (`NAVIGATION_ARCHITECTURE.md §2.3`). Back at step 1 exits `send`.
- **Data source:** selection via SAF `ACTION_OPEN_DOCUMENT`/`ACTION_OPEN_DOCUMENT_TREE` Activity Result APIs (`CONTRACTS.md §4` lines 77–81); ViewModel builds `SendRequest` (`HANDOFF.md:61–65`: `items, displayName?, destinationLabel?`) and calls `coordinator.createSend(params): String` (`CONTRACTS.md:45`) then `coordinator.begin(id)` (`CONTRACTS.md:50`); statuses/errors observed through `coordinator.transfers` + `coordinator.events`. **QR display** (`ui/.../send/WormholeCodeDisplay.kt`) may encode a real code only when one exists; with engines absent it renders the unavailable state (contract §0.7).
- **Actions:** add/remove items; submit selection; copy code (`UiEffect.Copied`); share code via system share sheet; confirm → `begin(id)`; cancel → `coordinator.cancel(id)` (`CONTRACTS.md:49`) and step back; retry on `Error`.
- **A11y notes:** file chips expose safe display name + size in content description; code display is selectable and has a "Copy code" button (never requires long-press); copy confirmation via `UiEffect.Copied` snackbar; phase changes announced; QR image (if any) has a text alternative with the raw code available through the copy button; camera never required to send.
- **Responsive:** compact = one column, step indicator; medium = selection list beside code/confirmation card; expanded = three-column wizard with persistent summary. Confirmation is a full step on compact, an inline card on wide screens.
- **Empty / error / loading:** no items → "Choose files to send"; code unavailable because engine absent → explicit `Blocked` with `UiMappers.failureGuidance(ENGINE_UNAVAILABLE)` (`UiMappers.kt:65–66`), **not** a generated code; selection load errors use typed `UiFailure` guidance; revoked URI grants → `URI_REVOKED` guidance ("A selected file is no longer available. Please choose it again.").

---

## 3. Receive (`receive`) — entry → offer → destination

- **Purpose:** enter or scan a Wormhole code, observe incoming offers, choose an opaque destination label, and accept/reject — with manual entry always available.
- **Entry points:** bottom bar/rail/drawer "Receive"; Home quick action; validated deep link `wormhole://receive?code=...` (pre-fills code entry, see `NAVIGATION_ARCHITECTURE.md §5`); global incoming-offer event.
- **State machine:** code entry `CodeEntryUiState.Editing / Connecting(phase) / Failed(error) / Blocked` (`CodeEntryScreen.kt:107–144`); code validation is offline via `CodeValidation.Valid/Invalid` (`CodeEntryScreen.kt:90–94`); error taxonomy `CodeEntryError.InvalidCode / ExpiredSession / PeerRejected / ConnectionFailed(UiFailure)` (`CodeEntryScreen.kt:100–105`). After a valid code: offer step (when `PlatformEvent.IncomingOffer` arrives) → destination selection → start → `Blocked` today. Back from step 1 exits `receive`.
- **Data source:** ViewModel calls `coordinator.createReceive(ReceiveRequest(...))` (`CONTRACTS.md:46`; fields `displayName?, destinationLabel?` per `HANDOFF.md:66–69`; D4's comment at `CodeEntryScreen.kt:71` expects `ReceiveRequest(code = validated.raw)` — integration lead must reconcile the exact field set, contract §3 line 17 warns fields may be ASSUMPTION-marked); maps statuses/phases via `UiMappers.transferStatus`/`appState` (`UiMappers.kt:14–51`); failure text from `UiMappers.failureGuidance` only — never echo code/key/path (`CodeEntryScreen.kt:74–78`). Offer events come from `coordinator.events` (`PlatformEvent.IncomingOffer`, `CONTRACTS.md:32`); acceptance/rejection via `acceptIncoming`/`rejectIncoming` (`CONTRACTS.md:47–48`).
- **Actions:** type/paste code (`onCodeChanged`/`onPasteRequested`), request QR scan (`onScanRequested` — camera permission **only** on explicit request), handle `onScanDenied` (manual entry stays usable), `onSubmitCode`, `onCancel`; offer Accept/Reject; destination pick (opaque label); retry.
- **A11y notes:** code field has a clear label and supporting text; scan button announces that manual entry remains available; scan denial is conveyed by text, not color only; offer card exposes sender label + summary + two distinctly labeled buttons; destination picker announces the selected label; no camera permission prompt at startup (contract §0.6, `CodeEntryScreen.kt:80–83`).
- **Responsive:** compact = stacked entry/offer/destination steps; medium = code entry beside offer list; expanded = persistent offer panel with destination picker in a side pane. Deep-link prefill shows on all widths.
- **Empty / error / loading:** no offer → "Waiting for a sender…"; invalid code → generic `InvalidCode` message (no code echo); expired/rejected/failed → typed guidance; engine absent → `CodeEntryUiState.Blocked(ENGINE_UNAVAILABLE)` with honest guidance (`CodeEntryScreen.kt:133–143`), no fabricated code or success.

---

## 4. Transfers dashboard (`transfers`, `transfers?id=`, `transfers/{id}`)

- **Purpose:** live list of in-flight/recent transfers with truthful progress and per-row actions; detail view for one transfer.
- **Entry points:** bottom bar/rail/drawer "Transfers"; Home preview/quick action; deep link variant `transfers?id=` opens the detail pane directly; History row tap → `transfers/{id}`; status-banner action.
- **State machine:** `Loading` (until first `transfers` emission) → `Content(rows)`; `Empty` (no rows); `Error` (from `PlatformEvent.Error` snackbar); each row's own state is `UiTransfer.status` mapped through `UiMappers.transferStatus` (`UiMappers.kt:14–26`), with terminal states `COMPLETED/FAILED/CANCELLED/INTERRUPTED/BLOCKED` (`UiModels.kt:91–95`). Detail screen mirrors the selected row or shows `NotFound` for an invalid `id` (`NAVIGATION_ARCHITECTURE.md §3`).
- **Data source:** `coordinator.transfers: StateFlow<List<TransferProgress>>` (`CONTRACTS.md:20`) → `UiTransfer`; `coordinator.events` for errors/offers; detail may cross-check `coordinator.history(query)` (`CONTRACTS.md:51`) for metadata of a finished transfer. `TransfersUiState` on disk (`ui/.../transfers/TransfersUiState.kt`) is the team-owned shape; contract §5 requires StateFlow + SharedFlow.
- **Actions:** row tap → detail; start/attach → `coordinator.begin(id)`; cancel → `coordinator.cancel(id)`; accept/reject incoming offer; acknowledge error. Because engines are absent, `begin()` yields `BLOCKED` and a `DEGRADED` banner (`TransferCoordinatorImpl.kt:298–317`) — the row/detail must show that, not "running."
- **A11y notes:** each row is a semantically grouped, clickable item with content description "direction, display name, status, progress if any"; progress indicator exposes `progress` semantics and is hidden entirely when `canShowProgress == false`; actions are separate focusable buttons with text labels; error banner announced; no byte/speed values presented when fabricated (they are never fabricated — §0.3).
- **Responsive:** compact = list; tapping opens detail screen (pushed). Medium = list + detail side pane when width allows. Expanded `?id=` = detail pane preselected beside the list. Row density from `UiSettings` (theme/prefs) uses token spacing only.
- **Empty / error / loading:** empty list → "No active transfers" + link to History; invalid detail id → "Transfer not found" + Back; per-row failure uses `UiMappers.failureGuidance` (e.g., `ENGINE_UNAVAILABLE` → "The transfer engine is not available in this build. Transfers are disabled."); loading skeleton clears on first StateFlow emission.

---

## 5. Transfer detail (`transfers/{id}`)

- **Purpose:** full, secret-free view of one transfer — status, truthful progress, destination label, verification label — and its available actions.
- **Entry points:** Transfers row tap; `transfers?id=` deep variant; History row tap (read-only framing for finished records).
- **State machine:** `Loading` → `Content(transfer: UiTransfer)`; terminal `NotFound` (bad/absent id); `Error(UiFailure)` overlay surfaced as snackbar/banner via `UiMappers.failureGuidance`. Status, progress, and ETA are derived strictly from `UiTransfer.canShowProgress` / `canShowEta` (`UiModels.kt:75–89`).
- **Data source:** resolve `id` against `coordinator.transfers` and, for finished records, `coordinator.history(HistoryQuery(...))` (`CONTRACTS.md:51`; `TransferRecord` fields at `HANDOFF.md:78–91`). Display fields: `displayName`, `direction`, `status`, `destinationLabel`, `verification`, `itemCount`, `startedAt`/`completedAt` (`UiModels.kt:58–74`). No secrets, paths, or raw URIs rendered.
- **Actions:** Start/attach (`begin`), Cancel (`cancel`), Copy verification label (`UiEffect.Copied`), Back/Up to originating list, "View in History" for terminal records. All coordinator calls return `Boolean` meaning "command accepted," not completion (`HANDOFF.md:38`) — the UI waits for the next snapshot.
- **A11y notes:** status is text, not just an icon/color; verification label has an explicit copy button; progress semantics only when `canShowProgress`; error guidance announced; focus returns to the originating row on Back.
- **Responsive:** compact = full-screen detail; medium = detail pane beside list; expanded = detail in the center pane with context in side panes. `?id=` preserves the detail selection across rotation via saved state (`NAVIGATION_ARCHITECTURE.md §6`).
- **Empty / error / loading:** unknown id → NotFound empty state with "Back to transfers"; engine-blocked transfer → status `BLOCKED` + guidance, **no** progress bar and ETA "—"; loading skeleton replaces values until snapshot arrives.

---

## 6. History (`history`, `history?direction=&status=`)

- **Purpose:** browse, search, filter, and sort completed/past transfers; navigate to their detail; delete records (never user files).
- **Entry points:** bottom bar/rail/drawer "History"; Transfers empty-state link; deep/filter variants `historyFiltered(direction, status)` (`Routes.kt:79–84`).
- **State machine:** `Loading` → `Content(records)` with `HistoryFilter(direction, statuses, query, sortNewestFirst)` (`UiModels.kt:99–104`); `Empty` when no records or filters exclude all; `Error` via `PlatformEvent.Error` snackbar. Filter arguments are validated case-sensitively against enum names and unknown values are dropped (`NAVIGATION_ARCHITECTURE.md §3`).
- **Data source:** `coordinator.history(query: HistoryQuery): Flow<List<TransferRecord>>` (`CONTRACTS.md:51`; `HistoryQuery` fields at `HANDOFF.md:70–73`: `limit`, `statusFilter` — integration lead may extend for direction/query). Each record maps to `UiTransfer` for row rendering via `UiMappers` (`UiMappers.kt:14–51`). `coordinator.deleteHistory(id)` (`CONTRACTS.md:52`) removes a record and **never deletes user files** (§7 line 101).
- **Actions:** type search query; select direction/status filters; toggle sort; tap row → `transfers/{id}`; delete record (with confirmation) → `deleteHistory(id)`; clear filters.
- **A11y notes:** search field has a label and clear button; filter chips expose selected state; date group headers are headings; row content descriptions include direction, display name, status, and date; delete requires an explicit confirmed action and announces the outcome; no color-only status encoding.
- **Responsive:** compact = single list with a filter bottom sheet; medium = filter panel beside list; expanded = list + detail side pane (row tap opens detail alongside). Filter state saved via `rememberSaveable`/`SavedStateHandle` and mirrored in the route query for shareable/deep-linkable filters.
- **Empty / error / loading:** no records → "No transfer history yet"; filters exclude all → "No matching transfers" + "Clear filters"; load error → snackbar with `UiMappers.failureGuidance`; deleted record disappears from the list on next Flow emission.

---

## 7. Settings (`settings`, `settings/{section}`)

- **Purpose:** appearance, transfer preferences, network diagnostics, storage, privacy, and about — all read/written through the real `SettingsRepository` seam, with an honest note that toggles cannot restore the missing engines.
- **Entry points:** bottom bar/rail/drawer "Settings"; deep link not defined for settings (contract §3 only allows the receive deep link); sub-sections via `settings/{section}` (`appearance`, `transfer`, `network`, `storage`, `privacy`, `about`).
- **State machine:** `Loading` (settings snapshot) → `Content(settings: UiSettings)`; `Error` on repository failure; unknown `section` → overview with inline "Unknown section" message (`NAVIGATION_ARCHITECTURE.md §3`). Sub-sections are pushes with normal Back pop.
- **Data source:** root composable receives `settings: SettingsRepository` (contract §1 line 19); snapshot type `UiSettings` (`UiModels.kt:107–118`: theme mode, accent, default destination label, incoming auto-accept policy, notifications enabled, confirm-before-send, concurrent transfers). Network diagnostics are secret-free (`platform/networking/NetworkDiagnostics.kt`; `ANDROID/CONTRACTS.md §8` — capabilities only, no private network details in UI). Stage 6 precedent `SettingsScreen.kt:23–30` confirms toggles are local/informational and never control transport, permissions, or engine internals.
- **Actions:** change theme/accent (drives `WormholeTheme`); set default destination label (opaque); toggle notification/auto-accept/confirm-before-send preferences; set concurrent transfer limit; view diagnostics; open sub-section; Back to overview. **No permission requests here** — camera is only requested on explicit QR scan in Receive (contract §0.6).
- **A11y notes:** each preference row is a labeled `Switch`/control with supporting text; selection controls expose checked state; theme changes preserve focus; diagnostics text is selectable and uses `bodySmall`/token typography; engine note is announced when opened; font scaling supported via `sp` tokens.
- **Responsive:** compact = scrolling list of section links; `settings/{section}` is a pushed screen. Medium/expanded = master-detail with sections in a pane beside the overview. Diagnostics table uses token spacing and wraps on narrow widths.
- **Empty / error / loading:** no empty state (static sections); repository load failure → error card with retry; engine-unavailable note uses the canonical guidance (`UiMappers.kt:65–66`) and is informational only, never a toggle that implies the engine can be enabled.

---

## 8. Cross-screen state/effect reference

| UI type / effect | Defined at | Used by |
|---|---|---|
| `UiTransfer`, `UiTransfer.canShowProgress/canShowEta/etaSeconds/isTerminal` | `UiModels.kt:58–96` | Home, Transfers, Detail, History rows |
| `UiSelectedItem`, `UiWormholeCode`, `ConnectionPhase` | `UiModels.kt:36–55` | Send, Receive |
| `HistoryFilter`, `UiSettings`, `UiThemeMode`, `UiAccent` | `UiModels.kt:99–118` | History, Settings |
| `UiEffect.Message/Navigate/Copied/Haptic` | `UiModels.kt:120–126` | all screens (snackbars, navigation, copy, feedback) |
| `UiMappers.transferStatus/failure/appState/failureGuidance` | `UiMappers.kt:14–68` | all ViewModels; only allowed mapping |
| `CodeEntryUiState`, `CodeValidation`, `CodeEntryError`, `CodeEntryUiEffect` | `CodeEntryScreen.kt:90–149` | Receive code entry |
| `SendUiState` | `STAGE7_CONTRACT.md:85`, `ui/.../send/SendUiState.kt` | Send |
| `TransfersUiState` | `ui/.../transfers/TransfersUiState.kt` | Transfers dashboard |

**Compile/test status:** `BLOCKED — no SDK/device` (no build command, emulator, or `adb devices` evidence produced; contract §7 line 95; `ANDROID/CONTRACTS.md §10` line 117). **Tests added:** none by B5 (docs-only ownership). **Known deviations from contract:** (1) `ReceiveRequest` field set differs between the frozen handoff (`displayName?, destinationLabel?`, `HANDOFF.md:66–69`) and D1's expected `code` field (`CodeEntryScreen.kt:71`) — integration lead must reconcile; (2) root composable FQN differs from contract §1 line 19 (`AppShell.kt:45–53`); (3) deep link not manifest-registered (`AndroidManifest.xml:66`); (4) expanded-width drawer not implemented (`AppShell.kt:180`); (5) `SettingsRepository` concrete type is a lead seam not yet on disk in the UI module — specs assume the contract §1 signature.
