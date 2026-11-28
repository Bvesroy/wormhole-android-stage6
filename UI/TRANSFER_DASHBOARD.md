# Active Transfer Dashboard — Stage 7 (Team E, agent E5)

Workspace: `/Users/bves/Developer/Projects/wormhole-android-stage6/`
Owner: agent E5. **Exclusive file:** `UI/TRANSFER_DASHBOARD.md`. This document owns no production code; it is the binding UI specification that Team E's `ui/.../transfers/**` implementation (E1 list, E2 row/progress, E3 details+actions, E4 ViewModel) must satisfy. Where a landed file already exists on disk, this doc cites it as evidence of alignment or deviation — it does not modify it.

Status legend used throughout:

- `DECLARED SEAM` — type/method frozen in `ANDROID/CONTRACTS.md`, no compiled/runtime verification yet.
- `SPECIFIED` — a UI-side requirement of this document, not an assertion that code exists.
- `LANDED` — present on disk at time of authoring (cite `file:line`).
- `BLOCKED — no device` — cannot be verified on hardware/emulator in this workspace (`adb devices` empty; `ANDROID/API_SURFACE.md §3 lines 206 – AUDIT/STAGE7_EXECUTION_LEDGER.md §0`).

**Honest baseline (non-negotiable).** The Stage 4 transit engine and Stage 5 transfer engine are **not implemented** (`AUDIT/STAGE7_EXECUTION_LEDGER.md §0 lines 12–15`; `ANDROID/API_SURFACE.md §3 lines 203–204`). The real coordinator deterministically publishes `TransferStatus.BLOCKED_ENGINE_UNAVAILABLE` + `FailureCategory.ENGINE_UNAVAILABLE` on `begin(id)` (`platform/foreground/TransferCoordinatorImpl.kt:298–317`) and returns `false`. The dashboard must therefore look like an honest instrument panel reporting "transfer engine unavailable", never like a working transfer app showing progress. No row, byte count, percentage, speed, ETA, or completed state may be fabricated, seeded, replayed from a fake, or inferred from an event. An empty or all-blocked dashboard is the **correct** current state.

---

## 1. Binding inputs

| Source | What it fixes |
|---|---|
| `UI/STAGE7_CONTRACT.md §0 lines 5–13` | One coordinator boundary; no production mock data; no fake progress/success; no networking/crypto/file I/O in Composables; tokens only; no forbidden permissions. |
| `UI/STAGE7_CONTRACT.md §2 lines 21–30` | `WormholeTheme.*` tokens for color, type, spacing, shape, elevation, motion. No hardcoded `dp`/`sp`/`Color(...)` in feature composables. |
| `UI/STAGE7_CONTRACT.md §3 lines 32–49` | Routes `transfers` (active dashboard; optional `?id=` for detail) and `transfers/{id}`; unknown args → error/empty state, never crash; every screen has loading/empty/error/content states. |
| `UI/STAGE7_CONTRACT.md §4 lines 51–78` | `UiTransfer`, `UiTransferStatus`, `UiFailure` canonical model; total mapping lives only in `UiMappers.kt`; progress and ETA truth rule. |
| `UI/STAGE7_CONTRACT.md §5 lines 80–86` | ViewModel exposes `StateFlow<UiState>` + one-shot `SharedFlow<UiEffect>`, collected with `collectAsStateWithLifecycle()`. |
| `ANDROID/API_SURFACE.md §0 lines 9–20` | No `core/**`, `platform/**`, `data/**`, Room imports from UI; safe display labels only; never resolve a `content://` URI or filesystem path. |
| `ANDROID/API_SURFACE.md §1.2 lines 36–57` | `TransferStatus` values and terminality; `INTERRUPTED` is terminal for its run but resumable via `begin(id)`. |
| `ANDROID/API_SURFACE.md §1.3 lines 58–76` | `FailureCategory` meanings; `ENGINE_UNAVAILABLE` is the Stage 6/7 reality. |
| `ANDROID/API_SURFACE.md §1.4 lines 77–102` | `TransferProgress` fields and field contract (id opaque, secret-free labels, guard `bytesTotal == 0`, do not recompute speed). |
| `ANDROID/API_SURFACE.md §1.5–1.6 lines 104–136` | `AppState` for the global banner; `PlatformEvent` one-shot handling (Progress/IncomingOffer/StateChanged/Error). |
| `ANDROID/API_SURFACE.md §2 lines 140–157` | `TransferCoordinator`: `transfers: StateFlow`, `events: Flow`, `cancel`, `begin`, `deleteHistory`; Boolean = command accepted, not completion. |
| `ANDROID/API_SURFACE.md §4.7–4.8 lines 251–260` | Monitoring (≤5 Hz progress) and cancel flow; `cancel(id)` is the only cancellation path. |
| `ANDROID/API_SURFACE.md §4.11 lines 273–276` | Open completed file: SAF viewer, guard `COMPLETED` + non-null `verification`; UI never constructs a path. |
| `ANDROID/API_SURFACE.md §3 lines 196–209` | Declared-seam vs implemented table; expect `BLOCKED_ENGINE_UNAVAILABLE` / `DEGRADED`, never simulate success. |
| `UI/src/main/kotlin/com/wormhole/android/ui/model/UiModels.kt:59–96` | `UiTransfer` and its truth properties (`canShowProgress`, `progressFraction`, `canShowEta`, `etaSeconds`, `isTerminal`). |
| `UI/src/main/kotlin/com/wormhole/android/ui/model/UiMappers.kt:14–39` | The only `TransferStatus → UiTransferStatus` and `FailureCategory → UiFailure` mapping. |

