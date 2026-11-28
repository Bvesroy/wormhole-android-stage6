# Responsive Layout Audit — Stage 7 Native Android UI

Owner: agent I5 (Team I — Accessibility & Responsive), exclusive file.
Workspace: `/Users/bves/Developer/Projects/wormhole-android-stage6/`
Date: 2026-11-27.

## 0. Status legend, strategy, honest gates

| Marker | Meaning |
|---|---|
| `PASS (static)` | Verified by reading source on disk; no runtime claim. |
| `FAIL (static)` / `GAP (static)` | Clear violation / no implementing source found (teams still in flight). |
| `SPECIFIED` | Requirement derived from the binding contract, not an assertion of code. |
| `BLOCKED — no device` | Needs emulator/foldable/tablet/landscape/font-scale runtime; `adb devices` empty (`AUDIT/STAGE7_EXECUTION_LEDGER.md` §0). Cannot be claimed. |

**Binding inputs:** `UI/STAGE7_CONTRACT.md` §2 (tokens; sp-only type; no hardcoded dp/sp/color in feature code), §3 (fixed route graph; top-level nav: NavigationBar compact / NavigationRail medium+ / permanent drawer expanded, driven by `WindowSizeClass`; smooth transitions; state restoration across config change; loading/empty/error/content per screen), §4 (progress rule), §5 (StateFlow + SharedFlow state). Skill: `.agents/skills/android-responsive-design/SKILL.md:8-12`.

**Environment:** SDK 35 at nonstandard path, `ANDROID_HOME` unset, `./gradlew` is a stub (`gradlew:1-13`). **Compile/test status: `BLOCKED — no SDK wired / no device`**. All layout behavior below is static analysis; no Compose layout test at multiple widths was executed for this audit.

**WindowSizeClass strategy on disk (partial):** `navigation/AppShell.kt` defines a local `WindowWidthClass { COMPACT, MEDIUM, EXPANDED }` (`:88`) and a defensive `rememberWindowWidthClass(windowSizeClass: Any?)` (`:95-112`) that accepts null/unknown and degrades to COMPACT (`:96-99`). The shell renders `NavigationBar` for COMPACT and `NavigationRail` for non-COMPACT (`:171-181`). **GAP:** the contract's **permanent drawer for EXPANDED** is not implemented (`:178-180` treats MEDIUM and EXPANDED identically), and there is no `WindowSizeClass` height-class handling (landscape/foldable height) anywhere on disk. Team I3 owns the real WindowSizeClass strategy; coordinate before integration. Feature screens currently use ad-hoc `BoxWithConstraints` width thresholds instead of a shared class (see §2).

**Adaptive technique inventory (static):**
- `BoxWithConstraints` + `isWide = maxWidth > space.xxl * 8` — receive code entry (`CodeEntryScreen.kt:245-247`), history detail (`HistoryDetailScreen.kt:134-136`).
- `LazyColumn` for unbounded lists — file selection items (`FileSelectionScreen.kt:321-333`).
- `verticalScroll` on content columns — code entry (`:252`), history detail (`:141`); **file selection does not wrap its column in verticalScroll** (`:171-177`) — see §2.2.
- `widthIn(max = contentWidth)` to cap content on wide screens — code entry (`:273`), history detail (`:164`, `:180`, `:212`, `:300`).
- Token-derived sizes only (`space.*`) — consistent with contract §2.

---

## 1. Shared responsive checks (every screen)

