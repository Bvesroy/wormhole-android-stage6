# Storage Access Framework (Stage 6)

**Ownership:** Team C (`platform/storage/**`). This document records the SAF adapter code that is actually on disk in this workspace, against the frozen interface lock in `ANDROID/CONTRACTS.md` §4. It does not modify any contract.

**Honest baseline:** the Stage 4 transit engine and Stage 5 transfer engine are **not implemented** (`AUDIT/STAGE6_EXECUTION_LEDGER.md` §0), and there is **no Android device or emulator** (`adb devices` empty, no AVD — ledger §0). Therefore: no transfer can complete, and no runtime SAF behavior has been measured. Everything below is either a source-code fact (with file:line evidence) or a declared contract rule. See **BLOCKED** at the end.

---

## 1. Scope and source map

| Concern | File | Notes |
|---|---|---|
| Picker launchers, persistable grants, metadata, bounded copy | `platform/storage/DocumentManager.kt` (497 lines) | C1 deliverable; SAF facade |
| Stream source/sink adapters, tree source, text source, typed errors, name policy | `platform/storage/StreamSources.kt` (540 lines) | C2 deliverable |
| Downloads destination (MediaStore + SAF fallback), space checks | `platform/storage/DownloadsDestination.kt` (268 lines) | C5 deliverable |
| Outbound/inbound share intent specs (uses the `DocumentManager` seam) | `platform/sharing/OutboundShare.kt` (340 lines) | Team E4; read-only rule |
| Coordinator stop-state that consumes the failure categories | `platform/foreground/TransferCoordinatorImpl.kt` (426 lines) | Team B4 |
| Pure JVM contract tests (policy mirrors, **not** wired into Gradle yet) | `tests/storage/SafeNameAndUriPolicyTest.kt`, `tests/storage/TestSafeName.kt` | see §9 |

Contract reference: `ANDROID/CONTRACTS.md` §4 (SAF contract), §1 (`FailureCategory`, `TransferProgress`), §2 (`StreamSource`/`StreamSink` progress callback), §9 (forbidden permissions).

---

## 2. The three Activity Result flows (CONTRACTS §4 line 78)

`DocumentManager` does not hold an Activity. The Activity/Fragment must call `registerForActivityResult` **before it is STARTED** and hand the launchers to the constructor; getter helpers otherwise throw an explanatory `error(...)` (`DocumentManager.kt:41-46`, `:168-190`).

| Action | Launcher type | Registration accessor | Launch helper |
|---|---|---|---|
| `ACTION_OPEN_DOCUMENT` | `ActivityResultLauncher<Array<String>>` | `registerOpenDocument()` — `DocumentManager.kt:168-172` | `pickDocuments(mimeTypes = arrayOf("*/*"), multiple = true)` — `:196-203`; MIME array must be non-empty and non-blank (`:464-467`) |
| `ACTION_OPEN_DOCUMENT_TREE` | `ActivityResultLauncher<Unit>` | `registerOpenTree()` — `:175-179` | `pickTree()` — `:205-208` |
| `ACTION_CREATE_DOCUMENT` | `ActivityResultLauncher<CreateDocumentRequest>` | `registerCreateDocument()` — `:181-186` | `createDocument(mimeType, suggestedDisplayName)` — `:210-215`; MIME must be non-blank, name is sanitized first |

`CreateDocumentRequest(mimeType, suggestedDisplayName)` is declared at `DocumentManager.kt:150-154`. `hasLaunchers()` reports whether all three are present (`:188-190`). A missing launcher launch throws `StorageFailure.ProviderUnavailable` (`:202`, `:207`, `:214`). A parallel pure spec builder for `ACTION_CREATE_DOCUMENT` exists in `platform/sharing/OutboundShare.kt:235-241` (`buildCreateDocumentSpec`) and is wired through `requestOutputDocument(documentManager, ...)` at `:295-303`.

**Note:** `pickDocuments(multiple = ...)` accepts the flag but the launcher input is the MIME-type array only; Android's multiple-pick boolean is a contract expectation at the call site of the Activity Result registration, which owns the actual `OpenDocument` contract setup. This document does not claim more than the on-disk code shows.

---

## 3. URI opacity rule (CONTRACTS §4 lines 79, 80)

Enforced at every entry point; the rule is explicit in the file headers (`DocumentManager.kt:27-39`, `StreamSources.kt:18-32`, `DownloadsDestination.kt:17-28`, `OutboundShare.kt:15-24`):