**Boundary rule for this feature:** the dashboard imports only `com.wormhole.android.ui.model.*` and its own `ui/.../transfers/**` types. It must never import `TransferProgress`, `TransferStatus`, `FailureCategory`, `PlatformEvent`, `AppState`, `TransferRecord`, Room, or any `platform/**` / `core/**` class. Team E4's `DashboardCoordinator` (`UI/src/main/kotlin/com/wormhole/android/ui/transfers/TransfersUiState.kt:23–38`) is the correct UI-local seam: the integration lead binds it to the frozen `TransferCoordinator` by adapting snapshots through `UiMappers`.

---

## 2. State taxonomy — honest meanings

The dashboard renders `UiTransferStatus` only. The mapping is total and lives in `UiMappers.kt` (`UiMappers.kt:14–26`); feature code must not re-map. `TransferStatus` → `UiTransferStatus` correspondence and the honest user-facing meaning of each state:

| `UiTransferStatus` | Coordinator source | Honest meaning shown to user | Terminal? | Progress allowed? | ETA allowed? | Primary actions |
|---|---|---|---|---|---|---|
| `PREPARING` | `QUEUED` (`UiMappers.kt:15`); also unknown/unmapped names (`:25`) | Accepted by the coordinator, not yet started. Nothing has moved. | No | **No** (`UiModels.kt:77`) | **No** (`:85`) | Details, Cancel, Start (`begin(id)`). |
| `WAITING` | `WAITING_FOR_ACCEPT` (`UiMappers.kt:18`) | Waiting for the remote peer to accept the offer. No bytes yet. | No | No | No | Details, Cancel. |
| `CONNECTING` | `CONNECTING` **and** `NEGOTIATING` (`UiMappers.kt:16–17`) | Establishing/joining the session and exchanging offer/answer metadata. Two engine phases collapse into one UI state by contract — do not invent a "negotiating" label of our own. | No | No | No | Details, Cancel. |
| `TRANSFERRING` | `ACTIVE` (`UiMappers.kt:19`) | Bytes are moving **only if** the coordinator reports them. Requires `bytesTotal > 0` for a bar and `speedBps > 0` for ETA. | No | Yes, guarded (`UiModels.kt:76–77`) | Yes, guarded (`:84–89`) | Details, Cancel. |
| `COMPLETED` | `COMPLETED` (`UiMappers.kt:20`) | Coordinator reported success with a verification label. | Yes | Yes (final 100% bar, only if `bytesTotal > 0`) | No (`:85`) | Details, Open (guarded), History/Delete record. |
| `FAILED` | `FAILED` (`UiMappers.kt:21`) | Terminal error; read `failure` + `detail` for guidance. | Yes | No | No | Details, Retry **only if** the engine supports re-attempt; see §6.2. |
| `CANCELLED` | `CANCELLED` (`UiMappers.kt:22`) | User cancelled. | Yes | No | No | Details, Delete record. No retry unless explicitly re-created by a workflow. |
| `INTERRUPTED` | `INTERRUPTED` (`UiMappers.kt:23`) | Backgrounded/killed/network loss ended **this run**. Terminal for that run but resumable via `begin(id)` (`API_SURFACE.md:55`). | Yes (for the run) | No | No | Details, Resume/Retry via `begin(id)`. |
| `BLOCKED` | `BLOCKED_ENGINE_UNAVAILABLE` (`UiMappers.kt:24`) | **Current reality.** Stage 4/5 engines absent; no transfer can run. Show the engine-unavailable banner, not a spinner, not progress, not success. Never present "Retry" as a promise that it will work. | Yes (until engine exists) | No | No | Details, Retry as an honest re-attempt that may fail again, engine-unavailable explanation. |

