# SAF JVM test pack (tests/storage/**, agent C4)

Pure JVM tests for the frozen SAF contract in `ANDROID/CONTRACTS.md` §4 (and the safe-field
rules in §1). **No Android framework, no emulator, no device, no runtime claims.** Every
assertion is on pure string/decision logic.

## Files

| File | Purpose |
|---|---|
| `TestSafeName.kt` | Pure helper reimplementation + explicit integration seam (see its header). |
| `SafeNameAndUriPolicyTest.kt` | 25 JUnit 5 tests: safe display names, URI opacity, grant decision table, streaming progress invariants, failure mapping. |
| `README.md` | This file. |

## Coverage

- `safeDisplayName`: plain names preserved; leaked POSIX/Windows/content path segments stripped;
  control chars dropped (CR/LF/TAB normalised to spaces); whitespace collapsed; blank/`.`/`..`
  fall back; >120-char names ellipsized; output never contains a separator, scheme, or control char.
- URI opacity: valid `content://` handles accepted; absolute/relative/Windows/`file:` paths rejected;
  `../` and percent-encoded/double-encoded traversal rejected; empty/blank/null rejected;
  non-content schemes and malformed content URIs rejected.
- Persistable grants: 4-state decision table — only `USER_GRANTED_PERSISTABLE` triggers take;
  `REVOKED` surfaces `URI_REVOKED`; temporary/unknown do nothing. `SecurityException` maps to
  `PERMISSION`, not `URI_REVOKED` (CONTRACTS §4 catch rule).
- Streaming progress: bytes never negative or above total; monotone across samples; negative
  totals rejected; empty sequence valid; 64 KiB chunked stream stays within bounds.
- Failure mapping: all 9 typed storage failures map to frozen `FailureCategory` values; enum
  matches CONTRACTS §1 exactly (10 values); `ENGINE_UNAVAILABLE` is explicit, never masked as
  success or `INTERNAL`.

## Seams for the integration lead

1. **Production swap**: `platform/storage/**` was not written when these tests were authored
   (Stage 6 ledger §0: team C PENDING). `TestSafeName.kt` is a small faithful reimplementation.
   When the production `safeDisplayName` / URI validator / grant mapper exists, replace the helper
   bodies with delegation (or delete the helper and import production code). Keep the test class
   unchanged — a failure then indicates a real contract violation.
2. **Gradle source set**: these files live under `tests/storage/`, outside the app module's default
   `src/test/kotlin`. Wire them in (e.g. `sourceSets { test { kotlin.srcDir("$rootDir/tests/storage") } }`)
   plus `testImplementation("org.junit.jupiter:junit-jupiter:5.11.0")` and
   `tasks.test { useJUnitPlatform() }`, or copy them into the module test source tree.
3. **Runtime SAF behavior** (Activity Result contracts, `ContentResolver` streams, actual
   `takePersistableUriPermission`, provider revocation) remains **BLOCKED — no device** and is
   deliberately not asserted here. `ANDROID/DEVICE_TEST_RESULTS.md` must carry any such evidence.

## Local verification performed (JVM only, 2026-11-27)

- Kotlin compiler 2.1.0 (Gradle cache), `-no-stdlib -no-reflect`, JUnit Jupiter 5.11.0:
  both source files compiled with no errors or warnings.
- JUnit Platform Launcher 1.11.0: `25 tests found`, `25 tests successful`, `0 tests failed`,
  process exit code `0`. No device, emulator, or `adb` involved.
