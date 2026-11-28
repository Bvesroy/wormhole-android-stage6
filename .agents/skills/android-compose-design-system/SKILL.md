---
name: android-compose-design-system
description: Compose design system & visual language. Use when working on Stage 7 native Android UI/UX for the Magic Wormhole client.
---

# Skill: android-compose-design-system

Purpose: Author and audit the centralized Material 3-based design system with a distinctive custom identity.
Procedures: (1) Define color tokens, typography scale, spacing, shape, elevation, iconography in ui/.../designsystem and theme. (2) Expose via WormholeTheme; extend, do not fork MaterialTheme. (3) Build reusable Button/Input/Card/Dialog/BottomSheet/Progress/Status components. (4) Support light/dark/system and accent variants. (5) Reject hardcoded styling values in feature packages.
Evidence: token files, component previews, design-system doc, contrast notes.
Testing: Preview rendered light+dark; token-only audit via grep for raw Color(/dp literals in feature code.
Completion: all features consume tokens; zero scattered hardcoded values; themes verified.
