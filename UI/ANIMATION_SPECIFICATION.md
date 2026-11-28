# Stage 7 Animation & Interaction Specification

**Owner:** H5 (Motion & interaction documentation). **Status:** DONE_UNVERIFIED — documentation only; no compile/test gate was run (no SDK/device configured in this workspace; see `AUDIT/STAGE7_EXECUTION_LEDGER.md:15-16`). This file is the sole file owned by H5; it does not modify the interface lock (`UI/STAGE7_CONTRACT.md:1-3`).

**Binding sources:** `UI/STAGE7_CONTRACT.md:21-30` (motion design tokens), `:32-49` (navigation/transitions), `:51-78` (canonical model, progress rule), `:80-86` (ViewModel + one-shot effects); `.agents/skills/android-motion-design/SKILL.md:8-12` (motion procedure and completion bar); `UI/DESIGN_SYSTEM.md:434-457` (token usage and motion rules); `AUDIT/STAGE7_EXECUTION_LEDGER.md:7-19` (honest engine state).

**Code state at authoring time:** The only Team H implementation on disk is `UI/src/main/kotlin/com/wormhole/android/ui/motion/AnimatedProgress.kt:1-252` (H2). H1 (screen transitions), H3 (micro-interactions), and H4 (reduced-motion gate) source files were **not present** at the time this document was written; their behavior below is therefore specified as a contract, not reported as implemented. Wherever this document names a call site that does not yet exist, it is marked **TO IMPLEMENT** rather than described as shipped. Team A5's `Motion.kt` is also not yet on disk; H2 documents its assumed token surface at `AnimatedProgress.kt:54-62`, and this document uses that same narrow surface so the two stay consistent.

---

## 1. Motion philosophy: understanding, not distraction

Motion in this client answers one of four questions, and nothing else:

1. **Where did I go?** — a screen change must preserve a sense of place (§4).
2. **What changed?** — a state swap must make the new state legible, not theatrical (§6).
3. **Is anything actually happening?** — progress and connection feedback may only animate when a real coordinator state justifies it (§5, §8).
4. **Did my action register?** — a tap, copy, or selection gets a brief acknowledgement (§7).

Anything that does not map to one of these is removed. The design language is restrained: near-neutral surfaces and a single teal-cyan accent (`UI/src/main/kotlin/com/wormhole/android/ui/theme/Color.kt:11-17`), so motion must not introduce "visual events" the palette deliberately avoids. In particular:

- **No decorative loops.** No shimmer on idle cards, no spinning logo on the home screen, no drifting accents, no breathing cards. The anti-pattern table in `UI/DESIGN_SYSTEM.md:486-493` is binding.
- **No motion as a substitute for copy.** A `BLOCKED` state is communicated by text and an icon in `warning` color, not by an uneasy pulsing border. `BLOCKED_ENGINE_UNAVAILABLE → BLOCKED` is the only honest engine state today (`UI/STAGE7_CONTRACT.md:9,76`; `AUDIT/STAGE7_EXECUTION_LEDGER.md:12-19`).
- **No invented progress.** Progress is a function of measured bytes, never of elapsed time (`UI/STAGE7_CONTRACT.md:78`; `UiModels.kt:75-89`). An indeterminate indicator is used only for a genuinely in-flight phase with no measurable total; a blocked or idle state gets a static indicator or none.
- **No completion that was not earned.** The celebration is keyed to `UiTransferStatus.COMPLETED` reported by the coordinator, never to a fraction reaching 1.0 (`AnimatedProgress.kt:132-134,248-250`).
- **Motion is optional.** Every animation collapses under reduced motion (§10). Nothing in the app is only discoverable by watching it move — a requirement of the accessibility work in Team I (`AUDIT/STAGE7_EXECUTION_LEDGER.md:45`) and of `UI/DESIGN_SYSTEM.md:448-450`.

---

## 2. Token model and single source of truth

