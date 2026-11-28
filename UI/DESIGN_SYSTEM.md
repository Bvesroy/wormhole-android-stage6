# Wormhole Android — Design System & Visual Language

**Status: LIVE SPEC — reconciled against landed code.** This is the authoritative
visual-language specification for Stage 7. It began as a contract-derived prescription
(binding input `UI/STAGE7_CONTRACT.md §2`; ownership matrix
`AUDIT/STAGE7_EXECUTION_LEDGER.md §3`) while A1–A4 were still implementing, then was
**reconciled during authoring** against the files that actually landed:
`ui/.../theme/{Color,Type,Dims,Theme}.kt` (A1/A5) and `ui/.../components/*.kt` (A2–A4).
Every hex value, token name, typographic value, and component signature below cites the
landed source line. **Code is authoritative:** if a file changes later, update this doc to
match — do not silently diverge. Where the contract left a value open, the landed code is
the decision of record; open issues are called out honestly in §12.

**Owner:** A5 (`UI/DESIGN_SYSTEM.md` only). **Binding inputs:**
`UI/STAGE7_CONTRACT.md` (no agent may modify), `.agents/skills/android-compose-design-system/SKILL.md`,
`.agents/skills/android-motion-design/SKILL.md`, `.agents/skills/android-accessibility/SKILL.md`.

---

## 1. Design philosophy

The app is a **utility for moving files between people**, not a consumer feed. The visual
language must communicate trust, calm, and honesty about state — especially the honest
reality that the Stage 4/5 transit engines are absent and every transfer action currently
resolves to `BLOCKED_ENGINE_UNAVAILABLE` (`ANDROID/STAGE_7_HANDOFF.md`; contract §0 rule 3).

Four principles, in priority order:

1. **Restrained deep surfaces.** The dominant field is a quiet near-black / near-white
   neutral, never a saturated brand wash. Depth comes from *tonal steps* (surface →
   surfaceDeep → surfaceRaised), not dramatic drop shadows. Screens should read like a
   well-lit instrument panel: content first, chrome last.
2. **One accent.** A single restrained teal-cyan (`accent`) is the only hue used to
   signal *interaction and progress*. It appears on primary actions, active navigation
   indicators, focused fields, and in-progress indicators — nowhere decorative. Semantic
   colors (`danger`, `success`, `warning`) are narrow exceptions used only for truthful
   status (contract §4 progress rule).
3. **Subtle depth.** Elevation is tonal and low (`none 0dp → high 6dp`). A card is
   separated by a hairline or a one-step tonal lift, never a heavy shadow. Layering must
   remain legible in both light and dark without relying on shadow interpretation.
4. **Honest state over pretty state.** No fabricated bytes, speed, ETA, or completed
   checkmarks (contract §0 rule 3; §4 progress rule). Status color and copy must reflect
   `UiTransferStatus` / `UiFailure` exactly. "Engine unavailable" is a first-class,
   well-designed state — not an afterthought or a hidden error.

Accessibility is a floor, not a feature: WCAG 2.2 AA contrast (4.5:1 body, 3:1 large),
≥48dp touch targets, font scaling via `sp`, and no color-only state encoding. All motion
is gated on reduced-motion. (`.agents/skills/android-accessibility/SKILL.md`.)

---

## 2. Token architecture & consumption contract

Tokens live in `theme/`, reusable components in `components/` (the landed Teams A2–A4
chose `components/` rather than the contract's illustrative `designsystem/components/`
path — recorded as a deviation in §12):

```
ui/src/main/kotlin/com/wormhole/android/ui/
├── theme/
│   ├── Theme.kt            # WormholeTheme object + @Composable wrapper, CompositionLocals
│   ├── Color.kt            # wormholePalette(), ColorScheme + ExtendedColors, WormholeAccent
│   ├── Type.kt             # WormholeTypography (M3 Typography instance)
│   └── Dims.kt             # Spacing, Shapes, Elevation, Motion data classes + instances
└── components/
    ├── Buttons.kt, Inputs.kt, Cards.kt, Dialogs.kt, BottomSheets.kt
    ├── Progress.kt, StatusIndicators.kt, EmptyStates.kt, Chips.kt, Snackbars.kt, TopBars.kt
    └── a11y/               # Team I: AccessibilitySemantics, AccessibilityTokens, ...
```

(Team A ownership per ledger §3: A1 color/typography, A2 shapes/elevation + buttons/inputs,
A3 cards/dialogs/bottom sheets, A4 progress/status indicators, A5 theme wiring + this doc.)

**Consumption rule (contract §2, hard):** feature composables call `WormholeTheme.*`
tokens exclusively. `Color(...)`, raw `dp`, and raw `sp` literals are rejected in feature
packages (`home/`, `send/`, `receive/`, `transfers/`, `history/`, `settings/`, `navigation/`)
except inside `theme/` and `components/`. The audit test for this is `grep`-based token
compliance (skill evidence requirement). The only exception is semantic-neutral values
such as `0.dp`/`1.dp` hairlines in a design-system component — never in a feature.

`WormholeTheme` **extends** Material 3; it does not fork `MaterialTheme`. The landed API
(`theme/Theme.kt`) has two surfaces, both named `WormholeTheme`:

- **Object** (`Theme.kt:41-95`): static `@Composable @ReadOnlyComposable` accessors —
  `colorScheme` (→ `MaterialTheme.colorScheme`, `:43-44`), `extendedColors` (`:47-48`),
  `typography` (`:51-52`), `typographyScale` alias (`:55-56`), `spacing` (`:58-60`),
  `shapes` (`:62-64`), `elevation` (`:66-68`), `motion` (`:70-72`), `codeStyle`
  (monospace `bodyMedium`, `:78-81`), and `tweenSpec<T>()` (`:88-94`) which applies
  reduced-motion gating for you.
- **Composable** (`Theme.kt:108-143`): wraps `MaterialTheme` and provides five
  `staticCompositionLocalOf`s (`:35-39`).

