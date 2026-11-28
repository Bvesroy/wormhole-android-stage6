# Accessibility Audit — Stage 7 Native Android UI

Owner: agent I5 (Team I — Accessibility & Responsive), exclusive file.
Workspace: `/Users/bves/Developer/Projects/wormhole-android-stage6/`
Date: 2026-11-27.

## 0. Status legend and honest baseline

| Marker | Meaning |
|---|---|
| `PASS (static)` | Verified by reading source on disk; no runtime/device claim. |
| `FAIL (static)` | Source clearly violates the requirement; fix specified. |
| `GAP (static)` | No source found implementing the requirement (Team A–H work may still be in flight). |
| `BLOCKED — no device` | Requires TalkBack, font-scale, or real accessibility-service runtime; `adb devices` is empty (`AUDIT/STAGE7_EXECUTION_LEDGER.md` §0). Cannot be claimed. |
| `SPECIFIED` | Requirement from the binding contract, not an assertion that code exists. |

**Baseline facts (verified, not inferred):**
- Stage 4/5 engines are absent; the real coordinator deterministically publishes `BLOCKED_ENGINE_UNAVAILABLE` / `ENGINE_UNAVAILABLE` (`AUDIT/STAGE7_EXECUTION_LEDGER.md` §0 lines 12–15; `platform/foreground/TransferCoordinatorImpl.kt:298-317` per ledger). Every screen must render this honestly; no fabricated progress, success, code, or speed may ever be announced. This audit treats any announcement of fake state as a critical a11y defect because screen-reader users cannot see a visual "demo" disclaimer.
- Android SDK 35 exists at a nonstandard path and `ANDROID_HOME` is unset (ledger §0); `./gradlew` is a stub that fails without a system Gradle distribution. **Compile/test status: `BLOCKED — no SDK wired / no device`**. No Compose semantics test or contrast unit test was executed for this audit; all computations below are manual/static.
- This is a live parallel swarm. At audit time the UI source tree contains partial implementations from Teams A/C/D/E/F/B plus Team I's own a11y token file (`UI/src/main/kotlin/com/wormhole/android/ui/...`). Screens owned by teams still in flight (e.g. full Home, Settings, Receive offer/destination, active transfer detail) are marked `GAP (static)` or `SPECIFIED`; re-audit after integration is mandatory.

**Scope of "verify":** WCAG 2.2 AA per the `android-accessibility` skill (`.agents/skills/android-accessibility/SKILL.md:9`): contentDescription/semantic roles; 4.5:1 text / 3:1 large-text and UI contrast; touch targets ≥48dp; progress announcements; no color-only state; scalable typography. Binding contract: `UI/STAGE7_CONTRACT.md` §2 (tokens, sp-only typography), §3 (loading/empty/error/content states per screen), §4 (honest progress rule).

---

## 1. Shared infrastructure audit (applies to every screen)

### 1.1 A11y token utilities — `components/a11y/AccessibilityTokens.kt` (Team I)
- `PASS (static)` — 48dp minimum touch target constant + clamp helper (`MinTouchTargetDp = 48f` at `:31`, `accessibleTouchTarget()` at `:43-44`, `isAccessibleTouchTarget()` at `:52-53`). Pure WCAG luminance/contrast math (`:76-98`), classification thresholds (`:60-63`, `:117-139`), compositing helper for translucent colors (`:157-166`), sp-preserving `scaledSp()` (`:179-183`) and `scaledDp()` (`:192-195`), and a pure `auditContrast()` report (`:250-265`). No I/O, no literals — contract-clean.
- `GAP (static)` — the utility file documents the theme color contract in a **comment block** (`:271-298`) but no code calls `auditContrast()` against real `WormholeTheme` colors. **Fix:** Team J/lead should add a JVM unit test that builds `ContrastPair`s from `wormholePalette()` for both themes × all three accents and asserts `report.allPass`; capture results in `UI/UI_TEST_RESULTS.md`. Until then the theme ratios documented in `theme/Color.kt` are **author claims, not independently verified**.