All durations and easings live in `WormholeTheme.motion` (`UI/STAGE7_CONTRACT.md:28-30`). Feature and motion code must read through that surface; no raw millisecond literals or `Easing` objects in feature packages. The values below mirror `UI/DESIGN_SYSTEM.md:438-445`:

| Token | Value | Use in this app |
|---|---|---|
| `motion.fast` | 150 ms | Press/ripple feedback, status badge swap, validation message crossfade, snackbar slide-in |
| `motion.medium` | 250 ms | Progress interpolation step, text-field focus emphasis, chip/filter selection, list-row reveal, bottom-sheet enter |
| `motion.slow` | 400 ms | Route transition (fade + short slide), dialog/sheet settle, screen-level state swap (`LOADING → READY`) |
| `easing.standard` | M3 standard, cubic-bezier(0.2, 0, 0, 1) | Default for almost every property change; used by the route transition (`UI/DESIGN_SYSTEM.md:451-452`) |
| `easing.decelerate` | cubic-bezier(0, 0, 0, 1) | Entering content: sheets, completion content sliding/fading into place |
| `easing.emphasized` | M3 emphasized variant | One-shot completion scale and "important" state changes only — used sparingly |

**Adapters.** H2 narrows the surface to `reducedMotion`, `fastMs`, `mediumMs`, `slowMs` (not yet consumed but part of the token family), `standard`, `decelerate`, `emphasized`, and snapshots them once per composition in `rememberMotionValues()` (`AnimatedProgress.kt:64-87`), mapping every easing to `LinearEasing` and every duration to `0` when reduced motion is active (`:80-85`). H1/H3/H4 must use the same adapter pattern (or a shared `rememberMotionValues()` in `motion/` once A5 lands `Motion.kt`) so the reduced-motion gate is applied in exactly one place. If A5's final `WormholeMotion` shape differs from the assumption at `AnimatedProgress.kt:54-62`, change the adapter only — never the animation specs.

**Mapping from meaning to token (decision table, to be applied uniformly):**