```kotlin
@Composable
fun WormholeTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    accent: WormholeAccent = WormholeAccent.TEAL,  // Theme.kt:109-111
    reducedMotion: Boolean? = null,                // null → platform animator scale
    content: @Composable () -> Unit,
)
```

Callers map `UiThemeMode { LIGHT, DARK, SYSTEM }` (`UiModels.kt:117`) to `darkTheme` and
`UiAccent` (`UiModels.kt:118`) to `WormholeAccent` (`Color.kt:80`) **by name** at the theme
boundary — the theme module deliberately has no UI-model dependency (`Theme.kt:102-104`).
Use `WormholeTheme.extendedColors.<token>` for extended colors and
`WormholeTheme.colorScheme.<token>` for M3 colors. Prefer `WormholeTheme.tweenSpec<T>()`
or `motion.effectiveDuration(...)` (`Dims.kt:70`) over raw durations.

---

## 3. Color

**Code is authoritative.** This section now reflects the **landed** A1 implementation in
`UI/src/main/kotlin/com/wormhole/android/ui/theme/Color.kt` (read during authoring, lines
cited below), not a separate prescription. Ratios below were independently recomputed
with the WCAG 2.x relative-luminance formula; where A1's inline comments disagree with the
computed value, the computed value is printed and the discrepancy is flagged in §12.

### 3.1 Philosophy

The palette is near-neutral with a single cool accent. Light theme uses a slightly cool
off-white background (`#F7F9F9`) with near-white surfaces (`#FFFFFF`) and cool charcoal
text (`#11191B`) rather than pure black/white. Dark theme uses a near-black blue-charcoal
background (`#0B1113`), a surface step (`#11191C`), a deepest step (`#070B0D`) and a raised
step (`#1A2427`). There are no gradients and no glassmorphism (`Color.kt:11-12`). Every
foreground/background pairing is intended to clear WCAG AA (4.5:1).

### 3.2 Light theme tokens (source: `Color.kt:30-55`, `:61-73`, `:178-208`, `:215-235`)

| Token | Hex | Source | Role / measured contrast |
|---|---|---|---|
| `background` | `#F7F9F9` | `Color.kt:30` | Screen background; `onBackground #11191B` **16.86:1** |
| `onBackground` | `#11191B` | `Color.kt:31` | Primary text on background |
| `surface` | `#FFFFFF` | `Color.kt:32` | Cards, sheets, dialogs; `onSurface #11191B` **17.82:1** |
| `onSurface` | `#11191B` | `Color.kt:33` | Primary text/icons |
| `surfaceDeep` (ext) | `#E8EDED` | `Color.kt:34,216` | Recessed wells, disabled fields; `onSurface` **15.07:1** |
| `surfaceRaised` (ext) | `#FFFFFF` | `Color.kt:35,217` | Raised panels (same value as surface in light) |
| `surfaceVariant` | `#ECF0F0` | `Color.kt:38,218` | `onSurfaceMuted` on it **7.31:1** |
| `onSurfaceVariant` = `onSurfaceMuted` (ext) | `#415055` | `Color.kt:51,219` | Secondary text; **7.94:1** on background |
| `onSurfaceDisabled` (ext) | `#7D8B8F` | `Color.kt:54,220` | Disabled text — **3.33:1 on background** (see §12) |
| `outline` | `#68797D` | `Color.kt:36,201` | Meaningful borders; **4.30:1** on background |
| `outlineVariant` | `#B9C5C7` | `Color.kt:37,202` | Hairline dividers only — **1.67:1** (non-text) |
| `primary` / `accent` (TEAL) | `#00747A` | `Color.kt:117,139` | Accent fill; white on it **5.56:1**; as text on bg **5.26:1** |
| `onPrimary` / `onAccent` | `#FFFFFF` | `Color.kt:119,140` | Text on accent fill |
| `primaryContainer` / `accentContainer` | `#D3ECEC` | `Color.kt:120,141` | Accent wash / selected rows |
| `onPrimaryContainer` / `onAccentContainer` | `#00383C` | `Color.kt:121,142` | Text on accent wash |
| `accentMuted` (ext / M3 `secondary`) | `#5F9A9E` | `Color.kt:118,143,183` | Muted accent — **3.18:1** on white (non-text/graphic only; see §12) |
| `success` (ext) | `#1B6E3C` | `Color.kt:61,211` | Completed; as text **5.95:1**; white on it **6.28:1** |
| `onSuccess` (ext) | `#FFFFFF` | `Color.kt:227` | Text on success fill |
| `successContainer` (ext) | `#D6EFDD` | `Color.kt:68,228` | Success wash; `onError`-colored content **14.24:1** |
| `danger` (M3 `error`, ext) | `#A5252B` | `Color.kt:63,204,212` | Failed/destructive; as text **6.85:1**; white on it **7.24:1** |
| `onDanger` (M3 `onError`, ext) | `#FFFFFF` | `Color.kt:205,230` | Text on danger fill |
| `dangerContainer` (ext) | `#F8DADC` | `Color.kt:70,231` | Danger wash; content **13.25:1** |
| `warning` (ext) | `#8A5A00` | `Color.kt:65,213` | Caution/attention and `INTERRUPTED`/`RECOVERING` tone; as text **5.61:1**; white on it **5.93:1** |
| `onWarning` (ext) | `#FFFFFF` | `Color.kt:233` | Text on warning fill |
| `warningContainer` (ext) | `#F6E7C4` | `Color.kt:72,234` | Warning wash; content **14.16:1** |

**Outline note:** `outlineVariant` `#B9C5C7` is a deliberately subtle hairline (<3:1) and
must never carry meaning alone (WCAG 1.4.11). Use `outline` `#68797D` (4.30:1) when a
border itself conveys state, and always accompany fields with a visible label.

### 3.3 Dark theme tokens (source: `Color.kt:40-55`, `:62-73`, `:145-176`, `:215-235`)

