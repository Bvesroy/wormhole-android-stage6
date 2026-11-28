---
name: android-accessibility
description: WCAG 2.2 AA for Compose. Use when working on Stage 7 native Android UI/UX for the Magic Wormhole client.
---

# Skill: android-accessibility

Purpose: Make the app screen-reader accessible, contrast-compliant, keyboard navigable.
Procedures: (1) contentDescription/semantic roles; (2) 4.5:1 text contrast, 3:1 large; (3) touch targets >=48dp; (4) progress announcements; (5) no color-only state; (6) scalable typography.
Evidence: ACCESSIBILITY_AUDIT.md with per-screen findings.
Testing: Compose semantics tests; contrast computation; TalkBack manual notes (BLOCKED if no device).
Completion: no critical a11y defects; honest device blockers recorded.
