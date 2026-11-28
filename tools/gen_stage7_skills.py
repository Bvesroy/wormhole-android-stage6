#!/usr/bin/env python3
"""Generate the 10 required Stage 7 reusable agent skills."""
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
SKILLS = ROOT / ".agents" / "skills"

SPECS = {
    "android-compose-design-system": ("Compose design system & visual language", """
Purpose: Author and audit the centralized Material 3-based design system with a distinctive custom identity.
Procedures: (1) Define color tokens, typography scale, spacing, shape, elevation, iconography in ui/.../designsystem and theme. (2) Expose via WormholeTheme; extend, do not fork MaterialTheme. (3) Build reusable Button/Input/Card/Dialog/BottomSheet/Progress/Status components. (4) Support light/dark/system and accent variants. (5) Reject hardcoded styling values in feature packages.
Evidence: token files, component previews, design-system doc, contrast notes.
Testing: Preview rendered light+dark; token-only audit via grep for raw Color(/dp literals in feature code.
Completion: all features consume tokens; zero scattered hardcoded values; themes verified.
"""),
    "android-navigation-architecture": ("Navigation Compose architecture", """
Purpose: Design and implement the validated navigation graph with correct back behavior and state restoration.
Procedures: (1) Fixed route graph from STAGE7_CONTRACT.md §3. (2) Argument validation; no crash on unknown args. (3) NavigationBar/Rail/Drawer by WindowSizeClass. (4) Smooth transitions respecting reduced motion. (5) Deep link wormhole://receive?code=... validated; no secret logged.
Evidence: NavHost file, route constants, argument validators, transition spec, deep-link tests.
Testing: navigation Compose tests for back stack, argument validation, deep link.
Completion: all routes reachable; back works; state restored across config change.
"""),
    "android-transfer-ui": ("Real-engine transfer UI", """
Purpose: Build send/receive/dashboard/history UI bound to the real TransferCoordinator.
Procedures: (1) Observe coordinator.transfers + events with collectAsStateWithLifecycle. (2) Map via UiMappers only. (3) Show progress/ETA only when truthful (UiTransfer.canShowProgress/canShowEta). (4) Render BLOCKED_ENGINE_UNAVAILABLE honestly. (5) No mock data in production; fake coordinator only in previews/tests.
Evidence: ViewModels, screens, mapping citations, tests.
Testing: ViewModel state tests with fake coordinator; progress truth tests.
Completion: every action calls a real coordinator method; no fake progress or success.
"""),
    "android-motion-design": ("Meaningful Compose motion", """
Purpose: Implement motion that improves understanding, gated on reduced motion.
Procedures: (1) Screen transitions via WormholeTheme.motion durations/easing. (2) Animated progress and state transitions. (3) Micro-interactions with haptic/snackbar feedback. (4) No infinite animations, no main-thread blocking, no heavy deps. (5) Respect reduced-motion preference.
Evidence: motion tokens, transition specs, reduced-motion gate citations.
Testing: frame-performance spot check; reduced-motion test.
Completion: motion is subtle, performant, and optional.
"""),
    "android-interaction-engineering": ("Polished micro-interactions", """
Purpose: Ensure every visible action has visible response, correct state update, error handling, a11y semantics.
Procedures: (1) Copy confirmation, file-selection feedback, swipe/drag where supported, long-press menus, confirmation dialogs. (2) Inline validation. (3) Haptics where useful. (4) Destructive actions require confirmation; history delete != file delete. (5) Every control wired to a real operation.
Evidence: interaction inventory with citations.
Testing: Compose UI tests for each interaction; no nonfunctional buttons audit.
Completion: zero dead controls; all interactions have feedback.
"""),
    "android-accessibility": ("WCAG 2.2 AA for Compose", """
Purpose: Make the app screen-reader accessible, contrast-compliant, keyboard navigable.
Procedures: (1) contentDescription/semantic roles; (2) 4.5:1 text contrast, 3:1 large; (3) touch targets >=48dp; (4) progress announcements; (5) no color-only state; (6) scalable typography.
Evidence: ACCESSIBILITY_AUDIT.md with per-screen findings.
Testing: Compose semantics tests; contrast computation; TalkBack manual notes (BLOCKED if no device).
Completion: no critical a11y defects; honest device blockers recorded.
"""),
    "android-responsive-design": ("Adaptive layouts across sizes", """
Purpose: Support compact phones, large phones, foldables, tablets, landscape, font scales.
Procedures: (1) WindowSizeClass navigation and content slots; (2) lazy lists for large collections; (3) no clipping/overflow/tiny targets; (4) dialogs/bottom sheets usable on all sizes; (5) config-change state survival.
Evidence: RESPONSIVE_LAYOUT_AUDIT.md; layout switches in code.
Testing: Compose tests at multiple widths; configuration-change tests.
Completion: all layouts adapt; no horizontal overflow; state restored.
"""),
    "android-ui-testing": ("Compose UI & ViewModel testing", """
Purpose: Test navigation, ViewModels, workflows, validation, persistence, theme, a11y, config changes.
Procedures: (1) Compose UI tests with fake coordinator; (2) ViewModel StateFlow tests with coroutines-test; (3) code validation & QR tests; (4) history/settings persistence; (5) theme changes and config changes.
Evidence: UI_TEST_RESULTS.md with test names and results.
Testing: ./gradlew :ui:test and connected tests (BLOCKED if no device).
Completion: all local JVM tests pass; device tests honestly BLOCKED without device.
"""),
    "android-visual-regression": ("Screenshot-based visual review", """
Purpose: Review visual consistency across all screens and themes.
Procedures: (1) Compose preview screenshots where toolchain allows; (2) compare light/dark; (3) check spacing/typography alignment to design system; (4) record gaps.
Evidence: VISUAL_REGRESSION_RESULTS.md, preview artifacts.
Testing: screenshot golden generation if harness available; else manual preview audit with honest BLOCKED notes.
Completion: visual consistency reviewed; deviations documented.
"""),
    "android-ui-recovery": ("UI state recovery & error handling", """
Purpose: Recover UI after process death, interruption, engine-unavailable, and errors.
Procedures: (1) Restore pending UI from coordinator state on STARTED; (2) INTERRUPTED/RECOVERING banners with begin(id) affordance; (3) error events surfaced once via channel; (4) URI_REVOKED prompts re-selection; (5) no state loss on rotation.
Evidence: recovery paths in ViewModels, tests.
Testing: config-change and process-death-simulation tests.
Completion: pending UI restored; errors never silently swallowed.
"""),
}

for name, (desc, body) in SPECS.items():
    d = SKILLS / name
    d.mkdir(parents=True, exist_ok=True)
    (d / "SKILL.md").write_text(
        f"---\nname: {name}\ndescription: {desc}. Use when working on Stage 7 native Android UI/UX for the Magic Wormhole client.\n---\n\n# Skill: {name}\n" + body
    )
    print("generated", d / "SKILL.md")