| Token | Hex | Source | Role / measured contrast |
|---|---|---|---|
| `background` | `#0B1113` | `Color.kt:40` | `onBackground #EAF1F1` **16.62:1** |
| `onBackground` | `#EAF1F1` | `Color.kt:41` | Primary text on background |
| `surface` | `#11191C` | `Color.kt:42` | `onSurface #EAF1F1` **15.56:1** |
| `onSurface` | `#EAF1F1` | `Color.kt:43` | Primary text/icons |
| `surfaceDeep` (ext) | `#070B0D` | `Color.kt:44,216` | Deepest layer; `onSurface` **17.27:1** |
| `surfaceRaised` (ext) | `#1A2427` | `Color.kt:45,217` | Cards/sheets; `onSurface` **13.84:1** |
| `surfaceVariant` | `#1B2629` | `Color.kt:48,218` | Secondary surface |
| `onSurfaceVariant` = `onSurfaceMuted` (ext) | `#A9B9BC` | `Color.kt:52,219` | Secondary text; **9.38:1** on background |
| `onSurfaceDisabled` (ext) | `#75878B` | `Color.kt:55,220` | Disabled text — **5.07:1** on background |
| `outline` | `#8A9A9E` | `Color.kt:46,169` | Meaningful borders; **6.52:1** on background |
| `outlineVariant` | `#3A4A4E` | `Color.kt:47,170` | Hairline dividers only |
| `primary` / `accent` (TEAL) | `#4DD0D6` | `Color.kt:117,139` | Accent fill; `#081012` on it **10.35:1**; as text on surface **9.59:1** |
| `onPrimary` / `onAccent` | `#081012` | `Color.kt:119,140` | Text on accent fill |
| `primaryContainer` / `accentContainer` | `#12363A` | `Color.kt:120,141` | Accent wash |
| `onPrimaryContainer` / `onAccentContainer` | `#C7EFF1` | `Color.kt:121,142` | Text on accent wash |
| `accentMuted` (ext / M3 `secondary`) | `#2E7C82` | `Color.kt:118,143,151` | Muted accent — **3.92:1** on background (graphic only) |
| `success` (ext) | `#5FD08A` | `Color.kt:62,211` | Completed; as text **9.22:1** |
| `onSuccess` (ext) | `#0A2410` | `Color.kt:227` | Text on success; **8.55:1** |
| `successContainer` (ext) | `#12351F` | `Color.kt:69,228` | Success wash |
| `danger` (M3 `error`, ext) | `#FF8A8A` | `Color.kt:64,172,212` | Failed/destructive; as text **7.84:1** |
| `onDanger` (M3 `onError`, ext) | `#2A0608` | `Color.kt:173,230` | Text on danger; **8.20:1** |
| `dangerContainer` (ext) | `#3D1618` | `Color.kt:71,231` | Danger wash; `onErrorContainer #FFD5D7` **11.88:1** |
| `warning` (ext) | `#E8B75A` | `Color.kt:66,213` | Caution/attention and `INTERRUPTED`/`RECOVERING` tone; as text **9.62:1** |
| `onWarning` (ext) | `#241703` | `Color.kt:233` | Text on warning; **9.47:1** |
| `warningContainer` (ext) | `#3A2A08` | `Color.kt:73,234` | Warning wash |

`Color.kt` also maps `inverseSurface`, `inverseOnSurface`, `inversePrimary`, `surfaceTint`,
`scrim` and `errorContainer`/`onErrorContainer` for full M3 component compatibility
(`Color.kt:159-175`, `:191-208`).

**Accent-as-text rule:** use the accent *fill* color as text **only in dark theme** (where
`#4DD0D6` is 9.59:1). In light theme, `#00747A` on `#F7F9F9` is 5.26:1 — acceptable for
large text but prefer `onPrimaryContainer`/`onSurface` for small inline labels. The
`accentMuted` (`#5F9A9E` light / `#2E7C82` dark) is a **muted graphic/secondary-container**
token, not body text — it clears 4.5:1 only against its own container, not plain surfaces.

### 3.4 Extended-token→Material-3 mapping (`Color.kt:145-209`)

`wormholePalette(darkTheme, accent)` (`Color.kt:114`) builds a standard M3 `ColorScheme`
plus an `ExtendedColors` data class (`Color.kt:86-106`). Feature code reads the extended
tokens through `WormholeTheme.extendedColors` (not `WormholeTheme.colorScheme.<ext>` — see
§12 deviation note).

| M3 slot | Light | Dark |
|---|---|---|
| `primary` | accent ramp `light` | accent ramp `dark` |
| `onPrimary` | `#FFFFFF` | ramp `onDark` |
| `primaryContainer` | ramp `containerLight` | ramp `containerDark` |
| `onPrimaryContainer` | ramp `onContainerLight` | ramp `onContainerDark` |
| `secondary` / `onSecondary` | `accentMuted` / `#FFFFFF` | `accentMuted` / `#EAF1F1` |
| `background` / `onBackground` | `#F7F9F9` / `#11191B` | `#0B1113` / `#EAF1F1` |
| `surface` / `onSurface` | `#FFFFFF` / `#11191B` | `#11191C` / `#EAF1F1` |
| `surfaceVariant` / `onSurfaceVariant` | `#ECF0F0` / `#415055` | `#1B2629` / `#A9B9BC` |
| `error` / `onError` | `#A5252B` / `#FFFFFF` | `#FF8A8A` / `#240608` |
| `outline` / `outlineVariant` | `#68797D` / `#B9C5C7` | `#8A9A9E` / `#3A4A4E` |

`ExtendedColors` exposes: `surfaceDeep`, `surfaceRaised`, `surfaceVariant`, `onSurfaceMuted`,
`onSurfaceDisabled`, `accent`, `accentMuted`, `onAccent`, `accentContainer`,
`onAccentContainer`, `success`/`onSuccess`/`successContainer`, `danger`/`onDanger`/
`dangerContainer`, `warning`/`onWarning`/`warningContainer` (`Color.kt:86-106`).

### 3.5 Semantic status → token mapping (truthful states only)

Used by A4's status components and by Teams E/F/H. Per contract §4, never infer progress
from status alone.

