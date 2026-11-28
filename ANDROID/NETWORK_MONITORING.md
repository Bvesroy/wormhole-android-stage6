# Stage 6 Network Monitoring (Team H)

**Owner:** Stage 6 swarm agent H3. **Status:** design + JVM policy tests only.
**Contract source of truth:** `ANDROID/CONTRACTS.md` §8 (frozen, integration-lead owned):

> `ConnectivityManager.registerDefaultNetworkCallback`; no polling. Capabilities: VALIDATED + INTERNET, transports Wi-Fi/cellular/Ethernet. Bridge to engine recovery. No private network details in logs.

This document records the intended on-disk design and the *actual* verification state. It does not
claim Android runtime behavior that has not been measured.

---

## 1. Design: callback-driven default-network monitoring

### 1.1 Registration and lifecycle

- Obtain `ConnectivityManager` from `Context.getSystemService(Context.CONNECTIVITY_SERVICE)`.
- Register **one** default-network callback with
  `ConnectivityManager.registerDefaultNetworkCallback(NetworkCallback)` (API 24+; `minSdk 26`
  per `CONTRACTS.md` §10). No `NetworkRequest` with `setNetworkSpecifier`, no explicit network
  selection, no `bindSocket`/`bindProcessToNetwork` — this app follows the default network only.
- Registration happens when the monitor is started (app foreground / active-transfer scope) and
  is paired with `unregisterNetworkCallback` on stop (`onStop`/`onDestroy` equivalent owned by
  Team F lifecycle). Registration is idempotent; a second start must not create a second callback.
  Re-registering after unregister is a fresh callback, not a resumed one.
- **No polling.** There is no `Handler.postDelayed`, `Timer`, `Job`, `WorkManager` periodic
  request, `Flow.timer`/`delay` loop, or `SystemClock` tick that queries connectivity. Every
  state change originates from a `NetworkCallback` invocation. The no-poll assertion is encoded
  as a source scan in `tests/network-monitoring/NetworkMonitoringPolicyTest.java`
  (`noPollingprimitivesInPolicySources`) and in §4 below.

Callback methods consumed:

| Callback | Meaning used by the bridge |
|---|---|
| `onAvailable(Network)` | a default network now exists — **hint only** |
| `onCapabilitiesChanged(Network, NetworkCapabilities)` | re-evaluate VALIDATED / INTERNET / transports |
| `onLinkPropertiesChanged(Network, LinkProperties)` | re-evaluate link state; log nothing from `LinkProperties` |
| `onLost(Network)` | default network gone → `LOST` |
| `onUnavailable()` | registration did not yield a usable default network → `UNAVAILABLE` |

Not used: `onLosing`, `onBlockedStatusChanged` (the latter is API 31+ and would add behavior not
required by §8; it may be added only through a contract amendment).

### 1.2 Capability classification (pure, JVM-testable)

Given a `NetworkCapabilities` snapshot, classification is a pure fold:

1. `hasCapability(NET_CAPABILITY_VALIDATED)` — the framework has validated connectivity
   (e.g. captive-portal check passed). Absence means **unvalidated**, not "offline".
2. `hasCapability(NET_CAPABILITY_INTERNET)` — the network claims Internet access. Absence means
   this is not an Internet network; do not route transfer recovery to it.
3. `hasTransport(TRANSPORT_WIFI)` → `WIFI`; `TRANSPORT_CELLULAR` → `CELLULAR`;
   `TRANSPORT_ETHERNET` → `ETHERNET`. Multiple transports present → the transport is
   `OTHER/MULTIPLE` for reporting (no private details), not a fabricated single type.
   No matching transport → `OTHER`.
4. Resulting coarse state:

| VALIDATED | INTERNET | state | app-facing meaning |
|---|---|---|---|
| yes | yes | `VALIDATED` | healthy default network; clear transient `DEGRADED` banner |
| no | yes | `UNVALIDATED` | possible captive portal / no real egress — degraded, do **not** start a new session |
| any | no | `DEGRADED` (non-Internet network) | no Internet capability; treat as degraded |
| — | — (`onLost`) | `LOST` | default network gone |
| — | — (`onUnavailable`) | `UNAVAILABLE` | no default network delivered |

