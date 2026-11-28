# History Interface — Stage 7 (Team F, agent F5)

Workspace: `/Users/bves/Developer/Projects/wormhole-android-stage6/`
Owner: agent F5, exclusive file `UI/HISTORY_INTERFACE.md`. No production code is owned by this file; this document specifies the contract that Team F's `ui/.../history/**` implementation must satisfy.

Status legend used throughout:

- `DECLARED SEAM` — defined in a frozen contract, no compiled/runtime verification yet.
- `BLOCKED — no device` — cannot be verified on hardware/emulator in this workspace.
- `SPECIFIED` — a UI-side requirement of this document, not an assertion that code exists.

Honest baseline: the Stage 4 transit engine and Stage 5 transfer engine are **not implemented** (`AUDIT/STAGE7_EXECUTION_LEDGER.md` §0 lines 12–15), so live transfers deterministically publish `BLOCKED_ENGINE_UNAVAILABLE` + `ENGINE_UNAVAILABLE`. History is different from the active dashboard: it displays **only records that were actually persisted** by the coordinator. No row, name, size, timestamp, status, or "recent activity" entry may be fabricated, seeded, or inferred from a transfer that never reached the persistence layer. An empty History screen is the correct and expected state in the current baseline until real records exist (`ANDROID/API_SURFACE.md` §3 lines 196–209).

---

## 1. Binding inputs

| Source | What it fixes |
|---|---|
| `UI/STAGE7_CONTRACT.md` §0 lines 5–13 | Single coordinator boundary; no production mock data; no fake progress/success; no networking/crypto/file I/O in Composables; design tokens only; no forbidden permissions. |
| `UI/STAGE7_CONTRACT.md` §2 lines 21–30 | `WormholeTheme.*` tokens for color, type, spacing, shape, elevation, motion. No hardcoded `dp`/`sp`/`Color(...)` in feature composables. |
| `UI/STAGE7_CONTRACT.md` §3 lines 32–49 | Route `history` with optional `?direction=&status=`; unknown args → error/empty state, never crash; every screen has loading/empty/error/content states. |
| `UI/STAGE7_CONTRACT.md` §4 lines 51–78 | `UiTransfer`, `UiTransferStatus`, `UiFailure` canonical model and progress rule (history detail reuses these statuses/labels). |
| `UI/STAGE7_CONTRACT.md` §5 lines 80–86 | ViewModel exposes `StateFlow<UiState>` + one-shot `SharedFlow<UiEffect>`; collected with `collectAsStateWithLifecycle()`. |
| `ANDROID/API_SURFACE.md` §0 lines 9–20 | No Room/DAO, no `core/**`, `platform/**`, `data/**` imports in UI; safe labels only. |
| `ANDROID/API_SURFACE.md` §2 lines 140–157 | `TransferCoordinator.history(query)` and `deleteHistory(id)` are the **only** history entry points. |
| `ANDROID/API_SURFACE.md` §2.2–2.3 lines 175–192 | `HistoryQuery` consumed opaquely; `TransferRecord` fields; delete is history-only, never user files. |
| `ANDROID/API_SURFACE.md` §4.9 lines 262–266 | Trigger, row action, and boundary for History. |
| `ANDROID/TRANSFER_PERSISTENCE.md` §2–§7 lines 26–198 | Real Room schema, indexes, filter semantics, safe deletion, stored-vs-not-stored boundary. |
| `ANDROID/CONTRACTS.md` §7 lines 99–101 | DB `wormhole_history.db`, exact 12 columns, no secrets, deleting history never touches user files. |

The UI must never import `androidx.room.*`, `TransferRecordDao`, `RoomTransferMetadataRepository`, `SettingsStore`, or any `platform/storage/**` class. The record type the UI renders is the frozen `TransferRecord` mirrored as a read-only UI row (see §3); Room remains behind `TransferCoordinator`.

---

## 2. What "real persisted records only" means

### 2.1 Source of truth

The History list is **derived exclusively** from `coordinator.history(query): Flow<List<TransferRecord>>` (`ANDROID/API_SURFACE.md:152`, `:178`; `TransferCoordinatorImpl.kt:344–346`). The returned `Flow` is reactive: Room emits a fresh list when the table changes (`ANDROID/TRANSFER_PERSISTENCE.md:145`). The UI collects that `Flow` with lifecycle-aware collection and renders exactly the emitted rows.

Explicit non-sources:

- `coordinator.transfers` (`StateFlow<List<TransferProgress>>`) is the **active dashboard** source (`ANDROID/API_SURFACE.md:144`, §4.7 lines 251–255). It must not be merged into History to "fill in" recent activity. A transfer that is currently `QUEUED`/`CONNECTING` may have a persisted row, but that row arrives only through `history()`, never by synthesizing a record from a `Progress` snapshot.
- `coordinator.events` (`Flow<PlatformEvent>`) is one-shot for toasts/banners/offer cards (`ANDROID/API_SURFACE.md:119–136`). History must not append rows from `Progress` or `IncomingOffer` events.
- No in-memory list, `listOf(...)` fixture, preview data, or hardcoded "example transfers" may be used in the production code path (`UI/STAGE7_CONTRACT.md:8`). Fakes are allowed only in `@Preview` and JVM/Compose tests.
- Transient `TransferProgress` fields (`bytesTransferred`, `speedBps`, `detail`) are **not persisted** (`ANDROID/TRANSFER_PERSISTENCE.md:180`) and therefore must never appear as history column values. History sizes come only from `TransferRecord.bytesTotal`.

### 2.2 Record boundary (safe fields only)

The 12 persisted columns are fixed (`ANDROID/TRANSFER_PERSISTENCE.md:28–43`; `ANDROID/CONTRACTS.md:99–100`). UI-facing treatment:

| `TransferRecord` field | UI use | Constraint |
|---|---|---|
| `id` | Stable list key, navigation argument, `deleteHistory(id)` argument | Opaque; never parse, format, or display as a user-facing label. |
| `direction` | Send/receive icon + label; direction filter | `SEND` / `RECEIVE` only. |
| `displayName` | Row title, detail title | Safe display name; never a path/secret. Do not treat as URI. |
| `itemCount` | "N items" subtitle | Non-negative `Int`; format via plural resources. |
| `bytesTotal` | Formatted size | Non-negative `Long`; guard against `0` before ratio math (none needed here). |
| `startedAt` | Date grouping, sort key, relative/absolute time label | Epoch millis UTC; convert with device timezone for display only. |
| `completedAt` | Detail "Completed" time | Nullable; render "—" when null; never invent a value. |
| `status` | Status chip, category, filter | Frozen `TransferStatus` values; map via `UiMappers.kt`, never invent states. |
| `failureCategory` | Failure guidance text | `NONE` when no failure; meaningful with terminal failure statuses. |
| `transport` | Optional detail row | Opaque coarse label; never show as a network address. |
| `destinationLabel` | Optional detail row; "Open" affordance label only | Opaque; **not a filesystem path**; UI never converts it to `File`/URI for deletion. |
| `verification` | Optional detail row; guards "Open" affordance | Result label only; no secrets. |

Explicitly never stored and therefore never requested or displayed as if it were history data: keys, tokens, passphrases, mailbox codes, raw protocol bytes, plaintext/file contents, filesystem paths, raw `content://` URIs, peer IPs/MACs, stack traces, progress snapshots (`ANDROID/TRANSFER_PERSISTENCE.md:174–181`).

### 2.3 Terminal-status expectations

A persisted row may carry any frozen `TransferStatus`, including `BLOCKED_ENGINE_UNAVAILABLE` (`ANDROID/API_SURFACE.md:39–56`). History must render such rows **as they were recorded** — e.g. a chip reading "Blocked — engine unavailable" with `ENGINE_UNAVAILABLE` guidance — not as completed successes and not hide them. This is the honest analogue of the Stage 6 baseline: history may legitimately contain only blocked/failed records until the engine exists. The UI never upgrades a `BLOCKED` or `FAILED` record to `COMPLETED` and never computes a fake "success rate".

---

## 3. UI model (Team F local read-only mirror)

Team F consumes the integration lead's canonical `UiTransfer`/`UiTransferStatus`/`UiFailure` (`UI/STAGE7_CONTRACT.md:51–76`) for shared status semantics. History additionally needs a read-only row model because `TransferRecord` carries fields (`completedAt`, `itemCount`, `transport`, `startedAt`) not present in `UiTransfer`. The mirror is defined in Team F's own `ui/.../history/model/` package and must be a pure data holder:

```
HistoryRow (
    id: String,
    displayName: String,
    direction: UiDirection,            // from TransferRecord.direction
    status: UiTransferStatus,          // mapped in model/UiMappers.kt (integration lead)
    failure: UiFailure,                // from TransferRecord.failureCategory
    itemCount: Int,
    bytesTotal: Long,
    startedAt: Long,
    completedAt: Long?,
    transport: String?,
    destinationLabel: String?,
    verification: String?,
)
```

