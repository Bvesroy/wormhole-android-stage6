# Stage 7 Navigation Architecture (Team B — B5)

**Owner:** B5 (docs only). **Status:** DOCUMENTED / design specified; runtime **BLOCKED — no SDK/device** (no compiled or device-verified navigation run exists). Audience: integration lead (wiring), Teams B1–B4 (implementation), Teams C–I (consumers), Team J (test authors).

**Binding input:** `UI/STAGE7_CONTRACT.md §3` (fixed route graph, top-level chrome, transitions, back stack, state restoration, deep links, per-screen states) and `§0` (one coordinator boundary, no production mock data, no fake progress/success, no forbidden permissions, QR as alternate representation only). Frozen capability surface: `ANDROID/CONTRACTS.md §2` (`TransferCoordinator`, lines 42–53). Canonical UI types: `UI/src/main/kotlin/com/wormhole/android/ui/model/UiModels.kt` (integration-lead owned, contract §4). Implemented route constants live in `ui/.../navigation/Routes.kt` (B1, lines 25–85) and the shell in `ui/.../navigation/AppShell.kt` (B4, lines 140–187). This document is a specification and an honest status record, not a claim of a running app.

---

## 0. Honest baseline — what navigation actually is in this build

1. **Engines absent.** Stage 4 transit and Stage 5 transfer engines are not on disk (`AUDIT/STAGE7_EXECUTION_LEDGER.md §0`, lines 12–13). The coordinator deterministically publishes `TransferStatus.BLOCKED_ENGINE_UNAVAILABLE` + `FailureCategory.ENGINE_UNAVAILABLE` from `begin()` (`platform/foreground/TransferCoordinatorImpl.kt:298–317`) and emits `AppState.DEGRADED`. Navigation may move between screens freely; **no route may ever render progress, a live code, or a completed transfer that the engine did not produce** (contract §0.3, §4 progress rule lines 78–79). Every flow's terminal truthful state today is `BLOCKED`.
2. **Deep links are contract-required but manifest-absent.** The Stage 6 manifest declares only MAIN/LAUNCHER and the share-sheet activity; it explicitly has **no deep-link intent filters** (`app/src/main/AndroidManifest.xml:66` "No boot receiver. No deep-link intent filters"). `ANDROID/CONTRACTS.md §9` line 111 likewise says "deep links disabled unless justified." The Stage 7 contract §3 line 48 nevertheless requires `wormhole://receive?code=...`. Resolution: the integration lead must justify and add a validated intent filter for exactly that one URI; until then the parser and route exist in code (`Routes.RECEIVE_DEEP_LINK`, `Routes.kt:68`) but **cannot be launched from outside the app**. This doc specifies the semantics assuming that manifest change; it does not claim the change has been made.
3. **Root composable FQN deviation.** Contract §1 line 19 expects `com.wormhole.android.ui.WormholeApp(...)`; B4 currently declares it at `com.wormhole.android.ui.navigation.WormholeApp` (`AppShell.kt:141–155`) with an `Any`-typed coordinator and a `content` slot instead of a direct NavHost. `AppShell.kt:45–58` documents the integration-lead re-export needed. Consumers must bind through that re-export, not assume the exact FQN exists yet.
4. **No compile/device evidence.** Per contract §7 line 95 and `ANDROID/CONTRACTS.md §10` line 117, no navigation behavior below is claimed as runtime-verified. All statements about animation timing, back-stack popping, and state restoration are design contracts to implement and test, not observed results.

---

## 1. Design principles