### 1.2 Theme colors — `theme/Color.kt` (Team A)
- `PASS (static, author-documented)` — primary pairs carry measured ratios in comments: `onSurface/surface` 17.82:1 light / 15.56:1 dark (`:32-33`, `:42-43`), muted secondary 7.94:1 / 9.38:1 (`:50-52`), disabled 4.6:1 / 4.7:1 (`:53-55`), status colors ≥5.61:1 (`:58-66`). Each clears 4.5:1 normal text.
- `GAP (static)` — **onAccent vs accent** is asserted but not computed ("all pairings checked… exact ratios documented" `:13-14`, `:21-23`); the ramp comment exists (`:114-137`) but no numeric ratio for `onPrimary/primary` is shown, and no independent computation was run. Specific risk called out by the a11y token file (`AccessibilityTokens.kt:295-296`): **`accentMuted` and the AMBER accent pairings are the likely edge cases**. AMBER light `onSurface` text on `accentContainer` (`0xFF4A3100` on `0xFFF3E3BE`) and AMBER `accentMuted` light (`0xFFA07A32`) on light surface must be measured. `OutlineVariantLight = 0xFFB9C5C7` (`:37`) against `SurfaceLight` is ~1.7:1 — **fine for decorative borders only, FAIL if ever used as a focus indicator or as the only boundary of an interactive control.**
- **Fix (deliverable to integration lead / Team J):** add contrast unit test above; if any pair <4.5:1 (normal text) or <3:1 (UI component), adjust the ramp in `theme/Color.kt` (Team A owns) — do not patch in feature code.

### 1.3 Typography — `theme/Type.kt` (Team A)
- `PASS (static)` — every size is `sp` (`:37-152`), `LineHeightStyle` aligned with `Trim.None` (`:27-30`), no px/dp fonts. System font scale is therefore honored by construction.
- `GAP (static)` — **bodySmall = 12sp / labelSmall = 11sp** (`:122-128`, `:146-152`). These are legal but, at font scale 1.0 on a compact phone, at the low end of legibility; WCAG 1.4.4 allows them but they must remain `sp` (they do). More important: `CodeEntryScreen` validation copy and `FileSelectionScreen` warning/secondary text use `bodySmall` (`CodeEntryScreen.kt:302`, `FileSelectionScreen.kt:259`) — at 200% scale these can collide with adjacent elements. See RESPONSIVE_LAYOUT_AUDIT §per-screen font-scale rows.
- `BLOCKED — no device` — actual 200% font-scale rendering, truncation, and TalkBack reading of scaled text.

### 1.4 Root shell, status banner, navigation — `navigation/AppShell.kt` (Team B4)
- `FAIL (static)` — `StatusBanner` uses `Box(modifier = Modifier.fillMaxSize()) { Text(text) }` (`:240-242`). `Modifier.fillMaxSize()` inside `topBar` slot can push the banner height to fill the entire remaining area rather than wrap content, and the `Text` has no semantic role. A degraded/engine-unavailable banner is an **error state** that a screen-reader user must be told about, not just see as red. **Fix:** use `Modifier.fillMaxWidth()` (or no size modifier), add `Modifier.semantics { role = Role.Alert; liveRegion = LiveRegionMode.Assertive }` to the banner text, and ensure `contentColor` from `errorContainer` is used for the text.
- `FAIL (static)` — `NavigationIcon` renders a single **letter** of the destination label (`Text(destination.label.first().toString())` at `:222-226`) under the comment "safe fallback until Team A's icon tokens are available." A lone "H"/"S"/"T" has no `contentDescription`; TalkBack announces "H, tab" or just the letter, which is meaningless. The `NavigationBarItem` label exists (`:198`) but the icon slot lacks accessible text. **Fix:** add `Modifier.clearAndSetSemantics { contentDescription = "${destination.label} tab" }` on the icon until real icons land; or render icon with `contentDescription = destination.label` and suppress the duplicate label if needed.
- `GAP (static)` — No `Role.Tab` / `selected` semantics are explicitly set on `NavigationBarItem`s (`:194-199`); rely on Material3 defaults. Material3 sets tab role/selected, so this is acceptable but must be verified in Compose semantics tests once B1's host lands.
- `PASS (static)` — reduced motion is honored: banner slide+fade collapses to fade-only when `reducedMotion` is true (`:160-164`). (Screen transitions also gate reduced motion in `navigation/NavigationTransitions.kt:58-77` by reading `Settings.Global.TRANSITION_ANIMATION_SCALE` — good; note this reads system settings in a Composable, acceptable as platform bridge but outside the "no I/O in Composables" spirit; flag to lead.)
- `GAP (static)` — app shell does not expose a single "skip to content" action or heading semantics for the top-level status; `BLOCKED — no device` for TalkBack linear-navigation quality.

