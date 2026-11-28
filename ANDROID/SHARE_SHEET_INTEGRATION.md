# Stage 6 Share-Sheet Integration — implemented intake (CONTRACTS §6)

**Scope:** what is actually on disk for share-sheet intake, with file references and honest status.
**Ownership (this deliverable):** `ANDROID/SHARE_SHEET_INTEGRATION.md` and `tests/sharing/**` (Stage 6 swarm agent E3). Implementation ownership stays with Team E (`platform/sharing/**`) and the manifest declarations with Team A.

**Baseline:** the Stage 4 transit engine and Stage 5 transfer engine are **not implemented** (`AUDIT/STAGE6_EXECUTION_LEDGER.md` §0–§2). Intake validates and hands off to a coordinator seam; no transfer can actually complete. No fake success is claimed. **No Android runtime result is claimed** — see §10 BLOCKED.

---

## 1. Declared intent filters (manifest)

`app/src/main/AndroidManifest.xml` lines 48–64 declare the share target:

- `<activity android:name="io.wormhole.android.platform.sharing.ShareIntakeActivity" android:exported="true" android:theme="@android:style/Theme.Translucent.NoTitleBar" android:noHistory="true">` (lines 53–57).
  - **ASSUMPTION recorded in the manifest comment (lines 48–52):** Team E2 implemented the intake as a `ComponentActivity` (`ShareIntakeActivity.kt` line 276), not the originally assumed `ShareReceiver`. The manifest's fully-qualified `io.wormhole...` name bridges the `io.wormhole` Kotlin package to the `com.wormhole.android` Gradle namespace (`app/build.gradle.kts` line 13).
  - `exported="true"` is required for an external share sheet to reach the component (CONTRACTS §6). `noHistory` + translucent/no-title theme make it an intake-only, no-UI component: `onCreate` calls `intake(...)` then `finish()` (`ShareIntakeActivity.kt` lines 297–309), and `setContentView` is deliberately never called.
- `<intent-filter>` lines 58–63:
  - `<action android:name="android.intent.action.SEND" />` (line 59)
  - `<action android:name="android.intent.action.SEND_MULTIPLE" />` (line 60)
  - `<category android:name="android.intent.category.DEFAULT" />` (line 61)
  - `<data android:mimeType="*/*" />` (line 62) — the wildcard registers the target for any shared type; the **payload** MIME is validated separately (§4).
- **Seam / defect to fix by the integration lead:** line 64 closes the `<activity>` element with `</receiver>`. The tag name does not match the opening element. This is a manifest-writer mismatch left by the hand-off from a receiver declaration to an activity declaration; it has not been compile-verified. No other deep-link filter and no boot receiver are declared (lines 66–67).

**No broad permissions (CONTRACTS §9/§6):** the manifest declares exactly four permissions at lines 8–11 — `INTERNET`, `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_DATA_SYNC`, `POST_NOTIFICATIONS`. There is no `READ/WRITE_EXTERNAL_STORAGE`, no `MANAGE_EXTERNAL_STORAGE`, and no contacts/location/microphone/camera/accessibility permission (comment lines 13–16). Share intake therefore relies **only** on the persistable URI grant carried on the incoming intent; it requests no broad storage access at install or runtime. A JVM invariant test asserts this closed permission set (`tests/sharing/ShareIntentValidationTest.java`, methods `noBroadStoragePermission`, `permissionSetImmutable`, `noForbiddenPermissions` coverage).

---

## 2. Intake pipeline (what happens to an incoming intent)

`ShareIntakeActivity.kt`:

1. `onCreate` (lines 297–309) calls `intake(intent, injectedResolver ?: contentResolver)` inside `try/catch/finally`; any exception is mapped to a fixed toast and the activity finishes. Exception text is never logged or displayed because provider exceptions may embed URIs (comment lines 302–304).
2. `intake` (lines 315–324) builds a pure snapshot via `ShareIntentHelper.snapshot(incoming)`, calls E1's `validate(snapshot)`, and maps each typed result to a **fixed, secret-free** toast (message constants at lines 59–66): `Revoked → IntakeMessages.REVOKED`, `Invalid → INVALID_INPUT`, `TooMany → TOO_MANY`, `TooLarge → TOO_LARGE`, `Valid → handOff(...)`.
3. `handOff` (lines 326–405) converts validated items into `StreamShareItem`s. For URI items it parses the opaque string with `Uri.parse`, **re-checks `isContentUri`** (lines 356–365), and wraps it in `UriStreamSource` — construction only, no `openInputStream` and no bytes read at intake (comment lines 367–370). Text-only shares use `TextSource` from in-memory text (lines 342–354), the one documented bounded text path.
4. The items go to the local `ShareCoordinator` seam (`fun interface ShareCoordinator`, lines 74–77). `TransferCoordinatorShareCoordinator` (lines 98–116) forwards to the frozen `TransferCoordinator.createSend` with opaque URI strings and safe display names only; a missing container or any exception yields `null` → fixed `INTERNAL` toast, fail-closed (lines 331–337, 408–428). **No transfer is simulated.**

`ShareIntentHelper.snapshot` (lines 138–205) is the Android→pure bridge:

- Reads only fixed platform extras (`Intent.EXTRA_TEXT`, `EXTRA_SUBJECT`, `EXTRA_TITLE`, `EXTRA_STREAM`) — no caller-supplied key names (lines 123–132).
- `ACTION_SEND` reads a single `Uri`; `ACTION_SEND_MULTIPLE` reads `ArrayList<Uri>` (lines 175–186). URIs are also collected from `ClipData` items via `collectClipData` (lines 207–215).
- Duplicate URIs are de-duplicated with a `HashSet<String>` over the opaque string (lines 150–173). Non-`content://` URIs (e.g. `file://`) are **dropped** with their raw scheme string discarded so they cannot be logged or opened (lines 162, 128–130).
- Display names are left deliberately untrusted; E1's `validate` rejects unsafe ones (lines 131–132, 263–267).
- Size hints (`EXTRA_ITEM_SIZE_BYTES`) pass through only when non-negative; negative hints become `null` (lines 164–171).
- Text is capped at 64 KiB (`MAX_TEXT_CHARS`, line 269) — oversized text becomes `null` rather than being copied (lines 253–261).
- A `SecurityException` while touching extras sets the revoked flag; exception text is not retained (lines 188–191).

---

## 3. Pure validation core (`platform/sharing/ShareIntentValidator.kt`)

The validator is a pure, no-Android-import, no-I/O, deterministic core (file header lines 5–27). It consumes `ShareIntentSnapshot` (lines 73–81) with `UriRef` opaque handles (lines 61–71; `toString()` is redacted at lines 68–70) and returns sealed `ValidationResult` values (lines 123–138): `Valid(items)`, `Invalid(reason)`, `Revoked`, `TooLarge(index)`, `TooMany(count, limit)`. `InvalidReason` labels are fixed (lines 94–103). Constants: `INBOUND_MAX_ITEMS = 100` (line 48), `INBOUND_MAX_ITEM_BYTES = 4 GiB` (line 51), `INBOUND_MAX_NAME_LENGTH = 128` (line 54), `FLAG_URI_GRANT_REVOKED = Int.MIN_VALUE` (line 42), `TEXT_SHARE_DISPLAY_NAME = "shared-text"` (line 45).

`validate(snapshot)` (lines 255–317) applies a single-pass, documented precedence:

1. revoked grant — flag or any per-URI marker → `Revoked` (lines 256–258);
2. action must be `SEND` or `SEND_MULTIPLE` → else `Invalid(BAD_ACTION)` (lines 259–261);
3. MIME grammar/classification → else `Invalid(BAD_MIME_TYPE)` (line 262);
4. empty payload (no text and no URIs) → `Invalid(EMPTY_PAYLOAD)` (lines 264–267);
5. negative item count → `Invalid(NEGATIVE_ITEM_COUNT)` (lines 268–270);
6. effective count `max(itemCount, uris.size) > 100` → `TooMany(effectiveCount, 100)` (lines 271–274) — an undercount cannot bypass the limit;
7. per-URI: blank URI → `Invalid(EMPTY_URI)`; negative size → `Invalid(NEGATIVE_SIZE)`; size > 4 GiB → `TooLarge(index)` (lines 276–287);
8. unsafe display name on any URI → `Invalid(UNSAFE_DISPLAY_NAME)` (lines 288–290);
9. success → one `ValidatedShareItem` per URI; a text-only share yields a single item with the fixed `shared-text` label and an empty URI string (lines 292–316). A null URI is never synthesised from text.

