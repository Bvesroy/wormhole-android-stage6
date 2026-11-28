# Navigation package — Stage 6, agent F2

Exclusive ownership: `app/src/main/kotlin/application/navigation/**`.
Package: `io.wormhole.android.application.navigation`.

## Routes

`NavigationRoute` (NavigationRoutes.kt) declares exactly six routes:

| Route string | Screen composable |
|---|---|
| `home` | `HomeScreen` |
| `send` | `SendScreen` |
| `receive` | `ReceiveScreen` |
| `transfers` | `TransfersScreen` |
| `history` | `HistoryScreen` |
| `settings` | `SettingsScreen` |

`WormholeNavHost` owns the current-route state, a small back stack, a Material3
`NavigationBar`, and `BackHandler` for system back.

## Coordinator seam

`TransferCoordinatorProvider` installs `LocalTransferCoordinator` (a
`compositionLocalOf`). The composition root (Team F `MainActivity`, or Team A's
`AppContainer`) calls:

```kotlin
TransferCoordinatorProvider(coordinator) {
    WormholeNavHost(coordinator = coordinator)
}
```

`PreviewTransferCoordinator` is a fail-closed fake for previews/JVM tests: it
never fabricates progress and returns `false` from `begin`.

### Where the contract types come from

`ANDROID/CONTRACTS.md` §1/§2 defines the model. Three on-disk declarations exist:

1. `core/api/ContractModels.kt` → `io.wormhole.android.core.api` — **not** a Gradle
   module, not on the `:app` compile classpath.
2. `platform/foreground/TransferCoordinatorImpl.kt` → `io.wormhole.android.platform.foreground` —
   also not on the `:app` classpath.
3. `app/src/main/kotlin/application/dependency/ContractTypes.kt` →
   `com.wormhole.android.application.dependency` — compiled into `:app`, owned by
   Team A (ledger §3), byte-for-byte mirror of the frozen contract.

This package imports **(3)**. No duplicate coordinator interface is declared here.
If the integration lead adds a `:core:api` Gradle module and repoints imports to
`io.wormhole.android.core.api.*`, only the import lists in `CoordinatorProvider.kt`
and `ObservableState.kt` change; no screen logic changes.

## Lifecycle-aware collection

- `rememberVisibleTransfers()` uses
  `collectAsStateWithLifecycle(initialValue = emptyList())` on the coordinator's
  `StateFlow` (internally `repeatOnLifecycle(STARTED)`).
- `rememberCoordinatorEvents()` collects the one-shot `events` `Flow` inside an
  explicit `lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED)` block in a
  `LaunchedEffect`. Collection stops when backgrounded and resumes on STARTED.
- `HistoryScreen` collects `coordinator.history(query)` with
  `collectAsStateWithLifecycle`; no Room/DAO import or direct DB access.

## Boundary and honesty

- No socket, crypto, mailbox, transit, `ContentResolver`, `Uri`, `androidx.room`,
  or platform-adapter import appears in this package.
- The opaque transfer `id` is only used as a list key and for coordinator calls;
  it is never rendered. All rendered strings are contract-guaranteed secret-free
  (`displayName`, `summary`, `senderLabel`, `destinationLabel`, `detail`,
  `verification`, error `message`).
- Every mutating user action is a `TransferCoordinator` call. With Stage 4/5
  engines absent, the coordinator fails closed with
  `BLOCKED_ENGINE_UNAVAILABLE` / `ENGINE_UNAVAILABLE`; no screen simulates bytes
  or success (CONTRACTS §2 line 61).
- Settings toggles are local UI preferences only (`rememberSaveable`); they do
  not control transport, permissions, or engine internals.
- No Android runtime behavior is claimed. `adb devices` evidence is empty, so
  runtime gates remain `BLOCKED — no device` (CONTRACTS line 117).

## Known dependency gap (integration lead action)

`androidx.navigation:navigation-compose` is not declared in
`app/build.gradle.kts` (Team A owns it). To keep the app compiling today,
`WormholeNavHost` is a self-contained Compose router with the same six routes.
If the Jetpack Navigation library is added, swap the state holder for
`rememberNavController()` and the `when` for a `NavHost { composable(...) }`;
no screen file changes. Documented in the source header of `WormholeNavHost.kt`.