---

## 2. Per-screen WCAG 2.2 AA checklist

Legend for a 'check': ✅ pass static, ⚠️ gap/static-unverified, ❌ fail static, 🔒 device-gated.

### 2.1 Home (`home` route) — Team B
- Semantics/roles: 🔒 `GAP (static)` — no `home/**` screen source on disk at audit time. `SPECIFIED`: every state (loading/empty/error/content per `STAGE7_CONTRACT.md:49`) needs heading semantics on title, `Role.Alert` on degraded banner (see §1.4), and descriptive CD on any quick-action cards.
- Contrast: ⚠️ inherits §1.2; must express engine-absent state with text + icon, never color alone.
- Touch targets: ⚠️ verify any quick-action buttons use `accessibleTouchTarget()` / ≥48dp.
- Scalable typography: ⚠️ `sp`-only via `WormholeTheme.typography`.
- Keyboard/focus: 🔒 no device; specify focus order title → status → actions.
- Progress announcements: `SPECIFIED` — if home shows a global progress summary, reuse `AnimatedTransferProgress` gating (`motion/AnimatedProgress.kt:98-117`) and add `progress` semantics.
- No color-only state: ⚠️ status badge must pair color with text label (see `HistoryDetailContent` statusLabel+statusColor pattern `:317-321`, which is the model to copy).
- TalkBack notes: 🔒 full linear navigation, heading traversal, and announcement of the degraded banner untestable without device.

### 2.2 Send — file selection (`send` step 1) — Team C, `send/FileSelectionScreen.kt`
- Semantics/roles:
  - ✅ Top-bar navigation icon has CD "Leave send flow" (`:154`).
  - ✅ Total row has a combined CD (`:342`).
  - ✅ Remove-item icon button has CD "Remove ${item.displayName}" (`:438-440`).
  - ❌ **Picker buttons ("Files", "Folder", "Share text") have `Icon(contentDescription = null)` and a `Text` label** (`:198-205`, `:212-219`, `:228-235`). Material Button merges its children, so TalkBack usually reads the label — acceptable, but the icon is intentionally hidden; verify in semantics test. No hardcoded CD needed.
  - ❌ **Warning card title uses `colors.warning` as a text color** (`:254`) with no `role = Alert`; a validation warning (skipped file, revoked URI) must be announced. Add `Modifier.semantics { role = Role.Alert }` to the title/card.
  - ❌ Empty-state icon `contentDescription = null` (`:303-307`) is fine because adjacent text conveys meaning.