Terminality is defined once by `UiTransfer.isTerminal` (`UiModels.kt:91–95`): `COMPLETED`, `FAILED`, `CANCELLED`, `INTERRUPTED`, `BLOCKED`. E4's cancel action already guards on it (`TransfersViewModel.kt:135–142`). Feature code must not keep a second terminal set.

### 2.1 Status-vs-event authority

`coordinator.transfers` is the **source of truth** for rendering (`API_SURFACE.md:144`, §4.7 lines 251–255). `PlatformEvent.Progress` snapshots are one-shot and may drive transient highlights/toasts only; they must never insert, remove, or mutate a row. `PlatformEvent.StateChanged` drives the global banner only. `PlatformEvent.Error` surfaces once as a message, never as durable row state (`TransfersViewModel.kt:93–96`). Unknown `?id=` or `transfers/{id}` arguments resolve to an empty/error state, never a crash (`STAGE7_CONTRACT.md:34`).

### 2.2 Failure guidance

Render `UiMappers.failureGuidance(failure)` (`UiMappers.kt:56–68`) as the canonical secret-free guidance string — it never prints paths, URIs, or keys. `UiTransfer.detail` is an optional secret-free diagnostics label; render as-is, never treat as a path or a user-facing promise. Pair failures with status: `failure` is meaningful for `FAILED` and `BLOCKED` (`API_SURFACE.md:101`); for all other statuses treat `UiFailure.NONE` as "no failure" and show no error text.

---

## 3. Displayed fields and formatting rules

Every displayed value comes from a `UiTransfer` field (`UiModels.kt:58–74`). There are no other data sources.