- **One graph, one host.** A single `NavHost` owns the back stack; no screen creates a nested `NavController`. Routes are named in exactly one place (`Routes.kt:47–85`); screens reference constants, never string literals. This keeps deep links, saved state, and tests on one spelling (contract §3 "all validated; unknown args → error/empty state, never crash").
- **Boundary purity.** Navigation code imports only UI model types and the coordinator seam. Per contract §0.1 and §4, no `core/**`, `platform/**`, `data/**`, Room, sockets, crypto, or `ContentResolver` imports appear in `ui/.../navigation/**` (`Routes.kt:5–11`, `AppShell.kt:36–42`). The host passes ViewModels/coordinator callbacks down; composables perform no I/O.
- **Truthful states everywhere.** Each entry exposes loading/empty/error/content states (contract §3 line 49). In the current build the honest "error" for transfer-producing routes is `UiFailure.ENGINE_UNAVAILABLE` / `UiTransferStatus.BLOCKED`, rendered via `UiMappers.failureGuidance(...)` (`UiMappers.kt:56–68`) — never a fabricated code or byte count.
- **Predictable back behavior.** Top-level destinations are sibling entries with single-instance launch modes; detail/sub-section entries push/pop normally. System Back and the app bar up-arrow share the same semantics so there is no "dead" back press.
- **State survives configuration.** Every argument and every scroll/selection/filter value that affects meaning is either in the route or in `rememberSaveable`/ViewModel `SavedStateHandle`; never trust an in-memory-only `remember` for user-visible state.

---

## 2. Route graph

### 2.1 Registered routes

All route strings below are copied from `Routes.kt:47–84`, which mirrors the contract §3 graph (lines 36–45).

| Route pattern | Type | Arguments | Host entry | Owner |
|---|---|---|---|---|
| `home` | top-level | none | `Routes.HOME` | B2 |
| `send` | top-level flow | none | `Routes.SEND` | C1–C5 (three internal steps, see §2.3) |
| `receive` | top-level flow | none (deep link injects `code`) | `Routes.RECEIVE` | D1–D5 |
| `transfers` | top-level | optional `?id=` | `Routes.TRANSFERS` / `Routes.TRANSFERS_WITH_ID` | E1–E5 |
| `transfers/{id}` | detail | `id` (opaque transfer id) | `Routes.TRANSFER_DETAIL_PATTERN` | E3 + F3 |
| `history` | top-level | optional `?direction=`, `?status=` | `Routes.HISTORY` / `Routes.HISTORY_FILTERED` | F1–F5 |
| `settings` | top-level | none | `Routes.SETTINGS` | G1–G5 |
| `settings/{section}` | sub-section | `section` (enum-like key) | `Routes.SETTINGS_SECTION_PATTERN` | G1–G4 |

Argument keys are centralized in `NavArgs` (`Routes.kt:26–33`): `TRANSFER_ID = "id"`, `HISTORY_DIRECTION = "direction"`, `HISTORY_STATUS = "status"`, `SETTINGS_SECTION = "section"`, `RECEIVE_CODE = "code"`. The `code` key is reserved for the validated deep link only and must never be logged (`Routes.kt:31–32`).

### 2.2 Graph shape (textual)

```
start: home
  home ──quick action──▶ send
  home ──quick action──▶ receive
  home ──quick action──▶ transfers
  home ──status banner / snackbar action──▶ transfers/{id}
  incoming offer (global event) ──▶ receive

  transfers ──row tap──▶ transfers/{id} ──Back──▶ transfers
  transfers?id=X  ──same destination, detail preselected──▶ (detail pane or sheet on wide screens)
  history ──row tap──▶ transfers/{id} (read-only detail for a completed record)
  history?direction=&status= ──filtered list
  settings ──section tap──▶ settings/{section} ──Back──▶ settings

  deep link wormhole://receive?code=<code> ──parse+validate──▶ receive (code pre-filled)
```

Top-level destinations in stable chrome order are `Routes.topLevel = [Home, Send, Receive, Transfers, History, Settings]` (`Routes.kt:70–71`, aligned with the six Stage 6 routes in `app/.../navigation/NavigationRoutes.kt:14–25`). The app shell renders the same six in `TopLevelDestination` (`AppShell.kt:77–84`).

### 2.3 `send` and `receive` internal steps (not separate routes)

The contract treats each as one route with internal phases (`STAGE7_CONTRACT.md` lines 38–39):

