@file:Suppress("unused")

package io.wormhole.android.platform.networking

/*
 * Stage 6 / CONTRACTS.md §8 — network diagnostics formatter (H4).
 *
 * Exclusive ownership: ONLY this file. This is the PURE core — no Android
 * imports, no ConnectivityManager, no I/O, no logging. The thin Android
 * adapter (owned by another agent) reads NetworkCapabilities via a
 * ConnectivityManager.NetworkCallback and constructs a [NetworkSnapshot]
 * containing ONLY fixed labels + booleans, then calls [formatDiagnostic].
 *
 * Security model (CONTRACTS §8: "No private network details in logs"):
 *  1. ALLOW-LIST, NOT BLOCK-LIST: [formatDiagnostic] never accepts a free-form
 *     string from the platform. The snapshot carries a fixed [Transport]
 *     enum and booleans only, so SSIDs, IPs, MACs, DNS servers, carrier names
 *     and raw capability strings CANNOT reach the output by construction.
 *  2. DEFENSE IN DEPTH: [sanitizeForLog] regex-redacts IPv4, IPv6, MAC,
 *     SSID-like (`ssid=...` / `SSID: ...`), DNS, carrier-name and generic
 *     `key=value` fragments for any diagnostic text that must be logged.
 *  3. NO SECRETS IN LOGS: this file never calls Log.* and never embeds any
 *     value other than fixed labels and non-sensitive counts/flags.
 *
 * All public functions are pure and top-level/object-level so they are
 * unit-testable on the JVM with no Android runtime.
 */

/*
 * The canonical [NetworkSnapshot], [Transport] and [RecoveryHint] types are
 * declared once, in NetworkMonitor.kt (the callback adapter and classifier).
 * This file is the PURE formatter only: it consumes that snapshot and never
 * redeclares platform types, so the three networking files share one coherent
 * type set. The snapshot remains allow-listed — no SSID, IP, MAC, DNS, carrier
 * name, link speed or raw capability string can reach the output.
 */

/* ------------------------------------------------------------------------- */
/* Pure, JVM-testable formatter                                              */
/* ------------------------------------------------------------------------- */

/**
 * Convert [snapshot] into a user-safe diagnostic string.
 *
 * Output is EXACTLY three allow-listed fields, in this order:
 *   `"transport=<CLASS> validated=<BOOL> hint=<HINT>"`
 *
 * - `<CLASS>` is one of the fixed [Transport] names.
 * - `<BOOL>` is `true`/`false` from the validated flag only.
 * - `<HINT>` is one of the fixed [RecoveryHint] names, derived from flags.
 *
 * No SSID, IP, MAC, DNS, carrier name, capability string, or any other
 * free-form input is ever read, so nothing sensitive can be emitted.
 */
fun formatDiagnostic(snapshot: NetworkSnapshot): String {
    val transport = snapshot.transport.name // enum name, never a platform string
    val validated = snapshot.validated.toString() // "true" | "false" only
    val hint = recoveryHintFor(snapshot).name // fixed enum label
    return "transport=$transport validated=$validated hint=$hint"
}

/**
 * Map the typed snapshot to a fixed recovery hint. Pure decision logic; no
 * strings from the platform are consulted.
 *
 * Rules (availability is a hint, not proof — defer to engine failures):
 *  - not available                -> SWITCH_NETWORK
 *  - available but no INTERNET    -> CHECK_CONNECTIVITY
 *  - INTERNET but not VALIDATED   -> WAIT_FOR_VALIDATION
 *  - validated                    -> RETRY_LATER (transient failure; retry)
 */
fun recoveryHintFor(snapshot: NetworkSnapshot): RecoveryHint = when {
    !snapshot.available -> RecoveryHint.SWITCH_NETWORK
    !snapshot.internetCapability -> RecoveryHint.CHECK_CONNECTIVITY
    !snapshot.validated -> RecoveryHint.WAIT_FOR_VALIDATION
    else -> RecoveryHint.RETRY_LATER
}

/* ------------------------------------------------------------------------- */
/* Defense-in-depth regex redaction for arbitrary diagnostic text             */
/* ------------------------------------------------------------------------- */

/**
 * Regex redaction applied to any free-form diagnostic text before it is
 * logged. This is a safety net, NOT the primary defense: [formatDiagnostic]
 * never emits free-form text in the first place.
 *
 * Patterns (all case-insensitive where relevant):
 *  - IPv4 (dotted quad, with optional CIDR suffix)
 *  - IPv6 (full, compressed `::`, and IPv4-mapped forms)
 *  - MAC (colon-, hyphen-, or dot-separated EUI-48/EUI-64)
 *  - SSID-like (`SSID: HomeNet`, `ssid="HomeNet"`, `wifi_ssid=...`)
 *  - DNS (`dns1=...`, `DNS: 1.1.1.1`, `dnsServers=[...]`)
 *  - carrier / operator names (`carrier=...`, `operator: ...`, `networkName=...`)
 *  - leftover generic `key=value` capability fragments (e.g. `TRANSPORT_WIFI`,
 *    `NET_CAPABILITY_VALIDATED`) are replaced by a fixed `[redacted]` token.
 */