1. **Compact / large phone / foldable / tablet / landscape:** ⚠️ `WindowWidthClass` covers only width, not height; a landscape phone (width ~medium, height ~compact) gets a NavigationRail with no height adaptation and no special treatment for short viewports. **Fix (Team I3 / lead):** expose `calculateWindowSizeClass()` from `material3-windowsizeclass` in the lead-owned root and pass both width and height classes; make the shell choose bar/rail/drawer by width and let screens react to height by collapsing headers/sheets. 🔒 device verification.
2. **WindowSizeClass navigation switch:** ❌ EXPANDED drawer missing (`AppShell.kt:178-180`). `SPECIFIED`: EXPANDED → `PermanentDrawerSheet` + `ModalDrawerSheet` for MEDIUM-landscape if needed.
3. **No clipping/overflow:** see per-screen. General risk: hardcoded `maxLines = 1` with `TextOverflow.Ellipsis` on file names (`FileSelectionScreen.kt:425-433`) and code (`WormholeCodeDisplay.kt:133-134`) — at 200% font scale and narrow widths these ellipsize (no horizontal overflow, but information loss; TalkBack retains full text).
4. **Touch-target size under density/font changes:** dp targets stay dp (correct); font scaling grows text but `heightIn(min = ...)` targets stay ≥48dp where used. See ACCESSIBILITY_AUDIT F6 for sub-48dp targets.
5. **Dialogs / bottom sheets:** ⚠️ `AlertDialog` used for history deletion (`HistoryDetailScreen.kt:256-280`); Material3 dialogs are width-capped and scroll internally on small screens — acceptable; 🔒 verify at 320dp width and 200% font scale. No bottom sheets on disk yet.
6. **Config-change state:** ✅ ViewModel pattern (`StateFlow` in `TransfersViewModel.kt:34-44`, `SendUiState.kt`, `CodeEntryUiState` in `CodeEntryScreen.kt:108-144`) means state survives rotation **provided ViewModels are scoped to the nav graph/activity and re-collected with `collectAsStateWithLifecycle()`** (`CodeEntryScreen.kt:220`, `HistoryDetailScreen.kt:115`). ✅ Local transient state (delete confirmation `HistoryDetailScreen.kt:132`) is `remember { mutableStateOf }` and **will reset on rotation** — acceptable for a confirmation dialog but note it. ⚠️ `TransfersViewModel.onUiStarted()` re-reads `coordinator.transfers.value` on STARTED (`:106-114`) for process death — good. 🔒 no device test performed.
7. **Lazy lists:** ✅ `LazyColumn` with stable keys (`FileSelectionScreen.kt:321-333`, key = `it.key`). GAP: history list (F1), transfers list (E1), settings list (G) not on disk — `SPECIFIED` lazy lists for all.
8. **Testing approach (recommended to Team J):** Compose `setContent` with `DeviceConfigurationOverride` / `WindowSizeClass` parameterization at widths 320/360/600/840/1280dp and font scales 1.0/1.3/2.0 in `ui/src/test` (Robolectric) + `ui/src/androidTest` (device); assert no horizontal overflow via `SemanticsNode` bounds, assert navigation slot presence per class, assert `IllegalStateException` not thrown on unknown route args (`navigation/Arguments.kt` is total). Configuration-change test: `ActivityScenario.recreate()` and assert selection/filter preserved. All **BLOCKED — no device / no SDK wired** for actual execution.

---

## 2. Per-screen responsive behavior

### 2.1 Home (Team B)
- `GAP (static)` — no `home/**` source. `SPECIFIED`: compact → bottom bar + single column; medium → rail + two-column quick actions; expanded → drawer + overview/content split. Landscape short-height → collapse hero header. 🔒 device.

### 2.2 Send — file selection (`send/FileSelectionScreen.kt`)
- Compact: ✅ `Column` with `weight(1f)` `LazyColumn` (`:171-177`, `:321-333`) keeps action buttons pinned. ❌ **The outer `Column` has no `verticalScroll`** (`:171`) while it contains header + picker row + share-text + optional warnings card + selection header + list + total + buttons. On a 320dp-wide / short-height landscape phone, or at 200% font scale, the non-list content can exceed the viewport with **no scroll path**, clipping buttons. **Fix:** wrap the non-list portion in `verticalScroll` or make the entire screen a `LazyColumn` with the list flattened (or give the list `weight` only when enough height remains). This is the **top responsive defect found**.
- Large / foldable / tablet: ⚠️ picker buttons use `Row` with `Modifier.weight(1f)` each (`:184-220`); at expanded widths they stretch very wide — acceptable but `widthIn(max=...)` cap is absent (contrast with code-entry/history detail). **Fix:** cap the whole content column with `widthIn(max = WormholeTheme.spacing.xxl * 12)` on wide layouts.
- Landscape: ❌ see no-scroll issue above; short viewport with keyboard open (share-text) is the worst case. 🔒 device.
- Font scale: ⚠️ `maxLines = 1` ellipsis on names (`:425-433`); combined total row CD (`:342`) survives. Buttons at 200% scale may wrap label text (Material button height grows) — verify no overlap.
- Clipping/overflow: ⚠️ `warnings.forEach` (`:256-262`) is unbounded inside a `Card`; many warnings push content off-screen with no scroll — covered by the scroll fix.
- Touch targets: see ACCESSIBILITY_AUDIT F6 (Clear all 4dp vertical padding `:281`; action buttons default 40dp `:349-367`).
- Config change: ✅ items/warnings/total are parameters from ViewModel (`:122-129`), so rotation restores via ViewModel; local `SnackbarHostState` (`:131`) resets (acceptable).
- **BLOCKED — no device** for all visual claims.

