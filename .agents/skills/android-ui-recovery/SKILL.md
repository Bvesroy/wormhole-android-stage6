---
name: android-ui-recovery
description: UI state recovery & error handling. Use when working on Stage 7 native Android UI/UX for the Magic Wormhole client.
---

# Skill: android-ui-recovery

Purpose: Recover UI after process death, interruption, engine-unavailable, and errors.
Procedures: (1) Restore pending UI from coordinator state on STARTED; (2) INTERRUPTED/RECOVERING banners with begin(id) affordance; (3) error events surfaced once via channel; (4) URI_REVOKED prompts re-selection; (5) no state loss on rotation.
Evidence: recovery paths in ViewModels, tests.
Testing: config-change and process-death-simulation tests.
Completion: pending UI restored; errors never silently swallowed.
