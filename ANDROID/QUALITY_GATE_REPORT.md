# Stage 6 Quality Gate Report — FAIL-CLOSED

Workspace: `/Users/bves/Developer/Projects/wormhole-android-stage6/`
Gate owner: J5 (quality gate, Stage 6 swarm). Exclusive ownership: this file only.
Method: deterministic shell checks against live filesystem; **no result is inferred from absence of evidence**; all runtime gates require `adb devices` evidence and are marked `BLOCKED` when no device is attached.

## Snapshot & partiality notice

- **Primary snapshot UTC: `2026-11-27T18:01:30Z`** (all counts below are from this single atomic command block unless a check is explicitly labelled otherwise).
- Additional observation snapshots: `18:01:13Z` (47 `.kt` files), `18:03:02Z` (48 `.kt` files, 13 `ANDROID/*.md`).
- **Files were actively written by other agents during this audit** (`find . -mmin -10` listed 50+ newly modified files between `17:57:59Z` and `18:01:13Z`; the `.kt` count rose 30 → 47 → 48 during the audit). Every quantitative check is therefore a **partial snapshot**, valid only at the stated instant. Any file written after the snapshot is NOT covered by this report. Re-run is required after all agents finish.
- `adb devices` was empty at `17:59:02Z` and again at `18:01:30Z`.

## Gate summary (verdict semantics: PASS / FAIL / BLOCKED / OUTSTANDING)

| Gate | Name | Verdict | Basis |
|---|---|---|---|
| A | Source generation & module structure | **FAIL** | 48 `.kt` files counted, but manifest references component classes that do not exist on disk |
| B | Manifest permissions, exported components, FGS policy | **FAIL** | Allowed permission set exact; 2 exported components; manifest declares nonexistent classes and omits a required receiver declaration |
| C | Secrets / secret-like tokens | **PASS** | Strict literal and known-token-pattern scans returned no hits |
| D | JVM test harness evidence | **OUTSTANDING** | 9 test files / 271 `@Test`/test-function declarations counted; no compile or test-execution evidence on disk, so no test can be claimed passing |
| E | Required `ANDROID/*.md` documentation | **FAIL** | 12 of 17 required docs present and >20 lines; 5 missing |
| F | Ledger statuses & runtime device gates | **BLOCKED / FAIL** | `adb devices` empty → all runtime gates `BLOCKED`; ledger statuses stale (`PENDING`/`IN_PROGRESS`) relative to files on disk |

**Overall gate: FAIL-CLOSED.** The stage must not be declared complete.

---

## Gate A — Source generation & module structure — **FAIL**

Exact command (snapshot `18:01:30Z`):

```
find . -type f -name '*.kt' | sort | wc -l
find app core data platform -type f -name '*.kt' 2>/dev/null | wc -l
```

Output:

```
48                 # all .kt files in workspace
42                 # .kt files under app/, core/, data/, platform/ (non-test source)
```

Supporting check:

```
for c in application/MainActivity platform/foreground/TransferService platform/sharing/ShareReceiver application/MainApplication; do
  p="app/src/main/kotlin/${c}.kt"; [ -f "$p" ] && echo "FOUND $p" || echo "MISSING $p"
done
```

Output:

```
FOUND app/src/main/kotlin/application/MainActivity.kt
MISSING app/src/main/kotlin/platform/foreground/TransferService.kt
MISSING app/src/main/kotlin/platform/sharing/ShareReceiver.kt
FOUND app/src/main/kotlin/application/MainApplication.kt
```

`find app platform -type f -name '*.kt' | grep -iE 'Service|Receiver|Activity'` showed the actual service implementation is named `platform/foreground/TransferForegroundService.kt` (not `TransferService.kt`) and **no `ShareReceiver` class file exists anywhere**. The manifest (Gate B) declares both missing classes. A manifest referencing absent classes cannot compile → **FAIL**. This is a partial snapshot; a later file could appear, but none was present at snapshot time.

## Gate B — Manifest permissions, exported components, FGS policy — **FAIL**

### B1 Permission set — PASS (sub-check)

Commands:

```
grep -oE 'android:name="android\.permission\.[A-Z_]+"' app/src/main/AndroidManifest.xml | sort -u
python3 -c "import re; s=open('app/src/main/AndroidManifest.xml').read(); s=re.sub(r'<!--.*?-->','',s,flags=re.S); print('\n'.join(re.findall(r'<uses-permission[^>]*>',s)))"
grep -niE 'READ_EXTERNAL_STORAGE|WRITE_EXTERNAL_STORAGE|MANAGE_EXTERNAL_STORAGE|ACCESS_FINE_LOCATION|ACCESS_COARSE_LOCATION|READ_CONTACTS|WRITE_CONTACTS|RECORD_AUDIO|CAMERA|BIND_ACCESSIBILITY' app/src/main/AndroidManifest.xml
```

Output (declared permissions only; comments stripped):

```
<uses-permission android:name="android.permission.INTERNET" />
<uses-permission android:name="android.permission.FOREGROUND_SERVICE" />
<uses-permission android:name="android.permission.FOREGROUND_SERVICE_DATA_SYNC" />
<uses-permission android:name="android.permission.POST_NOTIFICATIONS" />
```

Forbidden-permission grep hit only XML comments at lines 13–14 ("No READ/WRITE_EXTERNAL_STORAGE, ..."), which are not declarations. Declared set == allowed set from `CONTRACTS.md §9` exactly. **B1 PASS.**

### B2 Exported components — FAIL (sub-check)

Command / output:

```
grep -nE '(android:exported|<service|<activity|<receiver|<provider)' app/src/main/AndroidManifest.xml
30:        <service
32:            android:exported="false"
37:        <activity
39:            android:exported="true"
51:        <receiver
53:            android:exported="true">
```

- Service: `android:exported="false"`, `android:foregroundServiceType="dataSync"` — correct per `CONTRACTS §3`.
- Activity: `MainActivity`, exported=true with MAIN/LAUNCHER — expected launcher entry point.
- Receiver: `.platform.sharing.ShareReceiver`, exported=true with SEND/SEND_MULTIPLE `*/*` — expected share sheet.
- **Defect 1:** both the service (`.platform.foreground.TransferService`) and share receiver (`.platform.sharing.ShareReceiver`) classes are absent (Gate A evidence) → unresolved manifest components, build would fail.
- **Defect 2:** `platform/notifications/NotificationActionReceiver.kt:20-24` explicitly states the receiver "must be declared with android:exported=\"false\"" and shows a manifest snippet, but **no `<receiver>` for `NotificationActionReceiver` is present in the manifest**. The SEND/SEND_MULTIPLE exported receiver is the only declared receiver. Notification action broadcasts therefore cannot be delivered; ACCEPT/REJECT/CANCEL/OPEN actions are non-functional as wired.

Command / output confirming the missing declaration:

```
grep -rnE 'BroadcastReceiver|onReceive|android:exported' platform/notifications/NotificationActionReceiver.kt app/src/main/AndroidManifest.xml
platform/notifications/NotificationActionReceiver.kt:143:class NotificationActionReceiver : BroadcastReceiver() {
platform/notifications/NotificationActionReceiver.kt:153:    override fun onReceive(context: Context?, intent: Intent?) {
app/src/main/AndroidManifest.xml:33/40/54: (only three exported= attributes, no NotificationActionReceiver)
```

### B3 FGS policy — PASS (sub-check, static only)

```
grep -n 'foregroundServiceType\|FOREGROUND_SERVICE_TYPE' app/src/main/AndroidManifest.xml platform/foreground/*.kt
app/src/main/AndroidManifest.xml:33: android:foregroundServiceType="dataSync"
platform/foreground/TransferForegroundService.kt:120: CONTRACTS §3: dataSync bitmask
platform/foreground/TransferForegroundService.kt:291/301: ServiceCompat.startForeground(...)
grep -niE 'BOOT_COMPLETED|android.intent.action.VIEW|autoVerify' app/src/main/AndroidManifest.xml
15-16: (comment only — no boot receiver or deep-link filter declared)
```

No boot receiver, no deep links, no forbidden FGS type. Static policy PASS; runtime FGS behavior is **BLOCKED** (Gate F).

**Gate B overall: FAIL** due to B2 defects. Partial snapshot.

## Gate C — Secrets / secret-like tokens — **PASS**

Commands:

```
grep -rnIE '(val|var|const val|String|final String)\s+[A-Za-z_]*(apiKey|secret|password|passphrase|privateKey|accessToken|authToken)[A-Za-z_]*\s*[:=]\s*"[^"]{6,}"' --include='*.kt' --include='*.java' .
grep -rnE '(AKIA[0-9A-Z]{16}|AIza[0-9A-Za-z_-]{35}|ghp_[A-Za-z0-9]{36}|sk-[A-Za-z0-9]{32,}|-----BEGIN)' --include='*.kt' --include='*.java' --include='*.xml' --include='*.properties' .
```

Both outputs:

```
NO_SECRET_LITERAL_ASSIGNMENTS
NO_KNOWN_TOKEN_PATTERNS
```

A broader keyword grep produced only benign hits: MIME parser `isMimeToken` identifiers in `platform/sharing/*.kt`, secret-key **denylists** in `platform/permissions/IntentSanitizer.kt:51-54` and `data/preferences/SettingsStore.kt:196`, sanitizer logic in `TransferNotificationBuilder.kt:134`, and test fixtures containing strings like `"../../secret"` / `"secret-token"` used to assert rejection. No credential, key, or provider token literal found. **PASS** (static scan only; partial snapshot).

## Gate D — JVM test harness evidence — **OUTSTANDING**

Commands / outputs:

```
find tests -type f \( -name '*.kt' -o -name '*.java' \) | sort | wc -l
9
```

```
tests/foreground-service/ForegroundServicePolicyTest.java
tests/network-monitoring/NetworkMonitoringPolicyTest.java
tests/notifications/src/ProgressThrottle.kt
tests/notifications/src/ProgressThrottleTest.kt
tests/notifications/src/SafeTitle.kt
tests/process-death/ProcessDeathRecoveryTest.kt
tests/sharing/ShareIntentValidationTest.java
tests/storage/SafeNameAndUriPolicyTest.kt
tests/storage/TestSafeName.kt
```

Test-function/@Test declaration counts per file (grep `@...|fun ...(|void ...(`):

```
ForegroundServicePolicyTest.java: 53
NetworkMonitoringPolicyTest.java: 46
ProgressThrottle.kt: 2
ProgressThrottleTest.kt: 13
SafeTitle.kt: 4
ProcessDeathRecoveryTest.kt: 26
ShareIntentValidationTest.java: 64
SafeNameAndUriPolicyTest.kt: 50
TestSafeName.kt: 11
TOTAL: 271 candidate declarations (includes helper funcs; not a verified executed-test count)
```

**Gate D verdict: OUTSTANDING.** The harnesses exist as source, but:

```
find . -type f \( -name '*.log' -o -name '*gate*report*' -o -name '*.class' -o -name '*.apk' \) | sort
(no output)
ls -la gradlew gradle/wrapper
NO_GRADLE_WRAPPER
```

There is **no compiled class, no test report, no build log, and no Gradle wrapper** in the workspace. No JVM test has been demonstrated to run. Presence of test source is not evidence of passing tests; per the fail-closed rule this gate cannot be `PASS`. Partial snapshot — harness files were still being added during the audit.

## Gate E — Required `ANDROID/*.md` documentation — **FAIL**

Command (per-doc presence and line count, snapshot `18:01:30Z`):

```
for f in ANDROID/*.md; do printf '%s: %s lines, %s bytes\n' "$f" "$(wc -l < "$f")" "$(wc -c < "$f")"; done
```

Output (12 present, all >20 lines):

```
ANDROID/ANDROID_ARCHITECTURE.md: 205 lines, 25848 bytes
ANDROID/API_SURFACE.md: 292 lines, 19955 bytes
ANDROID/APPLICATION_LIFECYCLE.md: 140 lines, 12987 bytes
ANDROID/CONTRACTS.md: 117 lines, 6697 bytes
ANDROID/DEPENDENCY_SECURITY.md: 95 lines, 10559 bytes
ANDROID/FILE_SELECTION_AND_DESTINATIONS.md: 116 lines, 13876 bytes
ANDROID/FOREGROUND_TRANSFER_SERVICE.md: 281 lines, 16221 bytes
ANDROID/NETWORK_MONITORING.md: 194 lines, 11651 bytes
ANDROID/NOTIFICATION_ARCHITECTURE.md: 297 lines, 17704 bytes
ANDROID/PROCESS_DEATH_AND_RECOVERY.md: 73 lines, 13964 bytes
ANDROID/STORAGE_ACCESS_FRAMEWORK.md: 135 lines, 16833 bytes
ANDROID/TRANSFER_PERSISTENCE.md: 227 lines, 14824 bytes
```

