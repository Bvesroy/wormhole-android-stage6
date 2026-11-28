package tests.networkmonitoring;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.EnumSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Pure JVM policy tests for the Stage 6 network-monitoring contract
 * ({@code ANDROID/CONTRACTS.md} §8, documented in {@code ANDROID/NETWORK_MONITORING.md}).
 *
 * <p><b>Seam note — local fixtures.</b> No H1/H2 Kotlin implementation exists on disk at the time
 * of writing ({@code platform/networking/**} is absent; see
 * {@code AUDIT/STAGE6_EXECUTION_LEDGER.md} §2/§3). These tests therefore encode the same pure
 * classification/recovery rules as self-contained Java fixtures, mirroring the design in
 * {@code ANDROID/NETWORK_MONITORING.md} §1.2–§1.4. They do <b>not</b> test Android runtime behavior
 * or any compiled adapter. When H1/H2 land, these cases must be re-pointed at the Kotlin classes
 * and the duplicated fixtures removed. No device/emulator result is claimed here (runtime cases
 * are {@code BLOCKED — no device} per the ledger).
 */
class NetworkMonitoringPolicyTest {

    // -------------------------------------------------------------------------
    // Pure fixtures: no Android framework, no device, deterministic.
    // -------------------------------------------------------------------------

    /** Coarse capability state derived from a NetworkCapabilities snapshot. */
    enum NetworkState {
        VALIDATED,      // VALIDATED + INTERNET
        UNVALIDATED,    // INTERNET present, VALIDATED absent
        DEGRADED,       // INTERNET absent (non-Internet network)
        LOST,           // onLost(Network)
        UNAVAILABLE     // onUnavailable()
    }

    /** Coarse transport label. Deliberately carries no SSID / BSSID / IP / network id. */
    enum Transport { WIFI, CELLULAR, ETHERNET, OTHER }

    /**
     * Immutable input fixture modelling the capability bits consumed from NetworkCapabilities.
     * No private network details are modelled at all — that absence is itself the privacy rule.
     */
    static final class Capabilities {
        final boolean validated;
        final boolean internet;
        final Set<Transport> transports;

        Capabilities(boolean validated, boolean internet, Transport... transports) {
            this.validated = validated;
            this.internet = internet;
            Set<Transport> copy = EnumSet.noneOf(Transport.class);
            if (transports != null) {
                copy.addAll(Arrays.asList(transports));
            }
            this.transports = Collections.unmodifiableSet(copy);
        }
    }

    /** Public, secret-free snapshot published to the coordinator/UI. */
    static final class NetworkSnapshot {
        final NetworkState state;
        final Transport transport;
        final boolean validated;
        final boolean internet;

        NetworkSnapshot(NetworkState state, Transport transport, boolean validated, boolean internet) {
            this.state = Objects.requireNonNull(state, "state");
            this.transport = Objects.requireNonNull(transport, "transport");
            this.validated = validated;
            this.internet = internet;
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) {
                return true;
            }
            if (!(o instanceof NetworkSnapshot)) {
                return false;
            }
            NetworkSnapshot other = (NetworkSnapshot) o;
            return state == other.state
                    && transport == other.transport
                    && validated == other.validated
                    && internet == other.internet;
        }

        @Override
        public int hashCode() {
            return Objects.hash(state, transport, validated, internet);
        }
    }

    /** Callback event fixture. */
    static final class CallbackEvent {
        final String kind; // AVAILABLE, CAPABILITIES_CHANGED, LINK_PROPERTIES_CHANGED, LOST, UNAVAILABLE
        final Capabilities caps;

        CallbackEvent(String kind, Capabilities caps) {
            this.kind = Objects.requireNonNull(kind, "kind");
            this.caps = caps;
        }

        static CallbackEvent lost() {
            return new CallbackEvent("LOST", null);
        }

        static CallbackEvent unavailable() {
            return new CallbackEvent("UNAVAILABLE", null);
        }

        static CallbackEvent capabilities(boolean validated, boolean internet, Transport... transports) {
            return new CallbackEvent("CAPABILITIES_CHANGED",
                    new Capabilities(validated, internet, transports));
        }
    }

    /** Transport mapping: Wi-Fi / cellular / Ethernet; multiple or none => OTHER. */
    static Transport mapTransport(Set<Transport> transports) {
        Objects.requireNonNull(transports, "transports");
        if (transports.isEmpty()) {
            return Transport.OTHER;
        }
        Transport result = null;
        for (Transport t : transports) {
            if (t == Transport.OTHER) {
                continue;
            }
            if (result != null && result != t) {
                return Transport.OTHER; // multi-homed: coarse label only, no private detail
            }
            result = t;
        }
        return result == null ? Transport.OTHER : result;
    }

    /** Pure classification fold (ANDROID/NETWORK_MONITORING.md §1.2). */
    static NetworkSnapshot classify(Capabilities caps) {
        Objects.requireNonNull(caps, "caps");
        NetworkState state;
        if (!caps.internet) {
            state = NetworkState.DEGRADED;
        } else if (caps.validated) {
            state = NetworkState.VALIDATED;
        } else {
            state = NetworkState.UNVALIDATED;
        }
        return new NetworkSnapshot(state, mapTransport(caps.transports),
                caps.validated, caps.internet);
    }

    static NetworkSnapshot fromCallback(CallbackEvent event) {
        Objects.requireNonNull(event, "event");
        switch (event.kind) {
            case "LOST":
                return new NetworkSnapshot(NetworkState.LOST, Transport.OTHER, false, false);
            case "UNAVAILABLE":
                return new NetworkSnapshot(NetworkState.UNAVAILABLE, Transport.OTHER, false, false);
            case "AVAILABLE":
            case "CAPABILITIES_CHANGED":
            case "LINK_PROPERTIES_CHANGED":
                if (event.caps == null) {
                    throw new IllegalArgumentException("capability callback needs capabilities");
                }
                return classify(event.caps);
            default:
                throw new IllegalArgumentException("unexpected callback kind: " + event.kind);
        }
    }

    // -------------------------------------------------------------------------
    // Recovery bridge fixture (ANDROID/NETWORK_MONITORING.md §1.4).
    // -------------------------------------------------------------------------

    enum AppStateSnapshot { IDLE, DEGRADED, RECOVERING }

    static final class BridgeState {
        NetworkSnapshot current = null;
        AppStateSnapshot appState = AppStateSnapshot.IDLE;
        boolean recoveryInFlight = false;
        String activeSessionId = null;
        int sessionsCreated = 0;
        int recoveryAttempts = 0;

        boolean isHealthy() {
            return current != null && current.state == NetworkState.VALIDATED;
        }
    }

    /** Apply a snapshot; consecutive equivalent snapshots are deduplicated. */
    static boolean applySnapshot(BridgeState bridge, NetworkSnapshot next) {
        Objects.requireNonNull(bridge, "bridge");
        Objects.requireNonNull(next, "next");
        if (next.equals(bridge.current)) {
            return false; // dedupe equivalent onCapabilitiesChanged
        }
        boolean wasHealthy = bridge.isHealthy();
        bridge.current = next;

        switch (next.state) {
            case LOST:
            case UNAVAILABLE:
            case UNVALIDATED:
            case DEGRADED:
                bridge.appState = AppStateSnapshot.DEGRADED;
                bridge.recoveryInFlight = false; // cancel pending attempt
                break;
            case VALIDATED:
                bridge.appState = wasHealthy
                        ? bridge.appState
                        : (bridge.activeSessionId != null
                                ? AppStateSnapshot.RECOVERING
                                : AppStateSnapshot.IDLE);
                break;
            default:
                throw new IllegalStateException("unreachable state");
        }
        return true;
    }

    /**
     * Recovery decision. Bridge only removes the network-level block; it never creates a session.
     * Returns true when a re-attach is permitted.
     */
    static boolean mayReattach(BridgeState bridge) {
        Objects.requireNonNull(bridge, "bridge");
        if (!bridge.isHealthy() || bridge.activeSessionId == null || bridge.recoveryInFlight) {
            return false;
        }
        bridge.recoveryInFlight = true;
        bridge.recoveryAttempts++;
        return true;
    }

    /** Explicit user/coordinator action — the ONLY way a new wormhole is created. */
    static String createSessionExplicitly(BridgeState bridge, String id) {
        Objects.requireNonNull(bridge, "bridge");
        bridge.activeSessionId = Objects.requireNonNull(id, "id");
        bridge.sessionsCreated++;
        bridge.appState = AppStateSnapshot.IDLE;
        return bridge.activeSessionId;
    }

    /** Privacy check: only coarse labels may appear in a log line. */
    static String diagnosticLine(NetworkSnapshot snapshot) {
        return "network state=" + snapshot.state + " transport=" + snapshot.transport
                + " validated=" + snapshot.validated + " internet=" + snapshot.internet;
    }

    // =========================================================================
    // Tests — classification
    // =========================================================================

    @Test
    @DisplayName("VALIDATED + INTERNET on Wi-Fi classifies as VALIDATED/WIFI")
    void validatedWifi() {
        NetworkSnapshot s = classify(new Capabilities(true, true, Transport.WIFI));
        assertEquals(NetworkState.VALIDATED, s.state);
        assertEquals(Transport.WIFI, s.transport);
        assertTrue(s.validated);
        assertTrue(s.internet);
    }

    @Test
    @DisplayName("INTERNET without VALIDATED classifies as UNVALIDATED, not LOST")
    void internetWithoutValidatedIsUnvalidatedNotLost() {
        NetworkSnapshot s = classify(new Capabilities(false, true, Transport.WIFI));
        assertEquals(NetworkState.UNVALIDATED, s.state);
        assertNotEquals(NetworkState.LOST, s.state);
        assertFalse(s.validated);
        assertTrue(s.internet);
    }

    @Test
    @DisplayName("VALIDATED without INTERNET is DEGRADED (non-Internet network)")
    void validatedWithoutInternetIsDegraded() {
        NetworkSnapshot s = classify(new Capabilities(true, false, Transport.ETHERNET));
        assertEquals(NetworkState.DEGRADED, s.state);
        assertFalse(s.internet);
    }

    @Test
    @DisplayName("no capabilities at all is DEGRADED with OTHER transport")
    void noCapabilitiesIsDegraded() {
        NetworkSnapshot s = classify(new Capabilities(false, false));
        assertEquals(NetworkState.DEGRADED, s.state);
        assertEquals(Transport.OTHER, s.transport);
    }

    @Test
    @DisplayName("onLost maps to LOST; onUnavailable maps to UNAVAILABLE")
    void lostAndUnavailableCallbacks() {
        assertEquals(NetworkState.LOST, fromCallback(CallbackEvent.lost()).state);
        assertEquals(NetworkState.UNAVAILABLE, fromCallback(CallbackEvent.unavailable()).state);
        assertFalse(fromCallback(CallbackEvent.lost()).internet);
        assertFalse(fromCallback(CallbackEvent.unavailable()).validated);
    }

    @Test
    @DisplayName("AVAILABLE and LINK_PROPERTIES_CHANGED feed the same pure classification as CAPABILITIES_CHANGED")
    void allCapabilityCallbacksUseOneClassifier() {
        Capabilities caps = new Capabilities(true, true, Transport.CELLULAR);
        NetworkSnapshot a = fromCallback(new CallbackEvent("AVAILABLE", caps));
        NetworkSnapshot b = fromCallback(new CallbackEvent("CAPABILITIES_CHANGED", caps));
        NetworkSnapshot c = fromCallback(new CallbackEvent("LINK_PROPERTIES_CHANGED", caps));
        assertEquals(a, b);
        assertEquals(b, c);
        assertEquals(NetworkState.VALIDATED, c.state);
        assertEquals(Transport.CELLULAR, c.transport);
    }

    @Test
    @DisplayName("capability callback without capabilities fails fast")
    void capabilityCallbackRequiresCapabilities() {
        assertThrows(IllegalArgumentException.class,
                () -> fromCallback(new CallbackEvent("CAPABILITIES_CHANGED", null)));
        assertThrows(IllegalArgumentException.class,
                () -> fromCallback(new CallbackEvent("UNKNOWN", new Capabilities(true, true))));
    }

    // =========================================================================
    // Tests — transport mapping
    // =========================================================================

    @Test
    @DisplayName("Wi-Fi, cellular and Ethernet map to their coarse labels")
    void wifiCellularEthernetMapping() {
        assertEquals(Transport.WIFI, mapTransport(Collections.singleton(Transport.WIFI)));
        assertEquals(Transport.CELLULAR, mapTransport(Collections.singleton(Transport.CELLULAR)));
        assertEquals(Transport.ETHERNET, mapTransport(Collections.singleton(Transport.ETHERNET)));
    }

    @Test
    @DisplayName("multiple transports or none map to OTHER (no invented single transport)")
    void multiAndEmptyTransportMapToOther() {
        assertEquals(Transport.OTHER, mapTransport(EnumSet.of(Transport.WIFI, Transport.CELLULAR)));
        assertEquals(Transport.OTHER, mapTransport(Collections.<Transport>emptySet()));
        assertEquals(Transport.OTHER, mapTransport(Collections.singleton(Transport.OTHER)));
    }

    @Test
    @DisplayName("transport mapping is deterministic across repeated calls")
    void transportMappingDeterministic() {
        Set<Transport> input = EnumSet.of(Transport.WIFI, Transport.ETHERNET);
        assertEquals(mapTransport(input), mapTransport(input));
        assertEquals(Transport.OTHER, mapTransport(input));
    }

    // =========================================================================
    // Tests — state transitions / recovery bridge
    // =========================================================================

    @Test
    @DisplayName("loss while active moves app to DEGRADED and blocks reattachment")
    void lossMovesToDegradedAndBlocksRecovery() {
        BridgeState bridge = new BridgeState();
        createSessionExplicitly(bridge, "session-1");
        applySnapshot(bridge, classify(new Capabilities(true, true, Transport.WIFI)));
        assertTrue(bridge.isHealthy());

        applySnapshot(bridge, fromCallback(CallbackEvent.lost()));
        assertEquals(AppStateSnapshot.DEGRADED, bridge.appState);
        assertEquals(NetworkState.LOST, bridge.current.state);
        assertFalse(mayReattach(bridge), "must not reattach while network is LOST");
        assertEquals(0, bridge.recoveryAttempts);
    }

    @Test
    @DisplayName("VALIDATED after loss allows re-attach of the existing session")
    void validatedAfterLossAllowsReattach() {
        BridgeState bridge = new BridgeState();
        createSessionExplicitly(bridge, "session-1");
        applySnapshot(bridge, fromCallback(CallbackEvent.lost()));
        applySnapshot(bridge, classify(new Capabilities(true, true, Transport.CELLULAR)));

        assertEquals(AppStateSnapshot.RECOVERING, bridge.appState);
        assertTrue(mayReattach(bridge));
        assertEquals(1, bridge.recoveryAttempts);
        assertEquals("session-1", bridge.activeSessionId);
    }

    @Test
    @DisplayName("validated after loss does NOT create a new wormhole/session")
    void validatedAfterLossDoesNotCreateNewWormhole() {
        BridgeState bridge = new BridgeState();
        createSessionExplicitly(bridge, "session-1");
        applySnapshot(bridge, fromCallback(CallbackEvent.lost()));
        applySnapshot(bridge, classify(new Capabilities(true, true, Transport.WIFI)));
        assertTrue(mayReattach(bridge));

        assertEquals(1, bridge.sessionsCreated, "network recovery must never mint a session");
        assertEquals("session-1", bridge.activeSessionId);
    }

    @Test
    @DisplayName("only an explicit coordinator action creates a new session")
    void explicitActionIsTheOnlySessionCreator() {
        BridgeState bridge = new BridgeState();
        applySnapshot(bridge, classify(new Capabilities(true, true, Transport.WIFI)));
        assertEquals(0, bridge.sessionsCreated);
        assertFalse(mayReattach(bridge), "no session means nothing to reattach");

        assertEquals("session-2", createSessionExplicitly(bridge, "session-2"));
        assertEquals(1, bridge.sessionsCreated);
    }

    @Test
    @DisplayName("UNVALIDATED and non-Internet states suppress recovery even after a loss")
    void unvalidatedSuppressesRecovery() {
        BridgeState bridge = new BridgeState();
        createSessionExplicitly(bridge, "session-1");
        applySnapshot(bridge, fromCallback(CallbackEvent.lost()));
        applySnapshot(bridge, classify(new Capabilities(false, true, Transport.WIFI)));
        assertEquals(AppStateSnapshot.DEGRADED, bridge.appState);
        assertFalse(mayReattach(bridge));

        applySnapshot(bridge, classify(new Capabilities(false, false, Transport.WIFI)));
        assertEquals(NetworkState.DEGRADED, bridge.current.state);
        assertFalse(mayReattach(bridge));
    }

    @Test
    @DisplayName("equivalent consecutive snapshots are deduplicated")
    void equivalentSnapshotsAreDeduplicated() {
        BridgeState bridge = new BridgeState();
        Capabilities caps = new Capabilities(true, true, Transport.WIFI);
        assertTrue(applySnapshot(bridge, classify(caps)));
        assertFalse(applySnapshot(bridge, classify(caps)));
        assertFalse(applySnapshot(bridge, classify(new Capabilities(true, true, Transport.WIFI))));
    }

    @Test
    @DisplayName("recovery is single-flight: second VALIDATED event is coalesced")
    void recoveryIsSingleFlight() {
        BridgeState bridge = new BridgeState();
        createSessionExplicitly(bridge, "session-1");
        applySnapshot(bridge, fromCallback(CallbackEvent.lost()));
        applySnapshot(bridge, classify(new Capabilities(true, true, Transport.WIFI)));

        assertTrue(mayReattach(bridge));
        assertFalse(mayReattach(bridge), "in-flight recovery must not be started twice");
        assertEquals(1, bridge.recoveryAttempts);
    }

    @Test
    @DisplayName("a new loss cancels an in-flight recovery attempt")
    void lossCancelsInFlightRecovery() {
        BridgeState bridge = new BridgeState();
        createSessionExplicitly(bridge, "session-1");
        applySnapshot(bridge, fromCallback(CallbackEvent.lost()));
        applySnapshot(bridge, classify(new Capabilities(true, true, Transport.WIFI)));
        assertTrue(mayReattach(bridge));
        assertTrue(bridge.recoveryInFlight);

        applySnapshot(bridge, fromCallback(CallbackEvent.lost()));
        assertFalse(bridge.recoveryInFlight);
    }

    // =========================================================================
    // Tests — privacy and no polling
    // =========================================================================

    @Test
    @DisplayName("diagnostic line contains only coarse fields, never SSID/IP/network id")
    void diagnosticLineIsSecretFree() {
        String line = diagnosticLine(classify(new Capabilities(true, true, Transport.WIFI)));
        assertTrue(line.contains("state=VALIDATED"));
        assertTrue(line.contains("transport=WIFI"));
        for (String forbidden : Arrays.asList("ssid", "bssid", "192.168", "10.0.", "mac=",
                "linkProperties", "networkId")) {
            assertFalse(line.toLowerCase().contains(forbidden.toLowerCase()),
                    "leaked private detail: " + forbidden);
        }
    }

    @Test
    @DisplayName("network snapshots are immutable and null state fails fast")
    void snapshotsAreImmutableAndFailFast() {
        NetworkSnapshot s = classify(new Capabilities(true, true, Transport.WIFI));
        assertEquals(NetworkState.VALIDATED, s.state); // final field; no setter exists
        assertThrows(NullPointerException.class,
                () -> new NetworkSnapshot(null, Transport.WIFI, true, true));
        assertThrows(NullPointerException.class,
                () -> new NetworkSnapshot(NetworkState.VALIDATED, null, true, true));
        assertThrows(NullPointerException.class, () -> classify(null));
        assertThrows(NullPointerException.class, () -> mapTransport(null));
    }

    @Test
    @DisplayName("no polling loop exists in the policy -- only callback events advance state")
    void noPollingprimitivesInPolicySources() {
        // Static policy assertion: every transition in this policy is driven by an explicit
        // CallbackEvent fed in by the caller; there is no clock, timer, tick, or delay loop.
        // (A future platform/networking/ adapter is not on disk — BLOCKED, see seam note above.)
        BridgeState bridge = new BridgeState();
        createSessionExplicitly(bridge, "session-1");

        // Feeding no events must leave state untouched: no background poller changes it.
        NetworkSnapshot before = bridge.current;
        AppStateSnapshot appBefore = bridge.appState;
        int attemptsBefore = bridge.recoveryAttempts;
        assertNull(before, "monitor must not self-initialize without a callback");
        assertEquals(AppStateSnapshot.IDLE, appBefore);
        assertEquals(0, attemptsBefore);

        // Multiple observations with identical capabilities are deduplicated rather than
        // re-triggered by any periodic re-check.
        NetworkSnapshot s = classify(new Capabilities(true, true, Transport.WIFI));
        assertTrue(applySnapshot(bridge, s));
        assertFalse(applySnapshot(bridge, s));
        assertEquals(0, bridge.recoveryAttempts, "deduplication must not trigger recovery");
        assertEquals(s, bridge.current);

        // The design doc explicitly forbids polling primitives; confirm the prohibition is
        // present so a future silent edit that removes the rule is caught.
        List<String> prohibitions = scanDocumentFor("No polling.");
        assertEquals(1, prohibitions.size(), "design doc must state the no-polling rule");
    }

    /** Scan ANDROID/NETWORK_MONITORING.md for an exact literal via local file path. */
    private static List<String> scanDocumentFor(String literal) {
        java.io.File doc = new java.io.File("ANDROID/NETWORK_MONITORING.md");
        List<String> hits = new ArrayList<>();
        if (!doc.isFile()) {
            return hits; // test harness may run from another working directory; not a failure
        }
        try (java.io.BufferedReader reader = new java.io.BufferedReader(new java.io.FileReader(doc))) {
            String line;
            int n = 0;
            while ((line = reader.readLine()) != null) {
                n++;
                if (line.contains(literal)) {
                    hits.add("NETWORK_MONITORING.md:" + n);
                }
            }
        } catch (java.io.IOException e) {
            throw new IllegalStateException("cannot read design doc", e);
        }
        return hits;
    }

    @Test
    @DisplayName("full lifecycle sequence is deterministic and ends with no extra sessions")
    void fullLifecycleSequence() {
        BridgeState bridge = new BridgeState();
        List<NetworkSnapshot> seen = new ArrayList<>();
        seen.add(applyAndGet(bridge, classify(new Capabilities(false, true, Transport.WIFI))));
        seen.add(applyAndGet(bridge, classify(new Capabilities(true, true, Transport.WIFI))));
        seen.add(applyAndGet(bridge, fromCallback(CallbackEvent.lost())));
        seen.add(applyAndGet(bridge, classify(new Capabilities(true, true, Transport.CELLULAR))));
        seen.add(applyAndGet(bridge, fromCallback(CallbackEvent.unavailable())));

        assertEquals(Arrays.asList(
                NetworkState.UNVALIDATED, NetworkState.VALIDATED, NetworkState.LOST,
                NetworkState.VALIDATED, NetworkState.UNAVAILABLE), statesOf(seen));
        assertEquals(0, bridge.sessionsCreated);
        assertEquals(new LinkedHashSet<>(Arrays.asList(
                Transport.WIFI, Transport.WIFI, Transport.OTHER, Transport.CELLULAR, Transport.OTHER)),
                transportsOf(seen));
    }

    private static NetworkSnapshot applyAndGet(BridgeState bridge, NetworkSnapshot s) {
        applySnapshot(bridge, s);
        return s;
    }

    private static List<NetworkState> statesOf(List<NetworkSnapshot> snapshots) {
        List<NetworkState> out = new ArrayList<>();
        for (NetworkSnapshot s : snapshots) {
            out.add(s.state);
        }
        return out;
    }

    private static Set<Transport> transportsOf(List<NetworkSnapshot> snapshots) {
        Set<Transport> out = new LinkedHashSet<>();
        for (NetworkSnapshot s : snapshots) {
            out.add(s.transport);
        }
        return out;
    }

    @Test
    @DisplayName("null inputs fail fast throughout the bridge")
    void bridgeNullInputsFailFast() {
        BridgeState bridge = new BridgeState();
        assertThrows(NullPointerException.class, () -> applySnapshot(bridge, null));
        assertThrows(NullPointerException.class, () -> mayReattach(null));
        assertThrows(NullPointerException.class, () -> createSessionExplicitly(bridge, null));
        assertNull(bridge.current);
    }
}
