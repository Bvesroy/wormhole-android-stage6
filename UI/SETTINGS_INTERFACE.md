# Settings Interface (Stage 7 — Team G5)

**Owner:** Stage 7 swarm, agent G5 (SettingsViewModel + state + this document).
**Exclusive files:**

| File | Lines | Contents |
|---|---|---|
| `ui/src/main/kotlin/com/wormhole/android/ui/settings/SettingsUiState.kt` | 1–216 | `SettingsRepository`, `SettingsMaintenance`, `SettingsUiState`, permission/status/effect types |
| `ui/src/main/kotlin/com/wormhole/android/ui/settings/SettingsViewModel.kt` | 1–225 | `SettingsViewModel` (StateFlow + SharedFlow + all actions) |
| `UI/SETTINGS_INTERFACE.md` | this file | This document |

**Binding contracts:** `UI/STAGE7_CONTRACT.md` (§0 boundary, §1 module/root composable, §4 model, §5 ViewModel), `ANDROID/API_SURFACE.md` §4.12, `data/preferences/SettingsStore.kt`, `.agents/skills/android-persistence-engineering/SKILL.md`, `ANDROID/CONTRACTS.md` §9.

---

## 1. Honest compile status (read first)

**`BLOCKED — Android SDK Build-Tools 34 install fails; no successful Kotlin compile.`**

Command output (verbatim, 2026-11-27). The `:ui` module and `ui/build.gradle.kts` were
added by the integration lead during this task (`settings.gradle.kts:25` now includes
`:ui`); that removed the earlier "module not registered" blocker, leaving a toolchain blocker:

```
$ ./gradlew :ui:compileDebugKotlin --offline --console=plain
FAILURE: Build failed with an exception.
> Could not resolve org.jetbrains.kotlin:kotlin-gradle-plugin:2.0.21.
  > No cached version ... available for offline mode.
> Could not resolve org.jetbrains.kotlin.plugin.compose ... 2.0.21.
> Could not resolve androidx.room:room-gradle-plugin:2.6.1.
> Could not resolve com.android.tools.build:gradle:8.7.3 / sdk-common:31.7.3 / sdklib:31.7.3.
EXIT=1

$ timeout 75 ./gradlew :ui:compileDebugKotlin --console=plain
EXIT=124   # timed out fetching dependencies over the network

$ ANDROID_HOME="$HOME/.rentledger-toolchain/android-sdk" ./gradlew :ui:compileDebugKotlin --console=plain
Checking the license for package Android SDK Build-Tools 34 ...
License for package Android SDK Build-Tools 34 accepted.
Preparing "Install Android SDK Build-Tools 34 v.34.0.0".
Warning: Failed to download package!
"Install Android SDK Build-Tools 34 v.34.0.0" failed.
FAILURE: Build failed with an exception.
> Failed to install the following SDK components:
      build-tools;34.0.0 Android SDK Build-Tools 34
BUILD FAILED in 1m 46s
EXIT=1
```

`ANDROID_HOME`/`ANDROID_SDK_ROOT` are unset; SDK 35 exists at
`~/.rentledger-toolchain/android-sdk/` but AGP 8.7.3 requires Build-Tools 34, whose
download fails in this environment. Gradle plugin versions and `AndroidManifest.xml` are
integration-lead owned (ledger §2), so G5 cannot fix this.
**No PASS is claimed.** The three files are pure, boundary-respecting Kotlin written against
the frozen UI model; static review below is the substitute evidence until the lead resolves
the SDK and runs the compile gate (J-team / GATE-*).

---

## 2. Boundary compliance (contract §0.1)

- `com.wormhole.android.ui.settings` imports only: `androidx.lifecycle.ViewModel`,
  `kotlinx.coroutines.*` flows/dispatchers, and `com.wormhole.android.ui.model.*`
  (`UiSettings`, `UiAppState`, `UiThemeMode`, `UiAccent`).