Rules:

- Mapping lives in `model/UiMappers.kt` (integration lead owns it, `UI/STAGE7_CONTRACT.md:76`); Team F must not create a second mapping table. `BLOCKED_ENGINE_UNAVAILABLE → BLOCKED` only; no other mapping invents states.
- `HistoryRow` is immutable, produced by a pure mapper from `TransferRecord` in the ViewModel, never by a Composable.
- Timestamps stay `Long` (epoch millis) in the model; formatting happens in a pure formatter used by both list and detail so labels are consistent.
- `HistoryRow` must not carry a URI, path, secret, or raw coordinator object.

---

## 4. Query construction (search / filter / sort)

### 4.1 Canonical query vs on-disk mirror — deliberate honesty

Two shapes exist and the UI must reconcile them without pretending they are identical:

1. **Canonical persistence shape** (`ANDROID/TRANSFER_PERSISTENCE.md:119–127`):

   ```
   HistoryQuery(
       direction: TransferDirection? = null,
       status: TransferStatus? = null,
       since: Long? = null,       // inclusive startedAt lower bound, epoch millis
       until: Long? = null,       // inclusive startedAt upper bound
       limit: Int = 100,          // clamped 1..500; non-positive -> 100
   )
   ```

2. **On-disk coordinator mirror** (`platform/foreground/TransferCoordinatorImpl.kt:111–115`) currently declares only `direction`, `status`, and `limit`; `since`/`until` are absent there, although `TransferRecord.startedAt` and the `index_TransferRecord_startedAt` index exist (`ANDROID/TRANSFER_PERSISTENCE.md:73–82`).

Consequence for the UI: direction/status filtering and the limit are passed through `HistoryQuery` in both shapes. **Date-range filtering is not portable across the two shapes today.** The UI must not silently drop a user-visible date filter nor claim the coordinator applied it. Required behavior:

- Build the query with the fields available on the injected coordinator's `HistoryQuery` type. Do not reflectively inject `since`/`until` or fabricate a constructor argument the type does not have.
- When a date filter (e.g. "Last 7 days", "Today", custom range) is selected **and** the coordinator's `HistoryQuery` exposes `since`/`until`, pass them through (persistence semantics: `since <= until`, otherwise empty result — `ANDROID/TRANSFER_PERSISTENCE.md:143`).
- When the date filter cannot be expressed by the available query type, apply it as an explicit **UI-side filter** over the emitted rows using `startedAt`, and label it as such in diagnostics/accessibility text (e.g. "Filtered on device"). Never report it as a server/database filter.
- Cap `limit` to `1..500` with default `100` before building the query (`ANDROID/TRANSFER_PERSISTENCE.md:142`). A user choosing "Show more" must increase the limit within that bound, never request an unbounded list.

This reconciliation is a **known deviation to track with the integration lead** (§12); resolving it is not in F5's ownership.

### 4.2 Search

There is no free-text search over `displayName` in the persistence layer (`ANDROID/TRANSFER_PERSISTENCE.md:144` — no index, and it risks exposing values). The History screen's "search" is therefore a **structured UI-side filter** over the already-emitted safe rows:

- Match case-insensitively against `HistoryRow.displayName` only (a safe display name). Do not search `id`, `transport`, `destinationLabel`, `verification`, or any path-like text.
- Debounce text input (short window, e.g. `WormholeTheme.motion.fast`-scale or a standard 200–300 ms debounce implemented as a plain coroutine delay in the ViewModel — a value, not a hardcoded Composable constant) and apply it to the current emitted list.
- Clear-search affordance restores the unfiltered list. Search state survives configuration change via the ViewModel/rememberSaveable, not by re-collecting a different coordinator query.
- Honest labeling: the search field hint must say it filters the displayed history (e.g. "Filter transfers by name"), not imply a full-database text query.

### 4.3 Filters

Filters map cleanly onto `HistoryQuery` fields where available:

| UI control | Query field | Values |
|---|---|---|
| Direction: All / Sent / Received | `direction` | `null` / `SEND` / `RECEIVE` |
| Status: All / Completed / Failed / Cancelled / Interrupted / Blocked | `status` | `null` / corresponding frozen `TransferStatus` |
| Time: Any / Today / Last 7 days / Last 30 days / Custom range | `since`,`until` if available, else UI-side | epoch millis UTC bounds |
| Result limit | `limit` | 1..500, default 100 |

Rules:

