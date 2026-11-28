# File Selection and Destinations (Stage 6)

**Ownership:** Team C documentation deliverable (C3). This document describes the on-disk code that implements selection, receiving destinations and revocation handling, and cites the frozen interface lock in `ANDROID/CONTRACTS.md` (especially §4 SAF, §6 share-sheet, §1 observable model, §9 permissions). It does not modify contracts and does not claim any runtime test result.

**Honest baseline:** Stage 4 transit and Stage 5 transfer engines are **not implemented** (`AUDIT/STAGE6_EXECUTION_LEDGER.md` §0). Selection/destination plumbing exists, but `begin(id)` always publishes `BLOCKED_ENGINE_UNAVAILABLE` and returns `false` (`platform/foreground/TransferCoordinatorImpl.kt:293-318`; CONTRACTS §2 line 61). No bytes are moved end-to-end, and there is no device to test SAF UI flows (ledger §0, second blocker).

---

## 1. Source map

| Concern | File |
|---|---|
| SAF pickers, grants, bounded streams | `platform/storage/DocumentManager.kt` |
| URI source/sink, tree source, text source, name policy, typed errors | `platform/storage/StreamSources.kt` |
| Downloads destination and free-space checks | `platform/storage/DownloadsDestination.kt` |
| Outbound share intents / inbound share parsing | `platform/sharing/OutboundShare.kt` |
| Request/response models and blocked-state coordinator | `platform/foreground/TransferCoordinatorImpl.kt`; `core/api/ContractModels.kt` |
| UI-facing contract map (boundary rules) | `ANDROID/API_SURFACE.md` §§2, 4 |

---

## 2. Sending individual files, multiple files, directories, and text

### 2.1 Individual and multiple files — local SAF selection (CONTRACTS §4)

- `DocumentManager.pickDocuments(mimeTypes = arrayOf("*/*"), multiple = true)` launches `ACTION_OPEN_DOCUMENT` through the injected `ActivityResultLauncher<Array<String>>` (`DocumentManager.kt:196-203`; launcher accessor `registerOpenDocument()` at `:168-172`). MIME types are validated non-empty/non-blank (`:464-467`).
- Results are opaque `content://` URIs. The adapter never calls `.path` or converts a URI into a file (`DocumentManager.kt:27-30`, `:458-462`). Per-file metadata is label-only: `displayNameFor` / `mimeTypeFor` / `sizeFor` (`:300-351`).
- Each returned URI can be wrapped as a `UriStreamSource`: it takes opaque `uri`, caller-supplied `size`/`displayName`/`mime`, sanitizes the name via `SafeName.sanitize`, and opens fresh bounded streams on demand (`StreamSources.kt:389-412`). A `-1` size becomes `UNKNOWN_SIZE` in progress reporting (`:406`).
- "Multiple files" is represented both by multi-pick selection and by the `ACTION_SEND_MULTIPLE` share path in §2.4; the coordinator's `SendRequest` currently carries one safe display name and `bytesTotal`, not a URI list (`TransferCoordinatorImpl.kt:95-100`) — the list-of-`StreamSource` shape lives in the `TransferEngineGateway.sendFiles(session, items, ...)` contract (`CONTRACTS.md` §2 line 56), which has no implementation on disk.

### 2.2 Directories (trees) (CONTRACTS §4 line 78)

- `DocumentManager.pickTree()` launches `ACTION_OPEN_DOCUMENT_TREE` via `registerOpenTree()` / `ActivityResultLauncher<Unit>` (`DocumentManager.kt:174-179`, `:205-208`).
- `DirectoryTreeSource` (`StreamSources.kt:441-520`) accepts the tree URI plus a **relative document-id** root. It validates that the root is not a traversal/path and that the tree URI contains no `..` (`:458-467`).
- `children()` enumerates child document IDs with `DocumentsContract.buildChildDocumentsUriUsingTree`, skips the tree root, and builds opaque child URIs with `DocumentsContract.buildDocumentUriUsingTree` (`:474-503`). `sourceFor(documentId, size, displayName, mime)` creates one bounded `UriStreamSource` per child (`:509-519`), so files are streamed independently with only one 64 KiB buffer live at a time. A null query cursor maps to `StorageFailure.UriRevoked` (`:490`).