| Meaning | Duration | Easing | Gated? |
|---|---|---|---|
| Touch/press acknowledgement | `fast` | `standard` | reduced-motion → instant |
| Inline validation appear/disappear | `fast` | `standard` | yes |
| Status label/badge text swap | `fast` | `standard` | yes (`AnimatedProgress.kt:224-235`) |
| Progress fraction change | `medium` | `standard` | yes (`AnimatedProgress.kt:109-116`) |
| Sheet/dialog enter | `medium` enter, `slow` settle | `decelerate` | yes |
| Route change (forward/back) | `slow` | `standard` | yes; slide offset removed when reduced |
| Completion one-shot | `medium` | `decelerate` + `emphasized` for scale | yes (`AnimatedProgress.kt:152-154`) |
| Connection pulse | `fast × 4` period, reverse repeat | `FastOutSlowInEasing` (H2's local spec) | pulse suppressed entirely when reduced (`AnimatedProgress.kt:184-199`) |

---

## 3. Motion layering rules

Three layers exist, and they never overlap in purpose:

1. **Navigation layer** — route-scoped enter/exit; owns the full-screen area (§4).
2. **State layer** — `AnimatedContent`/`AnimatedVisibility` inside a screen, keyed by a state value, never by wall-clock time (§6).
3. **Feedback layer** — press states, snackbars, haptics, one-shot copy confirmation (§7).

Rule: a screen that is entering (layer 1) does **not** simultaneously run layer-2 reveal animations on every row; layer 2 reveals are reserved for content that appears *after* the route has settled (e.g. a list that loads asynchronously). This avoids the "everything flies in" effect and keeps the 400 ms route transition the only large movement on screen.

---

## 4. Screen transitions (H1 — TO IMPLEMENT)

**Route graph is fixed** by `UI/STAGE7_CONTRACT.md:34-45` and `navigation/Routes.kt:36-85`: `home`, `send`, `receive`, `transfers` (optional `?id=`), `transfers/{id}`, `history` (optional filters), `settings`, `settings/{section}`. Top-level destinations are `home, send, receive, transfers, history, settings` in that stable bar/rail order (`Routes.kt:70-71,87-93`).

**Forward transition.** Fade-in + short vertical/horizontal slide on enter, `motion.slow` / `easing.standard` (`UI/DESIGN_SYSTEM.md:451-452`; contract `:48`). Slide distance must be token-derived, not a hardcoded dp — use `WormholeTheme.spacing.*` multiples (contract `:25,30`). Exit is a plain fade at `motion.fast` so the incoming screen is not delayed; the two together stay within the 400 ms budget and never stack opaque full-screen animations.

**Back transition.** Reverse slide direction with the same tokens, and the back stack must be correct (`UI/STAGE7_CONTRACT.md:48`). No custom pop that re-creates state: screens read from `StateFlow` and restore across configuration change (`:48-49`; `TransfersUiState` fields are all always available at `transfers/TransfersUiState.kt:75-86` for exactly this reason).

**Top-level tab changes.** Fade-only at `motion.medium`; no slide. Tabs are peers, not a drill-down, and a slide would imply hierarchy that does not exist. NavigationBar/Rail/drawer selection itself uses `motion.fast` for the indicator.

**Detail drill-down** (`transfers/{id}`, `settings/{section}`): the one place a horizontal slide is appropriate — a short `spacing.md`-scale enter from the trailing edge with fade, `motion.slow` / `standard`. Return slides back.

**Deep link.** `wormhole://receive?code=...` (`Routes.kt:64-68`) validated before it reaches a ViewModel; its transition is the same as a normal forward navigation to `receive`, with **no** animation applied to the secret-bearing string itself (never logged — `UI/STAGE7_CONTRACT.md:48`; `Routes.kt:31-32`).

**Unknown/invalid args** must land in an error/empty state, never a crash (`UI/STAGE7_CONTRACT.md:34-35`). That state swaps with the ordinary `fast` fade; do not animate a crash-boundary fallback.

**Reduced motion:** all route slides are removed and durations collapse to 0; a crossfade may remain for comprehension (`UI/DESIGN_SYSTEM.md:448-450`). Implement through the same `rememberMotionValues()` adapter as H2 (`AnimatedProgress.kt:74-87`).

---

## 5. "Shared-element-style" transitions — deliberately minimal

There is no Jetpack Compose Shared Element Transition dependency in this module, and the contract forbids heavy animation dependencies (`.agents/skills/android-motion-design/SKILL.md:9`; `UI/DESIGN_SYSTEM.md:455-457`). Continuity is therefore achieved with **cheap, state-driven geometry continuity**, not a shared-element API:

- **Transfer row → detail** (`transfers` → `transfers/{id}`): the detail screen opens with the same transfer title and status badge in the same relative position (title top-left, badge trailing). Both screens render the status through `AnimatedStatusContent(statusKey = transfer.status.name)` (`AnimatedProgress.kt:217-235`), so the badge's *identity* is stable across the boundary even though no element is literally shared. Row progress and detail progress both use `AnimatedTransferProgress` (`AnimatedProgress.kt:101-121`), so the bar is visually continuous in fraction and shape. This is a **TO IMPLEMENT** coordination note for E2/E3 + H1.
- **Send file chips → confirmation summary**: use `AnimatedContent` keyed by the selected-item list identity (`SendUiState.Selecting → Confirming` at `send/SendUiState.kt:94-102`) with a `fast` crossfade. The chip→summary continuity is semantic (same display names), not geometric; no morph/stagger is required. **TO IMPLEMENT** with C1/C3 + H3.
- **Code text field → connection status** (`CodeEntryScreen.kt:282-355`): the inline field and the connecting block swap with a `fast` fade via `AnimatedVisibility`, keyed on `CodeEntryUiState` subtype (`receive/CodeEntryScreen.kt:108-144`). The field remains the same composable position in the column, so no movement is needed. **TO IMPLEMENT** with D4 + H3.
- **Do not** attempt sheet-to-full-screen morphs, image/large-card morphs, or staggered container transforms. Nothing in the contract's screens justifies that complexity, and the palette's restraint (`Color.kt:11-17`) makes such effects conspicuous.

---

## 6. Animated progress and state transitions (H2 — partially implemented)

**Progress (implemented).** `AnimatedTransferProgress` (`AnimatedProgress.kt:101-121`) returns immediately unless `UiTransfer.canShowProgress` is true — i.e. `bytesTotal > 0` AND status is `TRANSFERRING` or `COMPLETED` (`UiModels.kt:75-77`; contract `:78`). The target is `transfer.progressFraction`, clamped in `[0,1]` and derived from real bytes (`UiModels.kt:79-81`). The tween uses `medium` / `standard` (`:109-116`) and a stable `label` keyed by transfer id, so a stable fraction produces a stable target and no perpetual animation (`:52,115`).

**Progress rules to enforce in review:**
- Never drive the fraction from `AnimationSpec` duration or an `infiniteRepeatable`; only coordinator snapshot changes move it.
- Show ETA only when `UiTransfer.canShowEta` — `TRANSFERRING` with positive measured speed and remaining bytes (`UiModels.kt:83-89`); otherwise render "—" (contract `:78`). No animation of a fabricated ETA.
- `BLOCKED`, `WAITING`, `CONNECTING`, `FAILED`, `CANCELLED`, `INTERRUPTED` never show a determinate bar. For `WAITING`/`CONNECTING`, an *indeterminate* indicator is permitted only while genuinely in flight, and must be removed the instant the state leaves that phase.
- When reduced motion is on, `motion.mediumMs == 0` and easing is `LinearEasing` (`AnimatedProgress.kt:80-85`), so the bar jumps to the true value.

**Status content (implemented).** `AnimatedStatusContent` keys `AnimatedContent` on `statusKey` and crossfades with `fast`/`standard` (`AnimatedProgress.kt:217-235`). Key by a state value (e.g. `transfer.status.name`, `ConnectionPhase`, `TransfersPhase`), never by timestamp or a freshly constructed object, to avoid recomposition churn (`:51-52,213-215`).

**Completion celebration (implemented).** `CompletionCelebration` (`AnimatedProgress.kt:135-166`) runs a single `alpha 0→1` and `scale 0.92→1` tween, keyed by `transferId` with `remember(transferId)`-scoped `Animatable`s and a one-shot `LaunchedEffect(transferId, isCompleted, reducedMotion)` (`:143-155`). There is no `RepeatMode`; a completed state settles and stops (`:43-44,126-131`). It renders only when `isCompleted` is supplied as `transfer.status == COMPLETED` (`:248-250`) — never from bytes alone. Reduced motion snaps to resting values (`:148-150`). **Host requirement:** the host supplies its own completion badge/content in the slot; the convenience wrapper deliberately leaves the slot empty (`AnimatedProgress.kt:242-252`). Use `success` color from the theme (`Color.kt:96-97,132,261-263`) plus an icon and text label — never color alone (`UI/DESIGN_SYSTEM.md:488`).

**Connection pulse (implemented).** `ConnectionStatePulse` (`AnimatedProgress.kt:177-204`) creates `rememberInfiniteTransition` **only** while `active && !reducedMotion` (`:184-187`), with a `fast × 4` reverse-repeat period (`:191-194`). `active` must come from a genuine in-progress state: `isGenuineConnectingState()` returns true only for `CONNECTING` or `WAITING` (`:206-208`); callers on the send/receive side map `ConnectionPhase.CONNECTING/NEGOTIATING/WAITING_FOR_PEER` (`UiModels.kt:44-48`; phase copy at `receive/CodeEntryScreen.kt:187-196`) to the same. `BLOCKED`, `IDLE`, `ERROR`, `COMPLETED` render the static resting alpha `1f` (`:197-199`). Reduced motion suppresses the transition entirely (`:184`). **The pulse is the only sanctioned infinite animation in the app**, and it is bounded by a real state, not by time.

---

## 7. Micro-interactions and feedback (H3 — TO IMPLEMENT)

**Press feedback.** Buttons and chips use Material 3 press/ripple state at `motion.fast`/`standard`. Visible scale change, if any, must stay ≤ a few percent and use `graphicsLayer` scale (composite-only, §11). No bounce/overspring: the design language is "settles" (`easing.decelerate`), not "bounces".

**Copy confirmation.** A successful copy (e.g. copying the Wormhole code) emits `UiEffect.Copied` (`UiModels.kt:120-125`); the snackbar/copy label crossfades at `motion.fast`. The code text itself is never animated character-by-character and never logged (`UI/STAGE7_CONTRACT.md:48`).

**Haptic.** Emit `UiEffect.Haptic` from the ViewModel (`UiModels.kt:125`) on explicit user actions that have a real outcome — send confirm, cancel, copy. Do **not** vibrate on `BLOCKED`, on snapshot arrival, or on a timer (`UI/DESIGN_SYSTEM.md:455-457`). Haptics respect system settings; no local vibration API in Composables.

**Snackbars / one-shot messages.** `UiEffect.Message(text, actionLabel)` (`UiModels.kt:122`) slides/fades in at `motion.fast` and is dismissed by timeout or user action, not by an animation loop. `CodeEntryScreen` already routes messages to `SnackbarHostState` (`receive/CodeEntryScreen.kt:227-236`); H3 must not duplicate that logic locally.

**File-selection feedback.** The send flow is `Loading → Selecting → Confirming → Starting → Connecting …` (`send/SendUiState.kt:84-117`). Per-item add/remove uses a `fast` fade+small translate on the row, keyed by `UiSelectedItem.key` (`UiModels.kt:35-42`), so removing one row does not re-animate the whole list. Selection count/total bytes summary swaps through `AnimatedStatusContent`. The picker handoff (SAF) is an Activity result, so there is no in-app transition to animate; the returning `Selecting` state fades in at `fast`. Never animate a fake "uploading" shimmer while files are merely selected — selection is not transfer.

**Button enabled/disabled.** When the engine is absent, Connect/Scan buttons are disabled (`receive/CodeEntryScreen.kt:368-388`). Disabled state changes use a `fast` color crossfade; no "shaking" a disabled button to explain it. The explanation is the adjacent warning copy (`CodeEntryScreen.kt:338-346`).

---

## 8. Connection-state animation (H2 primitive + TO IMPLEMENT wiring)

The connection phases are `IDLE, GENERATING_CODE, CODE_READY, WAITING_FOR_PEER, CONNECTING, NEGOTIATING, CONNECTED, BLOCKED, ERROR` (`UiModels.kt:44-48`). Motion mapping:

| Phase | Motion |
|---|---|
| `IDLE`, `GENERATING_CODE` | Static; no pulse. A determinate bar only if a real total exists (normally it does not). `GENERATING_CODE`'s copy may crossfade at `fast` (`CodeEntryScreen.kt:189-190`). |
| `CODE_READY` | Static code display. No reveal animation on the secret string; if a code exists it appears with a single `fast` fade. |
| `WAITING_FOR_PEER`, `CONNECTING`, `NEGOTIATING` | `ConnectionStatePulse(active = true)` on the status dot/text, plus an **indeterminate** indicator with no fabricated percentage/ETA. Indeterminate motion stops the moment the phase changes. Copy swaps via `AnimatedStatusContent` (`CodeEntryScreen.kt:187-196`). |
| `CONNECTED` | Pulse stops; single `medium`/`decelerate` settle of the "connected" badge. Then navigate to the offer UI via `UiEffect`/effect flow, not by animation. |
| `BLOCKED`, `ERROR` | Fully static warning/error block with icon + text (`CodeEntryScreen.kt:338-364`). **No pulse, no retry spinner, no shimmer.** This is the Stage 6/7 reality (`AUDIT/STAGE7_EXECUTION_LEDGER.md:12-19`). |

Dashboard-level app state `UiAppState { IDLE, CONNECTING, AWAITING_ACCEPT, TRANSFERRING, RECOVERING, DEGRADED }` (`UiModels.kt:33`; consumed at `TransfersUiState.kt:83`) uses the same mapping: pulse only for `CONNECTING`/`AWAITING_ACCEPT` (the genuine waiting states), static warning treatment for `RECOVERING`/`DEGRADED`, plus the recovery banner (`TransfersUiState.kt:58-70`). Do not conflate `DEGRADED` with "working" — it gets no celebratory or reassuring loop.

---

## 9. Bottom sheets, dialogs, and state transitions (TO IMPLEMENT)

- **Bottom sheet enter:** `offset y: +spacing.lg → 0` with alpha `0→1`, `motion.medium` / `easing.decelerate`; settle any scrim at `motion.slow`. Exit reverses at `motion.fast` and must not outlive the dismissal gesture. Content inside the sheet does not run its own staggered reveal.
- **Dialog enter:** scale `0.92→1` + fade, `motion.medium` / `decelerate` (the same resting scale family as the completion celebration, `AnimatedProgress.kt:144`). Scrim fades at `motion.fast`.
- **Destructive confirmation** (cancel active transfer, delete history record): no special "danger pulse". Danger is conveyed by `danger` color + explicit copy (`Color.kt:98-99,133`, `UI/DESIGN_SYSTEM.md:486-488`); the transition is the ordinary dialog enter.
- **Permission rationale sheet** (camera for QR): shown only on explicit scan action (contract `:12`; `receive/CodeEntryScreen.kt:80-83`), normal sheet enter, static copy; denial returns to manual entry with a `fast` fade of the explanatory text (`CodeEntryScreen.kt:329-336`).
- **Screen-level `LOADING → READY/ERROR`**: `AnimatedContent` keyed on `TransfersPhase` (`transfers/TransfersUiState.kt:72-74,79-86`), `motion.slow` fade for the first content appearance; subsequent state changes use `fast`. The loading indicator is shown only while genuinely loading — never on `BLOCKED` or an empty list.
- **List changes** (history filter/sort, transfer list): keyed `AnimatedVisibility` per row with `motion.fast`; no whole-list stagger. Filter chips swap at `fast`. Sorting change crossfades the list at `medium` rather than animating every row to a new position (no `animateItemPlacement`-style reordering) — the cost is not justified for these screens.

---

## 10. Reduced-motion behavior (H4 — TO IMPLEMENT as shared gate)

**Requirement:** when the system reports reduce motion (`isReduceMotionEnabled()` per `UI/DESIGN_SYSTEM.md:448`), the app applies these rules globally through `WormholeTheme.motion.reducedMotion`:

1. Durations become `0` (instant) — `AnimatedProgress.kt:80-82` already implements this for progress/status.
2. Slide/scale offsets are removed; only a crossfade may remain where it aids comprehension (`UI/DESIGN_SYSTEM.md:448-450`). H2 additionally maps all easings to `LinearEasing` (`:82-85`).
3. `ConnectionStatePulse` creates **no** infinite transition and renders at resting alpha `1f` (`AnimatedProgress.kt:184,197-199`).
4. Completion celebration snaps to resting `alpha=1f, scale=1f` (`:148-150,161-164`).
5. Indeterminate indicators: a static "working" indicator with text is acceptable; a moving one is not. Use the phase copy at `receive/CodeEntryScreen.kt:187-196` as the primary signal.
6. Haptics and snackbars are unaffected (they are not visual motion), but no entrance animation is attached to them.

**Verification required from H4/J:** a reduced-motion Compose preview/test must show instantaneous state changes (`UI/DESIGN_SYSTEM.md:472`), and a test must assert no `infiniteRepeatable` transition is created under reduced motion (`.agents/skills/android-motion-design/SKILL.md:12`). H2's gate is per-composable (`rememberMotionValues()`); H4 must ensure H1's route transitions and H3's feedback obey the same flag — this is the main integration risk to review.

---

## 11. Performance rules

- **Transform-only animation.** Animate `alpha`, `translationX/Y`, `scale`, and composited color where possible. Do not animate `size`, `padding`, `offset` in a way that triggers layout on every frame, `fontSize`, or `Elevation` for long periods (`UI/DESIGN_SYSTEM.md:316,455`). H2's progress uses `LinearProgressIndicator(progress = …)`, which is a `draw`-phase update; its completion uses `.alpha`/`.scale` (`AnimatedProgress.kt:27-28,159-163`) — composite-friendly.
- **No main-thread blocking in animation callbacks.** All coordinator calls stay in ViewModels (`UI/STAGE7_CONTRACT.md:10`; feature seams at `send/SendUiState.kt:30-42`, `transfers/TransfersUiState.kt:23-38`). No file I/O, Room, sockets, or crypto from a Composable or animation lambda.
- **No heavy dependencies.** Use `androidx.compose.animation` primitives already present (`AnimatedProgress.kt:3-18`); no Lottie, no third-party motion engine (`.agents/skills/android-motion-design/SKILL.md:9`).
- **No infinite idle animation.** The only infinite transition is `ConnectionStatePulse` bounded by a real connecting state (§8; `AnimatedProgress.kt:184-187`). Anything else looping on a stable screen is a review rejection (`UI/DESIGN_SYSTEM.md:491`).
- **Stable keys prevent churn.** `remember(transferId)` and state-keyed `AnimatedContent` (`AnimatedProgress.kt:143-144,219-230`) exist specifically so a stable state does not re-trigger animation on recomposition. New motion code must follow that pattern.
- **Budget:** at most one full-screen transition at a time (§3); no overlapping sheet + route + list animations. Frame-performance spot check is required by `.agents/skills/android-motion-design/SKILL.md:12`; no measurement has been taken in this workspace — compile/device gate is `BLOCKED — no SDK/device` (`AUDIT/STAGE7_EXECUTION_LEDGER.md:15-16`).

---

## 12. Per-screen motion map

| Screen (route) | Entry/exit | State transitions | Feedback / progress | Motion prohibited |
|---|---|---|---|---|
| `home` | Fade-only tab entry, `medium` (`Routes.kt:37`) | Quick-action cards static; status banner swaps via `AnimatedStatusContent` at `fast` | Press ripple `fast`; no app-state pulse when `IDLE` | Idle shimmer, looping hero animation |
| `send` | Forward fade+slide `slow` (`Routes.kt:38`; `SendUiState.kt:84-117`) | `Selecting → Confirming → Starting → Connecting` crossfade at `fast`, keyed on state subtype; item add/remove `fast` keyed by item key (`UiModels.kt:35-42`) | Selection count fade; `Connecting` pulse only for `CONNECTING/NEGOTIATING/WAITING_FOR_PEER`; no bar until a real total exists | Fake uploading bar, completion animation before `COMPLETED` |
| `receive` | Forward fade+slide `slow` (`Routes.kt:39`) | Field ↔ connecting block `fast` swap (`receive/CodeEntryScreen.kt:282-355`); validation message `fast` fade (`:293-309`) | Pulse for genuine waiting; static blocked/error (`:338-364`); copy confirmation via `UiEffect.Copied` | Animated secret string, fake generated code, camera prompt at entry |
| `transfers` | Fade-only tab entry `medium` (`Routes.kt:40`) | `LOADING → READY` `slow` fade keyed by `TransfersPhase` (`TransfersUiState.kt:72-86`); banner appears `fast`; list rows `fast`, unstaggered | `AnimatedTransferProgressWithCompletion` per row (`AnimatedProgress.kt:242-252`); pulse only in genuine connecting state; completion one-shot per id | Progress for `BLOCKED`/`WAITING`; looping recovery banner |
| `transfers/{id}` | Detail horizontal slide+fade `slow` (`Routes.kt:41,73`) | Status badge `AnimatedStatusContent` keyed by status; progress fraction interpolated from real bytes (`AnimatedProgress.kt:101-121`) | Completion celebration one-shot; actions emit effects (`UiEffect.Haptic`) | Morph from row (use geometry continuity, §5), color-only status |
| `history` | Fade-only tab entry `medium` (`Routes.kt:42`) | Filter/sort changes crossfade list `medium`; chips `fast`; date-group headers `fast` | Snackbar for delete confirmation via `UiEffect.Message` (`UiModels.kt:122`) | Reordering every row on sort, decorative list stagger |
| `settings` | Fade-only tab entry `medium` (`Routes.kt:43`) | Theme/accent preview applies instantly (no flash); section list static | Toggle press `fast`; snackbar on persisted change | Theme-transition crossfade that delays the actual change; scale bounce |
| `settings/{section}` | Detail slide+fade `slow` (`Routes.kt:44,75`) | Sub-section content swaps `fast` | Same press feedback as parent | Nested sheets animating on top of a route transition |

**Cross-cutting surfaces:** bottom sheets/dialogs (§9) follow their own enter/settle rules regardless of host screen; navigation bar/rail indicator moves at `fast`; the `wormhole://receive` deep link inherits `receive`'s forward transition without animating the code value (`Routes.kt:64-68`; contract `:48`).

---

## 13. Review checklist (fail-closed items for integration lead / Team J)

1. Every duration/easing comes from `WormholeTheme.motion` — no literals in feature packages (contract `:11,28-30`).
2. Every animation is gated by `motion.reducedMotion`; reduced-motion test shows instant state changes (`UI/DESIGN_SYSTEM.md:448-450,472`).
3. No `infiniteRepeatable` except `ConnectionStatePulse`, and only with a genuine connecting `active` value (`AnimatedProgress.kt:184-199`).
4. Progress bar exists only when `canShowProgress`; ETA only when `canShowEta`; no fabricated values (`UiModels.kt:75-89`).
5. Completion celebration keyed to coordinator-reported `COMPLETED`, once per id; no repeat policy (`AnimatedProgress.kt:126-155`).
6. `BLOCKED_ENGINE_UNAVAILABLE` screens are static warning states — no pulse, shimmer, or success cue (§8; contract `:9`).
7. Animated properties are composite/draw-phase only; no layout-thrashing per frame (§11).
8. Route back stack + state restoration work after configuration change; transition stays `slow`/`standard` (contract `:48-49`).
9. Micro-interactions originate from `UiEffect.Copied/Haptic/Message` (`UiModels.kt:120-125`), not local animation state (`UI/DESIGN_SYSTEM.md:455-457`).
10. At most one full-screen transition at a time; no nested stagger on top of a route change (§3).

---

## 14. Known deviations / honest status

- **Documentation-only deliverable.** No motion code was written by H5; compile status is `BLOCKED — no SDK/device` and no tests were run by this agent (`AUDIT/STAGE7_EXECUTION_LEDGER.md:15-16`).
- **H1/H3/H4 not on disk at authoring time.** Sections 4, 7, 10 and parts of 5/9 are specifications, not descriptions of shipped code. They must be reconciled against the final `ui/.../motion/**` sources before the stage gate.
- **A5 token surface assumed.** This document (following H2 at `AnimatedProgress.kt:54-62`) assumes `WormholeTheme.motion` exposes `reducedMotion`, `fastMs`, `mediumMs`, `slowMs`, `standard`, `decelerate`, `emphasized`. If A5 ships different names/shapes, update the adapter(s) only.
- **H2 local easing.** `ConnectionStatePulse` uses `FastOutSlowInEasing` directly (`AnimatedProgress.kt:8,192`) instead of a `WormholeTheme.motion` token. This is a minor deviation from "all easings from tokens" (contract `:11,30`) and should be reconciled by A5/H2 if an `emphasized`/`standard` equivalent is acceptable — the pulse period (`fast × 4`) is already token-derived.
- **No frame measurements.** The frame-performance spot check required by `.agents/skills/android-motion-design/SKILL.md:12` and the performance results doc owned by J5 (`AUDIT/STAGE7_EXECUTION_LEDGER.md:46`) have not been produced; this spec sets budgets only.