- `send`: **selection** → **code/connection** → **confirmation**, then start. Modeled as a `SendUiState` state machine inside `SendViewModel` (`ui/.../send/SendUiState.kt`, contract §5 example line 85), not as stack entries. Only the completion of a step changes the state; Back from the final step returns to the previous step *within the ViewModel*, and Back from the first step leaves `send` to the previous top-level destination. This avoids polluting the global back stack with transient form screens.
- `receive`: **code entry** → **incoming offer** → **destination selection**. Code entry has its own state machine (`ui/.../receive/CodeEntryScreen.kt:90–149`: `Editing`, `Connecting`, `Failed`, `Blocked`). Incoming offer UI is described in Team D's ownership and surfaced through the coordinator's `PlatformEvent.IncomingOffer` (`ANDROID/CONTRACTS.md:32`, rendered globally by the shell banner in Stage 6 precedent `ScreenScaffold`). Destination selection yields an *opaque label* only; no filesystem path reaches the UI (contract §0.1, `ANDROID/CONTRACTS.md §4` lines 78–81).

**Consequence for deep links:** a validated code lands in `receive` → code entry state pre-filled → connection phase; it never jumps directly to the offer or destination step.

---

## 3. Argument contract and validation rules

All argument validation is **defensive and total**: an unknown, missing, or malformed argument renders an error/empty state, never throws, never navigates to an unregistered route (contract §3 line 34). The host must guard every `composable` body with a validation helper before invoking a screen.

| Argument | Allowed values | Validation rule | Invalid behavior |
|---|---|---|---|
| `id` (`transfers/{id}`, `transfers?id=`) | opaque transfer id returned by `createSend`/`createReceive` (`CONTRACTS.md:45–46`); treat as unparsed token | non-blank; `validTransferId` enforces `^[A-Za-z0-9._~:-]{1,256}$` (`ui/.../navigation/Arguments.kt:29,34,46–52`); **never interpret as a path**; existence checked against `coordinator.transfers` or `history(query)` | show `TransferDetailNotFound` empty state with "Back to transfers"; do not crash, do not fabricate a record |
| `direction` (`history?direction=`) | `SEND`, `RECEIVE` (`UiDirection`, `UiModels.kt:9`) | `validDirection` upper-cases input then matches enum names; unknown/missing → `null` (no filter) (`Arguments.kt:75–82`) | filter omitted; list still renders; never crash |
| `status` (`history?status=`) | one `UiTransferStatus` name (`UiModels.kt:16–26`): `PREPARING`, `WAITING`, `CONNECTING`, `TRANSFERRING`, `COMPLETED`, `FAILED`, `CANCELLED`, `INTERRUPTED`, `BLOCKED` | `validStatus` upper-cases then matches `UiTransferStatus.entries`; unknown/missing → `null` (`Arguments.kt:85–89`). Contract §3 line 42 also permits combined filter state via `HistoryFilter.statuses` (`UiModels.kt:99–104`); combine multiple args in the host. | unknown tokens dropped; if none valid, filter omitted; never crash |
| `section` (`settings/{section}`) | `appearance`, `transfer`, `network`, `storage`, `privacy`, `about` (`Arguments.kt:62–72`, contract §3 line 43) | `validSettingsSection` allows any safe key `^[A-Za-z0-9_-]{1,64}$`; `SettingsSections.isKnown` decides whether a concrete section exists (`Arguments.kt:55–71`) | unknown-but-safe keys pass validation and the screen shows an empty state; malformed/oversized → `null` → `settings` overview |
| `code` (deep link only) | Wormhole code string, `nameplate-rest` shape; validated offline by `validateWormholeCode` (`Arguments.kt:95–99`) and code entry (`CodeEntryScreen.kt:90–94`) | non-empty; ≤ 512 chars; `^[A-Za-z0-9._~+/-]{1,512}$`; **never log the value** (`Routes.kt:31–32`, `Arguments.kt:91–94`) | land on `receive` with generic error label via `receiveDeepLinkErrorLabel` (`Arguments.kt:138–142`: "Missing transfer code" / "Invalid transfer link"); no echo of the code |