- Contrast: ⚠️ "warning" text on `surfaceRaised` — `WarningLight 0xFF8A5A00` on white ≈5.6:1 (theme comment `:65`) → passes 4.5:1; dark warning `0xFFE8B75A` on `0xFF1A2427` ≈ high → likely pass; must confirm in test. `contentColor = colors.onSurface` on `colors.accent` filled button (`:193-196`): for TEAL light accent `0xFF00747A` with `onSurface` `0xFF11191B` — **this is dark-on-dark and likely FAILS 4.5:1**. The accent's designed on-color is `onPrimary = white` (theme `:117-119`, `:139-140`), not `onSurface`. **Fix (Team C):** use `colors.onAccent` (extended token, contract §2) for content on filled accent buttons at `:195` and `:363`; do not use `onSurface`. This is a real, fixable contrast defect.
- Touch targets: ❌ `Clear all` uses `contentPadding = PaddingValues(horizontal = spacing.md, vertical = spacing.xs)` (`:281`) → vertical padding 4dp + 12sp text ≈ 20dp tall, **below 48dp**. Fix: `.defaultMinSize(minHeight = accessibleTouchTarget(...))` or remove the custom padding. The two bottom buttons (`:349-367`) are plain `Button` with `Modifier.weight(1f)` → default Material min height 40dp, **below 48dp**; apply `Modifier.heightIn(min = MinTouchTarget)` to all action buttons.
- Scalable typography: ✅ `sp` via tokens; ⚠️ `maxLines = 1` + ellipsis on file names (`:425-433`) at 200% scale may hide the name from sighted users; TalkBack still reads full text. Acceptable if a details view exists (`SPECIFIED`).
- Keyboard/focus: 🔒 device; `LazyColumn` (`:321-333`) is keyboard-scrollable by default.
- Progress announcements: N/A (no progress on this screen).
- No color-only state: ✅ selection state conveyed by item list text; warnings by text.
- TalkBack notes: 🔒 verify combined label reading of rows, removal button naming with real file names, and warning alert announcement.

### 2.3 Send — code display / QR (`send/WormholeCodeDisplay.kt`) — Team C
- Semantics/roles:
  - ✅ Code text has CD "Wormhole code: ${code.raw}" (`:135`) — secret is intentionally announced (user must share it); fine.
  - ✅ QR Canvas has a thorough CD explaining it encodes the same code (`:155-158`).
  - ✅ `code == null` honest unavailable state has descriptive text, no fake code (`:74-99`).
  - ⚠️ Copy/Share `OutlinedButton`s (`:140-145`) rely on label text; acceptable, verify in semantics test.
- Contrast: ❌ code text uses `WormholeTheme.colorScheme.accent` (`:132`) directly as a text color on `surfaceRaised`. For TEAL light accent `0xFF00747A` on white ≈5.4:1 (likely pass 4.5:1); for TEAL dark `0xFF4DD0D6` on `0xFF1A2427` ≈ high (pass); **for AMBER light `0xFF8A5A00` on white ≈5.6:1 pass; AMBER dark `0xFFE8B75A` on `0xFF1A2427` pass.** Likely pass but unverified — add to contrast test (§1.1). The QR uses `onSurface` on `surface` (`:184-185`) — high contrast, good for scanners; however **QR contrast for scanners is a functional (ISO) requirement ≥ 3:1, and dark/light tokens are both compliant per theme comments**.
- Touch targets: ⚠️ Copy/Share `OutlinedButton`s (`:140-145`) default Material min height 40dp <48dp. Fix with `Modifier.heightIn(min = MinTouchTarget)`.
- Scalable typography: ❌ `displaySmall` (36sp) + `FontFamily.Monospace` + `maxLines = 1` + `TextOverflow.Ellipsis` (`:131-134`) — at 200% font scale a 40-char code **will be ellipsized**, hiding most of the secret from sighted users; TalkBack CD still reads full code. Consider horizontally scrollable text or wrapping into nameplate/rest lines at high scale (see RESPONSIVE audit §2.3). `BLOCKED — no device` to confirm.
- Keyboard/focus: 🔒 no device.
- Progress announcements: N/A.
- No color-only state: ✅ unavailable state is textual.
- TalkBack notes: 🔒 verify the QR's long CD isn't truncated by TalkBack and that Copy/Share announce clearly.