### 2.3 Send — code display / QR (`send/WormholeCodeDisplay.kt`)
- Compact: ✅ `Column` with `spacedBy` (`:117-121`) and no fixed heights; QR size `spacing.xxl * 4 = 192dp` (`:176`) fits 320dp width minus padding. ⚠️ Code text `displaySmall` (36sp) monospace `maxLines = 1` + ellipsis (`:131-134`): at 320dp the raw code (e.g. 40 chars) is heavily truncated visually; no horizontal overflow.
- Large/foldable/tablet: ✅ `Surface(modifier = modifier)` fills whatever the caller gives; no width cap — caller should cap. `SPECIFIED`.
- Landscape: ⚠️ QR + code + buttons in a single `Column` (`:117-170`) makes the content tall; in landscape short height it may not fit. **Fix:** on short height, place QR and copy/share buttons side-by-side (Row) using height-class.
- Font scale: ❌ high font scale worsens code truncation (see above). **Fix:** disable `maxLines=1` past scale 1.3, wrap into nameplate/rest lines, or use horizontally scrollable text; keep CD intact.
- Clipping/overflow: ✅ QR canvas uses `minOf(width,height)` cell sizing (`:189`), no overflow.
- Touch targets: ⚠️ Copy/Share default 40dp (`:140-145`).
- Config change: ✅ `code` is a parameter; `QrEncoder.encode` is `remember(code.raw)` (`:149`) so recomputation on rotation is fine and deterministic.
- **BLOCKED — no device**.

### 2.4 Receive — code entry (`receive/CodeEntryScreen.kt`)
- Compact: ✅ `BoxWithConstraints`, `isWide = maxWidth > space.xxl * 8 = 384dp` (`:245-247`); narrow → buttons in a `Column` (`:401-408`), content `widthIn(max = 384dp)` (`:273`). ✅ `verticalScroll` on content (`:252`).
- Large/foldable/tablet: ✅ wide → `Row` of buttons (`:395-400`), content cap `space.xxl * 12 = 576dp` (`:247`, `:273`). Good adaptive pattern; **recommend promoting this `isWide` threshold to a shared WindowSizeClass-derived token** rather than a raw `space.xxl * 8` comparison duplicated in history detail.
- Landscape: ⚠️ short height handled only by `verticalScroll` (`:252`); no height-based layout change. Acceptable because scrolling works.
- Font scale: ⚠️ `verticalArrangement spacedBy space.md` (`:255`) + multiple `Text`s; at 200% the column grows but scroll handles it. `singleLine = true` on the code field (`:289`) scrolls text horizontally inside field — no clipping of the field itself.
- Clipping/overflow: ✅ `.fillMaxWidth()` on texts; `widthIn(max=...)` caps cards.
- Touch targets: ✅ Connect/Scan `heightIn(min = space.xxl)` (`:373`, `:384`); ⚠️ Paste/Cancel TextButtons default 40dp (`:322-327`, `:390-392`).
- Config change: ✅ all state in `StateFlow` (`:208-220`), effect Flow via `LaunchedEffect(effects)` (`:227-236`); rotation re-collects. ⚠️ `LaunchedEffect(effects)` key is the Flow object — if the ViewModel recreates the Flow on rotation, collection restarts; one-shot effects may replay/lost depending on implementation (Team D owns). Flag to lead.
- **BLOCKED — no device** for visual verification.

### 2.5 Receive — offer / destination (Team D)
- `GAP (static)` — no source. `SPECIFIED`: compact → stacked offer details + accept/decline; medium+ → two-pane offer summary + destination list; landscape short → keep buttons reachable; no color-only selection; 48dp targets; config-change survival of chosen destination. 🔒 device.

### 2.6 Transfers dashboard + detail (Team E)
- ⚠️ State layer exists (`TransfersUiState.kt:79-94` with `selectedId`, filters shape; `TransfersViewModel.kt:116-118` `select(id)`), but **no dashboard/detail composable** on disk. `SPECIFIED`: compact → single-column list + detail as separate route; medium/expanded → list/detail two-pane with `selectedId` driving detail (the frozen `transfers?...id=` route supports this, contract `:40-41`); landscape short → collapse header, keep progress row visible.
- `AnimatedTransferProgress` (`motion/AnimatedProgress.kt:98-117`) is width-agnostic (`fillMaxWidth()`), fine at all widths; progress bar height is theme/Material-defined (not hardcoded).
- Config change: ✅ `TransfersUiState` is immutable with `selectedId` (`:82`), `onUiStarted()` (`:106-114`) covers process death; 🔒 verify with `ActivityScenario.recreate()`.
- **BLOCKED — no device**.

