# Receive Workflow — Stage 7 (`UI/RECEIVE_WORKFLOW.md`)

**Owner:** D5 (Team D — Receive workflow). **Exclusive path:** this file only
(`AUDIT/STAGE7_EXECUTION_LEDGER.md:40`). It does not modify the binding contract
(`UI/STAGE7_CONTRACT.md`) or any implementation file.

**Audience:** Stage 7 integrators, Team D implementers (D1–D4), QA (Team J), reviewers.
**Status of this document:** DESIGN / CONTRACT-DERIVED. It specifies the receive flow
against the frozen seams; it does **not** claim any compiled, tested, or device-verified
behavior. Where behavior depends on an absent engine, the status is `BLOCKED`, stated
plainly. See §12 (Honest status) and §13 (Boundary rules).

**Grounding sources (all read 2026-11-27):**
- Binding UI contract: `UI/STAGE7_CONTRACT.md:1-97` (tokens §2, navigation §3, model §4,
  ViewModel §5, permission/QR rules §0.6–0.7).
- UI-facing API surface: `ANDROID/API_SURFACE.md:1-292` (model §1, coordinator §2,
  flows §4, honest status §3).
- Frozen interface lock: `ANDROID/CONTRACTS.md:1-117` (engine rule line 61, permission
  rule §9 lines 107-111, SAF §4, notifications §5).
- Stage 6 handoff / limitations: `ANDROID/STAGE_7_HANDOFF.md:1-260`,
  `ANDROID/KNOWN_LIMITATIONS.md:1-204`, `AUDIT/STAGE7_EXECUTION_LEDGER.md:7-24`.
- On-disk Stage 6 receive/destination plumbing:
  `ANDROID/FILE_SELECTION_AND_DESTINATIONS.md:1-116`,
  `app/src/main/kotlin/application/navigation/ReceiveScreen.kt:1-89` (legacy Stage 6
  screen — NOT the Stage 7 `:ui` module),
  `app/src/main/kotlin/application/dependency/UnavailableImplementations.kt:1-75`.
- Code grammar (upstream-pinned, beta repo — NOT yet bound to Android UI):
  `wormhole-android-beta/core/crypto/code/CodeCodecImpl.kt:1-128`,
  `wormhole-android-beta/notes2/team_a/A2_code_revalidation.md:16-29`,
  `wormhole-android-beta/notes/team_a/A1_api_entry_points.md:107`.

> **Reading rule.** “Observe” always means: collect `coordinator.transfers`
> (`StateFlow`) for durable rendering and `coordinator.events` (`Flow`) once-shot for
> toasts/banners/offers (`ANDROID/API_SURFACE.md:157`, `:130-136`). “Call” always means
> a method on the single injected `TransferCoordinator` (`UI/STAGE7_CONTRACT.md:7`,
> `:17-19`). No UI file touches sockets, crypto, Room, `ContentResolver` streams, or
> file paths (`ANDROID/API_SURFACE.md:9-20`).

---

## 1. Scope and route

The receive workflow owns the `receive` destination in the fixed route graph
(`UI/STAGE7_CONTRACT.md:34-45`):

```
receive                       (code entry → offer → destination)
```

Stage 7 ships a single `:ui` module (`com.wormhole.android.ui`) whose root composable is
`WormholeApp(coordinator: TransferCoordinator, settings: SettingsRepository, ...)`
(`UI/STAGE7_CONTRACT.md:15-19`). The receive flow is reached from Home (“Receive”), and
may be pre-filled by the **only** allowed deep link,
`wormhole://receive?code=...`, which must be argument-validated and must never log the
secret (`UI/STAGE7_CONTRACT.md:48`). Unknown or malformed args render an error/empty
state — never a crash (`UI/STAGE7_CONTRACT.md:34`).

The receive flow is a sequence of five UI phases, each an explicit state of
`ReceiveUiState` (§7), never ad-hoc booleans:

1. **CODE_ENTRY** — enter / paste / QR-scan a Wormhole code (§2–§3).
2. **CONNECTING** — create the receive session and observe connection progress (§5).
3. **OFFER** — inspect the incoming offer (sender label if provided, item list/sizes/total) (§6).
4. **DESTINATION** — choose an opaque destination label (§6.4).
5. **ACTIVE / TERMINAL** — accept/reject outcome, monitoring, and terminal states (§8–§9).

At every phase an `ENGINE_UNAVAILABLE` / `BLOCKED_ENGINE_UNAVAILABLE` fact may short-circuit
into an honest blocked state (§10). With the current Stage 6 baseline this is the
**expected** outcome, not an exception (`AUDIT/STAGE7_EXECUTION_LEDGER.md:7-19`).

---

## 2. Code entry — D1 surface

### 2.1 What the user sees
- A single-line code field with an “ Enter code ” hint, a **Paste** action, a **Scan QR**
  action, and a primary **Join** action. A secondary “ How do I get a code? ” help link
  points to non-secret guidance (“the sender reads you their code”).
- Field styling is token-only: `WormholeTheme.typography.bodyLarge`,
  `WormholeTheme.colorScheme.onSurface`, `WormholeTheme.shapes.medium`,
  `WormholeTheme.spacing.md` — no hardcoded `dp`/`sp`/`Color`
  (`UI/STAGE7_CONTRACT.md:21-30`).
- The field holds the raw entered code **in memory only**. It is never written to logs,
  analytics, Saved State, or `TransferRecord`; the contract forbids secrets in UI,
  persistence, and notifications (`ANDROID/CONTRACTS.md:100`,
  `ANDROID/API_SURFACE.md:192`, `ANDROID/NOTIFICATION_ARCHITECTURE.md:236-237`).

### 2.2 Paste
- **Trigger:** user taps Paste (or long-press → Paste).
- **Action:** read the clipboard text through the platform clipboard API in the
  ViewModel/UI event handler, assign it as the field value, then run the **same**
  validation as typed input (§3). No separate “paste grammar.” Clipboard contents are
  never logged.
- **Guard:** a blank paste leaves the field unchanged and shows no error (no spam). An
  overlong paste is bounded by the field's max-length policy (§3.3) and shows a
  non-secret “Code is too long” error rather than silently truncating into a different
  code.