| `UiTransferStatus` | Extended token | Required label (text, not color-only) |
|---|---|---|
| `PREPARING`, `WAITING` | `onSurfaceMuted` (neutral) | "Preparing" / "Waiting" |
| `CONNECTING` | accent (dark) / `onPrimaryContainer` (light) as text | "Connecting" |
| `TRANSFERRING` | `accent` on track, accent text label | "Transferring" + measured `%` |
| `COMPLETED` | `success` | "Completed" |
| `FAILED` | `danger` | "Failed" + `UiFailure` reason |
| `CANCELLED`, `INTERRUPTED` | `onSurfaceMuted` | "Cancelled" / "Interrupted" |
| `BLOCKED` | **landed:** `danger` tone (`extendedColors.danger`) + `CloudOff` icon + "Blocked — engine unavailable" (`StatusIndicators.kt:68-70`) | never success |

**Amendment (landed wins):** the initial prescription used `warning` for `BLOCKED`;
A4 implemented `StatusTone.DANGER` for `BLOCKED` and `DEGRADED`, and `WARNING` for
`INTERRUPTED` (`StatusIndicators.kt:65-70`, `:103`). `warning` is still used for the
`warningContainer`/`onWarning` family and `RECOVERING` tone (`:99-101`). The key invariant
holds either way: the state is explicit in text + icon, never styled as success, and never
shows a fabricated bar. `BLOCKED` is the expected current state (ledger §0) and must look
intentional.

### 3.6 Accent variants (`Color.kt:115-137`)

A1 defines its own `WormholeAccent { TEAL, INDIGO, AMBER }` (`Color.kt:80`) mirroring
`UiAccent` (`UiModels.kt:118`) without importing UI models. Teams must map `UiAccent →
WormholeAccent` by name at the theme boundary. Each ramp supplies 10 values
(`AccentRamp`, `Color.kt:240-251`): light fill, dark fill, muted light/dark, on-light/on-dark,
container light/dark, on-container light/dark.

| Variant | Light fill / on | Dark fill / on |
|---|---|---|
| `TEAL` (default) | `#00747A` / `#FFFFFF` (**5.56:1**) | `#4DD0D6` / `#081012` (**10.35:1**) |
| `INDIGO` | `#3F51B5` / `#FFFFFF` (**6.87:1**) | `#A6B4FF` / `#0A0E22` (**9.64:1**) |
| `AMBER` | `#8A5A00` / `#FFFFFF` (**5.93:1**) | `#E8B75A` / `#1A1204` (**10.03:1**) |

Surfaces, `onSurface`, and semantic `success`/`danger`/`warning` stay invariant across
accents (`Color.kt:211-235`). New accents must keep ≥4.5:1 on their on-color pair.

### 3.7 Light / dark / system

- `UiThemeMode.SYSTEM` → `darkTheme = isSystemInDarkTheme()`; follow the OS.
- `UiThemeMode.LIGHT` / `DARK` → force the corresponding palette passed to
  `wormholePalette(darkTheme, accent)`; persist through the real `SettingsRepository`.
- Switching theme must not reset navigation state; tokens are read at composition time.
- Previews: every design-system component must have `@Preview` in **both** themes
  (skill completion criterion).

---

## 4. Typography

Landed verbatim by A1 in `UI/src/main/kotlin/com/wormhole/android/ui/theme/Type.kt`
(`WormholeTypography`, `Type.kt:33-154`), exposed as `WormholeTheme.typography`. It **is** a
Material 3 `Typography` instance — stock M3 components keep their slots. Sizes and
tracking are in **absolute `sp`** (Compose `TextStyle.letterSpacing`), not em. All styles
share `FontFamily.Default` and an aligned `LineHeightStyle` (`Alignment.Center`,
`Trim.None`, `Type.kt:25-30`) so line boxes don't shift when text scales.

| Style | Size (sp) | Weight (`FontWeight`) | Tracking (sp) | Line height (sp) | Source line | Use |
|---|---|---|---|---|---|---|
| `displayLarge` | 57 | Normal (400) | −0.25 | 64 | `:34-41` | Onboarding hero only (Team B) |
| `displayMedium` | 45 | Normal (400) | 0 | 52 | `:42-49` | Very large empty-state text |
| `displaySmall` | 36 | Medium (500) | 0 | 44 | `:50-57` | Large numeric totals |
| `headlineLarge` | 32 | SemiBold (600) | 0 | 40 | `:58-65` | Screen titles without app bar |
| `headlineMedium` | 28 | SemiBold (600) | 0 | 36 | `:66-73` | Section headers |
| `headlineSmall` | 24 | SemiBold (600) | 0 | 32 | `:74-81` | Card/dialog titles |
| `titleLarge` | 22 | SemiBold (600) | 0 | 28 | `:82-89` | Top app bar title, primary row |
| `titleMedium` | 16 | SemiBold (600) | 0.15 | 24 | `:90-97` | Subheads, emphasized values |
| `titleSmall` | 14 | Medium (500) | 0.1 | 20 | `:98-105` | Chips, small headings |
| `bodyLarge` | 16 | Normal (400) | 0.15 | 24 | `:106-113` | Primary body, input text |
| `bodyMedium` | 14 | Normal (400) | 0.25 | 20 | `:114-121` | Secondary copy, list subtitles |
| `bodySmall` | 12 | Normal (400) | 0.4 | 16 | `:122-129` | Captions, helper text, timestamps |
| `labelLarge` | 14 | Medium (500) | 0.1 | 20 | `:130-137` | Button labels, prominent tabs |
| `labelMedium` | 12 | Medium (500) | 0.5 | 16 | `:138-145` | Small button labels, badges |
| `labelSmall` | 11 | Medium (500) | 0.5 | 16 | `:146-153` | Overlines; **never essential status** |

Strictures:
- **No literal `sp` in feature code** — even a 12sp timestamp uses
  `WormholeTheme.typography.bodySmall`.
- Never set `fontScale` to a fixed value; Android system font scaling must flow through
  (`Type.kt:15-16` explicitly requires this).