| Field | Model source | Render rule | Truth constraint |
|---|---|---|---|
| **Name** | `displayName` | Row title. Safe to render directly. | Never a path/URI/secret (`API_SURFACE.md:97`). Do not truncate into a misleading label; ellipsis only with full text in semantics/detail. |
| **Direction** | `direction` (`SEND`/`RECEIVE`) | Icon + "Sending"/"Receiving" label; also usable as a small badge. | Two values only (`API_SURFACE.md:31`); no invented third direction. |
| **Item count** | `itemCount` (default `1`) | Subtitle "N items" via plural resources; `≤ 0` → "—". | `TransferProgress` has **no** `itemCount` (`TransferCoordinatorImpl.kt:72–84`); it reaches `UiTransfer` only through the history/record adapter. The active dashboard must not synthesize a count from a single display name — leave the default only if the adapter actually supplies it. |
| **Sizes** | `bytesTransferred`, `bytesTotal` | Format with binary units (B / KiB / MiB / GiB). Show total only when `bytesTotal > 0`; otherwise "—". | Guard `bytesTotal == 0` before any ratio math (`API_SURFACE.md:99`); never display `0 B / 0 B` as if meaningful. |
| **Bytes** | `bytesTransferred` | Show `{formatted transferred} of {formatted total}` **only when** `canShowProgress`; otherwise omit numeric bytes entirely. | Bytes are only trustworthy in `TRANSFERRING`/`COMPLETED` with positive total (`UiModels.kt:76–77`). |
| **Percent** | `progressFraction` | Render only when `canShowProgress`. Compute from the property (`UiModels.kt:80–81`), which clamps to `[0,1]`; format as whole percent. Do **not** compute a second fraction in the Composable. | No fabricated progress. A `BLOCKED`/`PREPARING`/`FAILED` row shows no percentage and no bar. |
| **Speed** | `speedBps` (bytes/sec) | Format as `{value}/s` (e.g. `1.2 MiB/s`) only when `status == TRANSFERRING` **and** `speedBps > 0`. Otherwise "—". | Do not recompute speed from successive snapshots in UI (`API_SURFACE.md:100`). |
| **ETA** | `etaSeconds` | Render only when `canShowEta`; format as `~N s`, `~N min`, `~N h`. All other states → "—" (explicitly, not blank). | `canShowEta` requires `TRANSFERRING && speedBps > 0 && bytesTotal > bytesTransferred` (`UiModels.kt:84–85`). Never show a "calculating…" or `0 s` placeholder. |
| **Status** | `status` | Human label + semantic indicator from §2, never color alone. `BLOCKED` shows the engine-unavailable copy, not a generic "Error". | Single authoritative source. |
| **Transport** | `transport` (nullable) | Show `Connection type: {transport}` only when non-null **and** non-blank **and** status is a connection-bearing state; otherwise omit the line entirely. | `TransferProgress` carries **no** transport field (`TransferCoordinatorImpl.kt:72–84`); it arrives only via the record adapter. Treat it as an opaque label — do not map to "direct"/"relay" ourselves. Team C's `truthfulTransport` precedent (`UI/src/main/kotlin/com/wormhole/android/ui/send/ConnectionScreen.kt:196–197`) is the pattern to follow. |
| **Started / completed** | `startedAt`, `completedAt` (nullable) | Detail screen only; `startedAt == 0L` → "—"; format epoch millis in device timezone for display only. | These are not in `TransferProgress`; do not synthesize timestamps from collection time. |
| **Destination** | `destinationLabel` (nullable) | Detail row / Open affordance only; render as an opaque label. | Never a filesystem path; never parsed (`API_SURFACE.md:102`, §4.11). |
| **Verification** | `verification` (nullable) | Detail row when non-null; also the Open guard. | Secret-free result label; no byte inspection in UI. |
| **Failure detail** | `failure`, `detail` | Detail screen only for `FAILED`/`BLOCKED`; guidance first, `detail` as secondary diagnostics. | `detail` is secret-free by contract but still diagnostics, never a promise. |

**Formatting placement rule:** size/speed/ETA/duration formatters are pure UI utilities. They must be unit-testable on the JVM and must not live inside a Composable body. Progress/ETA values come from `UiTransfer` computed properties; the Composable formats, never decides *whether* a value is truthful.

---

## 4. Multi-transfer rendering

### 4.1 List structure

- Collect `coordinator.transfers` with `collectAsStateWithLifecycle()` and map to `UiTransfer` via the integration lead's adapter (`UiMappers`). E4's `TransfersUiState.transfers: List<UiTransfer>` (`TransfersUiState.kt:79–86`) is the canonical list; `activeCount` (`:89`) counts `!isTerminal` rows.
- Use `LazyColumn` with `key = { it.id }`. `id` is opaque — never parse, format, or display it; use it as the stable key and for every coordinator call (`API_SURFACE.md:96`).
- Sort non-terminal transfers first, then terminal ones, each newest-first by `startedAt` where available; stable secondary order by `id`. Do not reorder on every progress tick (progress ≤5 Hz, `API_SURFACE.md:254`) — reorder only on status/identity change to avoid list churn and lost scroll position.
- Render multiple concurrent transfers as independent rows; a global `AppState` banner is shared and does not replace per-row status (`API_SURFACE.md:225`).
- Each row is one `UiTransfer`: no grouping into fake "sessions", no aggregated totals across transfers, no invented "queue position".