- Route arguments `?direction=&status=` (`UI/STAGE7_CONTRACT.md:42`) seed the **initial** filter state only. Parse defensively: unknown/blank values are ignored and the screen opens with "All" plus an honest inline notice, never a crash (`UI/STAGE7_CONTRACT.md:34`).
- Changing a filter rebuilds the `HistoryQuery` and re-collects `coordinator.history(query)` in the ViewModel. Collection uses `flatMapLatest`/`collect` keyed on the query so stale flows are cancelled; no manual list mutation across filter changes.
- Filters compose (AND semantics), matching `ANDROID/TRANSFER_PERSISTENCE.md:129–139`.
- A "Clear filters" action resets direction, status, time, and text in one step.
- UI-side filters (text, and time when `since`/`until` unavailable) must be applied **after** coordinator emission and before sorting/grouping, so counts and empty states reflect what is actually shown.

### 4.4 Sort and date grouping

- The persistence query returns `ORDER BY startedAt DESC` (`ANDROID/TRANSFER_PERSISTENCE.md:137`, `:145`). The default and canonical order is **newest first**. The UI must not silently re-sort ascending in a way that hides recency; an explicit "Sort: Newest / Oldest" toggle is allowed and applies only to the in-memory mapped rows.
- Secondary tie-break: when `startedAt` values are equal, keep the coordinator's emitted order (stable sort). Do not invent a second timestamp.
- **Date grouping** is a pure UI derivation over `startedAt`:
  - Convert epoch millis to the device's local date for display only; group buckets: `Today`, `Yesterday`, then a localized absolute date (e.g. `12 Nov 2026`) for older rows.
  - Buckets are rendered as section headers in the current sort direction; group order follows sort (newest group first unless "Oldest" selected).
  - Rows within a bucket follow the active sort by `startedAt`.
  - Malformed/non-positive `startedAt` (defensive: a row from a fake or a corrupt record) goes into an "Unknown date" bucket at the end — never dropped silently, never assigned a fabricated timestamp.
  - Group headers are semantic list sections for accessibility (§9), not decorative text.
- **Categories**: in addition to date grouping, the screen offers a category view — `All`, `Sent`, `Received`, `Completed`, `Failed/Cancelled`, `Blocked` — derived from `direction`, `status`, and `failureCategory`. Categories are mutually exclusive presentation buckets over the same rows; selecting a category is equivalent to applying the corresponding filter and is reflected in the filter chips (one source of truth, no divergent state).

---

## 5. Screens and navigation

### 5.1 History list (`route history`, `UI/STAGE7_CONTRACT.md:42`)

Layout (all spacing/typography/shapes/colors from `WormholeTheme.*`, `UI/STAGE7_CONTRACT.md:21–30`):

1. Top bar: title "History"; actions = search toggle and "Clear filters" (when active).
2. Search field (when expanded) + filter chips row: Direction, Status, Time, Category.
3. Content region with four explicit states (§7).
4. Rows grouped by date-bucket headers; per-row: direction icon, `displayName`, formatted `bytesTotal` + item count, status chip, `startedAt` label, trailing delete affordance and chevron to detail.
5. Delete confirmation dialog (§6.3).

Row click → `navController.navigate("transfers/{id}")` — the **existing detail route** (`UI/STAGE7_CONTRACT.md:41`) is reused for history-record detail; Team F does not add a new route. The `id` is the opaque `TransferRecord.id`. Unknown/missing id → error or empty state, never crash (`UI/STAGE7_CONTRACT.md:34`). Back returns to History with filter/search state preserved (state lives in the ViewModel scoped to the nav graph, not in the row composable).

### 5.2 Detail screen (`route transfers/{id}`, shared with Team E)

`UI/STAGE7_CONTRACT.md:41` fixes `transfers/{id}` as transfer detail. Team F's history rows navigate there, so Team F must consume, not redefine, that destination. The detail view must present the **persisted** fields available for a history record:

- Title: `displayName`; direction + status chips.
- Timeline: `startedAt` (always), `completedAt` (or "—" when null).
- Size: `bytesTotal` (formatted), `itemCount` (pluralized).
- Outcome: `status` + `failureCategory` guidance (e.g. "Engine unavailable" for `ENGINE_UNAVAILABLE`), `verification` if non-null, `transport` if non-null, `destinationLabel` if non-null.
- Actions:
  - **Delete history record** (§6).
  - **Open** only when the contract's guard holds: `status == COMPLETED` **and** `verification` is non-null/successful (`ANDROID/API_SURFACE.md:273–276`). Open uses SAF via the appropriate team's plumbing on an opaque label — never a filesystem path. With Stage 4/5 absent, `COMPLETED` records with verification are not expected, so the Open affordance will normally be absent; do not show a disabled-looking "Open" that implies success.
  - **Cancel / begin / accept** are *active transfer* actions and do not belong on a historical record. If the row is still active, Team E's dashboard is the correct place; Team F must not call `cancel`/`begin` from History.