An unvalidated-but-present network is deliberately **not** collapsed into `LOST`: losing the
distinction would erase information the UI needs (banner wording) and would let the recovery
bridge retry against a captive portal.

### 1.3 Availability is a hint, not proof of working Internet

`NET_CAPABILITY_VALIDATED` is the platform's *validation signal*, not an end-to-end guarantee:
it can pass while a server, relay, or peer is unreachable; it can be absent on otherwise working
networks with unusual validation endpoints. Therefore:

- Network state never marks a transfer `COMPLETED` or proves delivery. Only engine outcomes do.
- Network loss moves affected non-terminal transfers toward `INTERRUPTED`/`RECOVERING`
  (`CONTRACTS.md` §1 `AppState`, §2 coordinator), never to a fabricated success.
- Network recovery **does not** by itself resume a transfer. Actual recovery remains owned by the
  Stage 3 mailbox/policy layer and the Stage 4/5 engines; on Stage 6 those engines are absent
  (`AUDIT/STAGE6_EXECUTION_LEDGER.md` §0), so recovery can only re-attempt attachment and must
  still surface `TransferStatus.BLOCKED_ENGINE_UNAVAILABLE` /
  `FailureCategory.ENGINE_UNAVAILABLE` per `CONTRACTS.md` §2. **No fake success, no simulated
  transfer.**
- Engine-level failures take precedence over a "network looks fine" signal.

### 1.4 Recovery bridge to Stage 3 policy

The monitor publishes a minimal, secret-free snapshot:

```
NetworkSnapshot(state ∈ {VALIDATED, UNVALIDATED, DEGRADED, LOST, UNAVAILABLE},
                transport ∈ {WIFI, CELLULAR, ETHERNET, OTHER},
                validated: Boolean, internet: Boolean)
```

Bridge rules (pure functions; mirrored in the JVM tests):

1. `LOST`/`UNAVAILABLE` while a transfer is non-terminal → emit `AppState.DEGRADED` (or
   `RECOVERING` when the coordinator is already re-attaching) and mark affected runs
   `INTERRUPTED` for that attempt. Do **not** create a new wormhole/session.
2. `UNVALIDATED` or non-Internet → `DEGRADED`; suppress "network is back" recovery triggers.
3. `VALIDATED` after a previous `LOST`/`UNVALIDATED` → allow the coordinator to re-attach the
   existing session (Stage 3 policy/engine decision). "Allow" is not "perform": the bridge only
   removes the network-level block.
4. **No reconnection without a new wormhole:** entering `VALIDATED` never mints a new session,
   code, or mailbox. Re-attach reuses the existing session id; creating a new wormhole requires an
   explicit user/coordinator action elsewhere. The test
   `validatedAfterLossDoesNotCreateNewWormhole` locks this invariant.
5. Repeated `VALIDATED` snapshots are deduplicated: one transition per state change. Repeated
   `onCapabilitiesChanged` with equivalent capabilities must not spam UI events or recovery
   attempts.
6. Recovery is single-flight: a second network-up event while a recovery is in progress is
   coalesced; a network-down event cancels the pending recovery attempt.

### 1.5 Privacy and logging

- Never log or expose SSID/BSSID, IP addresses, DNS servers, MAC addresses, network ids,
  `Network` object handles, `LinkProperties` contents, or routing details.
- Allowed diagnostic vocabulary is exactly the coarse `state` and `transport` above plus
  boolean flags. Log lines carry no user identifiers and no location-derived data.
- Wi-Fi/cellular/Ethernet are reported only as coarse transport labels; the monitor does not
  request `ACCESS_FINE_LOCATION` or `ACCESS_NETWORK_STATE`-gated detail beyond the callback's
  capabilities. Permissions remain exactly those in `CONTRACTS.md` §9 (`INTERNET`,
  `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_DATA_SYNC`, `POST_NOTIFICATIONS`); no new permission
  is introduced by this design.

### 1.6 File references (intended implementation surface, Team H ownership)

