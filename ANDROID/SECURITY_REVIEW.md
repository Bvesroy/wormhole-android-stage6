# Stage 6 Security Review — Native Android Platform Integration

Reviewer: Stage 6 swarm, agent I2 (security auditor). Date: 2026-11-27.
Scope: `ANDROID/CONTRACTS.md` §§3–9, `app/src/main/AndroidManifest.xml` as written by Team A, and every implementation file present on disk at review time.
Method: **static source review only.** No device, no emulator, no runtime tests were executed (ledger §0: `adb devices` empty). Nothing in this document claims an observed runtime result. Findings cite exact file:line evidence. Fixes outside this file's ownership are described for the owning agent; this reviewer edited only `ANDROID/SECURITY_REVIEW.md`.

---

## 1. Executive summary

The permission set is contract-clean (exactly four permissions, no forbidden ones), URI handling is consistently opaque, notification `PendingIntent`s are immutable and explicit, and there is no fake-success path. However, the review found **three high-severity manifest/implementation integration defects**: (a) the manifest's declared component names do not match the classes that exist on disk, so the exported/inventory assumptions in the task brief are not true of the built artifact; (b) `MainActivity` is exported with a MAIN/LAUNCHER filter **and** blindly forwards any `ACTION_SEND` intent it receives — including all extras — to a hard-coded share-intake component, creating an unvalidated intent-bridge surface; (c) `NotificationActionReceiver` is neither declared in the manifest nor wired to the actions/extras the notification builder emits, so the receiver's validation boundary is dead code while notification actions target a service whose `onStartCommand` accepts an extra key the builder never writes. These are name/wiring faults with concrete security consequences (dead fail-closed boundary; unvalidated forwarding), not merely cosmetic. Medium/low findings concern bundle forwarding, temp-file cleanup on process death, and `allowBackup`/release hardening.

---

## 2. Exported-component inventory (as declared on disk)

Source: `app/src/main/AndroidManifest.xml` (64 lines).

| # | Component (manifest `android:name`) | Kind | `exported` | Intent filters | Reachable from other apps? |
|---|---|---|---|---|---|
| 1 | `.application.MainActivity` | Activity | `true` (line 39) | `MAIN` + `LAUNCHER` (lines 41–44) | Yes — launcher, and any app can `startActivity` with an explicit or implicit MAIN intent |
| 2 | `.platform.foreground.TransferService` | Service | `false` (line 32) | none | No — app-internal only |
| 3 | `.platform.sharing.ShareReceiver` | BroadcastReceiver | `true` (line 53) | `SEND`, `SEND_MULTIPLE`, `DEFAULT`, `mimeType */*` (lines 54–59) | Yes — share sheet; any app can broadcast to it |

**Declared but absent on disk:**
- `.platform.foreground.TransferService` — no such class. The service implementation is `TransferForegroundService` (`platform/foreground/TransferForegroundService.kt:113`) in package `io.wormhole.android.platform.foreground`, while the manifest resolves `.platform.foreground.TransferService` against namespace `com.wormhole.android` → `com.wormhole.android.platform.foreground.TransferService` (manifest lines 27–33; class kdoc lines 34–48).
- `.platform.sharing.ShareReceiver` — no such class in `platform/sharing/`.
- `.application.MainActivity` in the manifest resolves to `com.wormhole.android.application.MainActivity`, but the class on disk is `io.wormhole.android.application.MainActivity` (`app/src/main/kotlin/application/MainActivity.kt:3,137`; kdoc lines 29–37).

**Referenced but not declared in the manifest:**
- `NotificationActionReceiver` (`platform/notifications/NotificationActionReceiver.kt:142`) — its own header requires `<receiver android:exported="false">` with no filter (lines 19–31), but no such declaration exists in the manifest.
- `ShareIntakeActivity` — referenced as a hard-coded class-name string in `MainActivity.kt:65-66`; no class file and no manifest declaration exist.

**Task brief vs. disk:** The brief describes “TransferForegroundService exported=false; NotificationActionReceiver exported=false; ShareIntakeActivity exported=true with intent filters.” None of those three declarations exist on disk. The only exported components are `MainActivity` and `ShareReceiver`. This review reports the **disk manifest** and flags the mismatch as findings H-1/H-3; it does not assume unwritten declarations are present.

---

## 3. Intent-validation boundaries

