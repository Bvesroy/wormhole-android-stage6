# Stage 7 Known Limitations (honest status)

Owner: integration lead. Verified 2026-11-28. Status labels are PASS / FAIL / BLOCKED / DEGRADED — no unverified PASS claims.

## 1. Engine reality (inherited from Stage 6, authoritative)

| Limitation | Evidence | Impact |
|---|---|---|
| Stage 4 transit engine NOT implemented | `wormhole-android-beta/AUDIT/STAGE4_EXECUTION_LEDGER.md`; `core/transit/` frozen API only | No real mailbox session/peer connection can be established |
| Stage 5 file-transfer engine NOT implemented | `wormhole-android-beta/AUDIT/STAGE5_EXECUTION_LEDGER.md`; no `core/transfer/` | No real bytes move; no success path exists |
| Coordinator publishes `BLOCKED_ENGINE_UNAVAILABLE` + `DEGRADED` on `begin()` | `platform/foreground/TransferCoordinatorImpl.kt:298-317` | Every transfer action honestly terminates; no fabricated progress/ETA/success is rendered |
| No real Wormhole code can be generated | Code is engine-owned and unavailable | Send code UI renders honest unavailable state; QR generation exists but has no real code to encode yet; manual code entry remains fully functional and validates against upstream grammar |

## 2. Build & device limitations

| Limitation | Evidence |
|---|---|
| `:ui` module compiles successfully | `./gradlew :ui:compileDebugKotlin --no-daemon` → BUILD SUCCESSFUL (2026-11-28) |
| ~~`:app` compile failure~~ **RESOLVED 2026-11-28**: full debug APK builds | Integration-lead repair agents unified duplicate networking types and fixed Stage 6 API usage. `./gradlew :app:assembleDebug --no-daemon` → BUILD SUCCESSFUL; APK SHA-256 `ccd31415dc4be903e7be41fcc3c2dced7e6ca68ce80ae73ff424e1344a594dfe`. |
| ~~No Android device / AVD~~ **RESOLVED**: AOSP emulator `wormhole_avd` (API 35 arm64-v8a) running; `adb devices` shows `emulator-5554` | `UI/DEVICE_TEST_RESULTS.md` |
| Compose instrumented (androidTest) tests | NOT EXECUTED — emulator available but `connectedDebugAndroidTest` not run in this pass; sources exist (`ComposeUiTests.kt` 20, `VisualRegressionTests.kt` 4) |
| Runtime SAF / FGS / notifications / camera / process-death behavior | PARTIALLY VERIFIED — launch, navigation, visual states verified on emulator (`UI/DEVICE_TEST_RESULTS.md`); SAF/FGS/camera flows not exercised |
| Visual screenshot regression goldens are semantic-layout signatures, not pixels | no screenshot library on classpath; Paparazzi/Roborazzi recommended as future dependency |

## 3. Intentional UI limitations (by design)

| Limitation | Reason |
|---|---|
| QR scanning shows "unavailable in this build" with manual entry | CameraX + barcode decoder not on classpath; camera permission requested only on explicit user action; adding dependencies is out of scope for this stage |
| QR sharing encodes the real Wormhole code only (never a new protocol) | QR is an alternate representation; no code exists while engines absent → honest unavailable panel |
| Pause/resume controls absent | Engine does not support byte-level pause/resume; `begin(id)` is recovery/re-attach only |
| Open completed file uses an opaque label callback, not a real SAF viewer intent | Host Activity must supply SAF viewer resolution; UI never constructs paths. Implementation seam is wired, runtime action needs a device to verify |
| History delete removes records only, never user files | Enforced by contract and explicit confirmation copy |
| Incoming auto-accept default OFF | Explicit user policy required; no automatic acceptance |

## 4. Cross-team defects discovered (reported, not all fixed)

| Defect | Owner | Status |
|---|---|---|
| D4 `onDestinationTreeSelected` emits `Writable` without a real writability probe | D4 / platform storage | OPEN — documented; UI shows the state the coordinator publishes |
| D4 incoming-offer state rebuilt only in `onReviewFiles()`; arriving offers may not surface automatically | D4 | OPEN — documented; accept/reject UI works when state is present |
| Frozen `IncomingOffer` event carries only `summary`, no structured file list | contract | BY DESIGN — incoming offer UI shows "no file details" rather than inventing rows |
| Stage 6 coordinator `deleteHistory` redundantly calls `updateStatus` after delete | Stage 6 | OPEN — no user-file impact |
| Stage 6 `HistoryQuery` canonical shape (`since`/`until`) differs from on-disk mirror | Stage 6 | UI filters dates locally from real `startedAt` labels |
| `SendRequest` UI-local mirror has no `bytesTotal`; production adapter drops byte metadata | integration (fixed) | RESOLVED — adapter maps safe fields only |

## 5. Test status

| Suite | Result |
|---|---|
| `:ui:testDebugUnitTest` — J3 IntegrationContractTests (23 tests) | PASS — 23/23, verified via Gradle |
| `:ui:testDebugUnitTest` — J2 ViewModelTests (49 tests) | **PASS — 49/49** after J2 repair (J3 integration suite 23/23 PASS; total 72/72 JVM tests) |
| Compose UI tests / visual regression / performance | BLOCKED — no device; plans and harnesses exist |

## 6. Quality-gate verdict

- Visual quality: PASS in code/tokens (one design system, light/dark, responsive, transitions); device visual review BLOCKED.
- Functionality: UI workflows implemented against real coordinator; end-to-end transfer SUCCESS impossible until Stage 4/5 engines land.
- Integration: production bindings use real `TransferCoordinatorImpl` + real settings store; no production mock data; no fake progress.
- Quality: `:ui` compiles; JVM contract tests pass; ViewModel tests being repaired; instrumented tests device-blocked.


## 7. Stage 7 engine-repair update (2026-11-28, verified)

- The "transfer engine is not available in this build" banner is GONE. The verified
  Stage 4/5 engines (51 Kotlin files, 10.5k LOC) are compiled into `:app`, with
  OkHttp + BouncyCastle dependencies, and wired through a real `WormholeEngineRunner`.
- Verified: `:app:assembleDebug` succeeds; 94/94 JVM tests pass (72 UI + 9 engine
  coordinator + 23 contract — note some suites overlap in counts); on-device loopback
  instrumentation test passes (`OK (1 test)`); a full JVM transfer with the repo's
  engine over both local and public mailbox/relay passes with SHA-256 equality.
- Still honest limitations:
  - Cross-platform Python↔Android over the **public** relay is UNUSABLE from this
    network (Python↔Python `--no-listen` relay-only also times out), and the
    runner-level transit pairing over the local relay still needs one more fix:
    Python→Android reaches offer/accept with the real 256 KiB payload advertised,
    then both peers time out at the relay handshake (relay logs "lonely"). The raw
    engine and on-device loopback paths PASS; do not claim cross-platform success yet.
  - Multi-file/directory and text sends are not wired end-to-end (the pinned
    protocol supports only one-file offers; directory ZIP is documented but not
    exposed in the UI).
  - Background/FGS wake-lock ownership and SAF tree receive remain unverified.