### 2.3 Deep-link prefill
- `wormhole://receive?code=...` supplies the initial field value
  (`UI/STAGE7_CONTRACT.md:48`). The `code` argument is validated exactly like typed
  input (§3) before it is shown; malformed args produce an inline error state, never a
  crash (`UI/STAGE7_CONTRACT.md:34`). The value is not written to any log.
- The code is **not** auto-submitted: the user still taps Join. This preserves explicit
  user intent and avoids driving a coordinator call from an untrusted link.

---

## 3. Validation grammar (grounded, not invented)

The canonical Magic Wormhole code grammar is
`<nameplate>-<word>[-<word> ...]`: a numeric nameplate followed by hyphen-separated
words from the PGP word list. This is pinned upstream and reimplemented in Stage 2
(`wormhole-android-beta/core/crypto/code/CodeCodecImpl.kt:20-25`;
`wormhole-android-beta/notes2/team_a/A2_code_revalidation.md:16-29`). Critical facts a
UI validator must not get wrong:

| Fact | Evidence | UI consequence |
|---|---|---|
| Only the **first** `-` segment is validated; it must be all digits | `CodeCodecImpl.kt:67-79` (`split('-', limit=3).first()`, `all { it.isDigit() }`) | Validate nameplate, not the whole string, against the same rule. |
| Literal ASCII space `U+0020` anywhere → invalid | `CodeCodecImpl.kt:68-71` | Reject spaces with a code-level message; do not silently trim. |
| **No fixed word count** in the parser | `CodeCodecImpl.kt:20-24`; `A2_code_revalidation.md:18` (E1 accepted 3-word codes) | Do **not** require exactly two words. `7-guitar-elephant-tango` is valid. |
| No wordlist-membership check, no case folding, no trimming | `CodeCodecImpl.kt:25`, `:91-93`, `:116-117` | UI must not reject `1-CODE`, `1-Ä`, or a code whose words are not in the PGP list on grammar grounds. Case is significant (`CodeCodecImpl.kt:46-47`). |
| Unicode decimal digits accepted for nameplate | `CodeCodecImpl.kt:74-77`; `A2_code_revalidation.md:42` (`١٢-code`) | Use `Char.isDigit()` semantics, not ASCII-only regex. |
| Trailing/empty words and zero-mode are valid | `CodeCodecImpl.kt:22-24`, `:41` (`"1"`, `"0-"`, `"1-code--x"`) | Do not reject a trailing `-` or a bare numeric code as “incomplete.” |
| NFC normalization applies to password derivation, not validation | `CodeCodecImpl.kt:51-56`, `:95-100`, `:112-117` | UI validation is on the raw entered string; no NFKD/case normalization. |

### 3.1 UI validation policy
- **Approach:** implement a **client-side semantic mirror** of the upstream rule inside
  the `:ui` module or its ViewModel — never import `core/crypto/**`
  (`ANDROID/API_SURFACE.md:15`). It is a UX gate only; the engine/coordinator remains
  authoritative. A code that passes UI validation may still fail at protocol level
  (`FailureCategory.PROTOCOL`, `ANDROID/API_SURFACE.md:71`).
- **Rules (mirror):** (1) reject if the string contains `' '` → “Code contains spaces”;
  (2) let `nameplate = code.substringBefore('-')`; reject if empty or not
  `all(Char::isDigit)` → “Nameplate must be numbers”; (3) otherwise accept as
  well-formed. Do not check word count, word membership, case, or trailing hyphens.
- **Error messages are secret-free and stable** — they name the *rule*, never echo the
  entered code. (Upstream messages quote the code — `CodeCodecImpl.kt:83-86` — but that
  is a library diagnostic; the UI contract forbids secrets in UI surfaces,
  `ANDROID/API_SURFACE.md:192`.) So show “Code contains spaces.” / “Nameplate must be
  numeric.” with no `{code}` interpolation, and announce the same text to screen
  readers (§11).
- **Timing:** validate on Join (and optionally on focus loss for inline hints), not on
  every keystroke — avoids “Invalid” flashing while the user is mid-typing and avoids
  leaking whether a partially typed code is valid.

### 3.2 What “invalid code” is and is not
- A syntax failure (§3.1) never calls the coordinator: it stays in `CODE_ENTRY` with an
  inline error and a `UiEffect.Snackbar` only if the user retries.
- A **protocol-level** invalid/claim failure arrives from the coordinator as
  `TransferStatus.FAILED` + `FailureCategory.PROTOCOL` or `PlatformEvent.Error(PROTOCOL, …)`
  (`ANDROID/CONTRACTS.md:30-36`, `ANDROID/API_SURFACE.md:71`, `:134`). That is a
  different case (§9.3): show “The code could not be used. Check it with the sender.”
  and return to `CODE_ENTRY` without auto-resubmitting.
- “Expired session” is likewise a coordinator-observed failure, not a UI timer: the UI
  does **not** invent a countdown or expiration clock. It reacts to
  `FAILED`/`BLOCKED_ENGINE_UNAVAILABLE`/`INTERRUPTED` with the appropriate category
  (`ANDROID/API_SURFACE.md:45-56`, `:103`). Any future explicit “expired” category must
  be added by the contract owner, not inferred by the UI.

### 3.3 Input bounds
- Bound the field to a conservative maximum (e.g. 256 characters) to avoid unbounded
  text in the UI; this is a *display/UX* bound, not a protocol statement. The upstream
  validator imposes no word cap (`CodeCodecImpl.kt:20-24`), so an overlong-but-valid
  code should be surfaced as “Code is too long for this app” rather than silently
  accepted into a coordinator call. Document this as a deliberate UI policy in QA notes.

---

## 4. QR scan — alternate representation ONLY

### 4.1 What QR is (and is not)
- QR is an **alternate encoding of the same Wormhole code**, never a new protocol or a
  new pairing channel: “QR is an alternate representation of the original Wormhole code,
  never a new protocol” (`UI/STAGE7_CONTRACT.md:13`). The Stage 6 ledger repeats this:
  QR is implemented only as an alternate representation, and with engines absent there
  is no live code to show (`AUDIT/STAGE7_EXECUTION_LEDGER.md:19`).
