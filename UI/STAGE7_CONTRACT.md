# Stage 7 Binding UI Contract (Interface Lock)

**Owner:** integration lead. **No agent may modify this file.** All 10 teams implement against it.

## 0. Non-negotiable integration rules

1. **One coordinator, one boundary.** UI depends only on `TransferCoordinator` (frozen in `ANDROID/CONTRACTS.md §2`). No UI file imports `core/**`, `platform/**`, `data/**`, `androidx.room.*`, sockets, crypto, or `ContentResolver` streams.
2. **No production mock data.** Previews/tests may fake `TransferCoordinator`; production flows observe the real injected coordinator.
3. **No fake progress / fake success.** The current engine state is `BLOCKED_ENGINE_UNAVAILABLE`. Every transfer action must surface this honestly via `TransferStatus`/`FailureCategory`. Never render fabricated bytes, speed, ETA, or completed states.
4. **No networking/crypto/file-transfer in Composables.** Use ViewModels + repository/coordinator boundaries.
5. **One design system.** All colors, typography, spacing, shapes, elevation, icons, motion live in `designsystem/` and `theme/`. No hardcoded dp/sp/color values in feature composables.
6. **No forbidden permissions.** Allowed: INTERNET, FOREGROUND_SERVICE, FOREGROUND_SERVICE_DATA_SYNC, POST_NOTIFICATIONS. Camera permission ONLY on explicit user scan request (QR), never at startup.
7. **QR is an alternate representation** of the original Wormhole code, never a new protocol. If no real code can be generated (engine absent), show honest unavailable state; no fabricated codes.

## 1. Package / module

Single module `:ui` at `ui/`, namespace `com.wormhole.android.ui`. Depends on `:app` for the coordinator seam only via interfaces copied into `ui/.../model` (see §4). Integration lead owns `settings.gradle.kts`, `app/build.gradle.kts`, `ui/build.gradle.kts`, `AndroidManifest.xml`.

Root composable: `com.wormhole.android.ui.WormholeApp(coordinator: TransferCoordinator, settings: SettingsRepository, ...)`.

## 2. Design tokens (Team A owns implementation; all teams consume)

- **Color:** `WormholeTheme.colorScheme` from Material 3 with custom extended tokens: `surfaceDeep`, `surfaceRaised`, `accent` (restrained teal-cyan), `accentMuted`, `danger`, `success`, `warning`, `onSurface*` variants. Light + dark via `darkTheme: Boolean`.
- **Typography:** `WormholeTheme.typography` — displayLarge/Medium, headline*, title*, body*, label* from Material 3 with tuned tracking. Fluid via `sp` only; support font scaling.
- **Spacing:** `WormholeTheme.spacing` — `xs=4dp, sm=8dp, md=16dp, lg=24dp, xl=32dp, xxl=48dp`.
- **Shape:** `WormholeTheme.shapes` — `small=8dp, medium=12dp, large=20dp, pill=50%`.
- **Elevation:** tonal, not heavy shadows. `WormholeTheme.elevation` — `none=0dp, low=1dp, medium=3dp, high=6dp`.
- **Motion:** `WormholeTheme.motion` — durations `fast=150ms, medium=250ms, slow=400ms`; easing `standard`, `decelerate`, `emphasized`; all gated on reduced motion.

**Rule:** feature composables call `WormholeTheme.*` tokens exclusively. Code review rejects hardcoded `Color(...)`, `dp`, `sp` in feature packages except inside `designsystem/` and `theme/`.

## 3. Navigation (Team B owns; fixed route graph)

Navigation Compose. Routes (all validated; unknown args → error/empty state, never crash):

```
home
send                          (file selection → code/connection → confirmation)
receive                       (code entry → offer → destination)
transfers                     (active dashboard; optional ?id= for detail)
transfers/{id}                (transfer detail)
history                       (search/filter/sort; ?direction=&status=)
settings                      (appearance/transfer/network/storage/privacy/about sub-sections)
settings/{section}
```

- Top-level: `NavigationBar` (compact) / `NavigationRail` (medium+) / permanent drawer (expanded) driven by `WindowSizeClass` (Team I).
- Transitions: smooth fade+slide via `WormholeTheme.motion`; back stack correct; state restoration across config change; deep links only for `wormhole://receive?code=...` (validated, no secret logged).
- Every screen has loading / empty / error / content states.

## 4. Canonical UI model (integration lead owns `ui/.../model/UiModels.kt`)

Teams consume these; they mirror the frozen contract without leaking internals:

```kotlin
enum class UiTransferStatus { PREPARING, WAITING, CONNECTING, TRANSFERRING, COMPLETED, FAILED, CANCELLED, INTERRUPTED, BLOCKED }
enum class UiFailure { NONE, NETWORK, STORAGE, PERMISSION, PROTOCOL, PEER_REJECTED, INSUFFICIENT_SPACE, URI_REVOKED, ENGINE_UNAVAILABLE, INTERNAL }

data class UiTransfer(
    val id: String,
    val displayName: String,
    val direction: UiDirection,            // SEND / RECEIVE
    val status: UiTransferStatus,
    val bytesTransferred: Long,
    val bytesTotal: Long,
    val speedBps: Double,
    val failure: UiFailure,
    val detail: String?,
    val destinationLabel: String?,
    val verification: String?,
    val itemCount: Int = 1,
    val startedAt: Long = 0L,
)
```

Mapping `TransferStatus → UiTransferStatus` lives in one file (`model/UiMappers.kt`, owned by integration lead). `BLOCKED_ENGINE_UNAVAILABLE → BLOCKED`; no other mapping invents states.

**Progress rule:** render progress bar only when `bytesTotal > 0` AND status in {TRANSFERRING, COMPLETED}. ETA shown only when `speedBps > 0` AND status == TRANSFERRING; otherwise "—". Speed/ETA never fabricated.

## 5. ViewModel contract

Each feature ViewModel exposes `StateFlow<UiState>` + one-shot `SharedFlow<UiEffect>` (snackbar/navigation). Collect with `collectAsStateWithLifecycle()`. ViewModels call coordinator methods; they never hold sockets/Room. Example shapes owned by each team but must follow:

```
sealed interface SendUiState { Loading; Selecting(items: List<UiSelectedItem>); Connecting(code: String?, phase: ConnectionPhase); Confirming(...); Starting; Blocked(reason: String); Error(UiFailure, String) }
```

## 6. File / ownership matrix

See `AUDIT/STAGE7_EXECUTION_LEDGER.md §3`. Agents write ONLY their exclusive paths. Cross-team needs go through the integration lead, not direct edits.

## 7. Evidence every agent must return

- Files created/modified with `file:line` citations.
- Compile status (honest: `BLOCKED — no SDK/device` allowed; never claim PASS without command output).
- Tests added (if any) with names and results.
- Known deviations from this contract.