### 4.2 Row anatomy (E2)

1. Leading: direction icon with content description.
2. Title: `displayName`; subtitle: item count and/or direction label.
3. Trailing: status chip (label + icon/semantics), then either a guarded progress bar + percent or no progress UI at all.
4. Secondary line: speed and ETA **only** when guarded; otherwise "—" or omitted consistently.
5. Overflow/actions per §6, reachable by touch, keyboard, and screen reader.

**Progress bar rule (binding):** render only when `canShowProgress == true` (`UiModels.kt:76–77`; contract §4 line 78). `LinearProgressIndicator(progress = { transfer.progressFraction })` for `TRANSFERRING`; for `COMPLETED` show the final bar at the fraction reported by the model (do not force 1.0 if the coordinator's numbers differ — that would fabricate completeness). For all other states render **no bar** and **no percent** — not an indeterminate spinner, which would falsely imply active work. A `BLOCKED` row shows the engine-unavailable badge instead.

### 4.3 Banner for degraded/recovery state

Derive from `AppState` + transfers, exactly as E4's `recoveryBanner` does (`TransfersViewModel.kt:169–180`):

| Condition | Banner | User affordance |
|---|---|---|
| Any `BLOCKED` transfer | "Transfers unavailable — engine not available in this build" | Explanation + Details; retry offered honestly (§6.2). |
| `AppState.DEGRADED` with no `BLOCKED` row | "Connection degraded" | Non-fatal; no fake reconnect. |
| `AppState.RECOVERING` | "Restoring transfers…" | List `resumableIds` via `begin(id)`. |
| Any `INTERRUPTED` row | "A transfer was interrupted" | Resume via `begin(id)` for that row. |

The banner is informational and dismissible-but-recomputable; it never replaces the authoritative per-row statuses.

---

## 5. Loading / empty / error / content states

Every screen has all four (`STAGE7_CONTRACT.md:49`). E4's `TransfersPhase { LOADING, READY, ERROR }` (`TransfersUiState.kt:73`) plus `UiTransferError` (`:96–99`) is the canonical shape.

| Phase | Trigger | UI |
|---|---|---|
| `LOADING` | Initial collection before the first `transfers` emission. | Skeleton/token-based placeholder; **no** example rows. Since `transfers` is a `StateFlow` with an immediate current value (`API_SURFACE.md:157`), this phase should be brief and must resolve on the first actual emission. |
| `READY` + non-empty | First emission with rows. | Render list per §4 plus any banner per §4.3. |
| `READY` + empty | `transfers` emits `[]` and no banner applies. | Empty state: "No active transfers. Start a send or receive to see it here." Provide navigation to `send`/`receive`. This is **expected and correct** in the current baseline when no transfer has been created. |
| `READY` + all blocked | Rows exist but all `BLOCKED`. | Content state with engine-unavailable banner; empty state must **not** be shown (there are real rows). |
| `ERROR` | `coordinator.transfers` throws / collection error (`TransfersViewModel.kt:56–64`). | Error state with `UiMappers.failureGuidance` or the safe message; no stale list silently presented as current. Retry re-collects; never fabricate a fallback list. |

- Detail route `transfers/{id}` with unknown/missing id → error/empty state, never crash (`STAGE7_CONTRACT.md:34`). E4's `selected` lookup returns `null` for unknown ids (`TransfersUiState.kt:87`) — render the not-found state.
- One-shot `UiEffect.Message` (snackbar) is the only channel for command failures (`UiModels.kt:121–126`, `TransfersViewModel.kt:39–44`); it must not become a durable banner.

---

## 6. Actions — truth rules

### 6.1 Rule: Boolean means "accepted", not "done"

Every mutating coordinator method returns `String` (id) or `Boolean` ("command accepted by the coordinator") (`API_SURFACE.md:157`). Feature code must **never** mutate a local row on a `true` return. Observe the resulting `TransferStatus` via `transfers` for the real outcome. E4 does this correctly: `begin`/`cancel` only emit a message on rejection and explicitly avoid local success mutation (`TransfersViewModel.kt:121–142`).

### 6.2 Action matrix

| Action | When offered | Coordinator call | Truth rule |
|---|---|---|---|
| **Details** | Every row. | Navigation only (`transfers/{id}` / selection). | Read-only; shows the same authoritative fields. No fabricated detail data. |
| **Cancel** | Non-terminal rows (`PREPARING`, `WAITING`, `CONNECTING`, `TRANSFERRING`); E4 also blocks terminal rows (`TransfersViewModel.kt:139`). | `cancel(id)` (`API_SURFACE.md:258–260`) | Observe `CANCELLED` from `transfers`. Never close sockets directly. On `false`, message only; do not show "Cancelled" locally. |
| **Start / Resume** | `PREPARING` (`QUEUED`) and `INTERRUPTED` runs only. E4 guards on this set (`TransfersViewModel.kt:125–126`). | `begin(id)` (`API_SURFACE.md:236–238`, §4.7 recovery) | On `false`, non-fatal message. With engines absent this resolves to `BLOCKED` (`TransferCoordinatorImpl.kt:298–317`) — show that, not a spinner or "started". |
| **Retry** | `FAILED`, `INTERRUPTED`, `BLOCKED` — **only** as a re-attempt of `begin(id)`, which is the sole coordinator method that starts/re-attaches a run. E4 maps `retry(id) = begin(id)` (`TransfersViewModel.kt:132–133`). | `begin(id)` | No pause/resume of byte streams exists in the frozen interface (`API_SURFACE.md §2 lines 143–155`). "Retry" must be labeled as a fresh attempt, not "resume from X%". On `BLOCKED`, retry is honest only if the UI says it may fail again until the engine exists. |
| **Open** | `COMPLETED` **and** `verification != null` **and** `destinationLabel != null` (`API_SURFACE.md:276`; E4 guard `TransfersViewModel.kt:148–157`). | `OpenCompleted(destinationLabel, verification)` effect (`TransfersUiState.kt:56`); Activity resolves via SAF. | UI never builds or reads a path. If any guard fails, no Open affordance is shown — not a disabled button implying readiness. |
| **Delete record** | Terminal rows that have a persisted record (History owns the primary flow). | `deleteHistory(id)` (`API_SURFACE.md:265`) | History-only; never user files. Confirm that only the record is removed. |

### 6.3 Explicitly forbidden actions

- **No pause / resume of an in-flight transfer.** The frozen `TransferCoordinator` has no `pause(id)` or `resume(id)` (`API_SURFACE.md:143–155`). The only re-entry is `begin(id)` for `QUEUED`/`INTERRUPTED` runs. Do not render pause/resume controls or imply byte-position resume.
- **No "mark completed", "force success", "skip", or simulated progress/ETA/speed** (`STAGE7_CONTRACT.md:9`; `API_SURFACE.md:209`).
- **No direct notification/socket/FGS/SAF I/O from a Composable or ViewModel** (`STAGE7_CONTRACT.md:10`; `API_SURFACE.md:15–18`). Notification actions, if surfaced, call the same coordinator methods (§4.10).
- **No forbidden permissions** (`STAGE7_CONTRACT.md:12`; `CONTRACTS.md §9`). Camera only on explicit QR scan request, never from the dashboard.
- **No Room/DAO or `TransferRecord` import** in the dashboard.

---

## 7. Accessibility (WCAG 2.2 AA)

Binding: `.agents/skills/android-accessibility/SKILL.md`, Team I's `UI/ACCESSIBILITY_AUDIT.md`, `UI/STAGE_CONTRACT.md §2` tokens.

- **Semantics:** each row is a single clickable `Modifier.combineClickable`/`clickable` with a synthesized `contentDescription` = `"{direction}: {displayName}. {status label}. {progress percent if truthful}."`. Status chip carries its own text label so TalkBack announces state without color. Icon-only buttons (Cancel, More) have explicit `contentDescription`; icon and text are not duplicated announcements.
- **No color-only state:** `BLOCKED`/`FAILED`/`COMPLETED` differ by text label + icon + semantics, not just `danger`/`success` color (`android-accessibility` skill: "no color-only state").
- **Progress announcements:** announce meaningful status transitions (e.g. "Transferring", "Blocked — engine unavailable") via `LiveRegion` sparingly; do **not** announce every ≤5 Hz progress tick (would flood TalkBack). Announce completion once.
- **Contrast:** text ≥ 4.5:1, large text ≥ 3:1, using `WormholeTheme.colorScheme` tokens (Team A); `onSurface*` variants for secondary text. Verify via computed contrast, not eyeballing.
- **Touch targets:** ≥ 48dp for all controls (`android-accessibility` skill); spacing via `WormholeTheme.spacing`, no hardcoded dp in feature code.
- **Scalable typography:** `sp` only; layout survives font scaling without clipping (no fixed-height rows that truncate at 200% scale). Use `WormholeTheme.typography`.
- **Keyboard:** rows and overflow actions reachable and activatable by keyboard/focus; focus order follows reading order; focus visible via theme token.
- **Reduced motion:** status/progress transitions gated by `WormholeTheme.motion` + reduced-motion setting (Team H), no pulsing "active" animation on a `BLOCKED` row.

Cross-screen a11y findings belong to Team I's audit; this section fixes the dashboard-specific requirements only. Device/TalkBack manual verification is `BLOCKED — no device`.

---

## 8. Responsive behavior

Binding: `.agents/skills/android-responsive-design/SKILL.md`, Team I's `UI/RESPONSIVE_LAYOUT_AUDIT.md`, `NavigationBar`/`Rail`/drawer via `WindowSizeClass` (`STAGE7_CONTRACT.md:47`).

- **Compact:** one-column `LazyColumn`; full-width rows; actions in an overflow menu to keep row height sane. Detail is a separate route (`transfers/{id}`).
- **Medium (foldables/landscape):** `NavigationRail`; dashboard may use a two-pane layout — list left, selected detail right — driven by `selectedId` (`TransfersUiState.kt:82`). Selecting a row updates the pane without navigation.
- **Expanded:** permanent drawer; wider detail pane with fields in a two-column grid using `WormholeTheme.spacing`.
- **No horizontal overflow** at any width; long `displayName` ellipsizes with full value in semantics and detail. Use `LazyColumn` (not `Column`) so large transfer lists stay performant.
- **Configuration changes / process death:** state comes from `transfers` + `StateFlow`; E4's `onUiStarted()` re-reads `coordinator.transfers.value` on STARTED (`TransfersViewModel.kt:106–114`) so pending UI survives rotation/death. Selection/filters are in `UiState`, restored from arguments. No state is kept only in a Composable.
- **Font scale:** see §7; rows grow vertically, never clip.

---

## 9. Tests (Team J owns `ui/src/test/**`, `ui/src/androidTest/**`)

This document specifies the test matrix; J1–J3 implement it. Binding: `.agents/skills/android-ui-testing/SKILL.md`.

### 9.1 ViewModel tests (JVM, fake `DashboardCoordinator`)

- `TransfersViewModel_initialCollection_emitsReadyWithCoordinatorTransfers` — first emission populates `transfers`, no fabricated rows.
- `TransfersViewModel_emptyTransfers_showsEmptyState` — `[]` → empty UI, not error.
- `TransfersViewModel_allBlocked_showsEngineUnavailableBanner` — `BLOCKED` rows produce `RecoveryReason.ENGINE_UNAVAILABLE` (`TransfersViewModel.kt:171–175`).
- `TransfersViewModel_beginRejected_emitsMessageOnly_noLocalSuccess` — `begin()` false → `UiEffect.Message`, `transfers` unchanged.
- `TransfersViewModel_beginOnBlocked_publishesNoFakeTransfer` — real fake that flips to `BLOCKED`; assert no `TRANSFERRING`/`COMPLETED` ever appears.
- `TransfersViewModel_cancelTerminal_isRejected` — terminal row cannot be cancelled (`:139`).
- `TransfersViewModel_openCompleted_requiresCompletedAndVerification` — guards at `:152`.
- `TransfersViewModel_recoveryBanner_priority` — blocked > degraded > recovering > interrupted (`:169–180`).
- `TransfersViewModel_onUiStarted_restoresPendingUi` — re-read path `:107–114`.

### 9.2 Compose UI truth tests (fake coordinator)

- `blockedRow_rendersNoProgressBarNoPercentNoEta` — assert absence of progress semantics.
- `preparingRow_rendersNoProgress` — same for `PREPARING`/`WAITING`/`CONNECTING`.
- `transferringRow_withPositiveValues_rendersProgressSpeedEta` — uses `UiModels` computed properties.
- `transferringRow_zeroSpeed_rendersEtaDash` — `speedBps == 0` → "—", never "0 s".
- `completedRow_withVerification_offersOpen`; `completedRow_withoutVerification_hidesOpen`.
- `failedRow_showsFailureGuidance_neverFabricatesBytes`.
- `emptyState_offersSendReceiveNavigation`.
- `unknownDetailId_rendersNotFound_notCrash`.
- `multiTransferList_keysAreOpaqueIds_andSortsNonTerminalFirst`.

### 9.3 Model property tests (pure JVM)

- `canShowProgress` true only for `{TRANSFERRING, COMPLETED}` with `bytesTotal > 0`.
- `progressFraction` clamps to `[0,1]` and returns `0f` for non-positive total.
- `canShowEta`/`etaSeconds` null unless `TRANSFERRING && speedBps > 0 && bytesTotal > bytesTransferred`.
- `isTerminal` matches the five-state set.

### 9.4 Accessibility / responsive

- Compose semantics tests for content descriptions, roles, and 48dp targets.
- Width-variation tests at compact/medium/expanded; no overflow; font-scale test.
- Device/TalkBack and `connectedAndroidTest`: `BLOCKED — no device` (`adb devices` empty); never claim PASS without output (`API_SURFACE.md:206`, `CONTRACTS.md §10`).

Compile/test status of this **document** deliverable: not applicable (no code owned). Implementation compile status must be reported by E1–E4 and J1–J5 with actual command output.

---

## 10. Known deviations / open items

1. **Item count, transport, started/completed timestamps are not in `TransferProgress`** (`TransferCoordinatorImpl.kt:72–84`). They exist only on `TransferRecord`/`UiTransfer`. The active dashboard must render them only when the integration-lead adapter actually supplies them; it must not derive them locally. This is a data-source gap, not a UI bug.
2. **Two engine phases collapse into one UI state:** `CONNECTING` and `NEGOTIATING` both map to `UiTransferStatus.CONNECTING` (`UiMappers.kt:16–17`). The dashboard intentionally does not expose a finer distinction.
3. **Unknown `TransferStatus` names map to `PREPARING`** (`UiMappers.kt:25`). If the coordinator emits a future state, the dashboard will show "Preparing" rather than crash; flag to integration lead rather than inventing a new UI state.
4. **Retry semantics are limited** to `begin(id)`; there is no byte-level resume in the frozen contract (§6.3). UI copy must say "Try again", not "Resume where you left off".
5. **All live transfers currently resolve to `BLOCKED`** (`TransferCoordinatorImpl.kt:298–317`). The dashboard will show little or no progress in this baseline by design. This is correct behavior, not a defect to work around.
6. **`BLOCKED — no device`** for all runtime/visual/TalkBack verification; no Android runtime claim is made here.

---

## 11. Evidence summary

- Specified against `UI/STAGE7_CONTRACT.md`, `ANDROID/API_SURFACE.md`, `ANDROID/CONTRACTS.md`, `UI/.../model/UiModels.kt`, `UI/.../model/UiMappers.kt`, and the landed `ui/.../transfers/TransfersUiState.kt` / `TransfersViewModel.kt`.
- No production code written or modified by this agent; no compile/test claim made.
- Aligned with E4's existing guards (`TransfersViewModel.kt:121–180`) and the truth properties in `UiModels.kt:75–95`; §10 records the data-source gaps that the dashboard cannot resolve on its own.
