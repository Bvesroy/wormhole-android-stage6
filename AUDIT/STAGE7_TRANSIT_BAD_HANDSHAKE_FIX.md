# Stage 7 — Python receiver `BadHandshake: timeout` fix (2026-11-28)

## Report

User ran the original Python client (`wrc`) against an Android-sent file:

```
Receiving file (36 Bytes) into: 'send_crash_test.txt'
ok? (Y/n): y
...
wormhole.transit.BadHandshake: timeout
ERROR: timeout
```

Both attempts failed at the transit handshake, after the offer was accepted.

## Root cause

`WormholeMailboxDriver.deferredBound` (sender side) created a `BoundSession` whose
`sessionKey` was `transport.lazySessionKey()` — an all-zero 32-byte placeholder — and
whose `side` was empty. `BoundSession.awaitEstablished` had a default implementation
returning those placeholder fields verbatim.

`WormholeEngineRunner.send()` correctly called `bound.awaitEstablished()` before building
`TransferEngineImpl`, but that call returned the placeholder key. The sender therefore
derived its transit key and relay token from the wrong key, while the Python receiver
derived them from the real PAKE key. Relay connections from both sides had different
tokens (`please relay <64hex> ...`), so the relay never paired them ("lonely" rows) and
the receiver eventually raised `BadHandshake: timeout`.

Diagnostic proof: a TCP proxy in front of the relay showed two handshake lines with
different tokens; after the fix, the Kotlin sender's computed token matched the first
relay line byte-for-byte, and Python's matched the PAKE-derived value.

## Fix

- `platform/engine/WormholeMailbox.kt`: `deferredBound` now supplies an `awaitEstablished`
  lambda that calls `DeferredSessionPhaseTransport.ensureEstablished()` and returns the
  real `sessionKey`/`side`; the receiver-side `bind()` supplies the same values.
  `BoundSession.awaitEstablished` is now a required constructor parameter — the silent
  placeholder fallback is gone, so future handoffs must resolve the real key explicitly.
- `app/src/test/.../WormholeMailboxDriverTest.kt` (new): drives `allocate()` through an
  injectable fake `MailboxSessionFactory` and asserts the returned key is non-zero,
  equals the established key/side, is cached (one `awaitSession()` call), and produces a
  relay token different from the zero-key token (the exact timeout signature).

No production debug logging or secrets were added; temporary diagnostics were removed.

## Verification

- `./gradlew :app:assembleDebug :app:assembleDebugAndroidTest :app:testDebugUnitTest :ui:testDebugUnitTest --rerun-tasks`
  → **105 JVM tests, 0 failures / 0 errors**.
- Swarm quality gate → `VERDICT: PASS` (tests/build/artifact).
- Definitive cross-platform interop against the local mailbox (4300) and transit relay
  (4301), `tools/run_engine_interop.sh`:
  - A: on-device loopback — **PASS**
  - B: Android sender → Python receiver — **PASS** (received file SHA-256
    `e05202e0c81b95d2b6f8a2429addff753920387a01f52c2686bc3aac00620562`, equal to the
    sender's logged expected hash)
  - C: Python sender → Android receiver — **PASS**
  - `RESULT: PASS` (3 pass / 0 fail).
- Handshake byte comparison against magic-wormhole 0.24.0 (`transit.py`): relay token,
  side, role handshakes, `go`/`nevermind`/`ok`, and HKDF salt all byte-exact.

Harness fixes: section B now accepts optional local endpoint args and compares against
the SHA logged by the instrumented sender (its payload is fixed and differs from the
harness-generated one); section C reads `RECEIVE_RESULT=OK` from logcat; both sections
clear logcat to avoid stale codes. These were test-harness bugs, not engine bugs.

Artifact: `app/build/outputs/apk/debug/app-debug.apk` (22,062,797 bytes,
SHA-256 `1eda2712db8a0b1db46d19c69d28068030cc94e99955040744d3d0baaa0d07dc`).

Changed files (SHA-256):

| File | SHA-256 |
|---|---|
| `platform/engine/WormholeMailbox.kt` | `2e316ca0fcfa21d32cd9757bb7c83a1a7879010b572c9af1dc3de39375996353` |
| `app/src/androidTest/kotlin/io/wormhole/android/engine/EngineInteropTest.kt` | `de2e59fedbc4679dbf13fc0b9546065ccd506e14f3cdb948434ebeb30d1a553b` |
| `app/src/test/kotlin/io/wormhole/android/platform/engine/WormholeMailboxDriverTest.kt` | `9093a459dbca2a71b633df663aacbe0bdd32c0acc073f35108741a7f1136a2dd` |
| `tools/run_engine_interop.sh` | `8ca32b54ac678cc4b7e53f226d7a374f79686475da2b6148dd1fa9982160bd27` |

## Follow-up

Run the same harness against the public relay once to confirm outside the local setup;
the local run already exercises the real mailbox/transit protocols end to end.