- Upstream QR payload is `wormhole-transfer:<code>` (sender prints
  `qr.add_data(f"wormhole-transfer:{code}")`, `wormhole-android-beta/notes/team_a/A1_api_entry_points.md:107`).
  The receiver-side scanner must therefore: strip the exact `wormhole-transfer:` prefix
  if present, then feed the remainder through the **same §3 validator**. A raw code
  without the prefix is accepted as-is (manual-entry parity). No other scheme is
  trusted; unknown schemes are rejected as “Unrecognized QR code.”
- The UI must **not** generate a QR code from a fabricated/placeholder code. With the
  engine absent, no live code exists to encode → show an honest “QR unavailable — enter
  the code manually” state (`UI/STAGE7_CONTRACT.md:13`,
  `AUDIT/STAGE7_EXECUTION_LEDGER.md:19`). Team C owns QR **share** on the send side
  (`AUDIT/STAGE7_EXECUTION_LEDGER.md:39`); D5 owns this scan-spec doc only.

### 4.2 Camera permission — request only on explicit user action
- There is a genuine contract tension to flag honestly: the binding Stage 7 contract
  says “Camera permission ONLY on explicit user scan request (QR), never at startup”
  (`UI/STAGE7_CONTRACT.md:12`), while the frozen Stage 6 permission contract lists the
  allowed set as exactly `INTERNET`, `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_DATA_SYNC`,
  `POST_NOTIFICATIONS` and marks camera as **forbidden**
  (`ANDROID/CONTRACTS.md:107-111`). This document follows the binding Stage 7 contract
  for behavior (permission at scan request only) and records the conflict in §12 /
  §14 as an item for the integration lead. It does **not** silently add camera to the
  manifest — that file is owned by the lead (`UI/STAGE7_CONTRACT.md:17`).
- **Behavioral rules (must hold regardless of how the lead resolves the manifest):**
  1. No permission prompt at startup, on Home, or on mere entry to the `receive` route.
  2. The prompt is issued only inside the click handler of the **Scan QR** button, via
     the platform permission/Activity-Result API owned by the platform layer — never
     from a Composable side-effect that runs on composition (`UI/STAGE7_CONTRACT.md:12`,
     `:9`).
  3. If denied: keep manual entry fully usable, show a non-blocking explanation
     (“Camera needed to scan; you can type the code”), and do not re-prompt on every
     recomposition. A subsequent explicit Scan tap may prompt again with rationale.
  4. If permanently denied: offer only manual entry; no dead Scan button.
  5. No camera stream, image bytes, or scan-result secret is placed in `TransferProgress`,
     events, logs, or analytics (`ANDROID/API_SURFACE.md:192`).

### 4.3 Scan result handling
- On a successful scan: decode the string, apply the prefix rule (§4.1), validate
  (§3), populate the field, and navigate the user back to `CODE_ENTRY` with the code
  **pre-filled but not auto-submitted**. The user confirms with Join.
- On a malformed/unsupported QR: stay in `CODE_ENTRY`, show the secret-free error, and
  leave the field unchanged. Never fabricate a code to “make scanning work.”
- Camera/permission implementation itself is **not** in this doc's ownership: it is
  platform/scanner plumbing that the UI consumes through an Activity-Result-style
  seam (`ANDROID/API_SURFACE.md:229-233` describes the analogous SAF pattern). This doc
  specifies the UI contract around it; it does not claim a scanner exists on disk.

---

## 5. Connection progress — createReceive → CONNECTING

### 5.1 Exact coordinator interaction
- **Trigger:** user taps Join with a validated code.
- **Call:** `coordinator.createReceive(params: ReceiveRequest): String` — store the
  returned opaque `id`; never parse it (`ANDROID/API_SURFACE.md:142-157`, `:219`).
  The `ReceiveRequest` is built from safe inputs only: an optional safe display name
  and the opaque destination label (§6.4); the code value is passed through the
  request's documented field set, which is still marked ASSUMPTION by the integration
  lead (`ANDROID/STAGE_7_HANDOFF.md:56-69`, OUT-12 at `:243-244`). Construct it only
  from the frozen on-disk shape in `ContractTypes.kt` until teams ratify fields; do not
  invent fields in `:ui`.
- **Then:** `coordinator.begin(id): Boolean` starts/attaches the foreground service —
  only via this call; the UI never starts a `Service` itself
  (`ANDROID/API_SURFACE.md:236`, `:274`).
- **Observe:** `events` → `StateChanged(CONNECTING)` and `Progress` snapshots with
  `TransferStatus.CONNECTING → NEGOTIATING → WAITING_FOR_ACCEPT / ACTIVE`
  (`ANDROID/API_SURFACE.md:219-221`). Global banner reads `AppState` from
  `StateChanged` (`ANDROID/API_SURFACE.md:223-226`).
- **Boolean-return rule:** `Boolean` means “command accepted,” not “operation
  completed.” If `createReceive`/`begin` throws or returns false, re-read
  `transfers` for the real status; never display success from the return value
  (`ANDROID/API_SURFACE.md:157`, `:238`, `:290`).

### 5.2 Connection-progress UI
- Show a determinate *phase* list, not a fake byte progress bar:
  `Connecting → Negotiating → Awaiting offer`. Each step derives from the observed
  `TransferStatus`; highlight the current step, check prior steps, dim future steps.
- **No fabricated progress:** render a progress bar only when
  `bytesTotal > 0` AND status ∈ {`TRANSFERRING`, `COMPLETED`}; show ETA only when
  `speedBps > 0` AND status == `TRANSFERRING`, otherwise “—”
  (`UI/STAGE7_CONTRACT.md:78`). During CONNECTING/NEGOTIATING these guards are false,
  so **no bar and no ETA** are shown — only the phase label and a non-numeric spinner.
  Bytes/speed values come from the snapshot; the UI never recomputes or invents them
  (`ANDROID/API_SURFACE.md:100`).
