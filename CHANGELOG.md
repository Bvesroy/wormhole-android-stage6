# Changelog

All notable changes to this project are documented here. Format follows [Keep a Changelog](https://keepachangelog.com/) and versions follow [Semantic Versioning](https://semver.org/).

## [Unreleased]

### Added
- Complete Jetpack Compose UI with Material 3 design system, light/dark themes, navigation, send/receive flows, live transfer dashboard, history, and settings.
- Stage 2/3/4/5 Kotlin engine integrated into the app: real mailbox, transit, and file-transfer pipeline; no simulated transfers.
- Android production bindings: SAF source resolver, app-private and SAF receive destinations, mailbox driver, and engine runner.
- Room-backed transfer history with search/filter/sort and record-only deletion.
- Accessibility semantics, reduced-motion support, responsive layouts, and device test harnesses.
- Reusable agent skills and engineering/audit documentation under `UI/` and `AUDIT/`.

### Changed
- Bottom navigation uses Material icons with a non-color selected indicator; status and actions use a single `WormholeIcons` vocabulary.
- `TransferCoordinatorImpl` drives the real engine while retaining the legacy fail-closed `BLOCKED_ENGINE_UNAVAILABLE` state when no engine is wired.

### Fixed
- Mailbox phase transport stall (raw `phaseTransport()` only queued outbound frames); now delegates to `sendPhase`/`receivePhase`.
- Sender code allocation deadlock; the code is delivered immediately and the session establishes concurrently.
- Screen-reader status messages replaced by a generic "Status" label; real message text and live regions restored.

### Verified
- `:app:assembleDebug` succeeds; 108 JVM tests pass; on-device loopback transfer test passes; app launches on an API 35 emulator without crashing.
- Public-network cross-platform transfer remains unverified from the test host (see Known limitations).