### 2.3 Text

- `TextSource` (`StreamSources.kt:522-540`) is the in-memory source for small `EXTRA_TEXT` payloads: UTF-8 bytes, fixed safe display name `shared-text.txt`, MIME `text/plain`, still read through `BoundedInputStream`. It is explicitly documented as the only in-memory adapter, and callers must reject large payloads before constructing it (`:523-529`).
- Inbound text arrives as `IncomingShare.Text(text)` from `parseIncomingShare` when an `ACTION_SEND` has no `EXTRA_STREAM` but has `EXTRA_TEXT` (`platform/sharing/OutboundShare.kt:328-331`; CONTRACTS §6 line 94 says validate `EXTRA_TEXT`).

### 2.4 Outbound share-sheet sends (CONTRACTS §6)

- `SharePolicy` fixes the limits: `MAX_ITEM_COUNT = 100`, `MAX_ITEM_BYTES = 4 GiB`, `MAX_NAME_LENGTH = 128`, `REQUIRED_SCHEME = "content"` (`OutboundShare.kt:37-57`).
- `buildShareIntentSpec` / `checkOutgoingItem` require a `content://` URI, a strict MIME grammar (`validateOutgoingMime`, `:129-158`) and size ≤ 4 GiB; `checkOutgoingBatch` enforces 1..100 items (`:195-232`). Rejection reasons are fixed labels that never echo the input (`:86-99`).
- `buildAndroidShareIntent(safeName, mime, uri)` sets `ACTION_SEND`, `EXTRA_STREAM`, a safe `EXTRA_SUBJECT`, and **only** `FLAG_GRANT_READ_URI_PERMISSION` — no write, no persist, no broad storage permission (`OutboundShare.kt:261-277`). `buildChooser` adds no grants (`:279-287`). `sanitizeShareName` strips separators, controls, bidi overrides and leading dots (`:160-186`).
- `requestOutputDocument(documentManager, rawName, mime)` builds a validated create-document spec and delegates to `DocumentManager.createDocument` (`:289-303`) — the receive-side bridge to §3.

### 2.5 Inbound share selection (CONTRACTS §6)

`parseIncomingShare(intent)` (`OutboundShare.kt:305-351`):
1. Rejects actions other than `ACTION_SEND` / `ACTION_SEND_MULTIPLE` and invalid MIME (`:317-323`).
2. Derives a safe name from untrusted `EXTRA_SUBJECT` (`:325-326`).
3. Text-only `ACTION_SEND` → `IncomingShare.Text` (`:328-331`).
4. Collects `EXTRA_STREAM` (single or `ArrayList`) plus all `ClipData` item URIs, de-duplicates by opaque URI string (`:333-343`).
5. Rejects empty/>100 batches, any non-`content://` URI, and a size hint above 4 GiB (`EXTRA_ITEM_SIZE_BYTES`, `:347-354`). Returns `IncomingShare.Items(uris, safeName, mime)` (`:350`).

Per CONTRACTS §6 line 92, the receiver requires **no** broad storage permission: grants arrive with the intent.

---

## 3. Receiving into user-selected destinations

### 3.1 User-selected document / tree destination (CONTRACTS §4)

