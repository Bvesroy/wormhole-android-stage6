# Stage 7 — Visual Regression Results

Owner: J5 (Team J). Workspace: `/Users/bves/Developer/Projects/wormhole-android-stage6/`.
Date: 2026-11-27. Status: **BLOCKED — no device; no pixel goldens generated**.

> **Honesty statement.** No screenshot was captured, no pixel golden was generated,
> and no visual comparison test was executed. The harness authored by J4 exists on
> disk but is instrumented (`@androidTest`) and requires a device; `adb devices`
> returned an empty list, and `./gradlew :ui:test` failed at build configuration
> (see `UI/UI_TEST_RESULTS.md` §1 for exact output). Every per-screen review below
> is a **static source-level observation**, explicitly not a rendered visual PASS.
> There are **zero PASS claims** in this document.

Grounding: `UI/STAGE7_CONTRACT.md` §2/§3/§4,
`.agents/skills/android-visual-regression/SKILL.md`,
`J4 harness: UI/src/androidTest/kotlin/com/wormhole/android/ui/VisualRegressionTests.kt:1-325`,
`UI/DESIGN_SYSTEM.md`.

---

## 1. Harness state (what exists, what does not)

| Item | Status | Evidence |
|---|---|---|
| J4 instrumented harness file | Present | `UI/src/androidTest/.../VisualRegressionTests.kt:1-325` — 4 `@Test` methods |
| Screen matrix in harness | Specified, not executed | `capturesAllScreensInLightAndDarkAtCompactAndExpandedWidths` at `:187-199` — 6 screens × 2 themes × 2 widths = 24 combinations, nominal |
| Theme variants | LIGHT / DARK declared | `ThemeVariant` at `:79`; but renderer uses `MaterialTheme { }` directly at `:242`, not `WormholeTheme(darkTheme=...)` — see deviation D1 |
| Width variants | COMPACT / EXPANDED declared | `WidthVariant` at `:82-85`, mapped to `WindowWidthClass` at `:251-254` |
| Golden comparison mode | Semantic text signature only (fallback) | `captureLayoutSignature`/`assertExpectedLayout` at `:268-291`; uses `EXPECTED_TEXT` map `:156-175` |
| Pixel screenshot capture | **Not implemented** | `captureScreenshotBytes` throws `UnsupportedOperationException` at `:319-324`; no Paparazzi/Roborazzi on classpath (J4 comment `:47-50`) |
| Golden artifacts on disk | **None** | `find . -type f | grep -iE '(golden|screenshot|\.png$)'` returned nothing |
| Rendered screens using real feature composables | **No** | Specimens are hand-written `Column`/`Text` fakes at `:108-153`; J4 comment `:104-107` says real screens can be swapped in later |
| Harness execution | **BLOCKED — no device** | `adb devices` empty (UI_TEST_RESULTS.md §1.1); instrumented tests cannot run |

**Critical consequence:** even if the harness ran, it would *not* validate the real
feature screens' appearance — it validates deterministic fake text specimens
inside the real `WormholeApp` chrome. The 24 combinations are **nominal, not
observed**.

---

## 2. Per-screen light/dark/size review (static source-level only)

Each row records what can be read from source and marks all rendered states
`BLOCKED — no device`. No row is a visual PASS.

| Screen / route | Light (rendered) | Dark (rendered) | Compact / Expanded (rendered) | Golden status | Static notes / deviations |
|---|---|---|---|---|---|
| Home (`home`) | BLOCKED — no device | BLOCKED — no device | BLOCKED — no device | NO GOLDEN | Specimen text at `VisualRegressionTests.kt:109-115`; home screen source exists in `ui/.../home/` but not wired into harness. |
| Send (`send`) | BLOCKED — no device | BLOCKED — no device | BLOCKED — no device | NO GOLDEN | Specimen at `:116-123`; real files `FileSelectionScreen.kt`, `ConnectionScreen.kt`, `WormholeCodeDisplay.kt`, `SendViewModel.kt` on disk but not rendered by harness. |
| Receive (`receive`) | BLOCKED — no device | BLOCKED — no device | BLOCKED — no device | NO GOLDEN | Specimen at `:124-129`; real `CodeEntryScreen.kt:1-440` on disk, not rendered. QR scan camera runtime = BLOCKED. |
| Transfers / detail (`transfers`, `transfers/{id}`) | BLOCKED — no device | BLOCKED — no device | BLOCKED — no device | NO GOLDEN | Specimen at `:131-137` uses honest BLOCKED transfer (`FakeData.transfer` at `:88-101`); `noFabricatedProgress...` test at `:222-231` checks no `%`/`ETA`/`bytes/s` text — **not executed**. |
| History (`history`) | BLOCKED — no device | BLOCKED — no device | BLOCKED — no device | NO GOLDEN | Specimen at `:138-144`; real `HistoryDetailScreen.kt` on disk, not rendered. |
| Settings (`settings`, `settings/{section}`) | BLOCKED — no device | BLOCKED — no device | BLOCKED — no device | NO GOLDEN | Specimen at `:145-152`; settings package on disk, not rendered. Sub-sections not enumerated in harness. |
| All screens — status banner | BLOCKED — no device | BLOCKED — no device | BLOCKED — no device | NO GOLDEN | `statusBannerHonestlyReportsUnavailableEngineInBothThemes` at `:201-207` asserts honest unavailable-engine text in both themes; not executed. |
| All screens — responsive chrome | BLOCKED — no device | BLOCKED — no device | BLOCKED — no device | NO GOLDEN | `responsiveChromeExposesAllSixDestinationsAtBothWidths` at `:209-220`; not executed. |

