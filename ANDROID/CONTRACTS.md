# Stage 6 Frozen Contracts (Interface Lock)

All agents implement against these interfaces. No agent may change this file. Ownership: integration lead.

## 1. Observable transfer model (UI-facing; no socket/crypto/DB details)

```kotlin
enum class TransferDirection { SEND, RECEIVE }
enum class TransferStatus {
    QUEUED, CONNECTING, NEGOTIATING, WAITING_FOR_ACCEPT, ACTIVE,
    COMPLETED, FAILED, CANCELLED, INTERRUPTED, BLOCKED_ENGINE_UNAVAILABLE
}
enum class FailureCategory {
    NONE, NETWORK, STORAGE, PERMISSION, PROTOCOL, PEER_REJECTED,
    INSUFFICIENT_SPACE, URI_REVOKED, ENGINE_UNAVAILABLE, INTERNAL
}
data class TransferProgress(
    val id: String,
    val direction: TransferDirection,
    val displayName: String,          // safe display name only, never a path/secret
    val status: TransferStatus,
    val bytesTransferred: Long,
    val bytesTotal: Long,
    val speedBps: Double,
    val failure: FailureCategory,
    val detail: String?,              // secret-free, diagnostics only
    val destinationLabel: String?,    // opaque, never a filesystem path
    val verification: String?         // result label, no secrets
)
sealed interface PlatformEvent {
    data class Progress(val snapshot: TransferProgress) : PlatformEvent
    data class IncomingOffer(val id: String, val summary: String, val senderLabel: String?) : PlatformEvent
    data class StateChanged(val state: AppState) : PlatformEvent
    data class Error(val category: FailureCategory, val message: String) : PlatformEvent
}
enum class AppState { IDLE, CONNECTING, AWAITING_ACCEPT, TRANSFERRING, RECOVERING, DEGRADED }
```

## 2. Capability interfaces (implemented by platform adapters; fakeable on JVM)

```kotlin
interface TransferCoordinator {
    val transfers: StateFlow<List<TransferProgress>>
    val events: Flow<PlatformEvent>
    fun createSend(params: SendRequest): String                 // returns transfer id
    fun createReceive(params: ReceiveRequest): String
    fun acceptIncoming(id: String): Boolean
    fun rejectIncoming(id: String): Boolean
    fun cancel(id: String): Boolean
    fun begin(id: String): Boolean                             // starts/attaches FGS
    fun history(query: HistoryQuery): Flow<List<TransferRecord>>
    fun deleteHistory(id: String): Boolean                     // never deletes user files
}
interface TransferEngineGateway {                              // wraps Stage 4/5 engines
    suspend fun openSession(offer: EngineOffer): EngineSession
    suspend fun sendFiles(session: EngineSession, items: List<StreamSource>, onProgress: (Long, Long) -> Unit)
    suspend fun receiveFiles(session: EngineSession, sink: StreamSink, onProgress: (Long, Long) -> Unit)
}
```

**Engine availability rule:** the Stage 4 transit engine and Stage 5 transfer engine are NOT implemented on disk (see `AUDIT/STAGE6_EXECUTION_LEDGER.md` §0). `TransferEngineGateway` MUST throw a typed `EngineUnavailableException` and the coordinator MUST publish `TransferStatus.BLOCKED_ENGINE_UNAVAILABLE` with `FailureCategory.ENGINE_UNAVAILABLE`. No fake success; no simulated transfer is allowed.

## 3. Android foreground service contract (grounded in official docs)

Source: `https://developer.android.com/develop/background-work/services/fgs/service-types.md.txt` (fetched 2026-11-27).

- Target SDK 35 (Android 15); `minSdk 26`, compileSdk 35.
- Service type: `dataSync` (data upload/download, import/export, local file processing).
- Manifest: `android:foregroundServiceType="dataSync"`, `android:exported="false"`.
- Permissions: `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_DATA_SYNC`, `POST_NOTIFICATIONS`, `INTERNET`.
- `ServiceCompat.startForeground(id, notification, FOREGROUND_SERVICE_TYPE_DATA_SYNC)` (type bitmask passed for API 34+).
- Android 15 restriction: dataSync FGS may NOT be launched from `BOOT_COMPLETED`. No boot receiver will be registered.
- No `mediaProcessing`/`shortService`/`specialUse` misuse. No WorkManager as transport owner.
- Ongoing notification posted before service promotion; removed on stop; task-removal handled by explicit policy.

## 4. SAF contract

- `ACTION_OPEN_DOCUMENT`, `ACTION_OPEN_DOCUMENT_TREE`, `ACTION_CREATE_DOCUMENT` via Activity Result APIs.
- `content://` URIs are opaque: never `.path`, never string-to-file conversions.
- `takePersistableUriPermission` only on user-granted grants; release on revoke; catch `SecurityException`.
- Stream with `ContentResolver.openInputStream/openOutputStream` and bounded buffers (64 KiB).

## 5. Notification contract

- Channel `transfer_progress` (IMPORTANCE_LOW) + `transfer_alerts` (IMPORTANCE_DEFAULT).
- Progress updates throttled to <=5 Hz and only on change; no secrets/file content in text or extras.
- All `PendingIntent`s: `FLAG_IMMUTABLE or FLAG_UPDATE_CURRENT`; explicit component; action extras validated.
- Incoming offer actions: ACCEPT / REJECT; active: CANCEL / OPEN.

## 6. Share-sheet contract

- `ACTION_SEND` and `ACTION_SEND_MULTIPLE` receiver exported with `READ_EXTERNAL_STORAGE`? **No** — persistable URI grants arrive with the intent; no broad storage permission.
- MIME filter: `android.intent.action.SEND` + `android.intent.category.DEFAULT` + `mimeType */*`, plus `SEND_MULTIPLE`.
- Validate: action, type, `EXTRA_TEXT`, `EXTRA_STREAM`, `ClipData`, item count limit (<=100), size limit (<=4 GiB per item).
- Safe display names only; stream URIs; reject revoked grants as typed errors.

## 7. Persistence contract

Room database `wormhole_history.db`, single entity `TransferRecord` with columns:
`id, direction, displayName, itemCount, bytesTotal, startedAt, completedAt, status, failureCategory, transport, destinationLabel, verification`.
No secrets/keys/plaintext/file contents. Deleting history never touches user files. Indexes on `status`, `startedAt`, `direction`.

## 8. Network contract

`ConnectivityManager.registerDefaultNetworkCallback`; no polling. Capabilities: VALIDATED + INTERNET, transports Wi-Fi/cellular/Ethernet. Bridge to engine recovery. No private network details in logs.

## 9. Permission contract

Allowed: `INTERNET`, `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_DATA_SYNC`, `POST_NOTIFICATIONS`.
Forbidden: contacts, location, microphone, camera, accessibility, `READ/WRITE_EXTERNAL_STORAGE`, `MANAGE_EXTERNAL_STORAGE`.
Internal service exported=false; deep links disabled unless justified.

## 10. Build contract

Gradle 9.9.2 + AGP 8.7.x, Kotlin 2.0.21 (pinned toolchain compat), Compose BOM from Google Maven, Room, lifecycle, activity-compose, core-ktx, coroutines.
Repo resolution: `google()`, `mavenCentral()`.
No Android runtime test may be claimed without `adb devices` evidence in `ANDROID/DEVICE_TEST_RESULTS.md`.