- **No `.path` / no file conversion.** `validateUri` (`DocumentManager.kt:458-462`) rejects `Uri.EMPTY` and any scheme other than `content` (case-insensitive) with `StorageFailure.InvalidUri`. `StreamSources.SafeName.isTraversal` rejects path separators, `..`, absolute paths and drive prefixes (`StreamSources.kt:169-178`). `DirectoryTreeSource` uses `DocumentsContract.buildChildDocumentsUriUsingTree` / `buildDocumentUriUsingTree` (`:474-503`, `:509-519`) — document IDs, never paths. Tree `relativeRoot` is a logical document-id segment path and is guarded (`:458-467`).
- **Metadata is label-only.** `displayNameFor` queries `OpenableColumns.DISPLAY_NAME` and passes the provider hint through the sanitizer (`DocumentManager.kt:300-318`); `mimeTypeFor` falls back to `application/octet-stream` (`:320-329`); `sizeFor` returns -1 when the provider exposes no size (`:331-351`). `safeDisplayName` strips `/`, `\`, control chars and surrogates, collapses whitespace, caps at 128 chars, and falls back to `"document"` (`:82-109`). The fallback label uses only `uri.lastPathSegment` as an untrusted hint, split at `:` (`:111-117`) — never as a locator.
- **No URI logging.** Diagnostics contain counts, booleans and provider authorities only (`DocumentManager.kt:38-39`); `describe(failure)` returns a stable code (`StreamSources.kt:98`); `emitError` clips to 200 chars and strips newlines (`TransferCoordinatorImpl.kt:405-425`); `destinationLabel` is opaque and never a path (`:249`, `:424-425`).
- **No broad storage permission.** No `READ/WRITE_EXTERNAL_STORAGE` or `MANAGE_EXTERNAL_STORAGE` is requested anywhere in the storage layer, per CONTRACTS §9.

---

## 4. Persistable grants lifecycle (CONTRACTS §4 line 80)

All operations live in `DocumentManager.kt:217-290`:

| Operation | Code | Behavior |
|---|---|---|
| Take | `persistGrant(uri, writable = false)` — `:229-244` | Calls `takePersistableUriPermission` only after a user picker/create grant; read uses `FLAG_GRANT_READ_URI_PERMISSION`, write uses read+write (`PERSIST_FLAGS`, `:64-69`). `SecurityException` is caught and rethrown as typed `StorageFailure.Revoked` (`:240-243`). Returns `GrantState(persistable, readable, writable)` counts/booleans, `:156-161`. |
| Release | `releaseGrant(uri, writable = false)` — `:246-255` | Calls `releasePersistableUriPermission`; **idempotent** — `SecurityException` tolerated and not logged (`:252-254`). |
| Check before reuse | `hasPersistedPermission(uri, needWrite = false)` — `:257-278` | Compares by opaque URI string + flag bitset against `contentResolver.persistedUriPermissions`; never by path; `SecurityException` → `false`. |
| Gate reads | `requireReadable(uri)` — `:469-474` | Missing read grant → `StorageFailure.Revoked`. |
| Gate writes | `requireWritable(uri)` — `:476-484` | Write grant missing but read grant present → `StorageFailure.ReadOnly`; no grant at all → `StorageFailure.Revoked`. |
| One-shot grant to another component | `grantReadTo(uri, packageName)` — `:280-290` | `context.grantUriPermission(..., READ_FLAGS)`; never propagates write/persist; `SecurityException` → `StorageFailure.Revoked`. |

`StorageFailure` variants in `DocumentManager.kt:123-148`: `ProviderUnavailable`, `InsufficientSpace`, `ReadOnly`, `Revoked`, `InvalidUri`, `IoFailure` — all messages fixed and secret-free. The parallel typed set in `StreamSources.kt:49-92` carries stable codes (`URI_REVOKED`, `INSUFFICIENT_SPACE`, `READ_ONLY_PROVIDER`, `STORAGE_IO`, `INVALID_INPUT`) for coordinator mapping without message scraping.

**Reuse invariant:** every `openInputStream` / `openOutputStream` calls `requireReadable` / `requireWritable` first, so a stored URI is never used after revocation (`DocumentManager.kt:358-393`).

---

## 5. Streaming bounds (CONTRACTS §4 line 81)

- **64 KiB buffers.** `BUFFER_SIZE_BYTES = 64 * 1024` (`DocumentManager.kt:54-56`); `BUFFER_SIZE = 64 * 1024` (`StreamSources.kt:35-36`). `BufferedInputStream`/`BufferedOutputStream` wrap resolver streams (`:358-393`); `BoundedInputStream`/`BoundedOutputStream` allocate exactly one reusable 64 KiB array each and cap caller requests to it (`StreamSources.kt:260-341`).
- **No whole-file loads.** `copyTo` streams `source → sink` in a 64 KiB loop with cooperative cancellation checked every buffer, flushes, reports `(transferred, total)` per chunk, and never closes the caller's streams (`DocumentManager.kt:402-432`). `copyUri` opens both and closes both via `use` (`:438-452`).
- **Off-main-thread.** All stream open/copy operations run on `Dispatchers.IO` (`:358`, `:376`, `:407`, `:443`).
- **Progress contract.** `bytesTotal <= 0` becomes `0` in `copyTo` (`:410`); `UNKNOWN_SIZE = -1` in the source/sink adapters (`StreamSources.kt:38-39`, `:406`, `:437`). `StreamSource.open` / `StreamSink.open` accept per-chunk progress callbacks (`StreamSources.kt:221-247`).
- **Error translation.** `SecurityException` / `FileNotFoundException` / `OperationCanceledException` → `UriRevoked`; ENOSPC/quota/OUT_OF_MEMORY → `InsufficientSpace`; EROFS/read-only → `ReadOnlyProvider`; otherwise `Io` (`StreamSources.kt:353-374`). `DocumentManager.mapIo` applies the analogous message-based mapping (`:486-496`). `copyTo` lets `CancellationException` propagate unwrapped (`:425-426`).

`TextSource` (`StreamSources.kt:522-540`) is the **only** in-memory source and is explicitly restricted to small share-sheet `EXTRA_TEXT` payloads; it still uses a bounded wrapper.

---

## 6. Directory trees, providers, space and read-only handling

- **Tree enumeration** (`DirectoryTreeSource`, `StreamSources.kt:441-520`): `children()` queries child document IDs once via `DocumentsContract`, skips the root entry, and builds one opaque `UriStreamSource` per child; each is streamed independently so only one 64 KiB buffer is live at a time. A null cursor → `StorageFailure.UriRevoked` (`:490`).
- **Provider unavailable:** null resolver stream → `InvalidUri`/`UriRevoked` (`DocumentManager.kt:363`, `StreamSources.kt:401-402`); query exceptions → `ProviderUnavailable` (`DocumentManager.kt:125-127`) or translated typed failure (`StreamSources.kt:485-489`); `knownDownloadNames` degrades to an empty set on `SecurityException` rather than requesting broad access (`DownloadsDestination.kt:192-213`).
- **Insufficient space:** `requireWritable`/`mapIo` map "no space"/"insufficient"/"storage full" to `StorageFailure.InsufficientSpace` (`DocumentManager.kt:486-496`); ENOSPC/quota variants in `StreamSources.kt:358-369`. `DownloadsDestination.checkFreeSpace` uses `StatFs` on app-owned external storage / cache dir, returns `SpaceCheck.Ok`/`Insufficient`, and `requireFreeSpace` throws `InsufficientSpaceException(required, available)` (`DownloadsDestination.kt:128-138`, `:232-259`); the comment at `:250` maps it to `FailureCategory.INSUFFICIENT_SPACE`.
- **Read-only providers:** `requireWritable` distinguishes read-only from revoked (`DocumentManager.kt:476-484`); `UriStreamSink.open` maps a null output stream to `ReadOnlyProvider` and EROFS/read-only messages likewise (`StreamSources.kt:422-439`, `:366-369`). Coordinator-side categories are `STORAGE` / `INSUFFICIENT_SPACE` / `URI_REVOKED` (`CONTRACTS.md` §1; `TransferCoordinatorImpl.kt:59-70`).
- **Revocation / revoke flow:** persisted grants are released via `releaseGrant` (`:246-255`); reuse is gated by `hasPersistedPermission` (`:257-278`); opens throw typed revocation failures (`Revoked` / `UriRevoked`) that the coordinator surfaces as `URI_REVOKED` (`CONTRACTS.md` §1 lines 13-16; `API_SURFACE.md` §1.3 line 73). The UI's documented response is to prompt the user to re-select the document (`API_SURFACE.md:173`, `:231`).

**Divergence to flag for the integration lead:** the two storage files define two distinct `StorageFailure` sealed hierarchies (`DocumentManager.StorageFailure`, `StreamSources.StorageFailure`) and two distinct `CreateDocumentRequest` data classes (`DocumentManager.kt:151-154`, `DownloadsDestination.kt:103-107`). `OutboundShare.requestOutputDocument` references `DocumentManager.createDocument` (`OutboundShare.kt:295-303`). These must be reconciled before a single compile-time wiring; this document reports the on-disk state, not a claimed successful build.

---

## 7. Downloads convenience without broad permissions (CONTRACTS §4, §9)

`DownloadsDestination` (`platform/storage/DownloadsDestination.kt`):

- `DOWNLOADS_DISPLAY_LABEL = "Downloads"` — the only thing the UI sees; no path, row ID or URI is exposed as a label (`:31-32`).
- **API >= 29:** `createOutputUri` inserts a `MediaStore.Downloads` row with `RELATIVE_PATH = Environment.DIRECTORY_DOWNLOADS` and `IS_PENDING = 1`, returning opaque `OutputTarget.MediaStore(uri)` (`:158-178`, `:114-119`). `finalizeOutput` clears `IS_PENDING` and writes the size after bytes are written (`:219-230`).
- **API <= 28:** returns `OutputTarget.NeedsSaf(CreateDocumentRequest(...))`; the caller must launch `ACTION_CREATE_DOCUMENT` through Activity Result APIs. No raw external-storage path is constructed (`:180-183`, `:121-125`, `:261-267`).
- **Names:** `sanitizeDisplayName` removes path separators, ISO controls, bidi overrides and leading dots, collapses whitespace, falls back to `download` (`:45-61`); `uniqueDisplayName` adds ` (1)`, ` (2)`, … case-insensitively (`:79-97`).
- **No permission:** scoped storage path requires no `READ/WRITE_EXTERNAL_STORAGE` or `MANAGE_EXTERNAL_STORAGE`; `knownDownloadNames` never broadens access on `SecurityException` (`:186-213`).

---

## 8. How these pieces feed the transfer flow

1. User picks source(s) via `pickDocuments` / `pickTree` / `createDocument` (`DocumentManager.kt:196-215`) or receives a share-sheet URI (`OutboundShare.kt:316-351`, CONTRACTS §6).
2. UI/consumer passes opaque URIs and safe display names only; the SAF adapter wraps them as `UriStreamSource` / `DirectoryTreeSource` / `TextSource` (`StreamSources.kt:389-540`) — `StreamSource`/`StreamSink` are the shapes consumed by the `TransferEngineGateway.sendFiles/receiveFiles` contract (`CONTRACTS.md` §2 lines 54-58; `API_SURFACE.md:173` says the UI must not import `platform/storage/**`).
3. Bytes move in 64 KiB chunks with progress callbacks (`DocumentManager.kt:402-452`; `StreamSources.kt:260-341`).
4. Typed failures map to `FailureCategory` values (`URI_REVOKED`, `INSUFFICIENT_SPACE`, `STORAGE`, `PERMISSION`) in `TransferProgress` / `PlatformEvent.Error` (`CONTRACTS.md` §1; `TransferCoordinatorImpl.kt:211-291`, `:405-425`).
5. **Engine rule:** even with valid SAF inputs, `begin(id)` unconditionally publishes `BLOCKED_ENGINE_UNAVAILABLE` with `ENGINE_UNAVAILABLE` and returns `false` because Stage 4/5 engines are absent (`TransferCoordinatorImpl.kt:32-37`, `:293-318`; CONTRACTS §2 line 61). No bytes are transferred and no success is simulated.

---

## 9. Verification actually available

- **Source inspection:** file paths and line numbers in §§1-7 above are from the on-disk files in this workspace (read on 2026-11-27).
- **Pure JVM tests on disk:** `tests/storage/SafeNameAndUriPolicyTest.kt` (338 lines, 20+ JUnit tests) exercises safe names, URI opacity/traversal rejection, persistable-grant decision table, monotone progress and failure-category mapping against **pure mirrors** in `tests/storage/TestSafeName.kt`. That helper's header explicitly states it is *not* the production implementation and that no Gradle source set wires `tests/storage` into `./gradlew test` yet (`TestSafeName.kt:7-24`). **No test execution result is claimed here.**
- **Build/compile:** no compile or unit-test command was run as part of writing this document; no exit codes are reported.

---

## 10. BLOCKED — runtime SAF tests (no device)

Per `AUDIT/STAGE6_EXECUTION_LEDGER.md` §0 (second blocker) and CONTRACTS §10 line 117:

- `adb devices` returned an empty device list; no emulator/AVD image exists. Therefore **every Android-runtime SAF check is BLOCKED — no device**, never PASS:
  - actual `ACTION_OPEN_DOCUMENT` / `ACTION_OPEN_DOCUMENT_TREE` / `ACTION_CREATE_DOCUMENT` UI flows;
  - whether a given provider grants persistable permission, and post-revocation `SecurityException` timing;
  - `MediaStore.Downloads` insert/`IS_PENDING` behavior on API 29+ and the API <= 28 SAF fallback;
  - `StatFs` free-space accuracy, provider ENOSPC/EROFS messages, and `openInputStream`/`openOutputStream` behavior under revocation;
  - 64 KiB streaming performance and progress cadence on a real device.
- This stage records no `ANDROID/DEVICE_TEST_RESULTS.md` evidence (CONTRACTS §10). Any future runtime claim must be accompanied by `adb devices` output in that file.
- Separately, the engine-availability blocker (ledger §0) means no end-to-end send/receive can run even if a device were connected.