| Path | Role | Status |
|---|---|---|
| `ANDROID/CONTRACTS.md` §8 | frozen network contract | on disk (read-only) |
| `ANDROID/NETWORK_MONITORING.md` | this design + blockers | on disk (this file) |
| `platform/networking/NetworkMonitor.kt` | `ConnectivityManager` + `NetworkCallback` registration/unregistration | **not on disk yet** (H1/H2 deliverable) |
| `platform/networking/NetworkSnapshot.kt` | pure snapshot + capability/transport classification | **not on disk yet** |
| `platform/networking/RecoveryBridge.kt` | pure state-machine bridge to coordinator/Stage 3 policy | **not on disk yet** |
| `tests/network-monitoring/NetworkMonitoringPolicyTest.java` | JVM tests of the same pure policy | on disk (this task) |

The tests use **local fixtures** (Java re-encoding of the classification/transition rules) because
no H1/H2 Kotlin sources exist on disk at the time of writing. **Seam note:** if/when
`platform/networking/**` lands, the same test cases must be re-pointed at the Kotlin classes (or
the Kotlin policy compiled to a JVM test target) and the fixture duplication removed. Until then
these tests validate the *policy*, not the Android adapter implementation.

---

## 2. Verification performed

| Check | Command / evidence | Result |
|---|---|---|
| Contract read | `ANDROID/CONTRACTS.md` §8 | callback-only, VALIDATED+INTERNET, Wi-Fi/cellular/Ethernet, no private logs |
| No-polling static scan | `grep` of policy/test tree for timer/polling primitives (see test `noPollingprimitivesInPolicySources`) | design source contains none; **runtime adapter absent** |
| JVM policy tests | `tests/network-monitoring/NetworkMonitoringPolicyTest.java` (JUnit 5.14.4, javac 21 + JUnit Platform Launcher) | **23/23 pass**: `TESTS_FOUND=23 TESTS_SUCCEEDED=23 TESTS_FAILED=0` (2026-11-27). No Android classes or device involved; fixtures only — see seam note in §1.6. Gradle source-set wiring for `tests/**` remains the integration lead's task (not claimed here). |
| `adb devices` | not run by this agent; see `AUDIT/STAGE6_EXECUTION_LEDGER.md` §0 | empty (no device) — inherited evidence, not a new measurement |

No runtime result is claimed from this agent's work.

---

## 3. BLOCKED — runtime verification (no device/emulator)

Per `AUDIT/STAGE6_EXECUTION_LEDGER.md` §0 and `CONTRACTS.md` §117 note: `adb devices` is empty,
no AVD image, no emulator binary. All of the following remain **BLOCKED — no device** and must
never be reported as `PASS`:

- actual `registerDefaultNetworkCallback` registration and `unregisterNetworkCallback` cleanup
  on API 26/28/33/35;
- **Wi-Fi ↔ mobile transition** (`onLost` Wi-Fi → `onAvailable` cellular) and the reverse,
  including whether `VALIDATED` flips before or after `onAvailable`;
- Ethernet transport behavior;
- captive-portal / unvalidated-network behavior and whether `NET_CAPABILITY_VALIDATED` is
  present as expected;
- airplane-mode toggle, weak-signal `onLost`, and `onLinkPropertiesChanged` frequency;
- callback delivery while the app is backgrounded / under Doze, and callback restoration after
  process death;
- absence of private network data in real logcat output.

The required device harness (`tests/network-monitoring/` Android instrumentation companion) is
not written here: it would need a device owner and is out of scope for H3's JVM-only ownership.
Results, when obtained, belong in `ANDROID/DEVICE_TEST_RESULTS.md` (Team J ownership), not here.

---

## 4. Sources

- `ANDROID/CONTRACTS.md` §8 and §9 (frozen; local).
- Android developer documentation for `ConnectivityManager.NetworkCallback`,
  `NetworkCapabilities.NET_CAPABILITY_VALIDATED`, `NET_CAPABILITY_INTERNET`, transport
  constants, and `registerDefaultNetworkCallback` (API 24+) — official Android reference;
  no runtime claim is made from documentation alone.
- `AUDIT/STAGE6_EXECUTION_LEDGER.md` §0 (device blockage, missing engines).
- `ANDROID/API_SURFACE.md` §3 (engine-availability rule, `DEGRADED` semantics).
- `tests/network-monitoring/NetworkMonitoringPolicyTest.java` (this task's JVM policy tests).