`validateShareIntent` is an alias (line 320).

---

## 4. MIME support and classification

- `classifyMime(type)` (lines 146–161) returns `null` for malformed types; `*/*` is accepted as `MimeCategory.WILDCARD` (line 149); well-formed unknown types fall through to `BINARY`.
- Strict grammar `isWellFormedMime` (lines 168–183): `type/subtype` plus optional `; key=value` parameters; length 3..255; no ISO-control/whitespace; partial wildcards such as `image/*` are rejected for payloads; token charset at lines 185–189. **Observed quirk:** because whitespace is checked over the whole raw string, `"text/plain; charset=utf-8"` (space after `;`) is rejected while `"text/plain;charset=utf-8"` is accepted. This is documented in the tests rather than silently "fixed" by this agent.
- Fixed categories (enum lines 83–92): `WILDCARD`, `TEXT`, `IMAGE`, `VIDEO`, `DOCUMENT`, `ARCHIVE`, `BINARY`. Document types at lines 191–198; archive types at lines 200–211.
- When the intent type is `*/*`, each item's own MIME is classified and falls back to `BINARY` (lines 302–307).
- Outbound MIME validation lives in `platform/sharing/OutboundShare.kt` `validateOutgoingMime` (lines 129–152), which uses a similar grammar but **rejects wildcards entirely** (that helper is for payloads we send, not the intent filter).

---

## 5. Single / multiple / text / large-file paths

- **Single file:** `ACTION_SEND` + one `EXTRA_STREAM` URI → one `UriRef` → one `ValidatedShareItem` → one `UriStreamSource` (`ShareIntakeActivity.kt` lines 182–185, 355–385).
- **Multiple files:** `ACTION_SEND_MULTIPLE` + `ArrayList<Uri>` (and/or ClipData URIs), de-duplicated → up to 100 items, one stream source per item (helper lines 175–187; validator lines 271–274, 302–314; activity lines 339–387).
- **Text:** `EXTRA_TEXT` with no URIs → validator produces one `shared-text` item with an empty URI (validator lines 292–300); `handOff` uses bounded `TextSource` (activity lines 342–354). `ShareIntentHelper` caps text at 64 KiB (line 269).
- **Large files:** intake never loads a file into memory. Size hints > 4 GiB are rejected before hand-off (validator lines 284–286). URI bytes are read lazily by `UriStreamSource` with a fixed 64 KiB buffer defined in `platform/storage/StreamSources.kt` line 36 (`BUFFER_SIZE = 64 * 1024`); the source allocates exactly one reused buffer (lines 270–279) and maps provider failures including revoked grants to typed storage failures (lines 369–371). `ShareTempStore.kt` implements a bounded on-disk staging area with canonical-path containment checks (`resolveLocked` / `isWithin`, lines 385–409) and budget eviction (lines 346–373) for the receive side; it is not used to buffered-load a shared input at intake.

---

## 6. Safe display names

- Inbound: E1 **rejects** untrusted names rather than rewriting them. `isSafeDisplayName` (validator lines 224–239) rejects blank/over-128-char names, `..`, `/`, `\`, hidden prefixes (`.`/`~`), percent-encoded separators (`%2e`, `%2f`, `%5c`), URI-like prefixes (`file:`, `content:`, `http://`, `https://`, `C:`), and control/bidi/invisible characters (C0/C1, surrogates, U+202A..U+202E, U+2066..U+2069, U+200B..U+200F, U+FEFF). Failure is the fixed `UNSAFE_DISPLAY_NAME` reason — the rejected name is never echoed.
- Outbound: `sanitizeShareName` (`OutboundShare.kt` lines 165–186) performs the complementary "rewrite to a safe label" behavior for names we create; both paths avoid paths and secrets in UI text.
- All diagnostic `toString()` overrides are redacted (`UriRef` lines 68–70, `ValidatedShareItem` lines 112–115, `ValidationResult.Valid` lines 124–126). The activity uses fixed toast strings only (lines 58–66) and no logging (comment lines 41–42).

