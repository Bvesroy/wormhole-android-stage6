---
name: android-interaction-engineering
description: Polished micro-interactions. Use when working on Stage 7 native Android UI/UX for the Magic Wormhole client.
---

# Skill: android-interaction-engineering

Purpose: Ensure every visible action has visible response, correct state update, error handling, a11y semantics.
Procedures: (1) Copy confirmation, file-selection feedback, swipe/drag where supported, long-press menus, confirmation dialogs. (2) Inline validation. (3) Haptics where useful. (4) Destructive actions require confirmation; history delete != file delete. (5) Every control wired to a real operation.
Evidence: interaction inventory with citations.
Testing: Compose UI tests for each interaction; no nonfunctional buttons audit.
Completion: zero dead controls; all interactions have feedback.