| Boundary | Evidence | Assessment |
|---|---|---|
| FGS start actions | `ForegroundServiceController.kt:81-86` allowlists START/CANCEL/STOP and rejects blank id; buildIntent sets explicit component + package (170–179). Service re-checks action and id (`TransferForegroundService.kt:165-196`). | Sound. Explicit component + non-exported service + action allowlist. |
| Notification receiver actions | `NotificationActionReceiver.kt:155-173` allowlists 4 actions; validates id as UUID-like ≤64 (277–285); reads only `EXTRA_TRANSFER_ID`; state re-read from coordinator (213–253); fixed-message logs (256–263). | Sound **as code**, but unreachable (H-3). |
| Notification builder extras | `TransferNotificationBuilder.kt:435-441` rejects path/URI/control/secret-shaped ids; `PENDING_INTENT_FLAGS = FLAG_IMMUTABLE or FLAG_UPDATE_CURRENT` (452–453); explicit `ComponentName` (383, 406). | Sound; see H-3 for action/key mismatch with the service. |
| Incoming share parsing | `OutboundShare.kt:316-350`: action allowlist, strict MIME grammar (129–158), ≤100 items, `content://`-only (345), optional size hint ≤4 GiB (347–348), safe display name (325–326), no logging of rejected values. | Sound at parse layer; see M-1 for forwarding layer. |
| SAF URI validation | `DocumentManager.kt:460-464` and `StreamSources.kt:389-412`: `content` scheme only, no `Uri.path`, no `File`; grants checked before open (471–486). | Sound. |
| Permission policy | `PermissionManager.kt:73-101` forbidden/allowed sets; `assertManifestPolicy` (168–190). | Pure policy sound; manifest diff in §8. |

---

## 4. PendingIntent immutability

- `TransferNotificationBuilder.kt:451-455`: every action and content `PendingIntent` uses `FLAG_IMMUTABLE or FLAG_UPDATE_CURRENT`; no mutable flag anywhere. `openIntent` (381–392), `actionPendingIntent` (399–423), `putValidatedId`/`validatedTransferId` (425–441), stable request code per (action,id) (443–449).
- `NotificationActionReceiver.kt:33-59` documents and relies on the same flags; receiver validates extras defensively anyway (61–78).
- Extras carry only opaque transfer ids and safe labels; no URI, path, file content, or secret (`TransferNotificationBuilder.kt:19-31, 425-441`).
- **Conclusion:** immutability requirement (CONTRACTS §5 line 87) is satisfied in source. Residual risk is wiring (H-3), not flag misuse.

---

## 5. URI handling

- Opaque `content://` everywhere: `DocumentManager.kt` (never `.path`, `safeDisplayName` sanitizes provider hints 84–119), `StreamSources.kt` (`UriStreamSource`/`UriStreamSink`/`DirectoryTreeSource`, 389–519), `OutboundShare.kt` (`isContentUri` 216–219; `buildAndroidShareIntent` grants only `FLAG_GRANT_READ_URI_PERMISSION` 269–277), `DownloadsDestination.kt` (MediaStore `content://` output, opaque label 31–32).
- Persistable grants only after user picker/create: `DocumentManager.kt:231-246` (`takePersistableUriPermission` with `SecurityException` → typed `Revoked`), `releaseGrant` 249–257, `hasPersistedPermission` gate before every stream 471–486. No broad storage permission is requested.
- Revoked grants map to typed errors: `StorageFailure.Revoked` / `UriRevoked` → `FailureCategory.URI_REVOKED` (CONTRACTS §1); no raw exception text logged.
- Bounded 64 KiB buffers: `DocumentManager.kt:58, 404-434`, `StreamSources.kt:36, 260-341`.
- `file://` and all other schemes rejected at every external boundary (`OutboundShare.kt:345`, `IntentSanitizer.kt:115-123`, `DocumentManager.kt:460-464`).
- **Conclusion:** no path/URI leakage through code on disk. One note: `DownloadsDestination.checkFreeSpace` reads `dir.path` for `StatFs` (line 238–239) — internal only, never surfaced to UI/logs/component (documented lines 232–236). Acceptable.

---

## 6. Room data-at-rest (metadata only)