- `AppState.DEGRADED` shows a non-fatal banner (connectivity or engine blocked);
  `AppState.RECOVERING` / `TransferStatus.INTERRUPTED` shows a restore banner with a
  “Resume” affordance that calls `begin(id)` (`ANDROID/API_SURFACE.md:117`, `:255`).
- **No polling / no `ConnectivityManager`** in UI; network state arrives via events
  (`ANDROID/API_SURFACE.md:226`, `ANDROID/CONTRACTS.md:103-105`).

### 5.3 Stage 6 reality check (do not misread as a UI bug)
The default on-disk coordinator, `NotWiredTransferCoordinator`, publishes exactly one
blocked snapshot (`status = BLOCKED_ENGINE_UNAVAILABLE`, `failure = ENGINE_UNAVAILABLE`,
`bytesTotal = 0`, `speedBps = 0.0`), an `Error(ENGINE_UNAVAILABLE, …)` and
`StateChanged(DEGRADED)` event, and its mutating calls fail closed:
`createReceive(...)` **throws** `EngineUnavailableException`, while `begin`,
`acceptIncoming`, `rejectIncoming`, `cancel` return `false`
(`app/src/main/kotlin/application/dependency/UnavailableImplementations.kt:37-74`).
Therefore, until a real engine is bound (OUT-4,
`ANDROID/STAGE_7_HANDOFF.md:219-220`), a normal receive attempt will **not** produce a
usable transfer id. The UI must catch/handle the thrown typed failure from
`createReceive` as `ENGINE_UNAVAILABLE` and land in the blocked state (§10), not crash
and not synthesize a fake id. This is a design requirement on the ViewModel boundary.

---

## 6. Incoming offer — details a user can actually decide on

### 6.1 Trigger and event shape
- The offer arrives one-shot as
  `PlatformEvent.IncomingOffer(id, summary, senderLabel)`
  (`ANDROID/CONTRACTS.md:32`, `ANDROID/API_SURFACE.md:124`, `:241-244`).
  Consume it via `LaunchedEffect` + channel; `transfers` remains the source of truth
  for rendering (`ANDROID/API_SURFACE.md:130-136`).
- `summary` is already safe (“Do not read file contents; summary is already safe”,
  `ANDROID/API_SURFACE.md:242`). Render it verbatim; never attempt to resolve names or
  paths from it. `senderLabel` is nullable — render it **only when the protocol/event
  supplies it**, with a neutral fallback such as “Sender” (or omit the row) when null.
  Never invent a sender identity, avatar, or “verified” badge: the event carries no such
  data. `verification` on `TransferProgress` is a separate secret-free result label
  (`ANDROID/API_SURFACE.md:102`, `:276`) and is not a sender identity.

### 6.2 Offer detail card
The card shows, using only event/snapshot safe fields:
- **Sender:** `senderLabel` when non-null (§6.1).
- **What is offered:** `summary` — the safe, already-formatted description.
- **Item list / sizes / total:** render these **only if** the coordinator actually
  supplies them. The frozen `IncomingOffer` carries a single `summary` string, not a
  structured list (`ANDROID/CONTRACTS.md:32`); `TransferProgress` carries
  `displayName` and `bytesTotal` but no per-item list (`ANDROID/API_SURFACE.md:80-93`).
  Therefore the honest behavior is: show the summary and `bytesTotal` (formatted by a
  shared size formatter, guarded `bytesTotal > 0`), and show `itemCount` only if a
  future contract adds it to the UI model. Do **not** parse the summary into a fake
  file list, and do **not** fabricate per-file sizes. If a structured offer list is
  later added to the contract, the card consumes it as safe display names + sizes and
  shows “N items · total size.” This limitation is recorded in §12 and §14.
- **Optional destination preview:** the chosen opaque label (§6.4), shown as a label
  only.

### 6.3 Accept / Reject affordances
- Exactly two primary actions: **Accept** and **Reject**, plus a non-destructive
  “Not now”/back that leaves the offer pending without calling the coordinator.
- **No auto-accept.** There is no contract or policy permitting automatic acceptance;
  accept requires an explicit user action. “no auto-accept without explicit policy”
  (objective) is satisfied by requiring the Accept tap; if a future product policy wants
  auto-accept, it must be a documented, user-visible setting owned by the integration
  lead, not a UI default. In Stage 6/7 no such policy exists.
- Terminal/suspicious-offer guard: before showing the card, check the snapshot for
  `status == BLOCKED_ENGINE_UNAVAILABLE` / `failure == ENGINE_UNAVAILABLE` (§10) so the
  card does not promise a transfer that cannot start.

### 6.4 Destination selection (opaque label only)
- **Trigger:** user taps “Choose destination” (on the offer card or in CODE_ENTRY before
  Join). Per the frozen flow, SAF picking (e.g. `ACTION_CREATE_DOCUMENT` /
  `ACTION_OPEN_DOCUMENT_TREE`) is launched via Activity Result APIs, and the UI passes
  the returned **opaque label** into `ReceiveRequest(destinationLabel = …)`
  (`ANDROID/API_SURFACE.md:228-233`, `ANDROID/CONTRACTS.md:76-81`).
- **Critical boundary:** the UI receives a human-readable **label**, never a
  filesystem path, `content://` URI string, row id, or secret
  (`ANDROID/API_SURFACE.md:17`, `:173`). Legacy Stage 6 code kept this boundary by
  letting the user type a label and passing it through
  `ReceiveRequest(destinationLabel = destinationLabel.ifBlank { null })`
  (`app/src/main/kotlin/application/navigation/ReceiveScreen.kt:44-69`); the Stage 7
  UI keeps the same “label only” semantics but must use the validated SAF/permission
  seam rather than a free-text path (`ANDROID/FILE_SELECTION_AND_DESTINATIONS.md:64-69`:
  `safeLabel` clips and sanitizes; no path is carried in `TransferProgress.destinationLabel`).
  A known safe convenience label is `"Downloads"` as an opaque display label
  (`ANDROID/FILE_SELECTION_AND_DESTINATIONS.md:71-79`); even that is a label, not a path.
