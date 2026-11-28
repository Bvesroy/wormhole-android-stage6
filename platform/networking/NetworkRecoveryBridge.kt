@file:Suppress("unused")

package io.wormhole.android.platform.networking

/**
 * Ownership: Stage 6 swarm, agent H2 (network recovery bridge). Exclusive file.
 *
 * Connects NetworkMonitor snapshots to the engine recovery policy. Grounded in
 * `ANDROID/CONTRACTS.md` §8 (frozen 2026-11-27):
 *  - `ConnectivityManager.registerDefaultNetworkCallback` is the ONLY source of
 *    truth; this file does NO polling, opens NO socket, and starts NO coroutine
 *    or timer of its own. The caller feeds it snapshots from its callback.
 *  - Capabilities considered are `VALIDATED + INTERNET` and transports Wi-Fi /
 *    cellular / Ethernet. No SSID, BSSID, IP, MAC, or other private network
 *    detail is carried in any type here (§8 "no private network details in
 *    logs" — this file logs nothing at all).
 *
 * Stage 3 reconnect fact (verified handoff, `wormhole-android-beta/MAILBOX/
 * STAGE_4_HANDOFF.md` §5–6): reconnect does NOT restore PAKE. Once a session
 * was established, recovery requires starting a NEW wormhole with a new code;
 * the old `SessionKey`/`Verifier` cannot be reused. There is no live reconnect
 * loop in Stage 3 — `retryNow()` only changes state and `attachReconnectPolicy`
 * is an unused hook. Consequently this bridge NEVER claims resumability: every
 * recovery decision is accompanied by the typed hint
 * [RecoveryHint.RETRY_MAY_REQUIRE_NEW_WORMHOLE], which the UI MUST surface.
 *
 * This file contains NO Android imports and no secret material, so it is fully
 * JVM-testable. The Android platform adapter (H1, separate file) is responsible
 * for translating `NetworkCallback` events into [NetworkSnapshot] instances and
 * calling [NetworkRecoveryBridge.onSnapshot].
 */

// ---------------------------------------------------------------------------
// Observed network facts (secret-free, platform-agnostic)
// ---------------------------------------------------------------------------

/*
 * The canonical [NetworkSnapshot], [Transport] and [RecoveryHint] types are
 * declared once, in NetworkMonitor.kt. This file is the PURE recovery-policy
 * bridge: it consumes that snapshot and never redeclares platform types, so
 * the three networking files share one coherent type set. `NetworkSnapshot`
 * exposes `transport`, `hasValidatedInternet` and `isDefaultNetwork` directly,
 * which is all the decision functions below need. Recovery always carries the
 * typed [RecoveryHint.RETRY_MAY_REQUIRE_NEW_WORMHOLE] hint; the UI MUST surface
 * it because reconnect does not restore PAKE (Stage 3 handoff §6).
 */

/**
 * A pure, typed recovery decision produced by [NetworkRecoveryBridge]. It is a
 * value object with no behaviour, suitable for JVM tests and for crossing a
 * boundary into a UI state flow.
 *
 * @param reportDegraded true when the app should enter `AppState.DEGRADED`
 *   (CONTRACTS §1) because the default network became unusable.
 * @param triggerRecovery true when the engine recovery policy should be
 *   invoked (i.e. a usable default network returned after a loss).
 * @param hint always [RecoveryHint.RETRY_MAY_REQUIRE_NEW_WORMHOLE] whenever
 *   [triggerRecovery] is true; null otherwise. Never claims resumability.
 */
data class RecoveryDecision(
    val reportDegraded: Boolean,
    val triggerRecovery: Boolean,
    val hint: RecoveryHint?,
)

/**
 * Interface injected into [NetworkRecoveryBridge] by the engine/lifecycle
 * owner. Implementors perform the actual (asynchronous, engine-owned) work;
 * this bridge only decides *when* to call and *what* to tell the UI.
 *
 * No method returns a "resumed" result: per Stage 3 facts, restoration of a
 * prior session is not possible after a drop. `onNetworkRestored` therefore
 * means "a usable default network exists again — begin a NEW wormhole".
 */
interface NetworkRecoveryPolicy {
    /** Called exactly once when the default network transitions to unusable. */
    fun onNetworkLost()

    /**
     * Called exactly once when a usable default network returns after a loss.
     * Implementations MUST start a fresh wormhole; do not assume PAKE reuse.
     */
    fun onNetworkRestored()

    /**
     * Called when the default network remains usable but its transport changed
     * (e.g. Wi-Fi -> cellular) without an intervening loss.
     *
     * @param transport the new coarse transport, from [NetworkSnapshot].
     */
    fun onNetworkChanged(transport: Transport)
}

// ---------------------------------------------------------------------------
// Pure decision functions (no I/O, no Android, no coroutines)
// ---------------------------------------------------------------------------

/**
 * Pure predicate: a snapshot is "usable" under CONTRACTS §8.
 *
 * A usable default network has `VALIDATED + INTERNET` and is the current
 * default network. `hasValidatedInternet == false` covers both the "no network"
 * and the "network present but not validated" cases; `isDefaultNetwork == false`
 * prevents a stale callback for a non-default network from being acted upon.
 */
fun isUsable(snapshot: NetworkSnapshot): Boolean =
    snapshot.isDefaultNetwork && snapshot.hasValidatedInternet