- Entity `TransferRecordEntity.kt:33-90`: exactly the 12 frozen columns (CONTRACTS §7); no secret/key/plaintext/path/URI/content column by declaration and kdoc (11–31). Indexes on `status`, `startedAt`, `direction` (35–39).
- `TransferDatabase.kt:62-95`: single DB `wormhole_history.db`, `exportSchema = true`, no `fallbackToDestructiveMigration()` (52–60), application-context singleton.
- `TransferCoordinatorImpl.kt:348-352` `deleteHistory` deletes only via repository; CONTRACTS §2 line 52 forbids touching user files. `HistoryPruner.kt` is pure retention policy with no Android/Room imports (line 10).
- **Assessment:** data model is metadata-only and delete is history-only, as required. **Residual (L-2):** a Room database is generally written unencrypted; if a device is compromised with root/backup access, metadata (display names, timestamps, labels) is readable. CONTRACTS §7 does not require SQLCipher encryption, so this is documented as an accepted residual, not a contract violation. Unified backup is already disabled (`android:allowBackup="false"`, manifest line 20), which mitigates via adb backup.

---

## 7. Temp files in cacheDir

- `ShareTempStore.kt:54-157`: all files under `cacheDir/share-tmp`; canonical containment re-verified at init, create, resolve, and delete (144–156, 187–192, 385–394, 397–401); root-candidate containment check (153).
- Opaque ids with random per-instance salt and monotonic sequence (138, 174–178); no absolute path returned — `TempHandle` exposes id + cache-relative path only (95–105); zero log statements (48–52).
- Untrusted names sanitized by pure `SafeName` (428–488): separators, controls, drive prefixes, dot-only names rejected; leaf cap 80.
- 256 MiB budget with oldest-first eviction (59–60, 347–358); `release`/`releaseForTransfer`/`cleanupAll`/`close` idempotent cleanup (271–329).
- **Residual (M-2):** cleanup is caller-driven on every terminal state (kdoc 40–44) and there is no evidence on disk that a terminal-state handler actually calls `releaseForTransfer` for `BLOCKED_ENGINE_UNAVAILABLE`; on abrupt process death without `close()`, Android may retain cache files until it evicts them. Not a confidentiality leak (app-private dir), but a bounded disk-usage hygiene item for Team E/B.

---

## 8. Deep links

- No `BROWSABLE` category, no `http`/custom-scheme `<data>` filters, no `android:autoVerify`, no App Links anywhere in the manifest (lines 5–64). `MainActivity` has only MAIN/LAUNCHER (41–44). CONTRACTS §9 line 111 (“deep links disabled unless justified”) is satisfied. No deep-link surface to abuse.

---

## 9. Permission least-privilege — exact manifest diff

Manifest declarations (`AndroidManifest.xml:8-11`):
```
android.permission.INTERNET
android.permission.FOREGROUND_SERVICE
android.permission.FOREGROUND_SERVICE_DATA_SYNC
android.permission.POST_NOTIFICATIONS
```

| Set | Expected (CONTRACTS §9 / `PermissionManager`) | Manifest on disk | Diff |
|---|---|---|---|
| Allowed | INTERNET, FOREGROUND_SERVICE, FOREGROUND_SERVICE_DATA_SYNC, POST_NOTIFICATIONS | same four | **none** |
| Forbidden | contacts, location, microphone, camera, accessibility, READ/WRITE_EXTERNAL_STORAGE, MANAGE_EXTERNAL_STORAGE | absent | **none** |
| Extra / unknown | none permitted | none | **none** |

`assertManifestPolicy(present, 35)` would return an empty violation list for this manifest. `POST_NOTIFICATIONS` is declared (install-time) but requested at runtime only on API 33+ (`MainActivity.kt:79-91`). No `BOOT_COMPLETED` receiver (manifest comment 15–16), satisfying the Android 15 dataSync restriction (CONTRACTS §3 line 72). `android:allowBackup="false"` (line 20) prevents metadata backup exfiltration via adb backup. **Permission posture: PASS (static).**

---

## 10. Stage 4/5 missing engines and no fake-success risk

- Ledger §0 lines 15–22: Stage 4 transit (`core/transit/`) and Stage 5 transfer (`core/transfer/`) are **not implemented**; there are no sockets, no relay, no sender/receiver.
- `CONTRACTS.md:61` mandates `EngineUnavailableException` and `TransferStatus.BLOCKED_ENGINE_UNAVAILABLE` with `FailureCategory.ENGINE_UNAVAILABLE`, and explicitly forbids fake success.
- Implementation compliance verified:
  - `TransferCoordinatorImpl.begin` (298–318) attempts FGS start, then **unconditionally** publishes `BLOCKED_ENGINE_UNAVAILABLE` + `ENGINE_UNAVAILABLE`, emits a typed error and returns `false`. No `ACTIVE`/`COMPLETED` transition, no fabricated bytes/progress.
  - `TransferForegroundService.onStartTransfer` (249–269) catches `EngineUnavailableException` and any `Throwable` without logging messages, and stops itself; the flow collector (272–285) stops the FGS because blocked is non-active (365–379).
  - `AppContainer`/`UnavailableImplementations` fail fast; `MainApplication.kt:10-13` documents stubs, never simulated success.
  - Notifications only render states supplied by the coordinator (`TransferNotificationBuilder`), so no "Transfer complete" can be posted for a blocked transfer from code on disk.