---

## 7. Revoked URI grant handling

- E2's helper sets the app-private high-bit marker when `Intent` flags already carry it, or when `checkUriPermission(...)` reports `!= GRANTED` / throws `SecurityException` while probing the first URI (`ShareIntakeActivity.kt` lines 221–251). No exception text is retained.
- E1 maps the marker (or a per-URI `grantRevoked` marker) to `ValidationResult.Revoked` **before all other checks** (validator lines 256–258).
- The activity maps that to the fixed toast `REVOKED` (line 318, message line 63). At stream time, `UriStreamSource` maps `FileNotFoundException` / `SecurityException` / `OperationCanceledException` to `StorageFailure.UriRevoked` (`StreamSources.kt` lines 369–371), which the activity maps to the same fixed toast (`ShareIntakeActivity.kt` lines 393–404).
- Contract mapping: `FailureCategory.URI_REVOKED` (`core/api/ContractModels.kt` line 61) → UI prompt to re-share. No raw URI or token is ever placed in a result, toast, or log.

---

## 8. JVM unit tests (`tests/sharing/**`)

One file: `tests/sharing/ShareIntentValidationTest.java` — **794 lines, 35 `@Test` methods**, JUnit 5 (same convention as `tests/foreground-service/ForegroundServicePolicyTest.java`). Required scenarios and their test methods:

| Required case | Test method(s) |
|---|---|
| valid single file | `validSingleFile` |
| multiple files | `multipleFiles`, `exactlyOneHundredItemsAccepted` |
| text | `textShareAccepted`, `oversizedTextDroppedByHelper` |
| empty | `emptyPayloadRejected`, `nullMimeRejected` |
| too many | `tooManyItemsRejected`, `undercountCannotBypassLimit` |
| oversized | `exactlyFourGiBAccepted`, `oversizedItemRejected`, `negativeSizeRejected` |
| traversal name | `traversalNameRejected`, `controlCharsInNameRejected`, `uriLikeNamesRejected`, `nameOver128Rejected` |
| revoked grant | `revokedFlagRejectedTyped`, `perUriRevokedMarkerRejected`, `revokedPrecedenceOverOtherFailures` |
| wrong action | `wrongActionRejected`, `onlySendActionsAccepted` |
| unknown MIME | `unknownButWellFormedMimeAccepted`, `malformedMimeRejected`, `wildcardClassification`, `mimeCategories` |
| control chars | `controlCharsInMimeRejected` |
| mixed | `mixedBatchWithUnsafeNameRejected`, `mixedBatchWithOversizedItemRejected`, `mixedTextAndUriIsSafe` |
| cross-cutting | `noBroadStoragePermission`, `permissionSetImmutable`, `onlyContentSchemeAccepted`, `noRejectedInputEchoed`, `failureLabelsAreClosedSet`, `nullInputsFailFast` |

**Verification evidence (real command output, JVM only):**

```
javac -cp <junit-jupiter-api/engine 5.11.0, junit-platform commons/engine/launcher 1.11.0,
         opentest4j 1.3.0, apiguardian-api 1.1.2 from ~/.gradle/caches>
      -d /tmp/share_test_classes
      tests/sharing/ShareIntentValidationTest.java /tmp/RunShareTests.java
# JAVAC_RC=0

java -cp <same CP + /tmp/share_test_classes> RunShareTests
Test run finished after 67 ms
[         2 containers found      ]
[         0 containers failed     ]
[        35 tests found           ]
[         0 tests skipped         ]
[        35 tests started         ]
[         0 tests aborted         ]
[        35 tests successful      ]
[         0 tests failed          ]
TESTS_FOUND=35
TESTS_SUCCEEDED=35
TESTS_FAILED=0
TESTS_ABORTED=0
RUN_RC=0
```