- **Presentation:** a row/bottom-sheet “Destination: {label}” with Change/Clear.
  It never renders a URI. When null, show “Choose where to save” and require a choice
  before Accept if product policy requires it; otherwise leave destination optional and
  let the coordinator apply its default. Document the chosen policy in QA notes.
- **Revocation:** if a prior destination grant is revoked, the coordinator surfaces
  `FailureCategory.URI_REVOKED` via `Progress`/`Error`; the UI must **prompt
  re-selection**, never try to reconstruct a URI or re-take a grant
  (`ANDROID/API_SURFACE.md:73`, `:173`, `:231`;
  `ANDROID/FILE_SELECTION_AND_DESTINATIONS.md:85-93`). Re-selection returns to the
  DESTINATION phase with a non-blocking “Destination no longer available” banner.

---

## 7. ViewModel state contract (Team D D4 owns implementation)

Follow the mandatory shape: `StateFlow<UiState>` + one-shot `SharedFlow<UiEffect>`,
collected with `collectAsStateWithLifecycle()`
(`UI/STAGE7_CONTRACT.md:80-85`). Suggested receive shape (owned by D4, must not leak
internals):

```kotlin
sealed interface ReceiveUiState {
    data object Loading : ReceiveUiState
    data class CodeEntry(
        val code: String,
        val validationError: String?,     // secret-free rule text, never the code
        val destinationLabel: String?,
        val qrAvailable: Boolean = false  // false while engine absent (§4.1)
    ) : ReceiveUiState
    data class Connecting(
        val id: String,
        val phase: ConnectionPhase          // CONNECTING | NEGOTIATING | AWAITING_OFFER
    ) : ReceiveUiState
    data class Offer(
        val id: String,
        val summary: String,
        val senderLabel: String?,
        val bytesTotal: Long?,              // only when contract supplies it
        val itemCount: Int?,                // only when contract supplies it
        val destinationLabel: String?
    ) : ReceiveUiState
    data class Active(val id: String, val snapshot: UiTransfer) : ReceiveUiState
    data class Blocked(val reason: String) : ReceiveUiState   // ENGINE_UNAVAILABLE
    data class Error(val failure: UiFailure, val message: String) : ReceiveUiState
}

sealed interface ReceiveUiEffect {
    data class Snackbar(val message: String) : ReceiveUiEffect
    data object NavigateToTransfers : ReceiveUiEffect
    data object PromptCameraPermission : ReceiveUiEffect
    data object PromptDestinationReselection : ReceiveUiEffect
}
```

- Consume canonical UI models from `ui/.../model/UiModels.kt`
  (`UiTransferStatus`, `UiFailure`, `UiTransfer`) owned by the integration lead
  (`UI/STAGE7_CONTRACT.md:51-76`). Mapping lives only in `model/UiMappers.kt`;
  `BLOCKED_ENGINE_UNAVAILABLE → BLOCKED` and no other mapping invents states
  (`UI/STAGE7_CONTRACT.md:76`). Do not define a parallel status enum in the feature.
- The ViewModel calls only `TransferCoordinator`; it holds no sockets, Room, URI
  streams, or crypto (`UI/STAGE7_CONTRACT.md:9-10`, `ANDROID/API_SURFACE.md:15-18`).
- Store the opaque transfer `id` in ViewModel state for `acceptIncoming`,
  `rejectIncoming`, `cancel`, `begin`, and detail navigation; never parse it
  (`ANDROID/API_SURFACE.md:96`).
- Config change / process recreation: state is rebuilt by re-collecting `transfers`
  and replaying the current `id`; the entered code may be restored from Saved State
  only if the lead permits it (secret-handling decision) — default is **do not persist
  the code** (`ANDROID/CONTRACTS.md:100`, `UI/STAGE7_CONTRACT.md:48`). With no device
  and no engine, restoration behavior is `BLOCKED — no device` for runtime proof.

---

## 8. Accept / Reject — exact calls and observed states

| User action | Coordinator call | Observe | UI result |
|---|---|---|---|
| Accept | `coordinator.acceptIncoming(id): Boolean` | `Progress` → `ACTIVE` → `COMPLETED`; or `FAILED` | Show transfer as active; enable detail/Open only on `COMPLETED` + non-null `verification` |
| Reject | `coordinator.rejectIncoming(id): Boolean` | `CANCELLED` or `FAILED(PEER_REJECTED)` on the remote side (`ANDROID/API_SURFACE.md:246-249`) | Close offer, show “Offer declined,” return to Home/transfers |
| Not now | **no call** | `transfers` unchanged | Offer card dismissed from this screen; it can reappear via a fresh `IncomingOffer` event |
| Cancel (while active) | `coordinator.cancel(id): Boolean` | `CANCELLED` (`ANDROID/API_SURFACE.md:257-260`) | Confirm cancel first; then show cancelled state |

- Boolean returns are command acceptance only; the real outcome comes from
  `transfers` (`ANDROID/API_SURFACE.md:157`, `:249`). On `false`, show a non-fatal
  message and re-read status (`INTERRUPTED` / `BLOCKED_ENGINE_UNAVAILABLE`).
- Notification actions ACCEPT / REJECT must call these **same** coordinator methods —
  the UI never reimplements transport logic (`ANDROID/API_SURFACE.md:268-271`,
  `:243-249`). Note the Stage 6 review found the on-disk notification action/extra keys
  mismatched and the receiver undeclared (`ANDROID/SECURITY_REVIEW.md:137`, H-3); Stage 7
  must not rely on that broken chain until the lead reconciles it. This is recorded in
  §12/§14 and is outside D5's ownership.
- **Open completed file:** only when status is `COMPLETED` and `verification` is a
  non-null successful label (`ANDROID/API_SURFACE.md:274-276`). Open through SAF via the
  platform seam; the UI never constructs a filesystem path. In Stage 6 no `COMPLETED`
  snapshot can be produced honestly (`ANDROID/KNOWN_LIMITATIONS.md:135`, LIM-16), so
  this affordance is effectively unreachable until OUT-4 is closed.

---

## 9. Error taxonomy (user-facing, mapped from contract categories)

All messages are secret-free; use `detail` only as the contract guarantees
(`ANDROID/API_SURFACE.md:102`, `:134`). Pair message with `UiFailure` via the lead's
mapper (`UI/STAGE7_CONTRACT.md:76`). Never expose raw exceptions or event payloads
beyond the provided `message`.