---

## 3. Golden status

| Golden type | Expected location | Status |
|---|---|---|
| Pixel PNG per screen/theme/width (`<route>/light/compact` … ) | `ui/src/test/.../goldens/*.png` (J4 proposal at `:307-308`) | **NOT GENERATED** — no capture library, no device, no PNG files |
| Semantic text signature (`EXPECTED_TEXT` map) | `VisualRegressionTests.kt:156-175` | **PRESENT BUT UNVERIFIED** — checked-in expected strings, never compared at runtime |
| Design-system baseline for visual review | `UI/DESIGN_SYSTEM.md` | **PRESENT** — static reference only; no screenshot compared against it |

---

## 4. Deviations from the binding contract (honest, not resolved here)

| ID | Deviation | Evidence | Impact |
|---|---|---|---|
| D1 | Harness renders `MaterialTheme { }` instead of `WormholeTheme(darkTheme = theme.dark)`, so "dark" variants currently do not exercise the project's custom color/typography tokens. | `VisualRegressionTests.kt:237-258` (J4 comment at `:239-241` acknowledges this). | Light/dark review cannot confirm contract §2 tokens. |
| D2 | Specimens are fake `Text` columns, not the real feature composables. | `VisualRegressionTests.kt:103-153`. | Screens listed in §2 are nominal; real UI unverified visually. |
| D3 | Pixel golden capture is intentionally unimplemented. | `VisualRegressionTests.kt:296-324`; no Paparazzi/Roborazzi in `UI/build.gradle.kts`. | No pixel diff, no PNG artifacts. |
| D4 | Semantic golden comparison is weak: `assertExpectedLayout` asserts `true` for text membership via `assertTrue("...", true, text in signature)` at `:276-287`, with a commented-out `assertEquals(goldenFor(key), signature)` at `:288-290`. | Same lines. | Even if executed, structural regressions outside expected-text presence would not be detected. |
| D5 | Harness uses hardcoded `16.dp` padding in specimens. | `VisualRegressionTests.kt:110,117,125,132,139,146`. | Test-only code; contract §2 no-hardcoded-values rule applies to feature composables, but this prevents token-level visual review of specimens. |
| D6 | Theme/size matrix declared but never executed; build configuration failure also blocks JVM tests. | `UI_TEST_RESULTS.md` §1.2. | Zero observed visual results. |

---

## 5. What would make this PASS

1. Integration lead: fix Gradle/plugin resolution so `:ui` builds (`UI_TEST_RESULTS.md` §3).
2. Provide a device/AVD and confirm with `adb devices` (a line whose second field is `device`).
3. J1/J4: swap specimens for real feature screens, replace `MaterialTheme` with
   `WormholeTheme(darkTheme = ...)` (D1/D2), and add a screenshot library
   (Paparazzi or Roborazzi — J4 recommendation at `:298-303`, lead approval required).
4. Generate and commit golden PNGs for all 24 combinations, then execute:
   ```sh
   export ANDROID_HOME="$HOME/.rentledger-toolchain/android-sdk"
   ./gradlew :ui:connectedAndroidTest --console=plain
   # or, after Paparazzi: ./gradlew :ui:verifyPaparazziDebug
   ```
5. Replace each §2 `BLOCKED — no device` cell with the observed result and attach
   artifact paths. Until then, no visual PASS may be claimed.
