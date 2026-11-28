---
name: android-navigation-architecture
description: Navigation Compose architecture. Use when working on Stage 7 native Android UI/UX for the Magic Wormhole client.
---

# Skill: android-navigation-architecture

Purpose: Design and implement the validated navigation graph with correct back behavior and state restoration.
Procedures: (1) Fixed route graph from STAGE7_CONTRACT.md §3. (2) Argument validation; no crash on unknown args. (3) NavigationBar/Rail/Drawer by WindowSizeClass. (4) Smooth transitions respecting reduced motion. (5) Deep link wormhole://receive?code=... validated; no secret logged.
Evidence: NavHost file, route constants, argument validators, transition spec, deep-link tests.
Testing: navigation Compose tests for back stack, argument validation, deep link.
Completion: all routes reachable; back works; state restored across config change.
