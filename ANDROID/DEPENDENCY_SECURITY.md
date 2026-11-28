# Stage 6 Dependency Security Note

Owner: agent I3 (Team I, permissions & security). Exclusive ownership of this file.
Contract anchor: `ANDROID/CONTRACTS.md` §10 (Build contract); baseline: `AUDIT/STAGE6_EXECUTION_LEDGER.md` §0.

Status of this document: **written from contract + on-disk declarations + prior-stage verified evidence. No dependency scan was executed in this stage.** All scan/verification commands below are `PLANNED / UNEXECUTED` unless explicitly marked verified.

---

## 1. Verified facts (from prior stages / on-disk files)

| Fact | Evidence | Status |
|---|---|---|
| Gradle 9.9.2, AGP 8.7.x, Kotlin 2.0.21 are the frozen build contract | `ANDROID/CONTRACTS.md` §10, line 115 | VERIFIED (contract) |
| Root build declares AGP `8.7.3`, Kotlin `2.0.21`, Compose compiler plugin `2.0.21`, Room `2.6.1` | `build.gradle.kts` lines 7–10 | VERIFIED (declaration, not resolution) |
| App module declares Compose BOM `2024.10.01`, core-ktx `1.13.1`, lifecycle `2.8.6`, activity-compose `1.9.3`, Room `2.6.1`, coroutines `1.8.1`, JUnit `4.13.2`, androidx.test ext junit `1.2.1`, espresso `3.6.1` | `app/build.gradle.kts` lines 65–100 | VERIFIED (declaration, not resolution) |
| Repository resolution is `google()` then `mavenCentral()` with `FAIL_ON_PROJECT_REPOS` | `settings.gradle.kts` lines 5–19 | VERIFIED (declaration) |
| Maven Central and Google Maven reachable (HTTP 200 for AGP 8.7.3 POM) | `AUDIT/STAGE6_EXECUTION_LEDGER.md` §0 line 20 | VERIFIED |
| **BC 1.81 was quarantined; BC 1.87 pinned** in Stage 2 | `wormhole-android-beta/artifacts/stage2_gate_report.md` line 29: "BC 1.87 pinned (I4 OSV: 0 advisories); BC 1.81 removed from classpath (5 advisories, 2 CRITICAL)"; `wormhole-android-beta/AUDIT/STAGE2_EXECUTION_LEDGER.md` line 47: SEC-01 "Remove BC 1.81 jars — VERIFIED — `artifacts/toolchain/quarantine-vulnerable/`"; quarantine directory contains `bcprov-jdk18on-1.81.jar` and `bcutil-jdk18on-1.81.jar`; `libs/` holds only BC 1.87 + Kotlin 2.0.21 stdlib jars (`CRYPTOGRAPHY/SECURITY_REVIEW.md` S-14 CLOSED 2026-11-27) | VERIFIED (Stage 2, upstream repo) |
| BC 1.81 OSV detail: 5 advisories, 2 CRITICAL — CVE-2025-14813, CVE-2026-8763 (CRITICAL), CVE-2026-0636, CVE-2026-5598, CVE-2026-13506; BC 1.87 → `{"vulns":[]}` | `wormhole-android-beta/notes2/team_g/G5_dependency_security.md` lines 33–36 | VERIFIED (Stage 2 OSV queries, 2026-11-27) |

**Important scoping note:** the BC 1.81 → 1.87 fact is a **Stage 2 JVM crypto-core toolchain** result (`artifacts/toolchain/`). The Stage 6 Android app build declares **no Bouncy Castle dependency** in `app/build.gradle.kts`; this note carries the Stage 2 fact forward as a pinned-version precedent and a "do not regress" rule, not as a claim that BC is currently on the Android dependency graph. If a future module adds BC, it MUST pin 1.87 and MUST NOT stage 1.81.

---

## 2. Pinned versions (contract + declared)

All versions below are **exact pins** (no dynamic/`+` versions anywhere in the declarations).