If the detail screen receives an id with no matching record, show an honest "Record not found / it may have been deleted" empty state with a back action. Do not reconstruct a detail from `transfers` state to fill the gap.

### 5.3 State restoration

- Filter/search/sort/category state is held in the ViewModel and restored after configuration change and process recreation from `savedStateHandle` where appropriate (`UI/STAGE7_CONTRACT.md:48`).
- Scroll position of the grouped list is restored with `rememberLazyListState` + `rememberSaveable`-backed key where feasible; at minimum, returning from detail keeps the list at the same query and filters.
- Collecting flows with `collectAsStateWithLifecycle()` (`UI/STAGE7_CONTRACT.md:82`) ensures no collection when the screen is stopped and avoids duplicated collectors after rotation.

---

## 6. Delete history record (explicitly NOT file deletion)

### 6.1 Semantics

The only deletion API is `coordinator.deleteHistory(id): Boolean` (`ANDROID/API_SURFACE.md:153`, `:265`). Its documented meaning:

- Deletes **one row** in `wormhole_history.db` by `id`; returns true when a row was removed (`ANDROID/TRANSFER_PERSISTENCE.md:150–164`).
- Never touches user files: no `ContentResolver`, no `File`, no URI resolution, no `destinationLabel → path` conversion. The repository has no file APIs and the coordinator exposes no file-deletion method (`ANDROID/TRANSFER_PERSISTENCE.md:156–164`).
- Boolean is command acceptance, not proof of completion; the authoritative result is the next `history()` emission where the row is gone (`ANDROID/API_SURFACE.md:157`, §5).

UI requirements:

- The action label and confirmation copy must say "Delete history record" / "Remove this entry from history" — **never** "Delete file", "Delete transfer file", or "Delete download".
- Confirmation dialog body must state unambiguously: "This removes the record from history only. Your files are not deleted." Buttons: Cancel / Delete record.
- After a successful delete: dismiss dialog, emit a one-shot effect/snackbar "History record removed" (files untouched), and let the reactive `history()` flow remove the row. Do not locally remove the row and then claim success if `deleteHistory` returned false.
- If `deleteHistory` returns `false` or throws (coordinator wraps in `runCatching` and returns false — `TransferCoordinatorImpl.kt:348–352`), show an honest error: "Couldn't remove the record. Try again." Keep the row visible. Never show "Deleted" for a false return.
- Deleting the last visible row transitions the screen to the correct empty state (§7), not a blank screen.
- Delete must never be available as a swipe-to-delete that fires without confirmation; a dialog is mandatory.

### 6.2 Known implementation caveat to respect

`TransferCoordinatorImpl.deleteHistory` currently calls `repository.delete(id)` **then** `repository.updateStatus(id, CANCELLED, NONE)` (`TransferCoordinatorImpl.kt:348–352`). Persistence notes this is harmless (the UPDATE affects zero rows) but should be removed for clarity (`ANDROID/TRANSFER_PERSISTENCE.md:162`). Team F must not compensate in UI by re-deleting, by mutating the row locally, or by assuming the row becomes `CANCELLED`. The expected UI outcome is simply: the row disappears from the next `history()` emission.

### 6.3 Deletion audit copy (exact strings to use in UI resources)

- Dialog title: "Delete history record?"
- Dialog body: "This removes the entry from History only. It does not delete any files from your device."
- Confirm button: "Delete record"
- Success snackbar: "History record removed (files not affected)"
- Failure snackbar: "Couldn't remove the record. Try again."

These strings are `SPECIFIED` and must be placed in string resources (not hardcoded in Composables), consistent with the one-design-system rule.

---

## 7. States (all four required per `UI/STAGE7_CONTRACT.md:49`)