- The UI launches `ACTION_CREATE_DOCUMENT` via `DocumentManager.createDocument(mimeType, suggestedDisplayName)` (`DocumentManager.kt:181-186`, `:210-215`) or `ACTION_OPEN_DOCUMENT_TREE` via `pickTree()` (`:205-208`). `ACTION_CREATE_DOCUMENT` can also be requested from the share helper (`OutboundShare.kt:295-303`).
- A write stream is opened only after the write grant is verified: `openOutputStream(uri, append)` → `requireWritable(uri)` → `ContentResolver.openOutputStream(uri, "w"|"wa")` wrapped in `BufferedOutputStream(BUFFER_SIZE)` (`DocumentManager.kt:375-393`, `:476-484`).
- The adapter-level write sink is `UriStreamSink` (`StreamSources.kt:414-439`): opens a fresh bounded output stream in mode `"wt"` by default and maps revocation/read-only via `translate` (`:353-374`). Callers close streams deterministically; `copyUri` closes both ends via `use` (`DocumentManager.kt:438-452`).
- The consumer hands the coordinator an **opaque destination label** via `ReceiveRequest(destinationLabel = ...)` (`TransferCoordinatorImpl.kt:102-108`); `create` clips and sanitizes it with `safeLabel` (`:249`, `:423-425`). No path is ever carried in `TransferProgress.destinationLabel` (CONTRACTS §1 lines 27-28).

### 3.2 Downloads convenience (CONTRACTS §4, §9)

`DownloadsDestination.createOutputUri(context, safeDisplayName, mime)` (`platform/storage/DownloadsDestination.kt:146-184`):

- **API >= 29 (scoped storage):** inserts a `MediaStore.Downloads` row under `Environment.DIRECTORY_DOWNLOADS` with `IS_PENDING = 1` and returns `OutputTarget.MediaStore(uri)` — an opaque `content://` URI; **no** broad storage permission requested (`:166-178`, `:114-119`). The caller writes through `DocumentManager`/`UriStreamSink`, then calls `finalizeOutput(context, uri, sizeBytes)` to clear `IS_PENDING` and set the size (`:215-230`).
- **API <= 28 (no scoped storage):** returns `OutputTarget.NeedsSaf(CreateDocumentRequest(mime, name))`; the caller launches `ACTION_CREATE_DOCUMENT` through the Activity Result API. No raw path is built (`:180-183`, `:121-125`).
- Names are sanitized and collision-avoided (`sanitizeDisplayName` `:45-61`, `uniqueDisplayName` `:79-97`; best-effort lookup of existing names at `:186-213` degrades to an empty set on `SecurityException`).
- The UI sees only `DOWNLOADS_DISPLAY_LABEL = "Downloads"` (`:31-32`) — never a path, row ID or URI as a label.
- Free space: `checkFreeSpace` uses `StatFs` on `getExternalFilesDir`/`cacheDir` and returns `SpaceCheck.Ok`/`Insufficient`; `requireFreeSpace` throws `InsufficientSpaceException(required, available)` (`DownloadsDestination.kt:128-138`, `:232-259`), intended to map to `FailureCategory.INSUFFICIENT_SPACE` (`:250`).

Per CONTRACTS §9 line 109-110, allowed permissions are only `INTERNET`, `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_DATA_SYNC`, `POST_NOTIFICATIONS`; `READ/WRITE_EXTERNAL_STORAGE` and `MANAGE_EXTERNAL_STORAGE` are forbidden — none appear in the storage layer.

---

## 4. Permission-revocation flow