| Condition | Observed state / category | User-facing guidance | Next UI action |
|---|---|---|---|
| **Invalid code (syntax)** | local validation only (§3) | “Code contains spaces.” / “Nameplate must be numbers.” | Stay in CODE_ENTRY; no coordinator call |
| **Invalid code (protocol/claim)** | `FAILED` / `PROTOCOL`, or `Error(PROTOCOL, …)` (`ANDROID/API_SURFACE.md:71`) | “The code could not be used. Check it with the sender.” | Return to CODE_ENTRY; no auto-retry |
| **Expired session** | `FAILED` / `PROTOCOL` (no dedicated “expired” category exists in the frozen enum, `ANDROID/CONTRACTS.md:13-16`) | “This code is no longer valid. Ask the sender for a new one.” | Return to CODE_ENTRY; request a fresh code |
| **Rejected (remote declined)** | `FAILED` / `PEER_REJECTED` (`ANDROID/API_SURFACE.md:72`) | “The sender declined this transfer.” | Close offer; return Home |
| **Connection failure** | `FAILED` / `NETWORK`, `AppState.DEGRADED` (`ANDROID/API_SURFACE.md:68`, `:117`) | “Connection unavailable. Check your connection and try again.” | Retry Join (explicit tap); do not poll |
| **Interrupted / process death** | `INTERRUPTED`, `AppState.RECOVERING` (`ANDROID/API_SURFACE.md:55`, `:116`, `:255`) | “Transfer was interrupted. Resume or start a new transfer.” | Offer `begin(id)` resume; no claim of in-place resume (`ANDROID/PROCESS_DEATH_AND_RECOVERY.md:13`) |
| **Storage / out of space** | `STORAGE` / `INSUFFICIENT_SPACE` (`ANDROID/API_SURFACE.md:69`) | “Not enough space at the destination.” | Prompt destination re-selection |
| **Permission (notifications)** | `PERMISSION` (`ANDROID/API_SURFACE.md:70`, `:271`) | “Notifications are off; transfers still work in the app.” | Settings guidance; never request forbidden permissions (`ANDROID/CONTRACTS.md:107-111`) |
| **URI revoked** | `URI_REVOKED` (`ANDROID/API_SURFACE.md:73`, `:173`) | “The destination is no longer available.” | Prompt re-selection (§6.4), never reconstruct a URI |
| **ENGINE_UNAVAILABLE** | `BLOCKED_ENGINE_UNAVAILABLE` + `ENGINE_UNAVAILABLE`; Stage 6 default (`ANDROID/API_SURFACE.md:74`, `:205-209`) | “Transfers are unavailable: the transfer engine isn’t installed in this build.” | Show blocked state (§10); no retry that fabricates success |
| **Internal fallback** | `INTERNAL` (`ANDROID/API_SURFACE.md:75`) | “Something went wrong. Try again.” | Return to CODE_ENTRY; diagnostics only via non-secret `detail` |

- “Expired session” and “rejected” are distinguished by the **category the coordinator
  publishes**, not by UI timers or by parsing `detail`. If a future contract adds an
  explicit expiry signal, map it then; do not infer it locally.
- Do not attempt socket/engine interpretation of an error (`ANDROID/API_SURFACE.md:134`).

---

## 10. Honest ENGINE_UNAVAILABLE / BLOCKED behavior

This is the **central honesty requirement** for Stage 7 receive
(`UI/STAGE7_CONTRACT.md:9`, `ANDROID/CONTRACTS.md:61`,
`AUDIT/STAGE7_EXECUTION_LEDGER.md:19`):

- When `createReceive` throws `EngineUnavailableException` or the snapshot reports
  `BLOCKED_ENGINE_UNAVAILABLE`, transition to `ReceiveUiState.Blocked` with a stable
  explanatory reason; show an engine-banner visible on the receive screen (the legacy
  Stage 6 screen already rendered such a banner, `ReceiveScreen.kt:53`).
- **Never** render a fabricated code, transfer id, QR code, byte count, speed, ETA,
  or completed state. `bytesTotal = 0` / `speedBps = 0.0` in the blocked snapshot
  (`UnavailableImplementations.kt:43-45`) must not become a “0% complete” progress bar —
  the progress guard in `UI/STAGE7_CONTRACT.md:78` forbids it.
- Keep the code-entry UI usable (the user can still enter/scan a code) but clearly
  marked “Transfers unavailable in this build.” Accept/Reject affordances on a real
  offer may be shown for contract completeness, but they will fail closed (`false`) on
  the default coordinator (`UnavailableImplementations.kt:69-70`) — surface that as a
  non-fatal message, not as a successful accept.
- Settings cannot enable the engine; the engine banner is informational
  (`ANDROID/API_SURFACE.md:278-281`). Do not add a UI toggle.

---

## 11. Accessibility, responsiveness, and test cases

### 11.1 Accessibility (must hold; a11y audits owned by Team I, `AUDIT/STAGE7_EXECUTION_LEDGER.md:45`)
- Every field/action has a label: code field `contentDescription`/`label` “Wormhole
  code”; Paste, Scan QR, Join, Accept, Reject, Choose destination each have a clear
  name and role. Error text is associated with the field and announced
  (`UI/STAGE7_CONTRACT.md:49`: loading/empty/error/content states on every screen).
- Validation errors are **secret-free** (§3.1) so screen-reader announcements cannot
  leak the code. The code text field is not read aloud by a “value announced” pattern
  that would echo the secret in logs; standard field behavior is fine, but no custom
  TTS of the code.
- Touch targets ≥ the design-system minimum from Team A / a11y audit; colors and
  contrast from `WormholeTheme` tokens (light + dark via `darkTheme`,
  `UI/STAGE7_CONTRACT.md:22-28`).
- Motion (phase-list highlight transitions, card entrance) uses `WormholeTheme.motion`
  and is gated on reduced motion (`UI/STAGE7_CONTRACT.md:28`, `:30`).
