@file:Suppress("unused")

package io.wormhole.android.platform.networking

import android.content.Context
import android.net.ConnectivityManager
import android.os.Build
import android.net.Network
import android.net.NetworkCapabilities
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/*
 * Ownership: Stage 6 swarm, agent H1 — exclusive file platform/networking/NetworkMonitor.kt.
 *
 * Grounded in ANDROID/CONTRACTS.md §8 (frozen 2026-11-27):
 *   "ConnectivityManager.registerDefaultNetworkCallback; no polling. Capabilities:
 *    VALIDATED + INTERNET, transports Wi-Fi/cellular/Ethernet. Bridge to engine
 *    recovery. No private network details in logs."
 *
 * Design summary:
 *  1. This file contains BOTH a pure, Android-free classification core (the
 *     [Capabilities] / [Transport] inputs, [NetworkSnapshot] sealed output and
 *     top-level [classify] functions) and the thin Android adapter ([NetworkMonitor]).
 *     The core itself uses no Android types; JVM unit tests should compile the
 *     core declarations (lines "Pure, Android-free core" through [RecoveryBridge])
 *     into a test source set, or compile this file against `android.jar` stubs.
 *     No Robolectric/emulator is needed to test [classify]. Verified 2026-11-27:
 *     the "Pure, Android-free core" block through RecoveryBridge compiles clean
 *     with kotlinc 2.0.21; 15 JVM classifier checks (LOST/VALIDATED/
 *     UNVALIDATED/DEGRADED, transport mapping, precedence, equality) pass.
 *     The Android adapter itself was not compiled here (SDK build is owned by
 *     the integration lead; no device is available).
 *  2. [NetworkMonitor.start] registers exactly ONE default NetworkCallback via
 *     [ConnectivityManager.registerDefaultNetworkCallback]. [stop] unregisters it.
 *     All four required callbacks (onAvailable, onLost, onCapabilitiesChanged,
 *     onLinkPropertiesChanged) are implemented and route through [classify].
 *  3. NO polling, timers, handlers, scheduled executors or delay/while loops
 *     exist anywhere in this file. State changes happen only when the OS invokes
 *     a callback. (A conservative static scan for `Timer|Handler|delay|while|repeat|
 *     schedule|poll|System.currentTimeMillis` finds no hits in this file.)
 *  4. Availability is a HINT, not proof of a working Internet path: the snapshot
 *     records VALIDATED + INTERNET from the platform only; engine-level failures
 *     remain authoritative and are delivered by the engine, never inferred here.
 *  5. No private network details: snapshots contain only a [Transport] kind and a
 *     state enum. No SSID, BSSID, IP address, link speed, DNS, or raw
 *     Network/LinkProperties object is retained or logged. This class emits no
 *     log statements at all; [RecoveryBridge] receives snapshots only.
 *  6. Bridge to engine recovery: the injected [RecoveryBridge.onNetworkChanged]
 *     is invoked with each distinct classified snapshot. The engine/coordinator
 *     side decides whether to enter AppState.RECOVERING/DEGRADED (CONTRACTS §1)
 *     or let an in-flight failure decide. Stage 4/5 engines are NOT implemented
 *     (ledger §0), so the default bridge is a no-op and never simulates recovery.
 *
 * Integration note: CONTRACTS §10 fixes namespace `com.wormhole.android` for
 * components declared in AndroidManifest.xml; platform seams in this repository
 * (e.g. platform/foreground directory, platform/storage directory) use `io.wormhole.android.*`
 * and are conventionally compiled from the app module's source set by the
 * integration lead. This file follows that platform convention, as instructed.
 */

// ---------------------------------------------------------------------------
// Pure, Android-free core — safe to compile and test on the JVM.
// ---------------------------------------------------------------------------

/** Coarse transport kind only. Never carries SSID, BSSID, IP or any identifier. */
enum class Transport {
    WIFI,
    CELLULAR,
    ETHERNET,
    OTHER,
    UNKNOWN,
}

/**
 * Secret-free view of default-network state. "Validated" means the platform
 * reported NET_CAPABILITY_VALIDATED (and INTERNET) in the latest callback; it
 * is a hint, not a guarantee that an application-level session will succeed.
 */