- **Conclusion:** no fake-success path exists in reviewed source. Stage 4/5 absence is surfaced honestly. No runtime verification is claimed; all of the above is static.

---

## 11. Findings

Severity scale: **critical** = direct data compromise / privilege escalation; **high** = exploitable security boundary gap or dead security control; **medium** = weakening defense-in-depth or bounded leak; **low** = hardening / hygiene.

| ID | Sev | Finding (evidence) | Concrete fix | Owner |
|---|---|---|---|---|
| H-1 | **High** | Manifest names components that do not exist on disk: `.platform.foreground.TransferService` (manifest:31) vs `TransferForegroundService` (`TransferForegroundService.kt:113`); `.platform.sharing.ShareReceiver` (manifest:52) has no class; `.application.MainActivity` (manifest:38) resolves under `com.wormhole.android` while the class is `io.wormhole.android.application.MainActivity` (`MainActivity.kt:3,137`). Result: nonexistent exported receiver/activity and an unlaunchable launcher activity; the "exported=false" service declaration protects no real class, and the exported share receiver declaration protects no real implementation. | Reconcile in one integration commit: set Gradle `namespace`/manifest component names to the `io.wormhole.android.*` package actually used, and name the real service class (e.g. `.platform.foreground.TransferForegroundService`). If a share receiver is required, implement `ShareReceiver` or replace the receiver declaration with the E-team `ShareIntakeActivity` declared `exported="true"` **with the SEND/SEND_MULTIPLE/DEFAULT/*\/* filters** — exactly one exported share entry point. Verify with `aapt dump badging`/manifest merge output. | Team A (manifest + gradle); Team B/E (class names) |
| H-2 | **High** | `MainActivity` is exported (manifest:39) and `forwardIncomingShare` (`MainActivity.kt:102-121`) forwards **any** `ACTION_SEND`/`SEND_MULTIPLE` intent it receives — copying all extras verbatim (`incoming.extras?.let(::putExtras)` line 110) and ClipData — to `io.wormhole.android.platform.sharing.ShareIntakeActivity` with `FLAG_GRANT_READ_URI_PERMISSION`. It does **not** call `parseIncomingShare`/`OutboundShare.kt:316-350`, so MIME, item-count ≤100, per-item ≤4 GiB, `content://`-only, and safe-name checks are bypassed. Because `MainActivity` is exported, any app can inject a share intent (implicit or explicit) and cause URI-bundle forwarding; `ClipData` + extras can carry non-content URIs or oversized batches to the downstream component. | Validate at the boundary before forwarding: call `parseIncomingShare(incoming)` and forward only its typed `IncomingShare.Items`/`Text` output (allowlisted keys, `content://` URIs only, count/size checked). Drop unknown extras (use `sanitizeIntentExtras`, `IntentSanitizer.kt:196-209`) instead of `putExtras(incoming.extras)`. Restrict launcher activity's acceptable intents (e.g. only forward when launched with a share action from a trusted source, or move share intake to the dedicated exported activity and make MainActivity's forwarding conditional on a signature/permission check). | Team F (MainActivity) + Team E (intake) |
| H-3 | **High** | Notification action chain is broken and its fail-closed validation is dead code. `TransferNotificationBuilder` emits actions `ACCEPT_OFFER`/`REJECT_OFFER`/`CANCEL_TRANSFER`/`OPEN_TRANSFER` with extra key `io.wormhole.android.extra.TRANSFER_ID` (`TransferNotificationBuilder.kt:54-60, 246-294`), targeting `TransferService` (line 70) and `MainActivity` (line 69). `NotificationActionReceiver` allowlists **different** action strings (`...notifications.action.ACCEPT` etc., `NotificationActionReceiver.kt:81-84`) and a different extra key (`...notifications.extra.TRANSFER_ID`, line 87), and is **not declared in the manifest at all** (manifest has no `<receiver>` for it). Meanwhile the service reads `ForegroundServiceController.EXTRA_TRANSFER_ID` = `...foreground.extra.TRANSFER_ID` (`TransferForegroundService.kt:169,179`), a **third** key the builder never writes. Net effect: ACCEPT/REJECT/CANCEL/OPEN PendingIntents deliver ids that no handler reads, or target a non-declared/nonexistent class; the receiver's UUID validation and state re-check never execute. | Pick one canonical action/extra contract (CONTRACTS §5 names ACCEPT/REJECT/CANCEL/OPEN): (1) declare `NotificationActionReceiver` in the manifest with `android:exported="false"` and no filter; (2) have the builder emit those exact actions + that exact extra key via `getBroadcast` with `FLAG_IMMUTABLE`/`UPDATE_CURRENT` and explicit component to that receiver; (3) make the service's Cancel path read the same key, or route cancel through the receiver. Do not leave three divergent extra keys. | Team D (builder + receiver declaration seam), Team A (manifest), Team B (service key) |
| M-1 | **Medium** | `forwardIncomingShare` forwards `incoming.extras` wholesale (`MainActivity.kt:110`) including any caller-supplied "path"/"uri"/secret-like keys; downstream code must re-sanitize. `sanitizeIntentExtras` exists but is unused at this boundary. | Apply `sanitizeIntentExtras` and only explicit, validated extras (`EXTRA_STREAM`, type, safe subject) per H-2. | Team F |
| M-2 | **Medium** | Temp-file cleanup is caller-driven; no on-disk evidence that every terminal state (especially `BLOCKED_ENGINE_UNAVAILABLE`, which Stage 6 always produces) calls `ShareTempStore.releaseForTransfer`; on process death without `close()` files persist until OS cache eviction (`ShareTempStore.kt:40-44, 264-329`). App-private, so not a confidentiality leak, but unbounded until eviction. | Team E/B: call `releaseForTransfer(transferId)` in the coordinator's terminal-state handler for all five terminal states; call `ShareTempStore.close()`/`cleanupAll()` from service `onDestroy`/Application trim-memory. Add a JVM test asserting zero entries after a blocked terminal state. | Team E + Team B |
| M-3 | **Medium** | `ShareReceiver` (if implemented per manifest with `*/*` filter) is exported with no declared permission; any app can broadcast crafted `ACTION_SEND` to it. Parsing validation is sound (`OutboundShare.kt:316-350`), so risk is bounded to resource-exhaustion attempts (100-item/4 GiB checks mitigate), but no app-op-only guard exists. | Prefer an exported **Activity** share target (SAF share sheet uses activities) over a broadcast receiver; if keeping the receiver, validate as `parseIncomingShare` does and add a signature-level permission or `setPackage` expectation where feasible. Ensure the single exported share entry point is the one that actually exists (H-1). | Team A + Team E |
| L-1 | **Low** | `isContentUri` (`OutboundShare.kt:217-219`) accepts a string that merely starts with `content://` and has any non-empty remainder; a crafted `content://x` passes the pure check. Downstream `DocumentManager.validateUri` re-checks scheme, and grants are required for reads, so exploitation requires a valid grant — low risk. | Tighten to also require a non-empty authority (mirror `IntentSanitizer.isAllowedUriScheme`, lines 115–123) in both helpers. | Team E |
| L-2 | **Low** | Room metadata is unencrypted at rest; `allowBackup=false` mitigates backup leakage, but a rooted/local attacker can read `wormhole_history.db` metadata. CONTRACTS §7 does not require encryption. | Accepted residual; if future requirements demand it, use SQLCipher/Encryption with a Keystore-backed key. Document in `KNOWN_LIMITATIONS.md` (Team J). | Team G / Team J |
| L-3 | **Low** | Release build sets `isMinifyEnabled = false` (`app/build.gradle.kts:34`) — larger attack surface/debuggability in production. Out of scope per build contract comment. | Re-enable R8/minify for release in a later hardening pass; keep Stage 6 as-is per contract. | Team A |

**No critical findings.** All high findings are integration/wiring defects detected statically; none were runtime-tested.

---

## 12. Verification limits (explicit)

- No `adb devices` evidence exists; `ANDROID/DEVICE_TEST_RESULTS.md` was not used to claim any runtime pass. Every assessment above is **static**.
- Manifest-merge results and `aapt`/lint output were not available; component-name mismatches (H-1) are inferred from source names and manifest text, and must be confirmed by a compile + manifest inspection by the integration lead.
- "No fake success" (§10) is verified by reading coordinator/service/container source only; no transfer was executed.
- This document does not modify or replace any other team's file. Fixes are described for owners listed in §11.