| Component | Pin | Source |
|---|---|---|
| Gradle | 9.9.2 | `CONTRACTS.md` §10; `build.gradle.kts` `GRADLE_VERSION` (wrapper properties not yet present — see §5 outstanding) |
| Android Gradle Plugin | 8.7.3 (8.7.x line) | `build.gradle.kts` line 7; POM reachability confirmed in ledger §0 |
| Kotlin (Android plugin + Compose plugin) | 2.0.21 | `build.gradle.kts` lines 8–9 |
| Compose compiler plugin | 2.0.21 (Kotlin 2.0 compat; `kotlinCompilerExtensionVersion` intentionally omitted) | `app/build.gradle.kts` lines 51–54 |
| Compose BOM | 2024.10.01 (Google Maven) | `app/build.gradle.kts` line 67 — BOM governs `ui`, `ui-tooling-preview`, `material3`, `ui-tooling` |
| Room | 2.6.1 (plugin + runtime + ktx + compiler) | `build.gradle.kts` line 10; `app/build.gradle.kts` lines 84–86 |
| androidx.core:core-ktx | 1.13.1 | `app/build.gradle.kts` line 71 |
| androidx.lifecycle:* | 2.8.6 | `app/build.gradle.kts` lines 72–75 |
| androidx.activity:activity-compose | 1.9.3 | `app/build.gradle.kts` line 76 |
| kotlinx-coroutines (android/core/test) | 1.8.1 | `app/build.gradle.kts` lines 91–92, 98 |
| junit | 4.13.2 | `app/build.gradle.kts` line 97 |
| androidx.test.ext:junit | 1.2.1 | `app/build.gradle.kts` line 99 |
| espresso-core | 3.6.1 | `app/build.gradle.kts` line 100 |
| Bouncy Castle (Stage 2 precedent, NOT currently an Android dep) | 1.87 only; 1.81 quarantined | Stage 2 evidence in §1 |

"Compose/Room/coroutines latest resolvable from Google Maven" is interpreted as: the **latest versions available at contract freeze** are captured as exact pins above; they are NOT dynamic. Google Maven is the first repository in both `pluginManagement` and `dependencyResolutionManagement`; `mavenCentral()` is the fallback for non-AndroidX artifacts (coroutines, JUnit, BC). Precision of "latest resolvable" has **not** been re-checked in this stage — see §5.

---

## 3. Supply-chain risks

1. **Unverified transitive versions — OUTSTANDING.** Direct pins do not pin the full graph. Compose BOM 2024.10.01, lifecycle 2.8.6, Room 2.6.1, and androidx.test each pull transitive AndroidX artifacts whose resolved versions are **unknown until dependency resolution runs**. No `./gradlew dependencies` output exists in this stage. Treat every transitive version as UNVERIFIED.
2. **Maven Central vs Google Maven split.** AndroidX/AGP artifacts come from `google()`; coroutines, JUnit, Espresso transitive deps and any Bouncy Castle artifact come from `mavenCentral()`. A package present in both repos (or served with different metadata) resolves from the first declared repo; `FAIL_ON_PROJECT_REPOS` prevents module-level overrides. No artifact-verification (checksum/signature pinning) is configured in `settings.gradle.kts` — OUTSTANDING.
3. **No dynamic versions allowed.** No `+`, `latest.release`, or version ranges may be introduced in `build.gradle.kts`, `settings.gradle.kts`, or any future module build file. Any new dependency MUST be an exact pin with a justification comment and a re-check against OSV/CVE data before merge.
4. **Vulnerable-version regression risk (BC).** Stage 2 proved 1.81 is genuinely vulnerable (matching published SHA-256) and quarantined it; 1.87 is clean on OSV. Do not reintroduce 1.81 or any version below 1.87 into `artifacts/toolchain/libs/` or any Android module. Note scanners flag by version, not reachable code path, so an advisory on BC 1.87 appearing later must be triaged, not silently ignored.
5. **Wrapper pin not yet on disk.** `gradle/wrapper/gradle-wrapper.properties` is owned by the integration lead and was absent at time of writing (§5). Until it exists and matches `GRADLE_VERSION = 9.9.2`, the Gradle distribution itself is an unverified pin.
6. **No build resolution yet.** With no dependency graph resolved, no CVSS/CVE results exist for Stage 6 — **no CVE findings are claimed in this document** beyond the verified Stage 2 BC facts cited above.

