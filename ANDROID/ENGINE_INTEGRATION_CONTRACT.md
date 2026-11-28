# Stage 4/5 Engine Integration — Contract Additions (Stage 7 repair)

Date: 2026-11-28. Owner: integration lead. These additions extend the frozen Stage 6
contract **without breaking it** (all new fields are optional). They exist because a
real engine must surface a wormhole code and receive one.

## 1. Observable model

```kotlin
data class TransferProgress(
    /* …existing fields… */
    /** Sender-side wormhole code while waiting for the peer; display-only. NEVER log. */
    val code: String? = null,
)

sealed interface PlatformEvent {
    /* …existing… */
    /** The sender's allocated code is ready to display. NEVER log. */
    data class CodeReady(val id: String, val code: String) : PlatformEvent
}
```

Rules:
- `code` is populated only for `TransferDirection.SEND` while the session waits for the peer.
- The UI may display/copy it (the user must share it). It must never be written to logs,
  analytics, crash reports, or history records.
- When no engine is wired, `code` stays null and status stays `BLOCKED_ENGINE_UNAVAILABLE`.

## 2. Requests

```kotlin
data class SendRequest(
    val displayName: String,
    val destinationLabel: String? = null,
    val bytesTotal: Long = 0L,
    /** Opaque content references (content:// URI strings) resolved by the wired adapter. */
    val items: List<String> = emptyList(),
)

data class ReceiveRequest(
    val displayName: String = "Incoming transfer",
    val destinationLabel: String? = null,
    val senderLabel: String? = null,
    val summary: String = "Incoming transfer offer",
    /** The peer's wormhole code, validated by the UI before it reaches the engine. */
    val code: String? = null,
)
```

## 3. Engine seam (platform-only; not exposed to UI)

`platform/engine/EngineTypes.kt` defines the runner the coordinator drives:

```kotlin
interface EngineRunner {
    val available: Boolean
    suspend fun prepareSend(id: String, onCode: (String) -> Unit): PreparedSend
    suspend fun prepareReceive(id: String, code: String): PreparedReceive
    suspend fun send(prepared: PreparedSend, items: List<EngineSource>, onProgress: (Long, Long) -> Unit)
    suspend fun awaitOffer(prepared: PreparedReceive): RemoteOffer
    suspend fun acceptAndReceive(prepared: PreparedReceive, destination: EngineDestination, onProgress: (Long, Long) -> Unit)
    suspend fun reject(prepared: PreparedReceive)
    fun cancel(id: String)
}
```

## 4. State machine (real engine)

| Direction | Steps | Coordinator statuses |
|---|---|---|
| Send | createSend → allocate code → `CodeReady` → begin → offer → peer answer → stream | QUEUED → CONNECTING → WAITING_FOR_ACCEPT → ACTIVE → COMPLETED/FAILED |
| Receive | createReceive(code) → begin → join → offer received (`IncomingOffer`) → user accept → answer → stream | WAITING_FOR_ACCEPT → CONNECTING → NEGOTIATING → WAITING_FOR_ACCEPT → ACTIVE → COMPLETED |

`acceptIncoming(id)` is the only path that sends `file_ack`; no auto-accept unless the
user's persisted policy explicitly enables it. `rejectIncoming` sends a protocol reject.
`cancel` cancels the engine and the session.

## 5. Honesty invariants (unchanged)

- Progress/bytes come only from the engine callback (~200 ms snapshots).
- Completion requires the engine's `TransferResult.state == COMPLETED` **and**
  `protocolHashVerified == true`; otherwise the transfer is FAILED.
- With `engine.available == false`, `begin()` publishes BLOCKED_ENGINE_UNAVAILABLE and
  returns false — the legacy fail-closed path is preserved for builds without the engine.
- Codes are never logged; history records never contain codes or paths.
