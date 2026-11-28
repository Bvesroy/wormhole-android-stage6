---
name: android-motion-design
description: Meaningful Compose motion. Use when working on Stage 7 native Android UI/UX for the Magic Wormhole client.
---

# Skill: android-motion-design

Purpose: Implement motion that improves understanding, gated on reduced motion.
Procedures: (1) Screen transitions via WormholeTheme.motion durations/easing. (2) Animated progress and state transitions. (3) Micro-interactions with haptic/snackbar feedback. (4) No infinite animations, no main-thread blocking, no heavy deps. (5) Respect reduced-motion preference.
Evidence: motion tokens, transition specs, reduced-motion gate citations.
Testing: frame-performance spot check; reduced-motion test.
Completion: motion is subtle, performant, and optional.