Required-doc inventory check (17 names derived from ledger §2 `DOC-01..17` and Team J/I ownership in `AUDIT/STAGE6_EXECUTION_LEDGER.md:68-69`):

```
MISSING_ANDROID/DEVICE_TEST_RESULTS.md
MISSING_ANDROID/KNOWN_LIMITATIONS.md
MISSING_ANDROID/PERFORMANCE_RESULTS.md
MISSING_ANDROID/PERMISSION_MODEL.md
MISSING_ANDROID/SECURITY_REVIEW.md
PRESENT_OK_ANDROID/ANDROID_ARCHITECTURE.md (205)
PRESENT_OK_ANDROID/API_SURFACE.md (292)
PRESENT_OK_ANDROID/APPLICATION_LIFECYCLE.md (140)
PRESENT_OK_ANDROID/CONTRACTS.md (117)
PRESENT_OK_ANDROID/DEPENDENCY_SECURITY.md (95)
PRESENT_OK_ANDROID/FILE_SELECTION_AND_DESTINATIONS.md (116)
PRESENT_OK_ANDROID/FOREGROUND_TRANSFER_SERVICE.md (281)
PRESENT_OK_ANDROID/NETWORK_MONITORING.md (194)
PRESENT_OK_ANDROID/NOTIFICATION_ARCHITECTURE.md (297)
PRESENT_OK_ANDROID/PROCESS_DEATH_AND_RECOVERY.md (73)
PRESENT_OK_ANDROID/STORAGE_ACCESS_FRAMEWORK.md (135)
PRESENT_OK_ANDROID/TRANSFER_PERSISTENCE.md (227)
```

5 of 17 required docs missing → **FAIL** (partial snapshot; docs agents were still writing — 12 files existed at `18:01:13Z` and 13 at `18:03:02Z`, so at least one more appeared after the primary snapshot; a re-check is mandatory after all agents finish). No template-content verification was possible for missing files; present files are >20 lines but their content quality is not independently certified by this gate.

## Gate F — Ledger statuses & runtime device gates — **BLOCKED / FAIL**

### F1 Runtime gates — BLOCKED (all of them)

Commands:

```
which adb
adb devices
adb devices >/dev/null 2>&1; echo "rc=$?"
```

Output:

```
/opt/homebrew/bin/adb
List of devices attached
(empty — no device lines)
adb_rc=0
```

Per `CONTRACTS.md` line 117 and ledger §0/§24, **every Android-runtime gate is `BLOCKED — no device`**: foreground service start/promotion, Doze/background execution, process death & restore, SAF picker flows, URI grant revoke handling, notification display/channel behavior, share-sheet delivery, network callback transitions, and on-device performance. None of these may be recorded `PASS`. No `ANDROID/DEVICE_TEST_RESULTS.md` exists to supply contrary evidence.

### F2 Ledger status consistency — FAIL

Command:

```
wc -l AUDIT/STAGE6_EXECUTION_LEDGER.md
grep -nE '\| (PENDING|IN_PROGRESS|...|REJECTED_BY_REVIEW) \|' AUDIT/STAGE6_EXECUTION_LEDGER.md
```

Output (line count 74; representative rows at snapshot `18:01:30Z`):

```
36: ENV-01 VERIFIED
37: ENV-02 VERIFIED
38: MATRIX-01 VERIFIED
39: IFACE-01 IN_PROGRESS
40: A1–A5 PENDING
41: B1–B5 PENDING
42: C1–C5 PENDING
43: D1–D5 PENDING
44: E1–E5 PENDING
45: F1–F5 PENDING
46: G1–G5 PENDING
47: H1–H5 PENDING
48: I1–I5 PENDING
49: J1–J5 PENDING
50: DOC-01..17 PENDING
51: GATE-A..F PENDING
52: FINAL-01 PENDING
```

Teams A–J, DOC-01..17, GATE-* and FINAL-01 are still `PENDING`/`IN_PROGRESS` even though 42 non-test Kotlin files and 12+ docs are on disk. Ledger evidence column does not reflect current reality. A fail-closed gate cannot accept stale status accounting → **FAIL**. (This report is itself the GATE-* evidence; the coordinator must update the ledger after all agents finish.)

### F3 Engine-availability fail-closed check — PASS (static sub-check)