- **No imports** from `core/**`, `platform/**`, `data/**`, `androidx.room.*`, sockets,
  crypto, `ContentResolver`, or any permissions API. No Android permission string constant
  is requested anywhere; statuses are delivered as pure enums through
  `SettingsMaintenance` (`SettingsUiState.kt:93-119`).
- No Composable in these files: the ViewModel owns state; Team G1–G4 composables consume
  `uiState` via `collectAsStateWithLifecycle()` and emit `effects` as one-shot snackbars.

---

## 3. Persistence seam — `SettingsRepository`

Defined once at `SettingsUiState.kt:73-79`:

```kotlin
interface SettingsRepository {
    fun get(): Flow<UiSettings>          // current + every subsequent persisted change
    suspend fun update(settings: UiSettings)
}
```

This is the exact minimal shape requested and the one named in
`UI/STAGE7_CONTRACT.md:19` (`WormholeApp(coordinator, settings: SettingsRepository, ...)`).

### 3.1 Binding to the real Stage 6 `SettingsStore` (integration lead)

The lead implements the interface at the `WormholeApp` wiring boundary, adapting the
verified real store:

- `data/preferences/SettingsStore.kt:268-315` — `SettingsStore` interface and
  `SettingsStore.InMemory` fake.
- `data/preferences/SettingsStore.kt:350-426` — `SharedPreferencesSettingsStore` over
  `KeyValueStore`; all reads validated by `SettingsValidation`
  (`SettingsStore.kt:133-214`), only the four keys in `SettingsKeys.ALL`
  (`SettingsStore.kt:67-87`) are touched.
- `SettingsStore.kt:27-54` documents the exact `SharedPreferences` binding snippet
  (`fromSharedPreferences(get=…, put=…)`) the lead should use.

Recommended adapter behavior:

1. `get()` returns a hot `Flow<UiSettings>` seeded from `SettingsStore.snapshot()` and
   re-emitted on every `update()` or `SharedPreferences` change. The ViewModel's
   `collectLatest` (`SettingsViewModel.kt:72-77`) absorbs re-emissions safely.
2. `update()` writes through `SettingsStore` setters after clamping/sanitizing, then
   emits the new snapshot. Never store secrets, paths or URIs.

### 3.2 Field-by-field persistence honesty

`UiSettings` is integration-lead owned (`ui/.../model/UiModels.kt:106-118`). The Stage 6
store has **only four keys**, so the mapping is deliberately explicit:

| `UiSettings` field | Default | Real Stage 6 key | Status |
|---|---|---|---|
| `theme: UiThemeMode` | `SYSTEM` | none | UI-layer preference. Repository's own store (SharedPreferences/in-memory) until the lead extends `SettingsStore`; never claimed as engine-backed. |
| `accent: UiAccent` | `TEAL` | none | UI-layer preference; same honest caveat. |
| `defaultDestinationLabel: String?` | `null` | `SettingsKeys.DOWNLOAD_DESTINATION_LABEL` (`SettingsStore.kt:72`) | Real, sanitized by `SettingsValidation.sanitizeDestinationLabel` (`SettingsStore.kt:169-179`) which rejects paths, URIs, credentials. Opaque label only. |
| `incomingAutoAcceptPolicy: Boolean` | `false` | none | UI-layer preference. **Display-only**: the coordinator owns actual accept/reject; no UI code auto-accepts a real incoming offer. |
| `notificationsEnabled: Boolean` | `true` | none | UI-layer mirror of user intent; the OS `POST_NOTIFICATIONS` grant is reported separately via `notificationStatus()` and cannot be toggled by the app. |
| `confirmBeforeSend: Boolean` | `true` | none | UI-layer preference consulted by the send confirm step (Team C); never bypasses coordinator validation. |
| `concurrentTransfers: Int` | `1` | none | UI-layer preference, clamped to `1..4` in `setConcurrentTransfers` (`SettingsViewModel.kt:113-114`); cannot enable the absent engine. |