### 2.7 History list + detail (`history`) — Team F
- Detail: ✅ same adaptive pattern as code entry — `BoxWithConstraints`, `isWide > 384dp`, caps `contentWidth` 384/576dp, `verticalScroll` (`:134-142`, `:164`, `:180`, `:212`, `:300`). Compact → stacked; wide → capped centered column (no true two-pane, acceptable for a read-only detail).
- Landscape: ✅ scroll handles short height; dialog (`:256-280`) is Material-capped.
- Font scale: ⚠️ `DetailRow` uses `weight(1f)` label / `weight(2f)` value (`:408-414`); at 200% a long opaque ID ellipsizes in the value column. CD carries full value (`:398-400`). Acceptable; consider stacking label above value at large scale.
- Clipping/overflow: ✅ `maxLines = 2` title with ellipsis (`:313-314`); no fixed-height containers; `widthIn(max=...)` on cards.
- Touch targets: ✅ Copy/Delete `heightIn(min = space.xxl)` (`:370-383`), ⚠️ TextButtons default 40dp (`:200-205`, `:249-252`, `:277`).
- Config change: ✅ state from `StateFlow` (`:105-115`); delete-dialog local state resets on rotation (acceptable).
- History list screen (F1/F2): `GAP (static)` — no source; `SPECIFIED` lazy list + search + filter chips with horizontal scroll on compact, wrapping on wide. 🔒 device.

### 2.8 Settings (Team G)
- `GAP (static)` — no source. `SPECIFIED`: compact → single column list; medium+ → two-pane section list + detail; expanded → drawer; font scale → rows grow, no clipping; switches/sliders 48dp targets; config-change preserves selected section (contract `settings/{section}` `:44`). 🔒 device.

---

## 3. Consolidated responsive findings

| # | Severity | Finding | Location | Fix |
|---|---|---|---|---|
| R1 | **High** | File-selection column has no verticalScroll; non-list content clips on short/landscape/200% font | `FileSelectionScreen.kt:171-177` | Wrap header/pickers/warnings/actions in `verticalScroll` or flatten into one `LazyColumn` |
| R2 | **High** | EXPANDED width class not distinguished → no permanent drawer | `AppShell.kt:178-180` | Implement drawer for EXPANDED; pass real `WindowSizeClass` from lead root |
| R3 | **Medium** | No height-class handling (landscape/foldable) anywhere | global | Use `calculateWindowSizeClass()` height class; collapse headers/side-by-side QR on short height |
| R4 | **Medium** | Ad-hoc `BoxWithConstraints` width threshold duplicated; not tied to WindowSizeClass | `CodeEntryScreen.kt:245-247`; `HistoryDetailScreen.kt:134-136` | Promote to shared `WindowSizeClass`-derived token (Team I3) |
| R5 | **Medium** | Code text ellipsized at high font scale | `WormholeCodeDisplay.kt:131-134` | Wrap/scroll/nameplate-rest at scale >1.3 |
| R6 | **Low** | No width cap on file-selection content at expanded widths | `FileSelectionScreen.kt:171` | `widthIn(max = space.xxl * 12)` |
| R7 | **Low** | No Compose layout tests at multiple widths/font scales executed | global | Team J add parameterized tests; **BLOCKED — no SDK/device** |

## 4. Testing performed / not performed (honest)

- **Performed:** static inspection of all on-disk UI composables and state holders; review of window-class decision points, scroll containers, list usage, width caps, snapshot/state survival design.
- **Not performed (BLOCKED — no device):** emulator/phone/foldable/tablet/landscape rendering, 200% font-scale visual check, configuration-change recreation test, horizontal-overflow assertions. `adb devices` empty (ledger §0).
- **Not performed (BLOCKED — no SDK wired):** Compose multi-width layout tests and build; `ANDROID_HOME` unset; `./gradlew` stub.
- **Completion verdict:** **DONE_UNVERIFIED** for static portion. R1 and R2 are open and must be fixed before gate review; re-audit after Teams A–H land. This document does **not** claim all layouts adapt or state is restored at runtime.