/**
 * PURE decision: should the app report `AppState.DEGRADED`?
 *
 * True iff the previous snapshot was usable and the current snapshot is not —
 * i.e. the default network was just lost (or became unvalidated). This is an
 * edge-triggered decision: passing the same unusable snapshot twice yields
 * false the second time, so UI state is not spammed on every callback.
 *
 * @param snapshot current snapshot delivered by the platform callback.
 * @param previous last snapshot the bridge observed; null on first observation
 *   (a first-ever unusable snapshot does not count as a "loss" because there
 *   was no prior usable state to degrade from).
 */
fun shouldReportDegraded(snapshot: NetworkSnapshot, previous: NetworkSnapshot?): Boolean =
    previous != null && isUsable(previous) && !isUsable(snapshot)

/**
 * PURE decision: should engine recovery be triggered?
 *
 * True iff the previous snapshot was NOT usable and the current snapshot IS
 * usable — i.e. a usable default network just returned after a loss. This is
 * edge-triggered for the same reason as [shouldReportDegraded]. A stable,
 * continuously usable network never triggers recovery.
 *
 * The caller MUST pair a true result with
 * [RecoveryHint.RETRY_MAY_REQUIRE_NEW_WORMHOLE]; [RecoveryDecision] does so.
 * Per Stage 3 handoff §6 there is no resumable reconnect, so this function can
 * only mean "begin recovery of the app's networking posture", never "resume
 * the previous session".
 *
 * @param snapshot current snapshot delivered by the platform callback.
 * @param previous last snapshot the bridge observed; null on first observation.
 */
fun shouldTriggerRecovery(snapshot: NetworkSnapshot, previous: NetworkSnapshot?): Boolean =
    previous != null && !isUsable(previous) && isUsable(snapshot)

/**
 * PURE decision: did the default network change transport while staying usable?
 *
 * True iff both snapshots are usable and their coarse transports differ. This
 * is used to notify the policy via `onNetworkChanged(transport)`. A loss/restored
 * pair is reported as lost+restored, NOT as a transport change, so the three
 * callbacks stay mutually exclusive per snapshot transition.
 */
fun hasTransportChanged(snapshot: NetworkSnapshot, previous: NetworkSnapshot?): Boolean =
    previous != null &&
        isUsable(previous) &&
        isUsable(snapshot) &&
        previous.transport != snapshot.transport

/**
 * PURE aggregation of the three edge decisions into one [RecoveryDecision] for
 * a single snapshot transition. This is the function UI/lifecycle code should
 * use; the individual predicates are exposed for focused JVM tests.
 */
fun decideRecovery(snapshot: NetworkSnapshot, previous: NetworkSnapshot?): RecoveryDecision {
    val degraded = shouldReportDegraded(snapshot, previous)
    val recovery = shouldTriggerRecovery(snapshot, previous)
    return RecoveryDecision(
        reportDegraded = degraded,
        triggerRecovery = recovery,
        // Never claim resumability: any recovery hint is the new-wormhole hint.
        hint = if (recovery) RecoveryHint.RETRY_MAY_REQUIRE_NEW_WORMHOLE else null,
    )
}

// ---------------------------------------------------------------------------
// Bridge: wires callback-delivered snapshots to the injected policy
// ---------------------------------------------------------------------------

/**
 * Bridges `ConnectivityManager` callback snapshots to the engine recovery
 * policy. Holds only the last observed snapshot as in-memory state; it does
 * NOT register the platform callback itself, does NOT poll, does NOT create a
 * coroutine, and does NOT hold any secret.
 *
 * The Android adapter (owned by H1) constructs this bridge with its policy and
 * calls [onSnapshot] from `onAvailable` / `onLost` / `onCapabilitiesChanged` /
 * `onLinkPropertiesChanged`. Every call is a simple synchronous state update
 * plus at most one policy callback — O(1), no background work.
 *
 * @param policy the engine-owned recovery policy; injected for fakeability on
 *   the JVM.
 */
class NetworkRecoveryBridge(
    private val policy: NetworkRecoveryPolicy,
) {
    /** Last snapshot observed; null until the first callback arrives. */
    private var previous: NetworkSnapshot? = null

    /**
     * Last pure decision computed, kept so callers (UI state holders) can read
     * the current hint after a transition without re-deriving it. Initially a
     * no-op decision.
     */
    var lastDecision: RecoveryDecision = RecoveryDecision(false, false, null)
        private set

    /**
     * Feeds one platform snapshot into the bridge. Purely edge-triggered:
     *  - usable -> unusable: `policy.onNetworkLost()`; decision reports degraded.
     *  - unusable -> usable: `policy.onNetworkRestored()`; decision triggers
     *    recovery with the new-wormhole hint.
     *  - usable -> usable with a different transport:
     *    `policy.onNetworkChanged(snapshot.transport)`.
     *  - no change: no callback, no decision change.
     *
     * @return the [RecoveryDecision] for this transition, for the caller to map
     *   onto `AppState` / a UI event.
     */
    fun onSnapshot(snapshot: NetworkSnapshot): RecoveryDecision {
        val prior = previous
        val decision = decideRecovery(snapshot, prior)

        when {
            shouldReportDegraded(snapshot, prior) -> policy.onNetworkLost()
            shouldTriggerRecovery(snapshot, prior) -> policy.onNetworkRestored()
            hasTransportChanged(snapshot, prior) -> policy.onNetworkChanged(snapshot.transport)
        }

        previous = snapshot
        lastDecision = decision
        return decision
    }

    /**
     * Clears observed state (e.g. when the screen/app session ends and the
     * platform callback is unregistered). The next [onSnapshot] is treated as
     * a first observation again, so it cannot spuriously report a loss or
     * trigger recovery without a real prior usable state.
     */
    fun reset() {
        previous = null
        lastDecision = RecoveryDecision(false, false, null)
    }
}