Stage 6's other two keys (`NOTIFICATION_PROGRESS_THROTTLE_HZ`, `HISTORY_RETENTION_DAYS`)
and `DEGRADED_NETWORK_REPORTING` (`SettingsStore.kt:69-78`) are owned by existing Stage 6
surfaces (notification/retention/network adapters). G5 does not duplicate them as UI
toggles; the lead may surface them through `SettingsMaintenance.exportDiagnostics()` as
read-only secret-free lines.

### 3.3 No mock data in production

`SettingsRepository` and `SettingsMaintenance` are seams, not fakes. Production receives
the lead's real adapters. JVM fakes (`SettingsStore.InMemory` at `SettingsStore.kt:281-314`,
`KeyValueStore.InMemory` at `SettingsStore.kt:331-342`) are permitted **only** in previews/tests
(contract §0.2). Nothing in the three G5 files fabricates a preference, diagnostic line,
permission state or transfer status.

---

## 4. Settings action capabilities — `SettingsMaintenance`

`SettingsUiState.kt:93-119` declares a UI-local mirror of the side-effect surfaces the
settings screen needs. The lead binds it to real coordinator/platform adapters; the `:ui`
module never imports their internals. Every method returns a sealed/enum result, never a
raw exception, path, URI or secret.

| Method | Signature (`SettingsUiState.kt`) | Bound to | Guarantees |
|---|---|---|---|
| `clearHistory()` | `:104-109` | `TransferCoordinator.deleteHistory(id)` (API_SURFACE §2.3) | **History rows only — never user files** (persistence skill §3; API_SURFACE §2.3). |
| `cleanupTemp()` | `:112-116` | app-owned cache/temp adapter | Removes only app temp artifacts; never user files or history rows. |
| `exportDiagnostics()` | `:119-123` | secret-free diagnostics collector | Returns `SettingsDiagnostics` with `real: Boolean`; no keys/tokens/codes/paths/file contents. |
| `notificationStatus()` | `:126-127` | `POST_NOTIFICATIONS` + channel state | `GRANTED`/`DENIED`/`DISABLED_IN_SETTINGS`/`UNKNOWN`; cannot be faked as granted. |
| `allowedPermissionStatus()` | `:130-131` | permission adapter | Returns only the four allowed keys (see §6). |

`SettingsActionOutcome` (`SettingsUiState.kt:122-132`) = `SUCCESS` / `FAILED` /
`UNAVAILABLE`. `UNAVAILABLE` means **no real implementation is wired**; the ViewModel
surfaces the honest message `MESSAGE_NO_IMPLEMENTATION` (`SettingsViewModel.kt:222-224`)
instead of a fabricated success — this is how an absent platform adapter is reported
rather than hidden.

---

## 5. ViewModel contract — `SettingsViewModel`

`SettingsViewModel.kt:52-225`. Constructor:

```kotlin
SettingsViewModel(
    settingsRepository: SettingsRepository,        // required, real in production
    maintenance: SettingsMaintenance? = null,      // null => every action reports UNAVAILABLE
    initialAppState: UiAppState = UiAppState.IDLE,  // lead feeds coordinator StateChanged
    io: CoroutineDispatcher = Dispatchers.IO,       // injectable for JVM tests
) : ViewModel()
```

- **Durable state:** `val uiState: StateFlow<SettingsUiState>` (`:62`) — seeded with
  `loading = true`, `engineUnavailable = true`, then updated from `repository.get()`
  (`:72-77`) and status refresh (`:81`).
- **One-shot effects:** `val effects: SharedFlow<SettingsEffect>` (`:66-69`), replay 0,
  buffer 16, `DROP_OLDEST` — snackbars/navigation only, never durable state (contract §5).
- **Lifecycle:** uses `viewModelScope`; all I/O via `withContext(io)`; no socket/Room/
  file/crypto work on the main thread. Failures are caught (`runCatching`, `catch`) and
  mapped to safe messages, never rethrown into the UI.

### 5.1 Actions and exact state/effect behavior