1. **Grant acquisition** — persistable grants are taken only after a user picker/create grant: `persistGrant(uri, writable)` (`DocumentManager.kt:229-244`) with read-only or read+write flags (`:64-69`); `SecurityException` → `StorageFailure.Revoked` (`:240-243`). Temporary grants are never persisted (`grantReadTo`, `:280-290`).
2. **Reuse gate** — before any stream open, `requireReadable` / `requireWritable` calls `hasPersistedPermission(uri, needWrite)` (`DocumentManager.kt:257-278`, `:469-484`). A missing write grant that still has read → `ReadOnly`; no grant → `Revoked`.
3. **Revoked provider signal** — `openInputStream` / `openOutputStream` translate `SecurityException` to `StorageFailure.Revoked` (`:358-393`); `StreamSources.translate` maps `FileNotFoundException`, `SecurityException` and `OperationCanceledException` to `UriRevoked` (`StreamSources.kt:353-358`). Null resolver streams and null tree cursors also map to revocation (`DocumentManager.kt:363`; `StreamSources.kt:490`).
4. **Typed error surface** — failures are secret-free (`describe(failure)` returns a stable code, `StreamSources.kt:98`) and correspond to frozen categories: `URI_REVOKED`, `INSUFFICIENT_SPACE`, `STORAGE`, `PERMISSION` (CONTRACTS §1 lines 13-16; `TransferCoordinatorImpl.kt:59-70`). `PlatformEvent.Error` messages are clipped/diagnostic-only (`:405-425`).
5. **UI guidance** — `TransferProgress.failure == URI_REVOKED` tells the UI to prompt re-selection of the document (`ANDROID/API_SURFACE.md:73`, `:173`, `:231`); the UI must never resolve or reconstruct a path.
6. **Release on revoke** — `releaseGrant(uri, writable)` calls `releasePersistableUriPermission` and tolerates an already-released grant (`DocumentManager.kt:246-255`). This is the documented "release on revoke" half of CONTRACTS §4 line 80.
7. **Engine-stop boundary** — even with a valid grant, `begin(id)` publishes `BLOCKED_ENGINE_UNAVAILABLE` / `ENGINE_UNAVAILABLE` and returns false (`TransferCoordinatorImpl.kt:293-318`), so in Stage 6 no revocation is observed during a real transfer.

The pure test suite also encodes the policy that revocation maps to `URI_REVOKED` and never silently re-takes the grant (`tests/storage/SafeNameAndUriPolicyTest.kt:208-214`); note those tests use mirrors, not production code (`tests/storage/TestSafeName.kt:7-24`).

---

## 5. Contract cross-reference

| Contract | How this document's code relates |
|---|---|
| `CONTRACTS.md` §1 | Safe `displayName`, opaque `destinationLabel`, secret-free `detail`/`verification`, `FailureCategory` values used throughout (`TransferCoordinatorImpl.kt:72-84`) |
| `CONTRACTS.md` §2 | `StreamSource`/`StreamSink` shapes feed `TransferEngineGateway.sendFiles/receiveFiles`; engine-availability rule enforced at `begin` |
| `CONTRACTS.md` §4 | Three Action Result flows, URI opacity, persistable-grant lifecycle, 64 KiB streaming — `DocumentManager.kt`, `StreamSources.kt` |
| `CONTRACTS.md` §6 | Share-sheet limits (≤100 items, ≤4 GiB/item), `EXTRA_TEXT`/`EXTRA_STREAM`/`ClipData` validation, revoked grants as typed errors — `OutboundShare.kt` |
| `CONTRACTS.md` §9 | No broad storage permissions; internal components not exported — storage/sharing layer requests none |

---

## 6. Verification status and BLOCKED

- **On-disk evidence only.** The behaviors above are read from the cited source files in this workspace on 2026-11-27. No compile, unit-test execution, or device run was performed for this document; no results are invented.
- **Pure JVM tests exist** at `tests/storage/SafeNameAndUriPolicyTest.kt` (338 lines) but operate on mirrored helpers (`tests/storage/TestSafeName.kt`) and are **not wired into a Gradle source set** (`TestSafeName.kt:15-24`), so no test pass is claimed.
- **BLOCKED — runtime file-selection/destination tests (no device):** `adb devices` is empty and no AVD exists (`AUDIT/STAGE6_EXECUTION_LEDGER.md` §0). Picker intents, provider grants/revocations, `MediaStore.Downloads` pending-row behavior (API 29+) and the API ≤ 28 SAF fallback cannot be exercised here. Per CONTRACTS §10 line 117, no Android runtime result may be claimed without `adb devices` evidence in `ANDROID/DEVICE_TEST_RESULTS.md` (not present).
- **BLOCKED — end-to-end transfer:** with Stage 4/5 engines absent, no file can actually be sent or received regardless of destination correctness.