- `FontFeatureSettings` for tabular numerals is **not** implemented in landed `Type.kt`;
  it remains a recommendation for the A1 follow-up if progress rows visibly jitter. Do not
  claim it exists.
- Minimum body size is 12sp; `labelSmall` is metadata only.
- No external font assets are bundled (`Type.kt:16-17`), keeping the build offline-safe.

---

## 5. Spacing, shape, elevation

### 5.1 Spacing — `WormholeTheme.spacing`

Landed in `theme/Dims.kt` (`data class Spacing`, `Dims.kt:18-25`; exported instance
`WormholeSpacing`, `Dims.kt:88`) — fixed scale from contract §2:

| Token | Value | Typical use |
|---|---|---|
| `xs` | 4dp | Icon-to-label gap, badge padding |
| `sm` | 8dp | Tight internal gaps, chip inner padding |
| `md` | 16dp | Default gutter between cards/sections; screen horizontal padding |
| `lg` | 24dp | Section separation, between grouped controls |
| `xl` | 32dp | Major block separation, empty-state spacing |
| `xxl` | 48dp | Screen-level top/bottom breathing room, hero separation |

Rule: feature composables may combine tokens via arithmetic on the values
(`WormholeTheme.spacing.md + WormholeTheme.spacing.xs`) but may not introduce a new
literal `dp`. Extra-small hairlines (`1.dp`) are allowed only inside `components/`
for borders/dividers.

### 5.2 Shape — `WormholeTheme.shapes`

Landed in `theme/Dims.kt` (`data class Shapes`, `Dims.kt:28-33`; instance `WormholeShapes`,
`Dims.kt:89`). Contract §2 values:

| Token | Value (landed) | Applied to |
|---|---|---|
| `small` | `RoundedCornerShape(8.dp)` | Chips, small inputs, small cards |
| `medium` | `RoundedCornerShape(12.dp)` | Standard cards, text fields, dialogs |
| `large` | `RoundedCornerShape(20.dp)` | Bottom sheets, large cards, prominent surfaces |
| `pill` | `RoundedCornerShape(50)` (`Dims.kt:32`) | Buttons with compact height, status badges, toggles |

Note: landed `pill` uses the **dp** overload (`50.dp` radius), not `percent = 50`. For
compact 48dp-tall Controls this visually produces a pill; for taller surfaces it will not
be a true half-height capsule. Flag to A2 if a component needs a true percent pill — define
a named token rather than inlining a shape in feature code.

No sharp fully-square corners except full-bleed dividers/edges; no mixed per-corner radii
except where a sheet needs square top corners (then define a named `sheetTop` alias rather
than inlining in a feature).

### 5.3 Elevation — `WormholeTheme.elevation`

Landed in `theme/Dims.kt` (`data class Elevation`, `Dims.kt:40-45`; instance
`WormholeElevation`, `Dims.kt:90`). Values are deliberately tiny shadow radii from
contract §2 (`Dims.kt:35-38` documents the tonal-first intent):

| Token | Value | Meaning / surfaces |
|---|---|---|
| `none` | 0dp | Flat list rows, screen background, dividers |
| `low` | 1dp | Cards, list item containers resting on surface |
| `medium` | 3dp | Raised cards, clicked/pressed lift, snackbar |
| `high` | 6dp | Modal dialogs, bottom sheets, FAB |

Elevation must always be paired with a tonal step: e.g. a `medium` card uses
`extendedColors.surfaceRaised` (`#FFFFFF` light / `#1A2427` dark), not a shadow alone.
Avoid stacked shadows and avoid animating elevation for long periods (motion §8).

---

## 6. Component catalog (Teams A2–A4, landed)

Components live under `ui/.../components/` and consume only `WormholeTheme.*` tokens.
A shared internal bridge `WormholeComponentTokens` (`components/Buttons.kt:36-66`) derives
every component dimension from tokens — `minTouchTarget = spacing.xxl` (48dp, `:45-46`),
`iconSize`/`indicatorSize = spacing.lg` (`:48-52`), `gap = spacing.sm` (`:54-55`),
`buttonShape = shapes.pill` (`:57-62`), `chipShape = shapes.small`, and
`LoadingLabelAlpha = 0.7f` (`:64-65`) — so a token rename is a single-file fix. There are
**no raw color/dp/sp literals** in these component files. All interactive components carry
semantics labels and ≥48dp targets (accessibility skill).

### 6.1 Buttons (A2) — `components/Buttons.kt`

`WormholeButtonState { Enabled, Disabled, Loading }` (`:69-76`) is shared by every variant.
Shared state behavior: `Loading` suppresses click, keeps the label slot, shows a spinner
and dims the label to `LoadingLabelAlpha` over `motion.fast` / `motion.standard`
(`:93-101`); disabled semantics are explicit (`:109`, `:117`).

| Composable | M3 primitive | Colors (`:103-121` pattern) | Use |
|---|---|---|---|
| `PrimaryButton` (`:83`) | `Button` | `colorScheme.primary` fill / `onPrimary`; disabled `surfaceVariant` + `extendedColors.onSurfaceDisabled` | Single primary CTA per screen |
| `SecondaryButton` (`:129`) | `OutlinedButton` | Outline/neutral | Co-equal alternative (Cancel) |
| `TertiaryButton` (`:179`) | `TextButton` | Text-only | Low-emphasis action |
| `DangerButton` (`:225`) | `Button` | `extendedColors.danger` family | Destructive only |
| `IconButton` (`:272`) | `IconButton` | Icon with ≥48dp target | Compact affordances (copy, clear) |

All accept `text`, `onClick`, `modifier`, `state`, `enabled`, `leadingIcon`,
`contentDescription` (`:83-91`). Sentence-case labels; no raw typography literal — labels
come from M3 `Button` defaults backed by our tuned `Typography`.

### 6.2 Inputs (A2) — `components/Inputs.kt`

- `WormholeTextField` (`:41`) — filled field from `surfaceDeep`/`onSurface`, focused
  accent indicator, error text in `danger` + icon; never color-only. Code entry uses
  `WormholeTheme.codeStyle` (`Theme.kt:78-81`) for monospace values.