**Decoding rule:** Navigation Compose encodes arguments inside route patterns; the host must use the generated `NavType.StringType` with `nullable = true` for the query-form routes (`transfers?id=`, `history?...`). Manual `Uri.decode` must not be duplicated in screens. Unknown *routes* (not just unknown args) go to a single fallback composable that renders a "Page not found" empty state with a "Go home" action; the back stack is preserved so Back still works.

**Non-secret guarantee:** transfer ids, codes, destination labels, and verification strings are opaque. `UiTransfer` (`UiModels.kt:58–96`) exposes only safe display names, and `UiMappers.failureGuidance` (`UiMappers.kt:56–68`) is the only free-text source. No argument value is ever interpolated into a log, analytics event, or snackbar that could surface a secret (contract §0.1/§4; `ANDROID/STAGE_7_HANDOFF.md:96–98`).

---

## 4. Back-stack behavior

1. **Start destination:** `home` (`WormholeNavHost` precedent `app/.../navigation/WormholeNavHost.kt:81`; contract §3 graph). First launch has an empty back stack; pressing Back at `home` exits the app through the normal system behavior (the app does not intercept to show a fake confirmation).
2. **Top-level switching:** use `navController.navigate(route) { launchSingleTop = true; restoreState = true; popUpTo(startDestination) { saveState = true } }`. This gives one instance of each top-level destination, preserves each tab's scroll/filter state, and makes Back from any top-level screen return to `home` rather than replaying a long tab history. The Stage 6 host simply called `navController.navigate(route.route)` (`WormholeNavHost.kt:71`), which stacked duplicate instances; Stage 7 must replace that behavior.
3. **Detail push/pop:** `transfers` → `transfers/{id}` and `history` → `transfers/{id}` are ordinary pushes. Up-arrow and system Back both pop to the originating list (`popBackStack()`), keeping the list's filter/scroll state intact via `restoreState`.
4. **Flow steps are state, not stack:** `send` and `receive` internal steps live in ViewModels. Back at step 1 of a flow pops the flow; Back at later steps moves the ViewModel to the prior step and emits no navigation effect (`UiEffect.Navigate`, `UiModels.kt:123`, is reserved for host-level navigation only).
5. **Incoming offer from a global event:** an offer arrives via `PlatformEvent.IncomingOffer` (`CONTRACTS.md:32`). If the user is already on `receive`, update in place; otherwise navigate once with `launchSingleTop = true` so repeated offers do not stack. Accepting/rejecting is a coordinator command (`acceptIncoming`/`rejectIncoming`, `CONTRACTS.md:47–48`); because the engines are absent, acceptance yields `QUEUED` and the next `begin()` yields `BLOCKED` (`TransferCoordinatorImpl.kt:320–327`) — the UI must show that, not a "transfer started" screen.
6. **Deep-link entry:** the deep link is an *additional* start path into `receive`. With `launchSingleTop`, a cold start from the link yields `receive` with a back stack that still contains `home` beneath it (so Back returns to `home`), unless the OS delivers it as a fresh task — in that case the host sets `home` as the synthetic parent. No secret is stored in the back-stack entry's saved state; only the validated code text is placed in the ViewModel field and cleared on `onCancel`.
7. **No loops:** actions that would navigate to the current route are no-ops (`if (currentDestination?.route != target)`), preventing infinite snackbar/navigation loops from one-shot effects.

---

## 5. Deep link semantics — `wormhole://receive?code=...`

**Scope.** One deep link only, per contract §3 line 48. No other URI is accepted; no web URL fallback. The integration lead must add a single intent filter (currently absent, see §0.2) with scheme `wormhole`, host `receive`, and no broad path matching. `Routes.RECEIVE_DEEP_LINK` (`Routes.kt:68`) is the canonical template; the `code` key is `NavArgs.RECEIVE_CODE` (`Routes.kt:32`).

**Pipeline (all steps synchronous and secret-safe):**