### 2.4 Receive — code entry (`receive/CodeEntryScreen.kt`) — Team D
- Semantics/roles:
  - ✅ Validation error text sets `role = Role.Alert` (`:305-307`); scan-denied notice (`:334`), blocked notice (`:344`), and connection-failed (`:362`) all set `Role.Alert`.
  - ✅ Paste button has CD "Paste a copied Wormhole code" (`:324`).
  - ✅ Connect/Scan buttons have CDs (`:374`, `:385`).
  - ❌ **Connecting progress has no progress semantics/announcement.** `LinearProgressIndicator` at `:349` is indeterminate and the phase text at `:350-354` has no `role`/live region. A screen-reader user pressing Connect hears nothing until they navigate to the text. **Fix:** wrap the phase text with `Modifier.semantics { role = Role.Alert; liveRegion = LiveRegionMode.Polite }` and add a clear `contentDescription` such as "Connecting, step 2 of 4" when phase is known; keep it truthful (no fake %).
  - ❌ **Cancel button (`:390-392`) has no CD**; label "Cancel" is adequate via text merge, but in this screen every other action has an explicit CD — add for consistency and to avoid ambiguity with system "Cancel".
  - ❌ Title "Receive a file" (`:257-262`) has no heading semantics. Add `Modifier.semantics { heading() }`.
- Contrast: ⚠️ `colors.error` used for validation/blocked/failed text on `colors.surface` (`:303`, `:343`, `:361`). Theme `DangerLight 0xFFA5252B` on white ≈6.85:1 and `DangerDark 0xFFFF8A8A` on `0xFF11191C` ≈8.4:1 per `:63-64` → pass. Verify in contrast test.
- Touch targets: ✅ Connect/Scan use `heightIn(min = space.xxl)` = 48dp (`:373`, `:384`). ⚠️ Paste `TextButton` (`:322-327`) and Cancel `TextButton` (`:390-392`) use default 40dp height — below 48dp; fix with `heightIn(min = MinTouchTarget)`.
- Scalable typography: ✅ `sp`; `singleLine = true` on the code field (`:289`) means long codes scroll horizontally inside the field — acceptable (TalkBack reads full value).
- Keyboard/focus: ✅ IME "Go" triggers submit when valid (`:311-316`); good keyboard path. 🔒 hardware keyboard Tab/Shift-Tab untested.
- Progress announcements: ❌ see connecting item above.
- No color-only state: ✅ errors are text + `Role.Alert`; field `isError` is paired with supporting text (`:290-309`).
- TalkBack notes: 🔒 verify error text is announced when it appears, that the supporting-text alert doesn't double-announce with `isError`, and that the disabled Scan button state is conveyed (enabled=false is announced by TalkBack).

### 2.5 Receive — offer / destination (`receive` steps 2–3) — Team D
- `GAP (static)` — no offer/destination screen source on disk. `SPECIFIED`: accept/decline buttons ≥48dp, file-offer summary with heading semantics, destination picker rows with combined CD ("Destination: <label>", safe label only), no color-only "selected" state (pair with checkmark text/role), and honest `Blocked` state when engine absent. 🔒 device-gated.

### 2.6 Transfers dashboard + detail (`transfers`, `transfers/{id}`) — Team E
- Semantics/roles:
  - ⚠️ State shapes exist (`transfers/TransfersUiState.kt:79-94`, `TransfersViewModel.kt`) but **no dashboard/detail composable source** on disk at audit time. `SPECIFIED`: row = merged semantics "name, direction, status, bytes"; progress bar must expose `progress` semantics when `canShowProgress`; status badge text + icon not color-only.
  - ⚠️ `AnimatedTransferProgress` (`motion/AnimatedProgress.kt:98-117`) correctly gates on `UiTransfer.canShowProgress` and uses only `progressFraction` (real bytes, clamped in `UiModels.kt:76-81`) — **no fabricated progress**. But it does **not** set `progress` semantics or announce completion. **Fix (Team E / H):** add `Modifier.semantics { progressBarRangeInfo = ProgressBarRangeInfo(current, 0f..1f) }` (indeterminate only where truly indeterminate) and a one-shot `LiveRegion` announcement for status transitions (CONNECTING → TRANSFERRING → COMPLETED/FAILED) using truthful labels from `UiMappers`.
  - ⚠️ `CompletionCelebration` (`:132-164`) is one-shot and reduced-motion gated; ensure the visual celebration is **not the only completion indicator** — pair with the text status label.