| Action | Location | Behavior |
|---|---|---|
| `updateSettings(UiSettings)` | `:87-94` | Persists via repository on `io`; on success updates `settings`, on failure emits `MESSAGE_SAVE_FAILED`. |
| `setTheme(mode)` | `:93-94` | Copies `UiSettings.theme`, delegates to `updateSettings`. |
| `setAccent(accent)` | `:96-97` | Copies `UiSettings.accent`. |
| `setDestinationLabel(label?)` | `:100-101` | Trims and caps at 120 chars (`SettingsBounds.DESTINATION_LABEL_MAX_LENGTH`, `SettingsStore.kt:125`); still opaque label. Real stronger validation lives in the repository adapter. |
| `setIncomingAutoAccept(enabled)` | `:103-104` | UI policy only; never auto-accepts a real offer by itself. |
| `setNotificationsEnabled(enabled)` | `:106-107` | UI mirror of intent; does not change the OS permission grant. |
| `setConfirmBeforeSend(enabled)` | `:109-110` | UI confirm-step preference. |
| `setConcurrentTransfers(count)` | `:113-114` | Coerces to `1..4`. |
| `onAppStateChanged(state)` | `:121` | Lead feeds `coordinator.events → StateChanged`; drives app bar/banner. |
| `refreshStatus()` | `:124-146` | Reads notification + allowed permissions; filters adapter output against `SettingsPermission.ALLOWED`; `null` maintenance ⇒ all `UNKNOWN`. |
| `clearHistory()` | `:153-158` | `performAction`, success message "Transfer history cleared. Your files were not touched." |
| `cleanupTemp()` | `:159-163` | `performAction`, success message "Temporary files removed. Your files were not touched." |
| `exportDiagnostics()` | `:165-180` | Stores real, non-empty payload in `diagnostics`; otherwise `UNAVAILABLE` + `MESSAGE_NO_IMPLEMENTATION`. |
| `performAction(...)` | `:182-200` | Central honest outcome mapper: SUCCESS/FAILED/UNAVAILABLE → message + `lastAction`. |

### 5.2 State fields (`SettingsUiState.kt:187-211`)

| Field | Type / default | Meaning |
|---|---|---|
| `settings` | `UiSettings()` | Persisted user preferences (single source of truth). |
| `appState` | `UiAppState.IDLE` | Mirrors frozen `AppState`; expect `DEGRADED` with absent engines. |
| `engineUnavailable` | `true` (`:190`) | **Authoritative and default-true.** No code path sets it false. |
| `engineDetail` | `ENGINE_DETAIL` (`:200-203`) | Fixed secret-free text: engines not implemented, settings cannot enable them. |
| `notificationStatus` | `UNKNOWN` | OS notification capability; truthful unknown until read. |
| `permissions` | `emptyMap()` | Only the four allowed keys; `UNKNOWN` until read. |
| `diagnostics` | `null` | Real secret-free payload only; null when unavailable. |
| `lastAction` | `null` | Most recent action outcome (honest). |
| `loading` | `false` | Cleared on first repository emission or fatal error (`:72-77`, `:206-209`). |
| `showEngineBanner` | derived (`:206`) | `engineUnavailable`; drives the required banner. |
| `hasRealDiagnostics` | derived (`:209`) | `diagnostics.real && entries.isNotEmpty()`. |

---

## 6. Permissions — allow-list only (contract §0.6 / CONTRACTS §9)

`SettingsPermission` (`SettingsUiState.kt:141-153`) models exactly four entries, exposed
through the immutable ordered `SettingsPermission.ALLOWED` list:

1. `INTERNET`
2. `FOREGROUND_SERVICE`
3. `FOREGROUND_SERVICE_DATA_SYNC`
4. `POST_NOTIFICATIONS`

`refreshStatus()` (`SettingsViewModel.kt:124-146`) re-filters any adapter result with
`filterKeys { it in SettingsPermission.ALLOWED }` and reconstructs the map from the
allow-list, so even a faulty adapter cannot inject a forbidden permission into UI state.
**Not modeled, requested, or displayed:** camera (only Team D on explicit QR scan),
contacts, location, microphone, accessibility, `READ/WRITE_EXTERNAL_STORAGE`,
`MANAGE_EXTERNAL_STORAGE`. No runtime permission request is issued by G5 code.