- `SearchField` (`:166`) — leading search icon, ≥48dp clear affordance, `pill` shape.
- `SegmentedControl<T>` / `SegmentedOption<T>` (`:195-207`) — filter tabs backed by tokens.

Secrets are never logged; the `wormhole://receive?code=...` deep link is validated without
logging the secret (contract §3).

### 6.3 Cards (A3) — `components/Cards.kt`

`InformationCard` (`:56`) with `InformationCardVariant { Standard, Emphasized, Outlined }`
(`:37`). Fill from `extendedColors.surfaceRaised` / accent container per variant, `shapes.medium`,
`elevation.low`, `spacing.md` padding. Selection uses an accent wash, never shadow-only.
Transfer-row cards must honor `UiTransfer.canShowProgress` (`UiModels.kt:75-77`) and
`canShowEta` (`:83-89`) — see §6.6.

### 6.4 Dialogs (A3) — `components/Dialogs.kt`

- `ConfirmationDialog` (`:76`) — `surfaceRaised`, `shapes.large`, `elevation.high`;
  title `headlineSmall`, body `bodyMedium`, one primary accent action plus Cancel;
  destructive variant uses `extendedColors.danger`. `DestructiveAction` enum at `:35`.
- `ErrorDialog` (`:193`) — error copy + `UiFailure` reason, no fabricated recovery.
  Dismissible via back; focus contained; confirm-before-send respects
  `UiSettings.confirmBeforeSend` (`UiModels.kt:113`).

### 6.5 Bottom sheets (A3) — `components/BottomSheets.kt`

- `SelectionBottomSheet` (`:50`) with `SelectionOption` (`:33`) — destination/filter choice.
- `FileListBottomSheet` (`:158`) — send-flow file list.
  `surfaceRaised` fill, `shapes.large`, `elevation.high`, `outline` drag handle,
  width bounded by `WindowSizeClass` (Team I). Dismissible by swipe/back; state survives
  configuration change. QR sheet degrades to manual entry with an honest engine-unavailable
  state when no real code exists (contract §0 rule 7).

### 6.6 Progress (A4) — `components/Progress.kt`

- `TransferProgressIndicator` (`:48`) — emits **nothing** when `!transfer.canShowProgress`
  (`:52`); uses M3 `LinearProgressIndicator` with `progress = { fraction }` from
  `transfer.progressFraction` (`:54-59`), merged semantics with `ProgressBarInfo` and
  `stateDescription = "$percent%"` (`:62-70`). **No indeterminate variant by design**:
  the engine is `BLOCKED_ENGINE_UNAVAILABLE` and an animated bar would imply work that
  isn't happening (`:41-43`).
- `TransferProgressDetails` (`:83`) — bytes only when `canShowProgress`; speed only when
  positive/finite (`isMeaningfulSpeed`); ETA only when `canShowEta` via pure formatter
  `formatDuration` (`:88-91`, `:96-121`). Text `bodySmall` + `colorScheme.onSurfaceVariant`.
- `TransferProgress` (`:134`) — bar + details; emits nothing for BLOCKED/WAITING/FAILED.

This is the strongest implementation of contract §4's "no fake progress" rule in the codebase.

### 6.7 Status (A4) — `components/StatusIndicators.kt`

Every status has a **distinct icon + distinct text label** and a merged semantics node
(`:25-33`); color is never the sole differentiator (WCAG 1.4.1). Internal
`StatusTone { NEUTRAL, PROGRESS, SUCCESS, DANGER, WARNING }` (`:37`) resolves strictly
through extended tokens (`:111+`).

| `UiTransferStatus` | Label | Icon | Tone (landed) | Source |
|---|---|---|---|---|
| `PREPARING` | "Preparing" | `Schedule` | NEUTRAL | `:44-46` |
| `WAITING` | "Waiting for peer" | `HourglassEmpty` | NEUTRAL | `:47-49` |
| `CONNECTING` | "Connecting" | `Link` | PROGRESS | `:50-52` |
| `TRANSFERRING` | "Transferring" | `Sync` | PROGRESS | `:53-55` |
| `COMPLETED` | "Completed" | `CheckCircle` | SUCCESS | `:56-58` |
| `FAILED` | "Failed" | `Error` | DANGER | `:59-61` |
| `CANCELLED` | "Cancelled" | `Cancel` | NEUTRAL | `:62-64` |
| `INTERRUPTED` | "Interrupted" | `PauseCircle` | WARNING | `:65-67` |
| `BLOCKED` | "Blocked — engine unavailable" | `CloudOff` | **DANGER** | `:68-70` |

`UiAppState` has a parallel table (`:73-104`): `DEGRADED` → "Degraded — engine unavailable"
/ `CloudOff` / DANGER. Public composables: `TransferStatusPill` (`:131`),
`AppStatusPill` (`:141`), `TransferStatusBadge` (`:151`), `AppStatusBadge` (`:161`),
`FailureGuidance` (`:174`). Note the landed tone choice for `BLOCKED` is **DANGER**, not
the `warning` tone suggested in §3.5 — the landed file wins; §3.5 is amended to match
(this is a deliberate red "unavailable" signal, still paired with explicit text).

### 6.8 Empty states (A3/A5) — `components/EmptyStates.kt`

`EmptyState` (`:46`) — centered token-derived line-art slot, `titleLarge` title,
`bodyMedium` support, optional `PrimaryButton` (`Buttons.kt:83`). `EngineUnavailableEmptyState` (`:106`)
is the dedicated first-class state for the current engine-absent reality. Cases: no
transfers, no history matches, no selected files, permission denied. Copy is honest and
actionable; every screen has loading / empty / error / content states (contract §3).

---

## 7. Iconography

- Use **Material Icons (`androidx.compose.material:material-icons-extended`)** only; no
  custom icon font or third-party image icons unless approved and recorded here. Landed
  status icons are `Icons.Filled.*` (`StatusIndicators.kt:4-12`: `Schedule`, `HourglassEmpty`,
  `Link`, `Sync`, `CheckCircle`, `Error`, `Cancel`, `PauseCircle`, `CloudOff`) tinted from
  token-resolved `StatusTone` colors, never hardcoded.
