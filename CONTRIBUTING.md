# Contributing

Thanks for your interest in improving the Android client.

## Ground rules

- **Verify before claiming.** Every README claim, test result, screenshot, and release note must be backed by a command you ran or a file you inspected. "I could not verify this" is an acceptable sentence.
- **Keep protocol compatibility.** QR codes are an alternate representation of the Wormhole code, never a new protocol. Do not add UI conveniences that change wire semantics.
- **No fake data in production.** ViewModels observe the real coordinator; previews and tests may use fakes. Progress, speed, and ETA must come from engine events.
- **Respect the module boundary.** `ui/` never imports crypto, socket, Room, or platform internals. Engine work stays in `engine/`, `platform/engine/`, and `app/`.

## Development

```bash
# local.properties: sdk.dir=/path/to/android-sdk
./gradlew :app:assembleDebug
./gradlew :ui:testDebugUnitTest :app:testDebugUnitTest
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

Before opening a PR:
1. Run the builds and tests above and paste the exact command output in the PR description.
2. If you changed UI, capture a real screenshot and describe the states checked.
3. Update `UI/` specs and `KNOWN_LIMITATIONS.md` when behavior changes.
4. Use [Conventional Commits](https://www.conventionalcommits.org/) (`feat:`, `fix:`, `docs:`, `test:`, `refactor:`, `build:`).

## Scope notes

This repository is an integration build. Cross-platform interoperability with the original Linux/macOS/Windows clients is the next stage; see `UI/STAGE_8_HANDOFF.md`. Do not mark device or interop gates as PASS without real logs.