The launcher was a temporary JUnit Platform `SummaryGeneratingListener` runner in `/tmp` (not a repository artifact). `kotlinc` is not installed on this host; the Kotlin implementation was **not** compiled or executed by these tests.

**SEAM (reimplementation):** E1's `ShareIntentValidator.kt` is present on disk but not on this plain-JVM test classpath — `tests/sharing/**` sits outside the Gradle app module's source sets and no standalone Kotlin/JVM test source set is wired for it. The stage task explicitly permits a local reimplementation with a noted seam. The Java file is a faithful encoding of E1's `validate`/`classifyMime`/`isSafeDisplayName` and E2's `ShareIntentHelper` decisions, with the two known quirks preserved and documented (whitespace-in-parameter rejection; `max(itemCount, uris.size)` count). Keep the copies in sync; these tests prove the **contract decisions**, not that the Kotlin file was compiled here.

---

## 9. Cross-agent seams / integration notes

- **Manifest tag mismatch:** `AndroidManifest.xml` line 64 closes the activity with `</receiver>` (§1). Needs integration-lead correction before any build attempt.
- **Namespace bridge:** Kotlin sources use package `io.wormhole.android.platform.sharing`; the Gradle namespace is `com.wormhole.android` (`app/build.gradle.kts` line 13). The manifest uses the fully-qualified `io.wormhole...` activity name so the component resolves. `ShareIntakeActivity.COMPONENT_NAME` (line 442) mirrors the `com.wormhole...` variant; reconcile with the integration lead.
- **Snapshot helper defined locally:** `ShareIntentHelper` is defined inside `ShareIntakeActivity.kt` (line 138) because no on-disk definition existed when E2 wrote the file (comment lines 53–55).
- **Coordinator seam:** hand-off goes through the local `ShareCoordinator` → frozen `TransferCoordinator.createSend` (`ShareIntakeActivity.kt` lines 98–116). With the Stage 4/5 engines absent, the coordinator must publish `BLOCKED_ENGINE_UNAVAILABLE` / `ENGINE_UNAVAILABLE` (CONTRACTS §2); no success is simulated at intake.
- **Test wiring:** JUnit 5 is used to match the existing test convention, but `app/build.gradle.kts` only declares `junit:junit:4.13.2` (line 97) and does not enable `useJUnitPlatform()` or add `tests/**` as a source set. Wiring these JVM tests into Gradle is an integration-lead task; the tests were executed directly with cached JUnit 5 jars as shown in §8.

---

## 10. BLOCKED — runtime verification (no device)

No Android runtime behavior was exercised or claimed. Per `AUDIT/STAGE6_EXECUTION_LEDGER.md` §0 there is no device/AVD (`adb devices` empty, no usable AVD image, no emulator binary), and CONTRACTS §117 forbids claiming a runtime test without `adb devices` evidence in `ANDROID/DEVICE_TEST_RESULTS.md`. The following remain **BLOCKED — no device** and must be recorded as such, never `PASS`:

- Intent-filter resolution and external share-sheet appearance for `SEND`/`SEND_MULTIPLE` with `*/*`.
- Actual delivery/parsing of `EXTRA_STREAM`, `ArrayList<Uri>`, and `ClipData` from a real sharing app.
- Persistable URI grant semantics: `checkUriPermission`, `takePersistableUriPermission`/`releasePersistableUriPermission`, and real `SecurityException` on revocation.
- `UriStreamSource` opening a real provider stream with a 64 KiB buffer, and `StorageFailure.UriRevoked` mapping on a revoked provider grant.
- Activity lifecycle behavior of the translucent/no-history `ShareIntakeActivity` (immediate `finish()`, toast display) on a device.
- Large-file end-to-end path (>4 GiB rejection, on-disk temp staging, eviction under budget) under real provider conditions.

API-level context for future runtime tests: target/compile SDK 35, `minSdk 26` (`app/build.gradle.kts` lines 14, 18–19); runtime behavior on any specific API level is **unverified** in this document.