- Icon sizes come from tokens: `WormholeComponentTokens.iconSize = spacing.lg` (24dp,
  `Buttons.kt:48-49`) and `indicatorSize = spacing.lg` (`:50-51`); no raw `dp` in features.
  A dedicated `WormholeIconSize` token object is **not** landed — the shared bridge above
  is the current source of truth.
- Every meaningful icon has `contentDescription`; decorative icons use `null` and
  `Modifier.clearAndSetSemantics {}`.
- Semantic pairing is mandatory: a failure icon + "Failed" text; a blocked icon + "Unavailable"
  text. Never rely on a red glyph alone.
- Direction icons: `arrow_upward` = SEND, `arrow_downward` = RECEIVE; consistent across
  dashboard, history, and detail screens.
- QR uses the standard `qr_code` / `qr_code_scanner` glyphs; camera permission requested only
  on explicit user scan action (contract §0 rule 6).

---

## 8. Motion

Landed in `theme/Dims.kt` (`data class Motion`, `Dims.kt:60-80`) — durations are `Int`
milliseconds so they feed both `tween(durationMillis = ...)` and `Int` APIs
(`Dims.kt:47-50`). Team H consumes; `.agents/skills/android-motion-design/SKILL.md` binds.

| Token | Landed value | Source | Use |
|---|---|---|---|
| `motion.fast` | `150` ms | `Dims.kt:61` | Press feedback, ripple, small state swaps |
| `motion.medium` | `250` ms | `Dims.kt:62` | Field focus, chip selection, list reveal, sheet enter |
| `motion.slow` | `400` ms | `Dims.kt:63` | Screen fade+slide, dialog/sheet settle |
| `motion.standard` | `CubicBezierEasing(0.2, 0, 0, 1)` | `Dims.kt:64,83` | Everyday transitions (M3 emphasis) |
| `motion.decelerate` | `CubicBezierEasing(0, 0, 0, 1)` | `Dims.kt:65,84` | Elements arriving on screen |
| `motion.emphasized` | `CubicBezierEasing(0.2, 0, 0, 1)` | `Dims.kt:66,85` | Prominent transitions only |
| `motion.reducedMotion` | `Boolean` (default `false`) | `Dims.kt:67` | Supplied by `WormholeTheme` from reduce-motion setting |

Note: landed `standard` and `emphasized` easing curves are **identical** (`Dims.kt:83`
vs `:85`); `emphasized` is not yet visually distinct from `standard`. Record this with
Team H/A2 if a spec requires a stronger emphasis curve — do not assume a difference that
isn't in the code.

Reduction API (`Dims.kt:69-79`): `effectiveDuration(ms)` returns `0` when reduced motion is
on; convenience getters `effectiveFast`, `effectiveMedium`, `effectiveSlow`. Consumers
**must** use these (or `Motion.spec`) rather than the raw durations.

Rules:
- All motion is gated on **reduced motion**: when `motion.reducedMotion` is true,
  `effectiveDuration(*)` is `0` (instant) and slide offsets are removed. No animation is
  mandatory to understand state.
- Screen transitions: fade + small slide, `motion.slow`, `easing.standard`; back stack correct
  and state restored across configuration change (contract §3).
- Progress animation is truthful: it interpolates only between measured values; it never
  advances on a timer. Indeterminate motion appears only for genuine waiting states.
- No infinite/looping decorative animations, no main-thread blocking, no heavy animation
  dependencies. Micro-interactions (copy confirmation, haptic) use `UiEffect.Copied` /
  `UiEffect.Haptic` from `UiModels.kt:121-125` rather than local animation state.

---

## 9. Light / dark / accent usage checklist

For every component landed by A1–A4, verify:

1. `@Preview` exists in **both** light and dark.
2. Contrast ratios from §3.2/§3.3 hold for the actual rendered pairing (text on its container).
3. Depth uses tonal step + allowed elevation, never shadow-only.
4. Accent appears at most once as a fill per view; semantics stay invariant across accent variants.
5. `BLOCKED`/`ENGINE_UNAVAILABLE` renders with `danger` tone (`StatusIndicators.kt:68-70`)
   plus explicit icon + text in both themes; no fabricated bar (`:41-43`, `:52`).
6. Touch targets ≥48dp; text scales with system font size without clipping at 200%.
7. No raw `Color(...)`/`dp`/`sp` in feature code; grep audit passes.
8. Reduced-motion preview behaves instantaneously.

---

## 10. Anti-patterns (reject in review)

| Anti-pattern | Why | Correct approach |
|---|---|---|
| Hardcoded `Color(0xFF...)` in a feature composable | Breaks theme switching & token audit | `WormholeTheme.colorScheme.<token>` |
| Raw `16.dp` / `14.sp` in feature code | Unscalable, drifts from scale | `WormholeTheme.spacing.*` / `typography.*` |
| Pure black `#000000` / pure white `#FFFFFF` surfaces | Harsh, breaks tonal hierarchy | landed `#F7F9F9` / `#0B1113` family (`Color.kt:30,40`) |
| Heavy shadow (≥12dp elevation) or layered shadows | Violates "subtle depth" | tonal step + `elevation.low/medium/high` |
| Multiple saturated brand colors competing with teal | Violates "one accent" | single `accent`; semantics only for status |
| Accent used as decoration (e.g. teal dividers) | Dilutes interaction signal | `outline` for dividers |
| Fabricated progress/ETA/success while engine absent | Contract §0 rule 3; dishonest | `BLOCKED` + danger tone + explicit copy; no bar |
| Progress bar shown when `bytesTotal <= 0` | Contract §4 progress rule | render nothing; `UiTransfer.canShowProgress` |
| Color-only status (red dot = failed) | WCAG 1.4.1 | icon + text label + color |
| Lowercase `labelSmall` for essential status | Below legibility floor | `bodyMedium`/`labelLarge` |
| Fixed `fontScale`, `sp` avoided, or `dp` text | Blocks accessibility font scaling | `sp` + system scaling |
| Infinite shimmer/spinner on idle or blocked screens | Motion skill; misleading | static honest empty state |
| Camera/permission requested at startup (QR) | Contract §0 rule 6 | request only on explicit scan action |
| Fabricated QR code when no real Wormhole code exists | Contract §0 rule 7 | honest engine-unavailable + manual entry |
| Forking `MaterialTheme` instead of extending it | Skill: extend, do not fork | `WormholeTheme` wraps/tunes M3 |
| Scattered component variants in feature packages | Re-review burden | add a named variant in `components/` |