1. **Receipt.** `MainActivity`/root composable receives the `Intent`; extract exactly `?code=`. If the URI has extra query keys, ignore them; if the scheme/host do not match exactly, ignore the intent (no error, no navigation).
2. **Parse.** B1's `parseReceiveDeepLink(rawUri)` (`ui/.../navigation/Arguments.kt:114–135`, referenced by `Routes.kt:65–66` and called from `WormholeNavHost.kt:91`) returns `ValidationResult<ReceiveDeepLink>`: `Valid(ReceiveDeepLink(code))`, `Missing`, or `Invalid` (`Arguments.kt:19–24,105`). It requires scheme `wormhole` and host `receive` (case-insensitive compare, `Arguments.kt:123–124`), extracts `?code=` case-sensitively, catches URI parse exceptions, and funnels the value through `validateWormholeCode` (≤512 chars, `^[A-Za-z0-9._~+/-]{1,512}$`, `Arguments.kt:27,36,95–99`). **Do not print, persist, or log `code` at any step** (`Arguments.kt:91–94,101–104`). Safe display labels come only from `receiveDeepLinkErrorLabel` (`Arguments.kt:137–142`).
3. **Route.** `Valid(link)` → navigate to `Routes.RECEIVE` with `launchSingleTop = true` and hand `link.code` to `ReceiveViewModel.onScanResult`-equivalent prefill (same path as a QR scan, because a QR is "just another way to type the same `nameplate-rest` string" — `CodeEntryScreen.kt:85–87`). `Missing`/`Invalid` → still navigate to `receive`, but show the generic label from `receiveDeepLinkErrorLabel` and leave the field empty; never auto-submit. This honors "unknown args → error/empty state, never crash."
4. **State.** Pre-filled code enters `CodeEntryUiState.Editing(input)` (or `Failed(InvalidCode)` when invalid); the user explicitly submits via the existing UI. Auto-submitting would call `createReceive` without consent and could leak a code through an unintended connection.
5. **Engine truth.** With engines absent, `createReceive`/`begin` transitions code entry to `CodeEntryUiState.Blocked(failure = ENGINE_UNAVAILABLE)` (`CodeEntryScreen.kt:133–143`) and the app state banner to `DEGRADED` (`AppShell.kt:119–126`, `statusBannerText`). The deep link therefore *never* produces a live code or a completed receive in this build.
6. **Consumption.** After handling, clear the intent's extra by marking it consumed in the host (or `SavedStateHandle` remove) so process restoration or a second `onNewIntent` does not replay the code.

**QR relationship (contract §0.7):** a QR is an alternate representation of the same Wormhole code, not a new protocol. Scanning requires explicit user action; camera permission is requested only then (`CodeEntryScreen.kt:80–83`), never at startup, and denial leaves manual entry fully usable. When no real code can be generated (engine absent), the UI shows the honest unavailable state and does not fabricate a scannable code.

---

## 6. State restoration

- **Arguments:** every route argument is stored by Navigation Compose in the back-stack entry and survives process death; screens read arguments from `NavBackStackEntry.arguments` once and seed the ViewModel via `SavedStateHandle`. No screen caches an argument in a plain `remember`.
- **ViewModel state:** each feature ViewModel exposes `StateFlow<UiState>` + one-shot `SharedFlow<UiEffect>` (contract §5 line 82). Collect with `collectAsStateWithLifecycle()` (`CodeEntryScreen.kt:36` demonstrates the pattern). State that must survive recreation — selected items in send, code entry text, history `HistoryFilter` (`UiModels.kt:99–104`), settings toggles — is backed by `SavedStateHandle` or `rememberSaveable`; transient animation state may use `remember`.
- **Coordinator state:** `coordinator.transfers` is a `StateFlow` (always has a current value, `ANDROID/STAGE_7_HANDOFF.md:35`); after recreation the screen re-collects the authoritative snapshot rather than trusting a cached list. `coordinator.events` is one-shot and must **not** be replayed after restoration (`HANDOFF.md:36`); consumed offers/errors stay consumed.
- **Scroll/selection:** list scroll position, selected row, and expanded detail panes use `rememberSaveable` keys scoped to the route. On `transfers?id=` restored on a wide screen, the detail pane re-attaches from the preserved `id`.
- **Configuration change:** all animation values come from `WormholeTheme.motion` (contract §2 line 28) and reduced-motion is gated (`AppShell.kt:165–169`), so rotation/locale changes do not strand a mid-transition state.