- Keyboard: Tab order Code field → Paste → Scan QR → Choose destination → Join;
  Enter submits Join only when validation passes; focus moves to the error on failure.
  Configuration change (rotation) preserves field state per §7 policy.

### 11.2 Responsive (WindowSizeClass; Team I/B own layout switching, `UI/STAGE7_CONTRACT.md:47`)
- Compact: stacked field, full-width actions, offer card as a vertical card;
  destination via bottom sheet.
- Medium/expanded: two-column code+help layout; offer detail card uses a side panel;
  navigation via Rail/drawer per the fixed graph (`UI/STAGE7_CONTRACT.md:47`).
- The offer card must remain readable when `senderLabel`/`summary` are long — wrap,
  do not ellipsize away the file description; respect font scaling (`sp` only,
  `UI/STAGE7_CONTRACT.md:24`).

### 11.3 Test cases (implemented by Team J; D5 specifies them, does not own test files)
JVM Compose/ViewModel tests with a **fake** `TransferCoordinator`
(`UI/STAGE7_CONTRACT.md:8`, `ANDROID/API_SURFACE.md:207`, `:257`):
1. `code_accepts_two_word_code` — `123-purple-elephant` passes validation.
2. `code_accepts_three_word_code` — `7-guitar-elephant-tango` passes (no fixed word count).
3. `code_accepts_unicode_digits_and_trailing_hyphen` — `١٢-code`, `0-`, `1` pass.
4. `code_rejects_spaces` — `4 oops spaces`, ` 4-oops` fail with secret-free message.
5. `code_rejects_non_numeric_nameplate` — `four-oops` / `code-code` fail.
6. `code_does_not_casefold` — `1-CODE` distinct from `1-code` (no normalization in UI).
7. `qr_strips_wormhole_transfer_prefix` — `wormhole-transfer:4-purple-sausages` →
   field becomes `4-purple-sausages`; unknown scheme rejected.
8. `qr_scan_does_not_request_camera_at_startup` — no permission effect on entry to route.
9. `join_calls_createReceive_then_begin` — fake records exact calls, id stored.
10. `offer_renders_senderLabel_when_present_and_neutral_fallback_when_null` — no invented identity.
11. `offer_does_not_fabricate_file_list` — only summary + supplied bytesTotal shown.
12. `accept_and_reject_call_coordinator` — `acceptIncoming(id)` / `rejectIncoming(id)` exact id.
13. `no_auto_accept` — receiving an `IncomingOffer` never calls accept without user tap.
14. `uri_revoked_prompts_reselection` — `Error(URI_REVOKED)` emits `PromptDestinationReselection`.
15. `engine_unavailable_throw_lands_in_blocked` — fake `createReceive` throws
    `EngineUnavailableException`; state is `Blocked`, no progress/success rendered.
16. `blocked_snapshot_renders_no_progress_bar` — `bytesTotal=0`, status BLOCKED → no bar/ETA.
17. `invalid_deep_link_shows_error_not_crash` — malformed `?code=`.
18. `error_messages_contain_no_code` — assert no entered code substring in any error text.
19. `config_change_preserves_policy` — rotation keeps state per §7 (no secret persisted by default).
20. `reduced_motion_disables_phase_animation` — token/motion gate respected.

**BLOCKED — device/UI-runtime cases (no `adb devices`, no AVD; `ANDROID/KNOWN_LIMITATIONS.md:71-95`, BLK-5):**
camera permission dialog and actual QR decode, SAF picker + grant revoke, notification
ACCEPT/REJECT actions, FGS start via `begin`, and any transfer completion. Record as
`BLOCKED — no device`, never PASS (`UI/STAGE7_CONTRACT.md:96`).

---

## 12. Honest status (what is real, what is not)

| Item | Status | Evidence |
|---|---|---|
| `TransferCoordinator` seam, `ReceiveRequest`, events, statuses | **DECLARED SEAM** (contract types; UI fakeable) | `ANDROID/API_SURFACE.md:196-208`; `ANDROID/CONTRACTS.md:39-59` |
| Stage 4 transit engine | **NOT IMPLEMENTED** | `ANDROID/KNOWN_LIMITATIONS.md:27-35`, BLK-1 |
| Stage 5 transfer engine | **NOT IMPLEMENTED** | `ANDROID/KNOWN_LIMITATIONS.md:37-43`, BLK-2 |
| Default coordinator receive calls | **FAIL CLOSED** (`createReceive` throws; `begin`/accept/reject return false) | `UnavailableImplementations.kt:63-72`; `ANDROID/KNOWN_LIMITATIONS.md:45-49` |
| No end-to-end receive success possible today | **BLOCKED** | `ANDROID/KNOWN_LIMITATIONS.md:135`, LIM-16 |
| Device runtime (camera/SAF/FGS/notifications/network) | **BLOCKED — no device** | `ANDROID/KNOWN_LIMITATIONS.md:71-95`; `adb devices` empty |
| Code grammar facts (§3) | **VERIFIED from upstream-pinned source** (beta repo, not Android UI) | `CodeCodecImpl.kt:67-117`; `A2_code_revalidation.md:16-29` |
| QR payload `wormhole-transfer:<code>` | **VERIFIED from pinned upstream notes** (sender side) | `A1_api_entry_points.md:107` |
| Camera permission: Stage 7 rule vs Stage 6 allowed set | **CONFLICT — lead must resolve** (§4.2) | `UI/STAGE7_CONTRACT.md:12` vs `ANDROID/CONTRACTS.md:107-111` |
| Structured file list / sizes in `IncomingOffer` | **ABSENT from frozen contract** — do not fabricate (§6.2) | `ANDROID/CONTRACTS.md:32`; `ANDROID/API_SURFACE.md:80-93` |
| Notification action chain on disk | **DEFECTIVE at Stage 6 snapshot** — do not rely on it | `ANDROID/SECURITY_REVIEW.md:137` (H-3) |
| This doc's tests / compile | **NO TESTS RUN, NO COMPILE** — design only | D5 owns this doc only (`AUDIT/STAGE7_EXECUTION_LEDGER.md:40`) |

