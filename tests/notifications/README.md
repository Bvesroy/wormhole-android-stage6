# Notification pure-logic JVM tests (Stage 6, agent D3)

Owner: Stage 6 swarm agent D3. Exclusive ownership: `tests/notifications/**` and
`ANDROID/NOTIFICATION_ARCHITECTURE.md` (`AUDIT/STAGE6_EXECUTION_LEDGER.md` §3 line 63).

## What this is

Pure Kotlin/JUnit 4 tests of the **decision logic** defined by
`ANDROID/CONTRACTS.md` §5 (lines 83–88). They import no Android classes, use no
emulator, and assert no runtime behavior. The production notification code
(`platform/notifications/**`) is **not on disk** as of 2026-11-27; the `src/*.kt`
files here are self-contained reference implementations of the contract rules so the
tests are runnable and reviewable independently. When Team D lands the real adapter,
replace the reference implementations with imports of the production classes — the
test cases do not change.

## Files

| File | Lines | Purpose |
|---|---:|---|
| `src/ProgressThrottle.kt` | 56 | Pure ≤5 Hz + change-only decision rule (reference). |
| `src/ProgressThrottleTest.kt` | 129 | 12 decision-table tests. |
| `src/SafeTitle.kt` | 60 | Pure sanitizer: controls, length, path/secret rejection (reference). |
| `src/SafeTitleSanitizationTest.kt` | 91 | 13 sanitization tests. |
| `src/NotificationActionValidation.kt` | 39 | Pure action allowlist + transfer-id validation (reference). |
| `src/NotificationActionValidationTest.kt` | 102 | 11 action/id tests. |
| `src/NoSecretPayloadTest.kt` | 133 | 8 no-secret assertions over sample payloads. |

**Total: 44 `@Test` methods.**

## Enumerated test list

ProgressThrottleTest (12):
1. first update for an id is always allowed
2. update at 199 ms after last post is rejected as too frequent
3. update at exactly 200 ms is allowed
4. update beyond 200 ms with changed bytes is allowed
5. unchanged tuple is rejected even when the interval elapsed
6. unchanged tuple is rejected before the frequency check
7. status change with same bytes counts as change
8. bytesTotal change with same transferred bytes counts as change
9. apply stores new state only on allow
10. rejection does not advance the clock so stale state cannot be published
11. clock moving backwards is fail closed
12. states are independent per transfer id

SafeTitleSanitizationTest (13):
1. control characters are removed not echoed
2. DEL and C1 controls are removed
3. title is bounded to 120 characters
4. body is bounded to 200 characters
5. blank title falls back to generic label
6. unix absolute path is rejected to fallback
7. windows drive path is rejected to fallback
8. content and file uris are rejected to fallback
9. key value secret patterns are rejected to fallback
10. long hex and base64 tokens are rejected to fallback
11. uuid like token is rejected to fallback
12. ordinary safe display name is preserved
13. sanitize helper reports path and secret tokens

NotificationActionValidationTest (11):
1. allowlist contains exactly the four contract actions
2. each contract action is accepted
3. unknown action is rejected
4. null and blank actions are rejected
5. action matching is case sensitive
6. valid uuid transfer id is accepted
7. blank null and oversized ids are rejected
8. path-like and uri-like ids are rejected before any coordinator call
9. malformed uuid shapes are rejected
10. allowed actions map to the correct coordinator call
11. invalid inputs produce no coordinator call

NoSecretPayloadTest (8):
1. safe sample passes no secret assertion
2. path in display name never reaches notification text
3. secret bearing detail is redacted to fallback
4. uri in destination label never reaches notification text
5. sender label with control characters is normalized
6. no secret marker appears in any sanitized field of hostile payload
7. transfer id used as an extra is validated independently of text fields
8. all sanitized fields respect length bounds

## Compile / run instructions (not executed by this agent)

The JUnit 4 dependency already exists in `app/build.gradle.kts` line 79
(`testImplementation("junit:junit:4.13.2")`) and Kotlin 2.0.21 is pinned by
`build.gradle.kts`. These sources are not wired into any Gradle source set because
build files are owned by Team A (ledger line 60), not this agent. To run:

1. Integration lead copies `src/*.kt` into `app/src/test/kotlin/tests/notifications/`
   (or adds a `sourceSets` entry pointing at `tests/notifications/src`).
2. Run `./gradlew :app:testDebugUnitTest` with the pinned toolchain
   (`ANDROID/CONTRACTS.md` §10) and an Android SDK available.
3. Record real command output and exit code in `ANDROID/QUALITY_GATE_REPORT.md`;
   runtime Android behavior still requires `adb devices` evidence in
   `ANDROID/DEVICE_TEST_RESULTS.md` (`CONTRACTS.md` line 117).

**Status: UNVERIFIED — not compiled or run in this workspace.** No kotlinc is on PATH,
no JUnit jar is present locally, and no Gradle wrapper/SDK wiring exists in this
session. No pass/fail result is claimed. See
`ANDROID/NOTIFICATION_ARCHITECTURE.md` §9 BLOCKED.