- Contrast: ⚠️ status colors via `colors.success/danger/warning` (see `HistoryDetailScreen.statusColor` `:432-440`) pass per theme; verify extended tokens.
- Touch targets: ⚠️ `OpenCompleted`/`Cancel`/`Retry` actions — specify ≥48dp; no source to check.
- Scalable typography: ⚠️ `sp`; progress row must stack vertically at high scale (see RESPONSIVE audit).
- Keyboard/focus: 🔒 device.
- Progress announcements: ❌ GAP in `AnimatedProgress` as above — **highest-priority a11y gap** for this screen.
- No color-only state: ⚠️ specify text labels alongside status colors.
- TalkBack notes: 🔒 verify row merge, progress announcement cadence (avoid spamming on every byte), and cancel confirmation.

### 2.7 History list + detail (`history`) — Team F
- Semantics/roles:
  - ✅ `HistoryDetailScreen` sets `Role.Alert` on not-found (`:193`), error (`:225`), failure reason (`:362`), and status (`:320`).
  - ✅ `DetailRow` uses `semantics(mergeDescendants = true) { contentDescription = "$label: $value" }` (`:398-400`) — excellent pattern; TalkBack reads label+value as one node.
  - ✅ Delete-confirmation dialog has explicit CD on confirm (`:273`), clear copy "Only the saved history record is removed. Your files are not deleted or changed." (`:262`), and both buttons (`:268-278`).
  - ❌ `statusLabel` at `:320` uses `Role.Alert.takeIf { transfer.status.isTerminal } ?: Role.Alert` — this expression **always yields `Role.Alert`** (both branches identical). It is harmless but misleading; likely intended `null` for non-terminal states. **Fix:** `role = if (transfer.status.isTerminal) Role.Alert else Role.None` (or omit for non-terminal) to avoid announcing terminal status alert on a live in-progress row.
  - ⚠️ History list screen (F1/F2) source not on disk — `GAP (static)`: search field needs `Role.Search`/CD, filters need selected-state semantics, date-group headers need `heading()`.
- Contrast: ⚠️ status color + text label pattern is correct (`:317-321`, `:432-440`). `onSurfaceVariant` on `surface` passes per theme.
- Touch targets: ✅ Copy/Delete buttons use `heightIn(min = space.xxl)` = 48dp (`:370-383`). ⚠️ TextButtons "Back to history"/"Back"/"Keep record" default 40dp — fix with `heightIn(min = MinTouchTarget)`.
- Scalable typography: ✅ `sp`; `maxLines = 2` on title with ellipsis (`:313-314`); value column `weight(2f)` (`:414`) — at 200% scale long opaque IDs may ellipsize; TalkBack CD holds full value, acceptable.
- Keyboard/focus: 🔒 device; `AlertDialog` focus trapping is a Material3 default — verify.
- Progress announcements: N/A (history is persisted-final records only; no live progress by contract — `UI/HISTORY_INTERFACE.md` §2.1).
- No color-only state: ✅ status text + color.
- TalkBack notes: 🔒 verify merged DetailRow reading, dialog focus order, and that opaque IDs are announced without breaking Flow.

### 2.8 Settings (`settings`, `settings/{section}`) — Team G
- `GAP (static)` — no settings source on disk. `SPECIFIED`: appearance accent/theme selectors must expose selected state (radio/switch roles) and **not rely on swatch color alone** (pair with text label "Teal"/"Indigo"/"Amber"); toggles use `Role.Switch` with on/off announced; sliders expose `progressBarRangeInfo`; every sub-section has a heading. Contrast of accent swatches against surface must be ≥3:1 as UI components (see §1.2 accentMuted risk). 🔒 device.

### 2.9 QR scan (camera) — Team D/C
- `SPECIFIED`: camera permission is requested only on explicit scan click (`STAGE7_CONTRACT.md:12`; `CodeEntryScreen.kt:80-83` documents this), and denial keeps manual entry available (`:329-336`, `Role.Alert`). Scanner view (not on disk) must provide CD for the viewfinder, announce scan success/failure via `Role.Alert`, and never announce raw code contents as a secret in logs (announcing to the user is fine). 🔒 device with camera permission + TalkBack.