---

## 11. Traceability to contract & code

| Spec section | Binding source |
|---|---|
| Philosophy, honesty rules | `UI/STAGE7_CONTRACT.md:5-13` (§0), `AUDIT/STAGE7_EXECUTION_LEDGER.md:19` |
| Token names, exposed via `WormholeTheme` | `UI/STAGE7_CONTRACT.md:21-30` (§2); landed `ui/.../theme/Theme.kt:41-95` |
| Landed colors + ratios | `ui/.../theme/Color.kt:30-73,86-251` |
| Landed typography | `ui/.../theme/Type.kt:25-154` |
| Spacing/shape/elevation/motion values | `UI/STAGE7_CONTRACT.md:25-28`; landed `ui/.../theme/Dims.kt:17-90` |
| Status mapping, progress rule | `UI/STAGE7_CONTRACT.md:76-78` (§4); `ui/.../model/UiModels.kt:75-95`; `ui/.../components/Progress.kt:40-134`; `ui/.../components/StatusIndicators.kt:35-104` |
| Theme/accent enums | `ui/.../model/UiModels.kt:107-118`; `ui/.../theme/Color.kt:80` |
| Effects (haptic/copy) | `ui/.../model/UiModels.kt:120-125` |
| Component set, extend-not-fork, previews, token audit | `.agents/skills/android-compose-design-system/SKILL.md:8-12`; landed `ui/.../components/*.kt` |
| Motion gating, no infinite animations | `.agents/skills/android-motion-design/SKILL.md:8-12`; landed `ui/.../theme/Dims.kt:60-80`, `ui/.../theme/Theme.kt:88-94` |
| Contrast 4.5:1 / 3:1, 48dp, scalable type, no color-only | `.agents/skills/android-accessibility/SKILL.md:8-12` |
| Team A ownership | `AUDIT/STAGE7_EXECUTION_LEDGER.md:37` (row A) |

---

## 12. Implementation status & deviations (honest)

- **Authored by:** A5, exclusive path `UI/DESIGN_SYSTEM.md` only. **No code files touched.**
- **Implementation status:** A1–A5 code **landed concurrently during authoring**. Verified on
  disk at final reconciliation: `ui/.../theme/{Color,Type,Dims,Theme}.kt` and
  `ui/.../components/{Buttons,Inputs,Cards,Dialogs,BottomSheets,Progress,StatusIndicators,EmptyStates,Chips,Snackbars,TopBars}.kt`
  plus `components/a11y/**`. This document was rewritten from "prescription" to
  "description of landed code," with line citations throughout. Some feature packages
  (`home/`, `send/`, `receive/`, `history/`, etc.) were also landing from other teams; I did
  not audit or modify them.
- **Compile status:** N/A — documentation-only deliverable. **No build was run by A5; no
  claim of UI compile PASS.** Environment has no SDK/device (ledger §0), so verification of
  the landed code belongs to the integration lead / Team J.
- **Tests:** none added (doc-only). Contrast ratios in §3.2/§3.3 were independently
  recomputed with the WCAG relative-luminance formula (Python) against the landed hexes;
  the token-compliance grep audit is deferred to Team J / the completion gate.
- **Known deviations from contract / open issues (honest):**
  1. **Path:** components landed under `ui/.../components/`, not the contract's illustrative
     `ui/.../designsystem/components/`. Token ownership rule (contract §2) is unaffected.
  2. **`onSurfaceDisabled` contrast:** landed comments claim 4.6:1 light / 4.7:1 dark
     (`Color.kt:53-55`), but recomputation gives **3.33:1** (`#7D8B8F` on `#F7F9F9`) and
     **5.07:1** (`#75878B` on `#0B1113`). Light-theme disabled text is below WCAG AA 4.5:1.
     Disabled controls are exempt from contrast minimums under WCAG 1.4.3, but if the token
     is used for *meaningful* text it must be darkened. Flag to A1.
  3. **`accentMuted` contrast:** `#5F9A9E` on white is **3.18:1** (light) and `#2E7C82` on
     `#0B1113` is **3.92:1** (dark) — below 4.5:1. It is safe only as a graphic/container
     token, never as small body text. Landed buttons use it as M3 `secondary`, which is fine.
  4. **`BLOCKED` tone:** landed `StatusIndicators.kt:68-70` uses `DANGER`, not the `warning`
     tone §3.5 originally prescribed. §3.5 and §9 were amended to match the code.
  5. **Easing:** `motion.standard` and `motion.emphasized` are the identical curve in landed
     `Dims.kt:83,85`; `emphasized` is not yet distinctive.
  6. **Shape `pill`:** landed as `RoundedCornerShape(50)` dp (`Dims.kt:32`), a true pill only
     for ≤100dp-tall controls; acceptable for 48dp buttons/badges.
  7. **No `accentText` token:** original prescription referenced one; landed code does not
     define it. Use `colorScheme.onPrimaryContainer` (light) or `extendedColors.accent`
     (dark) for accent-colored text, plus `WormholeTheme.codeStyle` for monospace values.
  8. **Reduced motion:** landed `Theme.kt:118-127` reads the system animator-duration-scale
     via `Settings.Global` (a read-only settings lookup, no `ContentResolver` stream), with
     a `reducedMotion` override for tests/previews. This is stricter than the initial
     prescription and satisfies the motion skill.