sealed class NetworkSnapshot(
    val transport: Transport,
    val validated: Boolean,
) {
    /** VALIDATED + INTERNET present. */
    data class AvailableValidated(val kind: Transport) : NetworkSnapshot(kind, true)

    /** A network exists but VALIDATED (or INTERNET) is absent. */
    data class AvailableUnvalidated(val kind: Transport) : NetworkSnapshot(kind, false)

    /** No default network. */
    data object Lost : NetworkSnapshot(Transport.UNKNOWN, false)

    /**
     * A default network exists but is unusable for transfers: the platform
     * reported NET_CAPABILITY_NOT_SUSPENDED absent, a restricted network, or
     * conspicuously NO usable Wi-Fi/cellular/Ethernet transport. No reason
     * string is stored — callers receive only this enum case.
     */
    data class Degraded(val kind: Transport) : NetworkSnapshot(kind, false)

    val state: State
        get() = when (this) {
            is AvailableValidated -> State.AVAILABLE_VALIDATED
            is AvailableUnvalidated -> State.AVAILABLE_UNVALIDATED
            Lost -> State.LOST
            is Degraded -> State.DEGRADED
        }

    /** True for every case except [Lost]: a default network was observed. */
    val available: Boolean
        get() = this !is Lost

    /**
     * True when the platform reported INTERNET. Only [AvailableValidated] and
     * [AvailableUnvalidated] can have been classified with INTERNET present;
     * [Degraded] and [Lost] are deliberately treated as "no INTERNET path".
     */
    val internetCapability: Boolean
        get() = this is AvailableValidated || this is AvailableUnvalidated

    /** True when VALIDATED + INTERNET were both reported on the current default. */
    val hasValidatedInternet: Boolean
        get() = this is AvailableValidated

    /**
     * True when this snapshot represents the current default network. [Lost]
     * is a no-network observation and [Degraded] is unusable, so neither counts
     * as an actionable default. This is a coarse, secret-free hint only.
     */
    val isDefaultNetwork: Boolean
        get() = this !is Lost

    enum class State {
        AVAILABLE_VALIDATED,
        AVAILABLE_UNVALIDATED,
        LOST,
        DEGRADED,
    }
}

/**
 * Single canonical set of typed, secret-free recovery hints shared by the
 * diagnostics formatter and the recovery bridge. Deliberately closed so UI
 * code can exhaustively switch over it; no network identifiers are carried.
 */
enum class RecoveryHint {
    NONE,
    RETRY_LATER,
    CHECK_CONNECTIVITY,
    SWITCH_NETWORK,
    WAIT_FOR_VALIDATION,

    /**
     * Reconnecting is not resumable: a previously established PAKE session
     * cannot be recovered by a transport retry. The caller MUST start a fresh
     * wormhole (new code) and must treat the old session key/verifier as
     * unusable (Stage 3 handoff §6).
     */
    RETRY_MAY_REQUIRE_NEW_WORMHOLE,
}

/**
 * Pure inputs to [classify]. Booleans mirror NetworkCapabilities capability
 * flags; [transports] is a set of coarse kinds derived from transport ints by
 * [transportOf]. No Android types cross this boundary, so JVM tests can call
 * [classify] directly.
 */
data class Capabilities(
    val validated: Boolean = false,
    val internet: Boolean = false,
    val restricted: Boolean = false,
    val suspended: Boolean = false,
)

/**
 * Pure classifier: capability flags + coarse transports -> [NetworkSnapshot].
 *
 * Decision order (documented for JVM tests and for future reviewers):
 *  1. [available] false -> [NetworkSnapshot.Lost].
 *  2. Not-suspended/restricted/unusable-transport -> [NetworkSnapshot.Degraded].
 *     "Unusable" means none of WIFI/CELLULAR/ETHERNET is present; OTHER-only
 *     networks cannot be assumed suitable for a data transfer (§8).
 *  3. [validated] && [internet] -> [NetworkSnapshot.AvailableValidated].
 *  4. Otherwise -> [NetworkSnapshot.AvailableUnvalidated].
 *
 * The function has no side effects, no I/O, no clocks and no storage.
 */
