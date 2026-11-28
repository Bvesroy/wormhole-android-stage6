---
name: android-ui-testing
description: Compose UI & ViewModel testing. Use when working on Stage 7 native Android UI/UX for the Magic Wormhole client.
---

# Skill: android-ui-testing

Purpose: Test navigation, ViewModels, workflows, validation, persistence, theme, a11y, config changes.
Procedures: (1) Compose UI tests with fake coordinator; (2) ViewModel StateFlow tests with coroutines-test; (3) code validation & QR tests; (4) history/settings persistence; (5) theme changes and config changes.
Evidence: UI_TEST_RESULTS.md with test names and results.
Testing: ./gradlew :ui:test and connected tests (BLOCKED if no device).
Completion: all local JVM tests pass; device tests honestly BLOCKED without device.