---

## 7. Engine-unavailable banner (API_SURFACE §4.12)

Stage 4 transit and Stage 5 transfer engines are **not implemented**
(`AUDIT/STAGE7_EXECUTION_LEDGER.md §0`; `ANDROID/API_SURFACE.md:203-206`). The coordinator
publishes `BLOCKED_ENGINE_UNAVAILABLE` + `ENGINE_UNAVAILABLE`
(`TransferCoordinatorImpl.kt:298-317`). Therefore:

- `SettingsUiState.engineUnavailable` is hard-defaulted to `true` (`:190`) and no action
  clears it.
- Team G1–G4 composables MUST render `engineDetail` verbatim as the informational banner.
- Settings cannot enable the engine — that is platform work. No toggle, retry button or
  "enable engine" affordance is provided. No fake success, progress or code is emitted.

---

## 8. Diagnostics privacy contract

`SettingsDiagnosticEntry(label, value)` (`:160`) and
`SettingsDiagnostics(entries, exportedAtMillis, real)` (`:163-168`) are display-only string
pairs. The lead's exporter must:

- include only versions, app state, counts, enum status labels and sanitized settings;
- exclude keys, tokens, passphrases, mailbox codes, `content://` URIs, filesystem paths,
  raw share intent extras and file contents;
- set `real = false` when no real exporter exists — the ViewModel then reports
  `UNAVAILABLE` and keeps `diagnostics = null` (`SettingsViewModel.kt:171-177`).

This matches the "metadata only" rule of the persistence skill (§2.1) and the secret-free
rule for `detail`/`diagnostics` in API_SURFACE §1.3/§5.

---

## 9. Test doubles (JVM / previews only)

- `SettingsStore.InMemory` (`data/preferences/SettingsStore.kt:281-314`) and
  `KeyValueStore.InMemory` (`:331-342`) already exist for Stage 6 tests.
- A `FakeSettingsRepository` can expose `MutableStateFlow<UiSettings>` for `get()` and
  store into it on `update()`.
- A `FakeSettingsMaintenance` can return `SettingsActionOutcome.SUCCESS` for
  `clearHistory`/`cleanupTemp`, a fixed `SettingsDiagnostics(real = true, ...)` with
  synthetic-but-secret-free labels, `NotificationStatus.GRANTED`, and a map over
  `SettingsPermission.ALLOWED`.
- A `NullSettingsMaintenance` (every method returns `UNAVAILABLE`/`UNKNOWN`) verifies the
  honest degraded path; `SettingsViewModel(maintenance = null)` covers it without a fake.
- No test double may be injected in production; `WormholeApp` receives real adapters from
  the integration lead.

**Tests added by G5:** none — `ui/src/test/**` is Team J's exclusive path (ledger §3).
J2 (ViewModel tests) is the right owner for the fake-based suite; the seams above are
provided specifically to make that suite trivial.

---

## 10. Known deviations / notes for the lead

1. The lead registered `:ui` in `settings.gradle.kts:25` and added `ui/build.gradle.kts`
   during this task; compilation remains blocked by the SDK Build-Tools 34 download (§1).
2. Stage 6 `SettingsStore` persists only four keys; the remaining `UiSettings` fields
   need lead-side storage (§3.2). They are honestly labeled UI-layer preferences here.
3. `SettingsMaintenance` is a new UI-local seam (like Team C's `SendCoordinator` at
   `ui/.../send/SendUiState.kt:30-42`). It is intentionally narrow and fakeable; the lead
   binds it to the real coordinator/platform adapters. No contract file was modified.
4. `UiSettings.incomingAutoAcceptPolicy` is persisted/displayed but never used by G5 to
   accept real offers — that remains the coordinator's decision (API_SURFACE §2.6). If a
   future engine honors it, the lead should wire that policy at the coordinator layer.
5. No file outside the three exclusive paths was modified.