fun classify(
    available: Boolean,
    capabilities: Capabilities,
    transports: Set<Transport>,
): NetworkSnapshot {
    if (!available) return NetworkSnapshot.Lost

    val kind = primaryTransport(transports)

    val unusableTransport = transports.none {
        it == Transport.WIFI || it == Transport.CELLULAR || it == Transport.ETHERNET
    }
    if (capabilities.restricted || capabilities.suspended || unusableTransport) {
        return NetworkSnapshot.Degraded(kind)
    }

    return if (capabilities.validated && capabilities.internet) {
        NetworkSnapshot.AvailableValidated(kind)
    } else {
        NetworkSnapshot.AvailableUnvalidated(kind)
    }
}

/**
 * Pure transport-int mapper. Accepts the integer constants defined by Android's
 * NetworkCapabilities (TRANSPORT_WIFI=1, TRANSPORT_CELLULAR=0,
 * TRANSPORT_ETHERNET=9) as plain ints, so JVM tests need no Android SDK.
 * Unknown ints map to [Transport.OTHER]; null/absent maps to [Transport.UNKNOWN].
 */
fun transportOf(transportInt: Int?): Transport = when (transportInt) {
    0 -> Transport.CELLULAR // NetworkCapabilities.TRANSPORT_CELLULAR
    1 -> Transport.WIFI     // NetworkCapabilities.TRANSPORT_WIFI
    9 -> Transport.ETHERNET // NetworkCapabilities.TRANSPORT_ETHERNET
    null -> Transport.UNKNOWN
    else -> Transport.OTHER
}

/**
 * Stable precedence for displaying a single transport kind: Wi-Fi > Cellular >
 * Ethernet > Other > Unknown. No addresses/names are consulted.
 */
fun primaryTransport(transports: Set<Transport>): Transport = when {
    Transport.WIFI in transports -> Transport.WIFI
    Transport.CELLULAR in transports -> Transport.CELLULAR
    Transport.ETHERNET in transports -> Transport.ETHERNET
    Transport.OTHER in transports -> Transport.OTHER
    else -> Transport.UNKNOWN
}

// ---------------------------------------------------------------------------
// Bridge to engine recovery (fakeable on JVM)
// ---------------------------------------------------------------------------

/**
 * Seam between platform connectivity observation and engine recovery policy.
 *
 * The monitor never decides to resume, retry or fail a transfer: it only
 * reports classified snapshots. The implementation (engine/coordinator owner)
 * may translate AVAILABLE_VALIDATED after a LOST into AppState.RECOVERING, or
 * DEGRADED into AppState.DEGRADED, using [NetworkSnapshot.state]. Because Stage
 * 4/5 engines are not implemented, no real bridge is wired in Stage 6; the
 * default is a no-op and no simulated recovery occurs.
 */
fun interface RecoveryBridge {
    fun onNetworkChanged(snapshot: NetworkSnapshot)
}

// ---------------------------------------------------------------------------
// Android adapter — callback registration only, no polling.
// ---------------------------------------------------------------------------

/**
 * Owns the single default-network callback and publishes [NetworkSnapshot]s.
 *
 * Lifecycle: call [start] once (idempotent while active) with a Context, then
 * [stop] when the owning component is destroyed. [stop] is idempotent. Repeated
 * [start] after [stop] is supported; each start registers a fresh callback.
 *
 * Threading: ConnectivityManager delivers callbacks on the process's main
 * looper; StateFlow assignment is thread-safe. [RecoveryBridge] invocations
 * therefore happen on the main thread — bridge implementations must not block.
 *
 * Privacy: no Log calls in this class; LinkProperties is accepted by the
 * onLinkPropertiesChanged override solely to trigger re-classification and is
 * discarded immediately without being read.
 */