| State | Trigger | Rendering |
|---|---|---|
| **Loading** | ViewModel has issued `history(query)` but no emission yet (and no cached rows for that query) | Progress indicator + "Loading history…"; no placeholder rows, no skeleton that looks like data. |
| **Empty (no records)** | Emission is an empty list with no filters applied | Illustration/icon from design system + "No transfers yet" + explanation that transfers appear here after they run. Given the engine baseline, add honest guidance: transfers are currently blocked until the transfer engine is available. Do **not** render a "Try sample transfer" button that would fabricate data. |
| **No results** | Emission/list is empty **because** filters/search/category removed all rows | "No matching transfers" + active filter chips + prominent "Clear filters" action. Distinct from true-empty; never reuse "No transfers yet" copy. |
| **Error** | `history()` fails/cancels in a way the ViewModel can surface, or route args invalid | "Couldn't load history" + Retry (re-issues the query). For invalid route args: inline notice + default "All" filters. |
| **Content** | Non-empty mapped rows | Grouped list per §4.4, with row actions per §5–§6. |

Transitions are driven by the ViewModel's `StateFlow<HistoryUiState>`; the Composable is stateless with respect to data. A single `history()` flow failure must not crash the screen — the coordinator already swallows repository errors to `flowOf(emptyList())` (`TransferCoordinatorImpl.kt:344–346`); the ViewModel may still expose an error effect for an explicit failure signal, but must never fabricate rows to avoid the empty state.

---

## 8. ViewModel contract (`ui/.../history/HistoryViewModel`)

Follows `UI/STAGE7_CONTRACT.md:80–86`:

```
sealed interface HistoryUiState {
    Loading
    Content(
        rows: List<HistoryRow>,          // already filtered/sorted/grouped-ready
        groups: List<HistoryDateGroup>,  // pure derivation from rows
        activeFilters: HistoryFilters,
        query: HistoryQuerySnapshot
    )
    Empty                                // no records at all
    NoResults                            // records exist but filters removed them
    Error(message: String)
}

sealed interface HistoryUiEffect {
    Snackbar(text: String)
    NavigateToDetail(id: String)
    // no NavigateToSend/Receive: History does not start transfers
}
```

Requirements:

- Exposes `StateFlow<HistoryUiState>` and `SharedFlow<HistoryUiEffect>`; collected with `collectAsStateWithLifecycle()` and `LaunchedEffect` for one-shots respectively.
- Owns no sockets, Room, DAO, `ContentResolver`, or file handles. Only calls `coordinator.history(query)` and `coordinator.deleteHistory(id)`.
- Rebuilds the query on filter change with `flatMapLatest` (stale flow cancellation). Applies UI-side search/date filtering as a pure step after emission.
- Maps `TransferRecord → HistoryRow` via the shared mapper; derives groups via a pure function so both list and tests can assert it.
- Tracks whether the unfiltered dataset was empty vs filtered-to-empty so `Empty` and `NoResults` are distinguishable.
- Handles `deleteHistory` result explicitly (§6.1) and emits the exact audit strings (§6.3).
- Restores `HistoryFilters` from `SavedStateHandle` where available (`UI/STAGE7_CONTRACT.md:48`).

---

## 9. Accessibility and responsive behavior

### 9.1 Accessibility (consume Team I's a11y primitives; do not reimplement them)

- Every row is a semantic "button" with merged content description including direction, name, size, status, and date — e.g. "Received, report.pdf, 2.4 MB, Completed, 12 Nov 2026". The trailing delete is a **separate, clearly named** control ("Delete history record for report.pdf") so screen-reader users do not trigger deletion by opening detail.
- Date group headers are semantic headings/section titles; list uses `LazyColumn` with proper item semantics so heading navigation works.
- Status chips expose text labels (never color-only). Color meaning must also be conveyed by text/icon (`ENGINE_UNAVAILABLE` → "Blocked — engine unavailable").
- Touch targets meet the platform minimum (use design-system component sizing; do not hardcode a smaller value).
- Focus order: search → filters → group header → rows → delete controls; keyboard users can Tab/arrow through and activate with Enter/Space (`UI/STAGE7_CONTRACT.md:47–48` navigation responsibilities remain Team B/I).
- Dialogs are modal with focus trapped, dismissible by Escape/Back, and announce the file-safety statement.
- Text scales with system font size (`sp` tokens only, `UI/STAGE7_CONTRACT.md:24`); long `displayName` values truncate with ellipsis but remain fully available in the row's content description and in detail.
- Reduced motion: filter/list transitions and deletion row-removal animation follow `WormholeTheme.motion` gating (`UI/STAGE7_CONTRACT.md:28`).

### 9.2 Responsive

