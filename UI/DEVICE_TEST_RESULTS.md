# Stage 7 Android Device Test Results

Date: 2026-11-28. Emulator set up by integration lead (official AOSP Android Emulator, Apache-2.0, no Android Studio IDE).

## Environment

| Item | Value |
|---|---|
| Emulator | AOSP emulator 37.3.10.0, AVD `wormhole_avd`, Pixel 4 profile, 1080×2280 @ 440 dpi |
| System image | `system-images;android-35;default;arm64-v8a` (lightweight "default" flavor, no Google APIs) |
| Host | Apple M4 (arm64), macOS |
| SDK | `/Users/bves/.rentledger-toolchain/android-sdk` (platform 35, build-tools 35.0.0) |
| APK | `app/build/outputs/apk/debug/app-debug.apk`, SHA-256 `ccd31415dc4be903e7be41fcc3c2dced7e6ca68ce80ae73ff424e1344a594dfe` |

Setup notes: emulator initially failed with "Not enough space to create userdata partition" (only 6.5 GB free; needed 7.2 GB). Freed 2.3 GB by clearing the re-downloadable `~/.cache/uv` package cache; AVD data partition reduced to 2 GB, sdcard disabled, software GPU (SwiftShader), no audio. Boot succeeded in ~19 s; `adb devices` shows `emulator-5554`.

## Runtime defects found and FIXED (only possible on-device)

| Defect | Evidence | Fix |
|---|---|---|
| `ReceiveViewModel` NPE at init | `FATAL EXCEPTION: main ... NullPointerException ... MutableStateFlow.getValue() ... ReceiveViewModel.kt:110` | `_destinationState` was declared *after* the `init` block that reads it (Kotlin property-init order → null at runtime). Moved declarations before `init`. |
| Navigation crash on startup | `IllegalArgumentException: Cannot set route "transfers/{com.wormhole.android.ui.navigation.NavArgs@...TRANSFER_ID}" ... [id]` at `WormholeNavHost.kt:121` | `Routes.kt` used `"$TRANSFERS/{$NavArgs.TRANSFER_ID}"` which interpolates the object. Fixed all 5 route templates to `{${NavArgs.X}}` → `transfers/{id}` etc. |
| Bottom-nav taps did nothing | Tapping Send/Receive/etc. left Home selected | `WormholeAppRoot` did not pass `onDestinationSelected`; now hoists `rememberNavController()` and passes it to both `WormholeApp` and `WormholeNavHost`. |
| Duplicate "Wormhole" title + banner under status bar | Screenshot showed two titles and banner text overlapping the clock | Activity theme set to `Theme.Material.Light.NoActionBar`; removed `enableEdgeToEdge()`; Scaffold topBar wrapped with `WindowInsets.statusBars` padding; nav labels `maxLines=1` with `labelSmall`. |

## Verification results

| Check | Result |
|---|---|
| `adb install -r app-debug.apk` | Success |
| Launch `com.wormhole.android/io.wormhole.android.application.MainActivity` | Success; `topResumedActivity` = our Activity; no FATAL EXCEPTION in logcat |
| Home screen render | PASS — emblem, tagline, honest engine banner, Send/Receive cards, onboarding, 6-item nav bar |
| Navigate Send / Receive / Transfers / History / Settings / Home | PASS — no crashes; all screens render; `Connect`/code-entry surfaces shown |
| Engine-unavailable state | PASS — honest banner "The transfer engine is not available in this build. Transfers are disabled." (no fake progress) |
| Visual polish | PASS — status bar unobstructed, single app title, nav labels on one line |
| Real transfer end-to-end | BLOCKED — Stage 4/5 engines absent (by design, honest blocked state) |
| QR camera scanning | BLOCKED — CameraX not on classpath; honest unavailable UI |
| TalkBack / font-scale / foldable device review | NOT PERFORMED — single emulator profile; no accessibility device audit |

## Reproduce

```bash
SDK=/Users/bves/.rentledger-toolchain/android-sdk
$SDK/platform-tools/adb devices                        # emulator-5554 device
$SDK/platform-tools/adb install -r app/build/outputs/apk/debug/app-debug.apk
$SDK/platform-tools/adb shell am start -n com.wormhole.android/io.wormhole.android.application.MainActivity
$SDK/platform-tools/adb exec-out screencap -p > screen.png
```