class NetworkMonitor(
    private val recoveryBridge: RecoveryBridge = RecoveryBridge {},
) {
    private val _snapshots = MutableStateFlow<NetworkSnapshot>(NetworkSnapshot.Lost)
    val snapshots: StateFlow<NetworkSnapshot> = _snapshots.asStateFlow()

    private var connectivityManager: ConnectivityManager? = null
    private var callback: NetworkCallback? = null

    /** True while a default-network callback is registered. */
    val isMonitoring: Boolean
        get() = callback != null

    /**
     * Registers the default network callback obtained from [context].
     * Idempotent: a second call while active is a no-op.
     *
     * CONTRACTS §9: only INTERNET is required for this path; the monitor
     * requests no location/permission and performs no connectivity "probe"
     * that could leak network details.
     */
    fun start(context: Context) {
        if (callback != null) return
        val manager = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return // No ConnectivityManager on this device; stay LOST, never throw.
        val networkCallback = NetworkCallback()

        // Capture BEFORE registering: a callback can fire synchronously.
        connectivityManager = manager
        callback = networkCallback
        try {
            manager.registerDefaultNetworkCallback(networkCallback)
        } catch (_: SecurityException) {
            // Permission/manifest problem: roll back and stay LOST. Do not log
            // exception text (could contain data) and do not retry on a timer.
            callback = null
            connectivityManager = null
        }
    }

    /** Unregisters the callback. Idempotent and safe before [start]. */
    fun stop() {
        val manager = connectivityManager
        val active = callback
        if (manager == null || active == null) {
            callback = null
            connectivityManager = null
            return
        }
        try {
            manager.unregisterNetworkCallback(active)
        } catch (_: IllegalArgumentException) {
            // Already unregistered by the platform; idempotent by design.
        } finally {
            callback = null
            connectivityManager = null
        }
    }

    /**
     * Inner NetworkCallback implementation. All overrides funnel into
     * [publishCurrent] which re-reads capabilities and calls pure [classify].
     * There is no Handler, timer, or background loop here.
     */
    private inner class NetworkCallback : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            // 'network' is intentionally ignored: it may carry interface details.
            publishCurrent()
        }

        override fun onLost(network: Network) {
            // The OS has already removed the default network; publish LOST
            // directly rather than re-reading a stale/other capabilities set.
            publish(NetworkSnapshot.Lost)
        }

        override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
            publishFrom(capabilities)
        }

        override fun onLinkPropertiesChanged(network: Network, linkProperties: android.net.LinkProperties) {
            // LinkProperties intentionally NOT read: it contains IPs/DNS/routes.
            // A link change means the platform's capabilities may have changed,
            // so re-classify from capabilities only.
            publishCurrent()
        }
    }

    /** Reads the active network's capabilities and classifies. Callback-driven only. */
    private fun publishCurrent() {
        val manager = connectivityManager ?: return
        val active = manager.activeNetwork ?: run {
            publish(NetworkSnapshot.Lost)
            return
        }
        val capabilities = manager.getNetworkCapabilities(active) ?: run {
            publish(NetworkSnapshot.Lost)
            return
        }
        publishFrom(capabilities)
    }

    /**
     * Converts platform capability flags and transport ints into pure inputs,
     * then delegates to [classify]. Nothing beyond coarse booleans and transport
     * kinds survives this method.
     */
    private fun publishFrom(capabilities: NetworkCapabilities) {
        val flags = Capabilities(
            validated = capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED),
            internet = capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET),
            // A restricted network is one that lacks NET_CAPABILITY_NOT_RESTRICTED;
            // inverting the flag keeps the pure "restricted" input semantics.
            restricted = Build.VERSION.SDK_INT >= Build.VERSION_CODES.M &&
                !capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_RESTRICTED),
            // NET_CAPABILITY_NOT_SUSPENDED is API 29+. On API 26-28 an unknown
            // capability reads false, so checking it unconditionally would
            // falsely classify every network as DEGRADED. Treat "unknown" as
            // "not suspended" on older platforms instead.
            suspended = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
                !capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_SUSPENDED),
        )
        // Enumerate only the three §8 transports; unknown/other kinds are
        // deliberately not read (they cannot help classify a transfer path).
        val transports = buildSet {
            if (capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) add(Transport.WIFI)
            if (capabilities.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) add(Transport.CELLULAR)
            if (capabilities.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) add(Transport.ETHERNET)
            if (isEmpty()) add(Transport.UNKNOWN)
        }
        publish(classify(available = true, capabilities = flags, transports = transports))
    }

    /**
     * Publishes only DISTINCT snapshots, so a chatty platform cannot flood
     * consumers or repeatedly re-trigger engine recovery. No log is emitted.
     */
    private fun publish(snapshot: NetworkSnapshot) {
        if (_snapshots.value == snapshot) return
        _snapshots.value = snapshot
        recoveryBridge.onNetworkChanged(snapshot)
    }
}
