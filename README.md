# Wormhole for Android

![Architecture overview](docs/assets/architecture.svg)

A native Android client for [Magic Wormhole](https://magic-wormhole.readthedocs.io/): send files, folders, and text to another device with a short, one-time code. No account, no cloud upload — the transfer goes peer to peer (direct TCP where possible, via a relay otherwise).

![Home screen on an Android 15 emulator](docs/assets/home-emulator.png)

This repository is the integrated Stage 6/7 application: the Android platform layer (foreground service, Storage Access Framework, notifications, Room history, network monitoring, permissions), a complete Jetpack Compose UI, and the Stage 4/5 transfer engines compiled in from the verified Kotlin core.

> **Status: integration build.** The engine and UI are wired and the application builds and runs; real transfers work end to end in Kotlin↔Kotlin tests. Public-network cross-platform transfers with the original Python client reached the real mailbox/offer/accept stage in the emulator but did not complete the relay handshake from the test host — see [Known limitations](UI/KNOWN_LIMITATIONS.md). No claim of full cross-platform interoperability is made.

## Install

```bash
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

A prebuilt debug APK is attached to the [v0.1.0 release](https://github.com/Bvesroy/wormhole-android-stage6/releases/tag/v0.1.0), with SHA-256 in `SHA256SUMS.txt`.

## Usage

The app has six sections: Home, Send, Receive, Transfers, History, and Settings. Home gives one-tap access to Send and Receive; the bottom bar switches sections. See [UI/SCREEN_SPECIFICATIONS.md](UI/SCREEN_SPECIFICATIONS.md) for each screen's state machine and [UI/SEND_WORKFLOW.md](UI/SEND_WORKFLOW.md) / [UI/RECEIVE_WORKFLOW.md](UI/RECEIVE_WORKFLOW.md) for the full flows.

## What is actually implemented

- **Send**: pick files or a folder with the Android document picker, review the selection, get a real Wormhole code, copy/share it, and stream the data over the mailbox + transit + transfer engines.
- **Receive**: enter, paste, or scan a code; review the incoming offer; choose a destination; accept or reject explicitly (no automatic acceptance by default) and watch real progress.
- **QR codes**: generate a QR from the *same* Wormhole code (alternate representation only, never a different protocol). Manual entry is always available; camera permission is requested only when the user taps "Scan QR code". QR scanning itself is not wired in this build.
- **Transfers dashboard**: live status, real byte counts and speed, estimated time only when measurable, multiple transfers, cancellation, detail view, and completed-file affordances. No fabricated progress.
- **History**: Room-backed records with search, filters, sorting, date grouping, and record deletion (deleting a record never deletes user files).
- **Settings**: appearance (light/dark/system, accent), transfer preferences, network diagnostics, storage and privacy information; persisted via `SharedPreferences`.
- **Platform layer**: `dataSync` foreground service with notifications, SAF URI handling with persistable grants, connectivity monitoring, and process-death recovery.

## Build and verify

Prerequisites: JDK 21, Android SDK platform 35 with build-tools 35.0.0, Gradle wrapper included.

```bash
cd /Users/bves/Developer/Projects/wormhole-android-stage6
# local.properties must point at your SDK: sdk.dir=/path/to/android-sdk
./gradlew :app:assembleDebug            # builds app/build/outputs/apk/debug/app-debug.apk
./gradlew :ui:testDebugUnitTest :app:testDebugUnitTest
```

Verified in this repository: `:app:assembleDebug` succeeds and **108 JVM tests pass** (72 UI + 9 engine-coordinator + the remaining contract/unit tests). On-device instrumentation: the loopback transfer test passes (`OK (1 test)`), and the app launches on an API 35 emulator without crashing. See [UI/DEVICE_TEST_RESULTS.md](UI/DEVICE_TEST_RESULTS.md) and [UI/UI_TEST_RESULTS.md](UI/UI_TEST_RESULTS.md).

Install the APK on a connected device or emulator:

```bash
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

## Architecture

- `app/` — Android shell, dependency wiring, foreground service, permission/network adapters, and the production bridge to the engine.
- `ui/` — Jetpack Compose module: design system, navigation, screens, ViewModels, motion, accessibility helpers; depends only on `ui.model` types and never imports crypto/socket/Room internals.
- `engine/` — verified Stage 2 crypto, Stage 3 mailbox, Stage 4 transit, and Stage 5 transfer core (packages `wormhole.core.*`).
- `platform/engine/` — Android adapters: SAF sources, app-private/SAF destinations, mailbox driver, and the real engine runner.
- `data/` — Room database and preferences.
- `UI/` — design system, workflow specs, audits, test results, and Stage 8 handoff.

Contracts: [UI/STAGE7_CONTRACT.md](UI/STAGE7_CONTRACT.md), [ANDROID/CONTRACTS.md](ANDROID/CONTRACTS.md), [ANDROID/ENGINE_INTEGRATION_CONTRACT.md](ANDROID/ENGINE_INTEGRATION_CONTRACT.md).

## Limitations

- Public-network cross-platform transfer with the original Linux/macOS/Windows clients is **not verified** from this environment; see [UI/KNOWN_LIMITATIONS.md](UI/KNOWN_LIMITATIONS.md) and [UI/STAGE_8_HANDOFF.md](UI/STAGE_8_HANDOFF.md).
- QR scanning needs CameraX/ML Kit, which are not on the classpath; the UI degrades honestly to manual entry.
- Multi-file and directory sending are not exposed end to end (the pinned protocol supports a single-file offer; directory ZIP is implemented in the core but not surfaced in the UI).
- Pause/resume is not part of the original protocol and is not offered.
- Application version is `0.1.0-stage6`; `minSdk 26`, `targetSdk 35`.

## Credits

The Magic Wormhole protocol and the original Python client are by Brian Warner and the magic-wormhole contributors. This Android port builds on the protocol work of that project; the Kotlin engine, Compose UI, and Android integration are original work in this repository. See [LICENSE](LICENSE) and [UI/STAGE_8_HANDOFF.md](UI/STAGE_8_HANDOFF.md) for protocol attribution and compatibility notes.
