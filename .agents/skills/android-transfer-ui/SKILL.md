---
name: android-transfer-ui
description: Real-engine transfer UI. Use when working on Stage 7 native Android UI/UX for the Magic Wormhole client.
---

# Skill: android-transfer-ui

Purpose: Build send/receive/dashboard/history UI bound to the real TransferCoordinator.
Procedures: (1) Observe coordinator.transfers + events with collectAsStateWithLifecycle. (2) Map via UiMappers only. (3) Show progress/ETA only when truthful (UiTransfer.canShowProgress/canShowEta). (4) Render BLOCKED_ENGINE_UNAVAILABLE honestly. (5) No mock data in production; fake coordinator only in previews/tests.
Evidence: ViewModels, screens, mapping citations, tests.
Testing: ViewModel state tests with fake coordinator; progress truth tests.
Completion: every action calls a real coordinator method; no fake progress or success.