---

## 4. Verification command plan (PLANNED / UNEXECUTED)

These are **planned** commands. None were run in this stage; there is no captured output and no build resolution as of this writing.

| # | Command | Purpose | Status |
|---|---|---|---|
| V1 | `./gradlew --version` | Confirm Gradle distribution = 9.9.2 (after wrapper properties land) | PLANNED / UNEXECUTED |
| V2 | `./gradlew :app:dependencies --configuration releaseRuntimeClasspath` | Resolve full graph; record exact transitive versions; diff against §2 pins | PLANNED / UNEXECUTED |
| V3 | `./gradlew :app:dependencies --configuration debugRuntimeClasspath` | Same for debug (ui-tooling inclusion) | PLANNED / UNEXECUTED |
| V4 | `./gradlew :app:dependencyInsight --dependency bouncycastle --configuration releaseRuntimeClasspath` | Prove BC absent OR pinned 1.87 (never 1.81) | PLANNED / UNEXECUTED |
| V5 | `./gradlew :app:dependencyInsight --dependency kotlinx-coroutines --configuration releaseRuntimeClasspath` | Confirm coroutines 1.8.1 and no stray dynamic upgrade | PLANNED / UNEXECUTED |
| V6 | OWASP dependency-check Gradle plugin (`./gradlew dependencyCheckAnalyze`) — **if available/configured** | CVE scan of resolved artifacts; requires a plugin pin decision first | PLANNED / UNEXECUTED (plugin not present, not configured) |
| V7 | `gradle-versions-plugin` (`./gradlew dependencyUpdates`) — **if available/configured** | Detect outdated pins; findings are advisory only, pins do not auto-change | PLANNED / UNEXECUTED (plugin not present, not configured) |
| V8 | OSV exact-version queries (`POST https://api.osv.dev/v1/query`) for every resolved artifact | Replicate the Stage 2 G5 methodology against Stage 6 graph | PLANNED / UNEXECUTED |
| V9 | `shasum -a 256` on any locally staged jar vs published `.sha256` | Artifact integrity (Stage 2 precedent for BC 1.81/1.87) | PLANNED / UNEXECUTED |

No V-command has been executed; therefore no scanner output, no CVE list, and no "clean" conclusion is asserted here.

---

## 5. Outstanding (must close before any dependency-security PASS claim)

- **OUTSTANDING-1:** No dependency scan executed in Stage 6. No build resolution (`./gradlew dependencies`) has run; transitive versions are unverified. (Task explicitly requires this be marked outstanding.)
- **OUTSTANDING-2:** `gradle/wrapper/gradle-wrapper.properties` absent — Gradle 9.9.2 distribution pin unverified on disk (integration lead ownership).
- **OUTSTANDING-3:** "Latest resolvable from Google Maven" for Compose BOM / Room / coroutines was asserted at contract freeze and not re-validated this stage; run V7 (or an equivalent metadata check) when a build is available.
- **OUTSTANDING-4:** dependency-check / gradle-versions-plugin not configured; V6/V7 cannot run as-is. A plugin pin + owner decision is required.
- **OUTSTANDING-5:** Repository artifact verification (checksum/signature pinning) not configured in `settings.gradle.kts`.
- **OUTSTANDING-6:** No Android device/emulator (`STAGE6_EXECUTION_LEDGER.md` §0) — runtime dependency behavior (e.g. R8 shrinking, DEX method count for BC if reintroduced) cannot be measured; such gates remain BLOCKED — no device.

---

## 6. Conclusion

Pinned direct versions are declared and consistent with `CONTRACTS.md` §10, and no dynamic versions are present in the declarations. The only externally verified security fact carried into this note is the Stage 2 BC 1.81 quarantine / 1.87 pin. **The Stage 6 dependency graph itself is unscanned and unresolved; this document records that as outstanding and makes no CVE claims for Stage 6.**