---

## 7. Transition design

- **Motion tokens only:** durations `fast=150ms`, `medium=250ms`, `slow=400ms`; easing `standard`, `decelerate`, `emphasized`; all from `WormholeTheme.motion` (contract §2 lines 28–30). Feature navigation code contains no hardcoded durations or offsets.
- **Screen transitions:** contract §3 line 48 requires "smooth fade+slide." Use `fadeIn() + slideInVertically { it / 16 }` / matching out on the NavHost's `AnimatedContent`, with `fast`/`medium` durations. Detail pushes slide from the trailing edge; pops reverse. Cross-tab switches fade only (no directional slide) so sibling navigation does not feel like a stack push.
- **Reduced motion:** when `LocalReducedMotion` (Team A5) is true, collapse to `fadeIn()`/`fadeOut()` only — the shell already applies this to the status banner (`AppShell.kt:167–169`). No scale, parallax, or spring on reduced motion.
- **Banner/offer transitions:** `AnimatedVisibility` on the top bar (`AppShell.kt:165–171`) slides in at half height and fades out, gated on reduced motion. A `DEGRADED` banner uses the error color container (`AppShell.kt:231–239`) so the engine-unavailable state is visually distinct, never a success green.
- **No motion for correctness:** transitions never gate data loading or user input; a screen is interactive as soon as its `UiState` is `Content`/`Blocked`, not after an entrance animation finishes. Team H owns the detailed animation spec (`UI/ANIMATION_SPECIFICATION.md`); this doc defines only the navigation-level contract.

---

## 8. Responsive navigation (bar / rail / drawer)

Driven by `WindowSizeClass` from Team I (contract §3 line 47; shell accepts it as `Any` in `AppShell.kt:143, 95–112`). B4's `WindowWidthClass` maps COMPACT/MEDIUM/EXPANDED defensively (`AppShell.kt:86–112`).

| Width class | Chrome | Behavior | Source |
|---|---|---|---|
| **Compact** (phone portrait) | `NavigationBar` at bottom, 6 destinations, labels shown | One pane; detail (`transfers/{id}`) replaces the list; flow steps are in-screen state | `AppShell.kt:173–177`, `190–204` |
| **Medium** (tablet / landscape phone) | `NavigationRail` at start, icons + labels | Two-pane optional for `transfers` + detail; rail always visible | `AppShell.kt:180–183`, `207–221` |
| **Expanded** (desktop / large tablet) | Permanent `Drawer` (spec; not yet implemented in B4 — see deviation below) | Three-pane capable: list / detail / history context; deep link `?id=` opens detail pane alongside list | Contract §3 line 47 |

**Deviations to reconcile (honest):** B4 currently renders a `NavigationRail` for **both** MEDIUM and EXPANDED (`AppShell.kt:180`: `if (widthClass != COMPACT) rail`) and does **not** implement a permanent drawer. The contract requires a drawer on expanded. Integration lead: add the drawer branch (Team I owns `WindowSizeClass` plumbing) or accept a documented deviation in `UI/KNOWN_LIMITATIONS.md`. Icons are text fallbacks (`AppShell.kt:223–228`) pending Team A's icon set; no hardcoded icons should remain at handoff.

**Chrome consistency:** the six destinations and their order are identical across bar/rail/drawer (`Routes.topLevel`, `Routes.kt:70–71`; `TopLevelDestination`, `AppShell.kt:77–84`). Selecting the current destination is a no-op; selecting a detail route highlights the owning top-level destination (Transfer for `transfers/{id}`, Settings for `settings/{section}`).

---

## 9. Error / empty / loading states per route

Applied uniformly per contract §3 line 49. The canonical failure text comes from `UiMappers.failureGuidance` (`UiMappers.kt:56–68`); engine absence is always `ENGINE_UNAVAILABLE` → "The transfer engine is not available in this build. Transfers are disabled."