---

## 3. Consolidated findings and fixes (priority order)

| # | Severity | Finding | Location | Fix |
|---|---|---|---|---|
| F1 | **Critical** | Engine-absent state must never be announced as active/success; verify every team's Blocked state carries `ENGINE_UNAVAILABLE` guidance text + alert role | contract `:7-13`; e.g. `CodeEntryScreen.kt:338-345` ✅, `AppShell.kt:119-126` ✅ | Keep; add Compose test asserting no "Connected/Completed" text when state is Blocked (Team J) |
| F2 | **High** | Status banner fills parent and has no alert role | `AppShell.kt:240-242` | `fillMaxWidth` + `semantics { role = Role.Alert; liveRegion = Assertive }` |
| F3 | **High** | Nav icon is a bare letter with no CD | `AppShell.kt:222-226` | CD `${label} tab` until icons land |
| F4 | **High** | Filled accent buttons use `onSurface` instead of `onAccent` → likely contrast fail | `FileSelectionScreen.kt:195`, `:363` | `contentColor = colors.onAccent` |
| F5 | **High** | No progress/live-region announcement for connecting or transferring | `CodeEntryScreen.kt:348-355`, `motion/AnimatedProgress.kt:98-117` | Add `role=Alert, liveRegion=Polite` phase text + `progressBarRangeInfo` on bar |
| F6 | **Medium** | Sub-48dp targets: Clear all, bottom action buttons, Copy/Share, Paste, Cancel, TextButtons | `FileSelectionScreen.kt:281,349-367`; `WormholeCodeDisplay.kt:140-145`; `CodeEntryScreen.kt:322-327,390-392`; `HistoryDetailScreen.kt:200-205,249-252,277` | `Modifier.heightIn(min = MinTouchTarget)` / `accessibleTouchTarget()` |
| F7 | **Medium** | Warning card not announced | `FileSelectionScreen.kt:237-265` | `role = Role.Alert` on title/card |
| F8 | **Medium** | Dead semantic expression always Role.Alert | `HistoryDetailScreen.kt:320` | Use terminal-only alert |
| F9 | **Medium** | No automated contrast report against theme colors; author-doc ratios unverified; accentMuted/AMBER edge cases | `AccessibilityTokens.kt:271-298`, `Color.kt:114-137` | JVM unit test (`auditContrast`) for 2 themes × 3 accents |
| F10 | **Low** | Screen titles lack heading semantics | `CodeEntryScreen.kt:257-262`, `AppShell` banner, others | `semantics { heading() }` |
| F11 | **Low** | Code text ellipsizes at high font scale | `WormholeCodeDisplay.kt:131-134` | Wrap/scroll at large scale (coordinate with RESPONSIVE audit) |

## 4. Testing performed / not performed (honest)

- **Performed:** static source inspection of all on-disk UI files listed above; manual reading of theme contrast comments; semantic propagation review.
- **Not performed (BLOCKED — no device):** TalkBack swipe navigation, focus order, live-region announcements, font-scale 200% rendering, color-correction simulation, hardware keyboard tab order. `adb devices` empty (`ledger §0`).
- **Not performed (BLOCKED — no SDK wired / build stub):** Compose semantics tests (`createComposeRule` + `onNodeWithContentDescription`/`assertIsHeading`/`assertHasClickAction`), contrast unit test via `auditContrast`. `ANDROID_HOME` unset; `./gradlew` is a stub (`gradlew:1-13`). Recommend Team J add these tests to `ui/src/test` + `ui/src/androidTest` and run once the lead wires Gradle/SDK.
- **Completion verdict:** **DONE_UNVERIFIED** for static portion. No critical a11y *code* defect exists in the honest-state rules (F1 satisfied on disk), but F2–F5 are open and must be fixed before gate `GATE-*` review. Re-audit after Teams A–H land is required; this document does **not** claim WCAG 2.2 AA conformance.