- Compact: single `LazyColumn`; filters in a horizontally scrollable chip row or a bottom sheet; search collapses to an icon.
- Medium: `NavigationRail` context (`UI/STAGE7_CONTRACT.md:47`); filters visible in a top row; list could use two columns only if detail remains reachable — default to single list for clarity.
- Expanded: permanent drawer; list pane + detail pane (list-detail) is acceptable if the detail route still works standalone; selecting a row highlights it and shows detail in the second pane. Deep-linked `transfers/{id}` works without History present.
- `WindowSizeClass` comes from Team I's infrastructure; Team F does not define its own breakpoints.
- Rotation/config change preserves query, filters, sort, and scroll as specified in §5.3.

---

## 10. Tests (Team J owns execution; F5 specifies the cases)

All tests use a **fake `TransferCoordinator`** (`UI/STAGE7_CONTRACT.md:8`, `ANDROID/API_SURFACE.md:207`) backed by an in-memory list of `TransferRecord` — no Room, no device, no engine. JVM tests are feasible today; Compose instrumentation/device tests are `BLOCKED — no device` (`ANDROID/API_SURFACE.md:206`).

### 10.1 ViewModel/JVM tests (feasible on JVM)

1. `history_emits_only_coordinator_records` — fake returns two records; assert `HistoryUiState.Content.rows` contains exactly those two, in `startedAt DESC` order; no extra rows.
2. `empty_dataset_yields_empty_not_no_results` — fake returns `emptyList()` with no filters → `Empty`.
3. `filters_remove_all_rows_yields_no_results` — one record present, direction filter excludes it → `NoResults` with active filter retained.
4. `direction_and_status_filters_build_expected_query` — assert `HistoryQuery.direction`/`status` values passed to fake; unknown route args ignored → `null` filters + inline notice effect.
5. `time_filter_uses_query_when_supported_otherwise_ui_side` — two subtests: (a) fake query type with `since`/`until` → bounds forwarded; (b) mirror type without them → rows filtered by `startedAt` and labeled "Filtered on device" in diagnostics. This directly covers §4.1.
6. `limit_clamped_to_1_500` — negative/0 → 100; 501 → 500; default 100.
7. `sort_toggle_reverses_rows_and_groups` — newest vs oldest; group headers follow.
8. `date_grouping_buckets_today_yesterday_older_and_unknown` — inject fixed epoch values with an injected clock; assert bucket membership and "Unknown date" fallback.
9. `categories_are_mutually_exclusive_with_filter_chips` — selecting "Blocked" category sets status filter to `BLOCKED_ENGINE_UNAVAILABLE`; clearing restores.
10. `search_matches_display_name_only_case_insensitive` — a substring matches; searching an `id` or `destinationLabel` does not.
11. `debounce_collapses_rapid_search_input` — advance test dispatcher; only final query applied.
12. `record_to_row_mapping_preserves_nullable_fields` — `completedAt=null` stays null; `verification`/`transport`/`destinationLabel` not invented.
13. `delete_history_calls_coordinator_and_waits_for_flow` — fake records the id; on `true`, assert no optimistic row removal until fake re-emits without it; on `false`, assert row retained + exact failure snackbar string.
14. `delete_history_never_requests_file_deletion` — fake exposes only coordinator methods; assert no file/URI/path API is called (compile-time boundary: test compiles with a fake that has no such methods).
15. `terminal_blocked_record_renders_blocked_not_completed` — a `BLOCKED_ENGINE_UNAVAILABLE` record maps to `UiTransferStatus.BLOCKED` with `ENGINE_UNAVAILABLE` guidance.
16. `state_survives_configuration_change` — save/recreate ViewModel with `SavedStateHandle`; filters restored.

### 10.2 Compose UI tests (JVM/Robolectric-style where supported)

1. `history_screen_loading_then_content` — fake flow emission; assert progress indicator then rows.
2. `history_screen_empty_state_copy` — assert "No transfers yet" and engine-unavailable guidance; assert no fabricated rows.
3. `history_screen_no_results_shows_clear_filters` — assert distinct copy and action.
4. `delete_dialog_states_file_safety` — assert "does not delete any files" text before confirm.
5. `row_click_navigates_to_transfers_id` — assert route `transfers/{id}` with opaque id.
6. `unknown_route_arg_does_not_crash` — malformed `?direction=` shows default filters + notice.
7. `content_descriptions_include_status_and_date` — semantics assertions per §9.
8. `long_display_name_truncates_and_description_is_complete`.
9. `reduced_motion_disables_row_removal_animation`.

### 10.3 Device/instrumentation tests (`BLOCKED — no device`)