| Route | Loading | Empty | Error | Content (truthful) |
|---|---|---|---|---|
| `home` | skeleton status banner while first `transfers` snapshot arrives | no active transfers → "Nothing in progress" + quick actions | `DEGRADED` banner when app state is DEGRADED (`AppShell.kt:119–126`) | quick actions + ≤3 active rows; Stage 6 precedent `HomeScreen.kt:40–55` shows honest blocked copy |
| `send` | selection: spinner while SAF items are resolved (ViewModel) | no items selected → "Choose files to send" | `Blocked(reason)` / `Error(UiFailure, msg)` per `SendUiState` (contract §5 line 85); engine absent → Blocked | selection → code/connection → confirmation; code display only if a real code exists, else unavailable state (contract §0.7) |
| `receive` | code validation is offline/instant; connection phases show `ConnectionPhase` progress (`UiModels.kt:45–48`) | no incoming offer → "Waiting for a sender…" | `CodeEntryUiState.Failed` (`CodeEntryScreen.kt:126–131`) or `Blocked` (`133–143`) on engine absence | entry → offer → destination (opaque label only) |
| `transfers` | shimmer rows until `coordinator.transfers` emits (StateFlow always emits) | "No active transfers" + link to History | error snackbar from `PlatformEvent.Error`; engine block shown per row | rows using `UiTransfer.canShowProgress`/`canShowEta` (`UiModels.kt:75–89`) — no bar/ETA when not truthful |
| `transfers/{id}` | detail skeleton | unknown id → TransferDetailNotFound + "Back to transfers" (§3 validation) | row failure detail via `UiMappers.failureGuidance` | id, direction, status, safe display name, opaque destination label, verification label; no fabricated bytes |
| `history` | loading while `coordinator.history(query)` Flow emits | no records / filters exclude all → "No matching transfers" + clear-filters action | `PlatformEvent.Error` snackbar | grouped records, filters from `HistoryFilter` (`UiModels.kt:99–104`), row tap → detail |
| `settings` / `settings/{section}` | settings snapshot load (theme, prefs) | n/a | unknown section → overview + inline message (§3) | toggles bound to `UiSettings` (`UiModels.kt:107–118`); engine note informational only — Stage 6 precedent `SettingsScreen.kt:23–30` confirms toggles never control transport |

**Global overlay states:** the top status banner (`AppShell.kt:163–172`) and snackbar host (`AppShell.kt:161–162`) are shared by every route. One-shot `UiEffect.Message` texts (`UiModels.kt:120–126`) are consumed exactly once; a consumed error does not reappear after rotation (state restoration §6).

---

## 10. Integration checklist for the lead (doc-identified gaps)

1. Add the `wormhole` deep-link intent filter to `AndroidManifest.xml` (absent today, §0.2) with a documented justification against `ANDROID/CONTRACTS.md §9` line 111.
2. Add the root re-export `com.wormhole.android.ui.WormholeApp` (contract §1 line 19; B4 deviation §0.3).
3. Replace `navigate(route)` with the single-top/restore-state pattern (§4.2); verify Back from each top-level screen returns to `home`.
4. Implement `transfers?id=` and `history?direction=&status=` composable overloads plus the argument validators in §3 (B1); wire `historyFiltered`/`transfersWithId` (`Routes.kt:77–84`).
5. Implement expanded-width permanent drawer (§8) or record the deviation.
6. Add Compose navigation tests: route pattern resolution, invalid-arg fallback, deep-link validation (valid/invalid/no secret logged), back stack pop, and process-death restoration (Team J, `UI/UI_TEST_RESULTS.md`).

**Compile/test status:** `BLOCKED — no SDK/device` (no build command or `adb devices` evidence produced by B5; contract §7 line 95). No tests added by B5 (docs-only ownership). **Known deviations:** deep link not manifest-registered; root FQN differs; expanded drawer not implemented; navigation artifact must be added to `ui/build.gradle.kts` (Stage 6 precedent notes it was missing from `app/build.gradle.kts`, `WormholeNavHost.kt:18–27`).