private val IPV4_REGEX = Regex(
    """\b(?:\d{1,3}\.){3}\d{1,3}(?:/\d{1,2})?\b"""
)

private val IPV6_ZONE = """(?:%[\w.-]+)?"""

private val IPV6_REGEX = Regex(
    """(?<![:.\w])(?:[0-9a-fA-F]{1,4}:){2,7}[0-9a-fA-F]{1,4}(?:/\d{1,3})?$IPV6_ZONE(?![:.\w])""" +
        """|(?<![:.\w])(?:[0-9a-fA-F]{1,4}:){1,7}:(?:[0-9a-fA-F]{1,4}(?::[0-9a-fA-F]{1,4})*)?(?:/\d{1,3})?$IPV6_ZONE(?![:.\w])""" +
        """|(?<![:.\w])::(?:[0-9a-fA-F]{1,4}(?::[0-9a-fA-F]{1,4})*)?(?:/\d{1,3})?$IPV6_ZONE(?![:.\w])"""
)

private val MAC_REGEX = Regex(
    """\b(?:[0-9a-fA-F]{2}[:-]){5}[0-9a-fA-F]{2}\b""" +
        """|\b(?:[0-9a-fA-F]{4}\.){2}[0-9a-fA-F]{4}\b"""
)

/**
 * Value fragment shared by the structured-assignment patterns. It accepts a
 * bracketed token (`[redacted]`), a quoted string, or a bare run up to a
 * delimiter. Including the bracketed form makes redaction idempotent.
 */
private const val REDACTED_VALUE = """(\[[^\]]*\]|"[^"]*"|'[^']*'|[^\s,;\]}]+)"""

/** Matches `SSID: value`, `ssid=value`, `ssid="value"`, `wifi_ssid=value`. */
private val SSID_REGEX = Regex(
    """(?i)\b(?:wifi[_-]?)?ssid\s*[:=]\s*$REDACTED_VALUE"""
)

/** Matches `dns1=value`, `DNS: value`, `dnsServers=[...]`. */
private val DNS_REGEX = Regex(
    """(?i)\b(?:dns[_-]?\d*|dnsServers)\s*[:=]\s*(\[[^\]]*\]|[^\s,;\]]+)"""
)

/** Matches carrier/operator/network-name assignments (all words up to a delimiter). */
private val CARRIER_REGEX = Regex(
    """(?i)\b(?:carrier|operator|networkName|network_name|simOperator)\s*[:=]\s*(\[[^\]]*\]|"[^"]*"|'[^']*'|[^\n,;\]]+)"""
)

/**
 * Matches leftover capability/link fragments such as `TRANSPORT_WIFI`,
 * `NET_CAPABILITY_VALIDATED`, `linkSpeedMbps=...`, `signalDbm=...`.
 */
private val CAPABILITY_FRAGMENT_REGEX = Regex(
    """\b(?:TRANSPORT_[A-Z_]+|NET_CAPABILITY_[A-Z_]+|LINK_SPEED_[A-Z_]+|RSSI_[A-Z_]+)\b"""
)

/** Replacement that keeps the numeric-key name but redacts its value. */
private val NUMERIC_VALUE_REGEX = Regex(
    """(?i)\b(linkSpeedMbps|signalDbm|frequencyMHz|rxBytes|txBytes)\s*[:=]\s*[-+]?\d+"""
)

/** Fixed token substituted for every redacted fragment. */
private const val REDACTED = "[redacted]"

/**
 * Redact network identifiers from arbitrary [raw] diagnostic text.
 *
 * Order matters: structured assignments (SSID/DNS/carrier) are redacted first
 * so their values cannot survive as bare tokens, then MAC/IP literals, then
 * leftover capability fragments. The function is pure and idempotent apart
 * from the stable `[redacted]` token itself.
 */
fun sanitizeForLog(raw: String): String {
    var text = SSID_REGEX.replace(raw, "ssid=$REDACTED")
    text = DNS_REGEX.replace(text, "dns=$REDACTED")
    text = CARRIER_REGEX.replace(text, "carrier=$REDACTED")
    text = MAC_REGEX.replace(text, REDACTED)
    text = IPV6_REGEX.replace(text, REDACTED)
    text = IPV4_REGEX.replace(text, REDACTED)
    // Numeric link metrics: keep the key, redact the value (idempotent).
    text = NUMERIC_VALUE_REGEX.replace(text) { match ->
        val key = match.groupValues[1]
        "$key=$REDACTED"
    }
    text = CAPABILITY_FRAGMENT_REGEX.replace(text, REDACTED)
    return text.trimEnd()
}

/** Convenience: format then sanitize — safe for any log sink. */
fun safeDiagnosticForLog(snapshot: NetworkSnapshot): String =
    sanitizeForLog(formatDiagnostic(snapshot))
