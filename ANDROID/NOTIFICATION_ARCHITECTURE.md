# Notification Architecture — Stage 6 (Team D)

Workspace: `/Users/bves/Developer/Projects/wormhole-android-stage6/`
Owner: Stage 6 swarm, agent D3. Exclusive ownership: this file and `tests/notifications/**`
(`AUDIT/STAGE6_EXECUTION_LEDGER.md` §3, line 63 — Team D owns `platform/notifications/**`;
D3's scope is the architecture document and the pure-logic tests).

## Status: DESIGNED — NOT IMPLEMENTED ON DISK

This document describes the notification design that is **frozen by contract** and the
pure rules that have been written as JVM tests. It is **not** a post-implementation
report. As of 2026-11-27 there is **no `platform/notifications/` directory on disk**
in this workspace: the on-disk tree contains only `platform/foreground/`,
`platform/storage/` and the app shell. Every `platform/notifications/**` path below is
therefore a **declared seam** (the file Team D must create), not a citation to existing
code. Where a rule is already backed by an on-disk file, I cite its real path and line
numbers; where it is not, I say so explicitly. No Android runtime behavior is asserted
as measured — see §9 BLOCKED and `ANDROID/CONTRACTS.md` line 117.

Frozen source of truth for this document:
- `ANDROID/CONTRACTS.md` §5 (lines 83–88) — notification contract.
- `ANDROID/CONTRACTS.md` §3 (lines 63–74) — FGS contract (ongoing notification).
- `ANDROID/CONTRACTS.md` §9 (lines 107–111) — permission contract.
- `ANDROID/CONTRACTS.md` §2 (lines 42–61) — coordinator capability interface, event model and the no-fake-success rule.
- `.agents/skills/android-notification-engineering/SKILL.md` §§2–5 (lines 12–39).
- `app/src/main/AndroidManifest.xml` lines 8–11 (permissions), lines 32–36 (internal FGS declaration).
- `platform/foreground/TransferCoordinatorImpl.kt` lines 419–425 (`safeDisplay`/`safeLabel` clipping) and lines 88–93 (`PlatformEvent` shapes consumed by notifications).

---

## 1. Scope and dependency direction

Notifications are an output adapter. They **consume** `PlatformEvent` and
`TransferProgress` from the frozen observable model (`ANDROID/CONTRACTS.md` §1,
lines 5–37; mirrored on disk at `core/api/ContractModels.kt` lines 79–116) and turn
them into `NotificationCompat.Builder` posts. They **never** originate transport work:
every notification action delegates to a `TransferCoordinator` method
(`acceptIncoming`, `rejectIncoming`, `cancel`, `begin`) — the same methods the UI
calls (`ANDROID/API_SURFACE.md` §4.5–§4.8, lines 172–196).

Dependency direction (consistent with `ANDROID/ANDROID_ARCHITECTURE.md` §2.1):
`platform/notifications/**` may import `core/api/**` and Android/Jetpack, but must not
import `application.*`, `feature.*`, or any engine internals. The pure decision logic
(throttle, sanitization, allowlist, transfer-id validation, no-secret assertion) is
kept in **pure Kotlin with zero Android imports** so it is JVM-testable; the Android
`NotificationManager`/`PendingIntent` code is a thin shell around it. Those pure rules
and their tests live in `tests/notifications/` (this agent's ownership); when Team D
lands `platform/notifications/`, the reference implementation there can be replaced
by imports of the production classes with no change to the test cases.

---

## 2. Channels

Two channels are required by `ANDROID/CONTRACTS.md` §5 line 83:

| Channel id | Importance | Carries | Why |
|---|---|---|---|
| `transfer_progress` | `IMPORTANCE_LOW` | Ongoing FGS notification + progress updates | Low importance avoids sound/heads-up spam at up to 5 Hz (contract line 84; skill §2 line 15). |
| `transfer_alerts` | `IMPORTANCE_DEFAULT` | Incoming offer, completion, failure/blocked notices | Needs to be noticeable once, not on every byte. |

Declared seam: `platform/notifications/NotificationChannels.kt` (to be created by Team D).
It must call `createChannel` on Android 8+ (API 26; `minSdk 26`, so the guard is a
formality) at app startup, using the exact ids above. Channel creation belongs in the
app composition root `MainApplication.kt` (owned by Team A per ledger line 60); the
**cross-team seam** is flagged in `ANDROID/ANDROID_ARCHITECTURE.md` §8 item 3. Once a
channel is created its importance cannot be changed programmatically, so the ids and
importances are part of the frozen contract, not a runtime preference.

Status: **NOT IMPLEMENTED** — no channel-creation code exists on disk; the contract
line 83 is the only authority. Channel behavior on a real device is **BLOCKED — no
device** (§9).

---

## 3. Permission flow for Android 13+

`POST_NOTIFICATIONS` is a runtime (dangerous) permission on Android 13 / API 33. The
app declares it at `app/src/main/AndroidManifest.xml` line 11, and the permission
contract (`ANDROID/CONTRACTS.md` §9 lines 107–111) allows exactly four permissions —
`INTERNET`, `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_DATA_SYNC`, `POST_NOTIFICATIONS` —
and forbids contacts, location, microphone, camera, accessibility and broad storage.
No notification feature may widen that set.

Flow (declared design; not on disk):

1. On API < 33, notifications are enabled by manifest declaration; no runtime prompt.
2. On API ≥ 33, request `POST_NOTIFICATIONS` through an Activity Result API from a
   user-initiated screen (Settings or the first user action that needs a notification),
   never from the foreground service or a broadcast.
3. If denied, degrade honestly: no notification is posted, and the UI surfaces
   `FailureCategory.PERMISSION` guidance (`ANDROID/API_SURFACE.md` §4.10). The transfer
   is not faked as running; with the missing-engine seam it is
   `BLOCKED_ENGINE_UNAVAILABLE` anyway (`CONTRACTS.md` line 61;
   `platform/foreground/TransferCoordinatorImpl.kt` lines 298–318).
4. Permission revocation while running: re-check before each post; do not crash or
   retry-loop. Revocation is a UI/permission concern owned by Team I
   (`platform/permissions/**`), not a notification-builder concern.

Declared seam: `platform/notifications/NotificationPermissionGate.kt` (Team D) with a
pure predicate `shouldRequest(apiLevel, alreadyGranted, previouslyDenied)` that is
unit-testable without an Activity. Status: **NOT IMPLEMENTED**; runtime grant/denial
behavior is **BLOCKED — no device** (§9).

---

## 4. Notification kinds and their lifecycle

All four kinds consume the frozen `PlatformEvent`/`TransferProgress` shapes defined at
`ANDROID/CONTRACTS.md` §1 lines 25–37 (on disk at `core/api/ContractModels.kt` lines
97–116) and `TransferStatus` (contract lines 10–21; on disk lines 32–43).

| Kind | Trigger | Channel | Actions |
|---|---|---|---|
| Outgoing (ongoing FGS) | `begin(id)` for a `SEND` transfer | `transfer_progress` | CANCEL, OPEN (OPEN only when `COMPLETED`) |
| Incoming offer | `PlatformEvent.IncomingOffer(id, summary, senderLabel)` | `transfer_alerts` | ACCEPT, REJECT |
| Active transfer | `PlatformEvent.Progress` with `status == ACTIVE` | `transfer_progress` | CANCEL, OPEN |
| Completion | `PlatformEvent.Progress` with `status == COMPLETED`, or terminal `FAILED`/`CANCELLED` | `transfer_alerts` | OPEN (completed only) |

Contract authority:
- Ongoing notification must be posted **before** service promotion and removed on
  stop: `ANDROID/CONTRACTS.md` §3 line 74. The FGS itself is declared internal
  (`android:exported="false"`, `foregroundServiceType="dataSync"`) at
  `app/src/main/AndroidManifest.xml` lines 32–36.
- Incoming offer actions ACCEPT / REJECT and active actions CANCEL / OPEN:
  `ANDROID/CONTRACTS.md` §5 line 87.
- `begin(id)` is the sole UI-to-transport start handle (contract line 50); in the
  current missing-engine state it publishes `BLOCKED_ENGINE_UNAVAILABLE` and returns
  `false` (`platform/foreground/TransferCoordinatorImpl.kt` lines 298–318), so **no
  notification should claim progress for a transfer that never ran**.

Declared seams (Team D): `platform/notifications/TransferNotificationManager.kt`,
`platform/notifications/NotificationActionReceiver.kt`,
`platform/notifications/NotificationContent.kt`. Status: **NOT IMPLEMENTED**; the
on-disk evidence is the contract and the coordinator, not these files. Runtime
posting/cancellation/task-removal behavior is **BLOCKED — no device** (§9).

---

## 5. Progress throttling

Contract: progress updates are throttled to **≤ 5 Hz** and emitted **only on change**
(`ANDROID/CONTRACTS.md` §5 line 84; skill §2 line 15). UI must not expect higher
frequency (`ANDROID/API_SURFACE.md` §4.7).

Pure decision rule (implemented and tested under `tests/notifications/`):

- Minimum interval between two posts for the same transfer id: **200 ms** (5 Hz ⇒
  `1000 / 5 = 200`). A candidate at `t` where `t - lastPostAt < 200 ms` is **rejected**.
- Equality at exactly 200 ms is **allowed** (the boundary is inclusive on the allowed
  side), because "≤ 5 Hz" permits one post per 200 ms window.
- Change-only: a candidate whose `(status, bytesTransferred, bytesTotal)` tuple equals
  the last posted tuple is **rejected** even if the time window has elapsed.
- Anti-starvation: when a changed candidate is rejected purely by time, the latest
  state is retained so that once the window opens the next post carries current
  values rather than an obsolete snapshot. (This is a design decision in the seam;
  the pure predicate only decides allow/reject.)

Declared seam: `platform/notifications/ProgressThrottle.kt`. The decision table is
covered by JVM tests in `tests/notifications/src/ProgressThrottleTest.kt` (§7).

---

## 6. Action security

Contract: every `PendingIntent` uses `FLAG_IMMUTABLE or FLAG_UPDATE_CURRENT`, has an
**explicit component**, and validates action extras on receipt (`ANDROID/CONTRACTS.md`
§5 lines 85–86; skill §2 line 17; permission skill §2 line 17).

Rules (declared design, pure parts tested):

1. **Immutable flags:** all action `PendingIntent`s are built with
   `PendingIntent.getBroadcast(context, requestCode, intent,
   PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)`. No mutable
   flag and no `FLAG_MUTABLE` anywhere in `platform/notifications/**`.
2. **Explicit component:** the intent targets the app's own
   `NotificationActionReceiver` by concrete class name, so it cannot be hijacked by
   another exported receiver. The receiver is **not exported**
   (`android:exported="false"`), consistent with the internal-service policy at
   `app/src/main/AndroidManifest.xml` line 34 and permission skill §2 line 16.
3. **Action allowlist:** only `ACCEPT`, `REJECT`, `CANCEL`, `OPEN` are accepted. Any
   other action string is rejected. The receiver must not derive a coordinator call
   from arbitrary extras.
4. **Transfer-id validation:** the `transferId` extra must be a non-blank, bounded
   string matching the opaque-id shape the coordinator produces (UUID string, see
   `platform/foreground/TransferCoordinatorImpl.kt` line 234). Invalid ids are dropped
   before any coordinator call; they are never parsed into paths or decoded.
5. **Delegation:** an allowed action calls exactly one coordinator method —
   ACCEPT → `acceptIncoming(id)`, REJECT → `rejectIncoming(id)`, CANCEL → `cancel(id)`,
   OPEN → UI/SAF viewer (only when status `COMPLETED` and `verification` non-null,
   `ANDROID/API_SURFACE.md` §4.11). Notification code never opens a socket or a stream.
6. **Extra validation on receipt:** extras are read defensively; a missing or
   wrong-typed extra is treated as invalid input, not as an exception path that could
   leak stack traces into a notification.

Declared seam: `platform/notifications/NotificationActions.kt` (pure allowlist + id
validation) and `platform/notifications/NotificationActionReceiver.kt` (Android shell).
Pure rules are tested in `tests/notifications/src/NotificationActionValidationTest.kt`.

---

## 7. Process recreation and no-secret policy

### Process recreation

The notification layer holds **no transport state**. Sockets and streams die with the
process; the architecture states this explicitly
(`ANDROID/ANDROID_ARCHITECTURE.md` §3.3) and the foreground-service resources report
every still-live transfer as `INTERRUPTED`, never "resumed in place"
(`platform/foreground/TransferServiceResources.kt` lines 19–21). After the process is
recreated, notifications must be rebuilt from persisted metadata
(`TransferRecord`, `ANDROID/CONTRACTS.md` §7 lines 97–101; repository seam at
`platform/foreground/TransferCoordinatorImpl.kt` lines 155–168) via
`TransferCoordinator.history(query)` — never by trusting a stale `PendingIntent` extra.
Declared seam: `platform/notifications/NotificationRestorer.kt`; pure rule
"only rows with a non-terminal status get a progress notification" is tested by
`tests/notifications/src/NotificationActionValidationTest.kt` indirectly through the
action/status mapping, and is **not** a runtime claim. Runtime process-death behavior
is **BLOCKED — no device** (§9).

### No-secret policy

Contract: no secrets or file content in notification text or extras
(`ANDROID/CONTRACTS.md` §5 line 85). The UI-facing model already constrains this:
`displayName` is a safe display name, `destinationLabel` opaque, `detail` secret-free,
`verification` a result label (`core/api/ContractModels.kt` lines 7–17 and 66–78).
The coordinator already clips and strips CR/LF from display text and labels
(`platform/foreground/TransferCoordinatorImpl.kt` lines 419–425). Notification code
must apply a second, independent boundary sanitization:

- strip control characters (including `\n`, `\r`, `\t`, DEL and C0/C1 ranges);
- bound length (e.g. 120 chars for a title, 200 for a body) to avoid overflow and to
  match the coordinator's clipping at lines 421/425;
- reject strings that look like paths or secret-like tokens (absolute `/` or Windows
  drive paths, `content://`/`file://` URIs, UUID-like tokens used as secrets,
  `password=`/`token=`/`code=` key-value patterns, long hex/base64 runs);
- never place file bytes, keys, passphrases, mailbox codes, or private network details
  in text or extras.

Declared seam: `platform/notifications/SafeTitle.kt`. Pure rules are tested in
`tests/notifications/src/SafeTitleSanitizationTest.kt` and the no-secret assertion over
sample payloads is in `tests/notifications/src/NoSecretPayloadTest.kt`.

---

## 8. Test inventory (pure JVM, no device)

All tests live under `tests/notifications/` (this agent's exclusive ownership) and use
JUnit 4 (`junit:junit:4.13.2`, already a `testImplementation` dependency in
`app/build.gradle.kts` line 79). They import no Android classes and make no runtime
claims. For compilation they can be copied/linked into the app's `src/test/kotlin`
source set by the integration lead; I did not edit build files (not my ownership).

| File | Focus |
|---|---|
| `tests/notifications/src/ProgressThrottle.kt` | Pure throttle + change-detection rule under test (reference implementation of contract §5 line 84). |
| `tests/notifications/src/ProgressThrottleTest.kt` | Decision table: >5 Hz rejected, change-only, boundary, reset per id. |
| `tests/notifications/src/SafeTitle.kt` | Pure sanitizer under test (control chars, length, path/secret token rejection). |
| `tests/notifications/src/SafeTitleSanitizationTest.kt` | Sanitization assertions. |
| `tests/notifications/src/NotificationActionValidation.kt` | Pure action allowlist + transfer-id validation under test. |
| `tests/notifications/src/NotificationActionValidationTest.kt` | Allowed/denied actions and id shapes. |
| `tests/notifications/src/NoSecretPayloadTest.kt` | No-secret assertion over representative sample payloads. |
| `tests/notifications/README.md` | Compile instructions and honest status. |

Total: **44 JVM unit tests** (12 progress-throttle, 13 sanitization, 11 action/id
validation, 8 no-secret payload; see README for the enumerated list). None were
executed in this workspace — see §9.

---

## 9. BLOCKED — device and build verification

The following are explicitly **BLOCKED**, not PASS:

1. **No Android device / emulator.** `adb devices` is empty and no AVD image exists
   (`AUDIT/STAGE6_EXECUTION_LEDGER.md` line 18). Therefore channel creation, runtime
   `POST_NOTIFICATIONS` grant/denial, actual notification posting, action taps,
   ongoing-notification lifecycle, task removal and process-death restoration are
   all **unverified**. Per `ANDROID/CONTRACTS.md` line 117, no Android runtime test
   may be claimed without `adb devices` evidence in `ANDROID/DEVICE_TEST_RESULTS.md`
   (owned by Team J, not this agent).
2. **No `platform/notifications/**` implementation on disk.** All production
   notification classes cited in §§2–7 are declared seams, not existing files. Static
   audit of immutability flags/explicit components can only be performed once Team D
   lands those files.
3. **JVM tests not executed here.** There is no `kotlinc` on PATH in this workspace
   and no local JUnit jar; a Gradle 9.9.2 binary exists but no Gradle wrapper and no
   `ANDROID_HOME`/SDK wiring in this session (SDK is at the nonstandard path noted in
   ledger line 19). The test sources are written but **compile/test status is
   UNVERIFIED**; no pass/fail result is asserted. The integration lead or Team J must
   run them with the pinned toolchain (`CONTRACTS.md` §10) and record real output.
4. **Missing engines dominate runtime state.** Stage 4 transit and Stage 5 transfer
   engines are absent (`AUDIT/STAGE6_EXECUTION_LEDGER.md` lines 15–16), so any real
   device run in Stage 6 would observe `BLOCKED_ENGINE_UNAVAILABLE`
   (`CONTRACTS.md` line 61) and no progress notifications. A "notification showed
   progress" claim would be false.

Nothing in this document is a measured runtime result.
