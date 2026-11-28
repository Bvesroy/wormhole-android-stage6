---
name: android-responsive-design
description: Adaptive layouts across sizes. Use when working on Stage 7 native Android UI/UX for the Magic Wormhole client.
---

# Skill: android-responsive-design

Purpose: Support compact phones, large phones, foldables, tablets, landscape, font scales.
Procedures: (1) WindowSizeClass navigation and content slots; (2) lazy lists for large collections; (3) no clipping/overflow/tiny targets; (4) dialogs/bottom sheets usable on all sizes; (5) config-change state survival.
Evidence: RESPONSIVE_LAYOUT_AUDIT.md; layout switches in code.
Testing: Compose tests at multiple widths; configuration-change tests.
Completion: all layouts adapt; no horizontal overflow; state restored.