**Implication:** implement the complete receive UI against these seams, build a JVM fake
coordinator for previews/tests, and expect `BLOCKED_ENGINE_UNAVAILABLE` / `DEGRADED` as
the honest first-run result. Do not “work around” the missing engine by simulating a
code, an offer, bytes, or success (`UI/STAGE7_CONTRACT.md:8-9`,
`ANDROID/API_SURFACE.md:209`).

---

## 13. Boundary rules (non-negotiable, receive-specific)

1. **No internals import.** `:ui` receive code never imports `core/transit/**`,
   `core/crypto/**` (including `CodeCodecImpl`), `core/mailbox/**`, `core/transfer/**`,
   `platform/foreground/**`, `platform/storage/**`, `platform/networking/**`,
   `platform/sharing/**`, `platform/permissions/**`, or Room
   (`ANDROID/API_SURFACE.md:15`). The §3 validator is a UI-local mirror, not an import.
2. **No secrets/paths in UI.** No `content://` string, filesystem path, key,
   passphrase, or raw code is put into `TransferProgress`, events, logs, Saved State, or
   test names (`ANDROID/API_SURFACE.md:17`, `:192`; `ANDROID/CONTRACTS.md:100`).
   `destinationLabel` is an opaque label, rendered as-is (`ANDROID/API_SURFACE.md:102`).
3. **No I/O in Composables.** Validation, coordinator calls, clipboard reads,
   permission requests, and SAF launches go through the ViewModel / platform seams
   (`UI/STAGE7_CONTRACT.md:10`, `ANDROID/API_SURFACE.md:16`).
4. **One design system.** Only `WormholeTheme.*` tokens; no hardcoded
   `Color(...)`/`dp`/`sp` in `ui/.../receive/**` (`UI/STAGE7_CONTRACT.md:30`).
5. **One coordinator.** All receive actions go through the single injected
   `TransferCoordinator` (`UI/STAGE7_CONTRACT.md:7`); no second client, no direct service
   start.
6. **One-shot events.** `IncomingOffer`, `Error`, `StateChanged`, `Progress` are
   consumed once, never stored as durable truth (`ANDROID/API_SURFACE.md:136`).
7. **No fake data in production.** Previews/tests may use a fake coordinator
   (`UI/STAGE7_CONTRACT.md:8`); production observes the injected real one.
8. **No fabricated progress/success.** Progress/ETA guards and engine-blocked honesty
   are mandatory (`UI/STAGE7_CONTRACT.md:78`, `ANDROID/API_SURFACE.md:205-209`).

---

## 14. Open items / deviations for the integration lead

1. **Camera permission conflict (§4.2):** Stage 7 allows camera on explicit scan request
   (`UI/STAGE7_CONTRACT.md:12`); Stage 6 §9 forbids camera entirely
   (`ANDROID/CONTRACTS.md:107-111`). D5 follows the binding Stage 7 rule for behavior but
   does not edit the manifest (lead-owned). Lead must reconcile and record the decision.
2. **`ReceiveRequest` field set is ASSUMPTION-marked** (`ANDROID/STAGE_7_HANDOFF.md:243-244`):
   D5 documents “code + opaque destination label + safe display name” but the exact
   field names must be ratified before D4 locks construction. Method names are frozen.
3. **No structured offer list in contract** (§6.2): item list/per-file sizes cannot be
   rendered without inventing data. Lead may extend `IncomingOffer`/UI model in a future
   iteration; this doc then updates.
4. **Expired-session signal absent** (§9): mapped to `PROTOCOL` today; needs a contract
   decision for a dedicated category if product wants distinct copy.
5. **Notification action chain defect** (`ANDROID/SECURITY_REVIEW.md:137`): Stage 7 UI
   calls the same coordinator methods, but the on-disk notification actions are not a
   reliable trigger until the lead fixes the action/extra mismatch and receiver
   declaration.
6. **QR scanner implementation:** this doc specifies the UI contract only; no scanner
   implementation or camera plumbing exists in `:ui` ownership. With no engine, QR
   degrades to manual entry (`AUDIT/STAGE7_EXECUTION_LEDGER.md:19`).
7. **Device verification:** all runtime receive cases remain `BLOCKED — no device`;
   no compile/test PASS is claimed by this document (`UI/STAGE7_CONTRACT.md:96`).

---

## 15. Evidence and citation index

- `UI/STAGE7_CONTRACT.md:7-13` boundary, honest state, permission, QR rules; `:15-19`
  module root; `:21-30` tokens; `:34-45` routes/deep link; `:51-78` model/progress guard;
  `:80-85` ViewModel shape; `:88-97` ownership/evidence.
- `ANDROID/API_SURFACE.md:9-20` boundary; `:24-136` observable model and event handling;
  `:140-173` coordinator and request shapes; `:196-209` declared vs implemented;
  `:213-281` interaction flows; `:285-292` implementer rules.
- `ANDROID/CONTRACTS.md:5-37` model; `:39-61` capability + engine rule; `:76-81` SAF;
  `:83-88` notifications; `:97-111` persistence/network/permissions.
- `ANDROID/STAGE_7_HANDOFF.md:1-8` honest framing; `:16-98` stable seams/types/events;
  `:206-260` outstanding items and safe actions.
- `ANDROID/KNOWN_LIMITATIONS.md:12-21` vocabulary; `:25-113` blockers; `:116-162`
  limitation register; `:166-189` explicit non-claims.
- `AUDIT/STAGE7_EXECUTION_LEDGER.md:7-19` baseline; `:33-47` team/ownership matrix.
- `ANDROID/FILE_SELECTION_AND_DESTINATIONS.md:62-93` destinations + revocation.
- `app/src/main/kotlin/application/dependency/UnavailableImplementations.kt:37-74`
  default fail-closed coordinator; `app/src/main/kotlin/application/navigation/ReceiveScreen.kt:24-89`
  legacy receive screen.
- `wormhole-android-beta/core/crypto/code/CodeCodecImpl.kt:20-25,51-117` code grammar;
  `wormhole-android-beta/notes2/team_a/A2_code_revalidation.md:16-29` validation facts;
  `wormhole-android-beta/notes/team_a/A1_api_entry_points.md:107` QR payload.
