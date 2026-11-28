## What changed in v0.1.0

### Features

- initial Android Magic Wormhole client with integrated transfer engines (34f5d935)

## Notes

Built and packaged from the tagged commit. See `SHA256SUMS.txt` for artifact checksums.

### Artifacts
- `app-debug-0.1.0.apk` — debug APK built from commit `34f5d93` (SHA-256 in `SHA256SUMS.txt`).
- Verified in-repo: 108 JVM tests pass, `:app:assembleDebug` succeeds, on-device loopback transfer test passes.
- Cross-platform relay interop over the public network remains unverified from the test host; see `UI/KNOWN_LIMITATIONS.md`.