- Real Room `wormhole_history.db` emission across a test-created record and app restart (persistence across restart).
- Permission/SAF "Open" affordance on a genuinely completed + verified record — unreachable in Stage 6 baseline.
- Accessibility scanner / TalkBack traversal on device.

Status: the JVM cases above are **specified, not yet implemented by F5** (F5 owns only this document). Team J must record actual results in `UI/UI_TEST_RESULTS.md`; no PASS may be claimed without command output.

---

## 11. Persistence across restart (what can and cannot be claimed)

- History rows live in `wormhole_history.db`, not in UI memory (`ANDROID/CONTRACTS.md:99–100`; `ANDROID/TRANSFER_PERSISTENCE.md:15`). The UI's contract is to re-collect `coordinator.history(query)` on every entry to the screen; after process death/restart, rows reappear because the coordinator/repository reads the DB. The UI must not cache rows in a static/companion object or `SavedStateHandle` as the source of truth — saved state holds only filters/search/sort (§5.3).
- `allowBackup="false"` in the manifest means the DB/settings are not cloud-backed up (`ANDROID/TRANSFER_PERSISTENCE.md:210`); after uninstall/reinstall, history is expected to be gone. The UI must not promise cloud sync.
- Retention cleanup (`history_retention_days`, default 30, clamp 0..730 — `ANDROID/TRANSFER_PERSISTENCE.md:188–195`) may remove old rows; the UI must handle a shrinking dataset reactively and never show a cached row that is no longer emitted.
- Honest status: actual restart behavior is **BLOCKED — no device** (`ANDROID/TRANSFER_PERSISTENCE.md:214–227`; `ANDROID/API_SURFACE.md:206`). Only the JVM-verifiable pieces (query semantics, mapping, grouping, fake-collector behavior) can be tested here. This document does **not** claim a device-verified restart test.

---

## 12. Known deviations / open items for the integration lead

1. **`HistoryQuery` shape mismatch** (§4.1): canonical persistence type has `since`/`until` (`ANDROID/TRANSFER_PERSISTENCE.md:119–127`) but the on-disk coordinator mirror has only `direction`/`status`/`limit` (`TransferCoordinatorImpl.kt:111–115`). The UI handles it with an explicit UI-side date filter and honest labeling; the lead should reconcile the type so the two are identical.
2. **Delete follow-up UPDATE** (§6.2): `deleteHistory` calls `updateStatus` after deletion (`TransferCoordinatorImpl.kt:348–352`); harmless but confusing. UI ignores it; lead/persistence owner should remove it.
3. **Detail route ownership** (§5.2): Team F reuses `transfers/{id}` (`UI/STAGE7_CONTRACT.md:41`), which Team E also owns. Detail content must come from persisted records when reached from History; if Team E's detail reads only `transfers`, History-sourced detail could be empty. Lead must confirm one detail composable handles both sources without inventing data.
4. **No device verification** (§10.3, §11): all runtime/persistence-restart claims are `BLOCKED — no device`.
5. **Engine baseline** (§0, §2.3): history will usually contain blocked/failed records until Stage 4/5 land. UI must not "fix" this by seeding successes.

---

## 13. Compliance checklist (fail-closed for Team F code review)

- [ ] Only `coordinator.history()` is used as a data source; no `transfers`/events merge, no fixtures in production.
- [ ] No `androidx.room.*`, `core/**`, `platform/**`, `data/**`, sockets, crypto, `ContentResolver` imports in `ui/.../history/**`.
- [ ] All color/type/spacing/shape/elevation/motion from `WormholeTheme.*`; no hardcoded `dp`/`sp`/`Color(...)`.
- [ ] Mapping only via integration lead's `UiMappers.kt`; no invented statuses; blocked records honest.
- [ ] Search is name-only, labeled as displayed-history filtering; no full-text DB claim.
- [ ] Query `limit` clamped 1..500; route args defensive; filters compose.
- [ ] Date grouping pure from `startedAt`; Today/Yesterday/absolute/Unknown buckets; sort toggle explicit.
- [ ] Reuse `transfers/{id}`; no new route; missing id → empty/error, no crash.
- [ ] Delete = `deleteHistory(id)` only; dialog says history-only/files-not-deleted; false return keeps row; no optimistic removal.
- [ ] Four states (loading/empty/no-results/error) + content; distinct empty vs no-results copy.
- [ ] A11y: merged row semantics, separate delete control, text labels for status, focus order, font scaling, reduced motion.
- [ ] Responsive: compact/medium/expanded layouts; state restored across rotation/restart of the screen.
- [ ] Tests specified (§10) and delegated to Team J; honest status recorded.