```
grep -rn 'BLOCKED_ENGINE_UNAVAILABLE\|EngineUnavailableException' --include='*.kt' . | head -20
```

Hits in `core/api/TransferEngineGateway.kt`, `core/api/ContractModels.kt`, `app/src/main/kotlin/application/dependency/UnavailableImplementations.kt`, `AppContainer.kt`, `CoordinatorProvider.kt`, and `ProcessDeathRecovery.kt` confirm the typed unavailable path is present in source. Static policy PASS; runtime behavior of the coordinator remains unverified (no JVM test execution, Gate D) and is therefore not claimed.

**Gate F overall: FAIL (ledger) + BLOCKED (all runtime gates).**

---

## Exact command inventory (all commands run by J5)

1. `pwd && date -u '+%Y-%m-%dT%H:%M:%SZ' && ls -la`
2. `cat app/src/main/AndroidManifest.xml`
3. `find . -name '*.gradle.kts' -type f | sort` ; `cat app/build.gradle.kts`
4. `which adb || echo "adb NOT on PATH"` ; `adb devices 2>&1` ; `adb devices >/dev/null 2>&1; echo "rc=$?"`
5. `grep -n 'android:exported' app/src/main/AndroidManifest.xml` ; `grep -nE '<(service|activity|receiver|provider|activity-alias)' ...`
6. `grep -niE 'BOOT_COMPLETED|android.intent.action.VIEW|autoVerify' ...` ; `grep -n 'foregroundServiceType\|FOREGROUND_SERVICE_TYPE' ...`
7. `find . -type f -mmin -10 | sort | head -50`
8. Broad secret keyword grep over `*.kt/*.java/*.xml/*.properties/*.kts` with comment/documentation exclusions
9. `find . -type f -name '*.kt' | sort | wc -l` ; `find app core data platform -type f -name '*.kt' 2>/dev/null | wc -l`
10. `grep -oE 'android:name="android\.permission\.[A-Z_]+"' ... | sort -u`
11. `find tests -type f \( -name '*.kt' -o -name '*.java' \) | sort | wc -l` ; per-file test-declaration counts
12. `for f in ANDROID/*.md; do printf ... wc -l/wc -c; done`
13. `grep -nE '\| (PENDING|IN_PROGRESS|...) \|' AUDIT/STAGE6_EXECUTION_LEDGER.md`
14. `grep -niE '<forbidden permissions>' app/src/main/AndroidManifest.xml`
15. Strict secret-literal regex grep and known token pattern grep over sources
16. `find . -type f \( -name '*.log' -o -name '*gate*report*' -o -name '*.class' -o -name '*.apk' \) | sort` ; `ls -la gradlew gradle/wrapper`
17. Python comment-stripping permission decoder and component/intent-filter extractor
18. Component-class existence loop; `find app platform -type f -name '*.kt' | grep -iE 'Service|Receiver|Activity'`
19. `grep -rnE 'BroadcastReceiver|onReceive|android:exported' ...`
20. `grep -rn 'startForeground\|FOREGROUND_SERVICE_TYPE_DATA_SYNC\|POST_NOTIFICATIONS' platform/foreground/*.kt`
21. `grep -rn 'BLOCKED_ENGINE_UNAVAILABLE\|EngineUnavailableException' --include='*.kt' .`

Files read: `AUDIT/STAGE6_EXECUTION_LEDGER.md`, `ANDROID/CONTRACTS.md`, `app/src/main/AndroidManifest.xml`, `app/build.gradle.kts`.

## Required actions before any FINAL-01 declaration

1. Fix manifest component/class mismatches (`TransferService`, `ShareReceiver`) or correct manifest to the actual class names; declare `NotificationActionReceiver` with `exported="false"`.
2. Add the 5 missing required `ANDROID/*.md` docs.
3. Produce actual compile/test evidence (Gradle wrapper + build/test log) or keep Gate D `OUTSTANDING`.
4. Update ledger statuses from `PENDING`/`IN_PROGRESS` to evidence-backed `VERIFIED`/`BLOCKED` values.
5. Re-run every check in this report at a new snapshot after all agents finish — all current results are partial snapshots taken while other agents were writing.
6. Keep every device-dependent gate `BLOCKED — no device` until `adb devices` lists a real device and `ANDROID/DEVICE_TEST_RESULTS.md` contains matching evidence.
