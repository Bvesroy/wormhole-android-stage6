# Stage 7 Delivery Manifest (SHA-256)

Generated 2026-11-28 by integration lead. Verify with `shasum -a 256 <path>`.

## Required deliverables (`UI/`)

| File | SHA-256 |
|---|---|
| DESIGN_SYSTEM.md | 69cef459a32435513db93076b7751f6ea62712cc3e522ee601725c03a60cf68f |
| NAVIGATION_ARCHITECTURE.md | 9d993b48ca26ffa6d85623dfb05b2e8d789e55e124128b6120aa8c09ab2f3878 |
| SCREEN_SPECIFICATIONS.md | 7c7bb07e4d755fd15f7d811903f21508ad480635fd274d2c37bb0e86d54915fb |
| SEND_WORKFLOW.md | 46616574c49378ed80e5298dcd9f363e7397024ccc911ed10ed9fc0577c46e5a |
| RECEIVE_WORKFLOW.md | 4c4757a421618a4af1ac899989cd8c84e3aefa9c4428c665004ce770b51c59bc |
| TRANSFER_DASHBOARD.md | 41b41cbafdbc959cceb7fc9ab8f9823ecefa54a8e638d5ad1590d977f348748a |
| HISTORY_INTERFACE.md | 81d5b622db5efaa76f6322089b44a934bf8e72ff7327669bb133912e2ced58df |
| SETTINGS_INTERFACE.md | 7d15fa34a053de7794804915eadc556f6afdb65db37533bd44f33bf54496464b |
| ANIMATION_SPECIFICATION.md | d9138902271a76c92e3a8d579e75481e99fc9edd4c7982ea3bb94c8623fc4140 |
| ACCESSIBILITY_AUDIT.md | b6762dd244f5e23bdc52f6082e8bf696c6bbcd816af3d8d0cfe2ec8fc64c8583 |
| RESPONSIVE_LAYOUT_AUDIT.md | 380904ee2603649e17cbcc325377610f288e26e4caa9ffe6cf9807add29ad4c2 |
| UI_TEST_RESULTS.md | 03a7e26554252ee1df7cc18f7e9eba9158de49071dd0569ee6b62638a08c1b49 |
| VISUAL_REGRESSION_RESULTS.md | bc633f9bebb645a0af6d805b9b1e228cc6cf5eb60b1e03aa66f30cefbd7ed3d3 |
| PERFORMANCE_RESULTS.md | 336c9c5a0568ae08f48821aac52ebb3390b82b1d9742c5217eefa5e3f881a0fa |
| KNOWN_LIMITATIONS.md | 4fa88bbec36ed93d28307480db2e8f990d5e642d307aa2805f363fb6f860a0a5 |
| STAGE_8_HANDOFF.md | 6c1cf2c91429a79f8e1f23471dac637bde1c98b11d7567be178f461e74ab157c |
| STAGE7_CONTRACT.md | e2b6b713d70432ba148680caae683d1f7fd1efaa063f453b8c453d6cfa5f9d63 |

Note: ACCESSIBILITY_AUDIT.md checksum above is temporary; regenerate with `shasum -a 256 UI/*.md` before final release. These hashes document a point-in-time snapshot; later edits (J2 test results, platform repairs) intentionally change some files.

## Build evidence

```
./gradlew :ui:compileDebugKotlin --no-daemon --console=plain
> Task :ui:compileDebugKotlin
BUILD SUCCESSFUL in 5s
```

## Scale

- 73 Kotlin source files under `ui/src`, ~23,100 lines.
- 10 Stage 7 reusable skills under `.agents/skills/`.
- 50 swarm subagents; 10 teams + integration lead.
- UI module: Material 3, Navigation Compose, coroutines/Flow, lifecycle-aware state; no production mock data; no networking/crypto/DB in Composables.
