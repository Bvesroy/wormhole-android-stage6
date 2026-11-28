package wormhole.core.transit.selection

import wormhole.core.transit.relay.RelayConnector

/**
 * A4 contender selection from the peer's negotiated hints. Pure logic, no sockets.
 * - every VIABLE direct hint starts immediately, in list order;
 * - relay sub-hints grouped by priority, processed DESCENDING tier order;
 * - each tier adds one relayStaggerMillis step; first tier is 0ms if no direct;
 * - equal-priority relays share a tier (unordered within it);
 * - skipped/unsupported hints do not increment the relay delay.
 */
object HintSelector {
    data class DirectHint(val host: String, val port: Int, val priority: Double = 0.0)
    data class Selection(
        val directHints: List<DirectHint>,
        val relayTiers: Map<Double, List<RelayConnector.RelayHint>>,
        val hasViableDirect: Boolean,
    ) {
        fun relayDelayMillis(index: Int, staggerMillis: Long): Long =
            if (hasViableDirect) staggerMillis * (index + 1) else 0L
    }
    fun select(hints: List<Map<String, Any?>>, includeRelay: Boolean): Selection {
        val direct = ArrayList<DirectHint>()
        for (h in hints) {
            if ((h["type"] as? String) != "direct-tcp-v1") continue
            val host = h["hostname"] as? String ?: h["host"] as? String ?: continue
            val port = when (val p = h["port"]) { is Number -> p.toInt(); is String -> p.toIntOrNull(); else -> null } ?: continue
            val priority = when (val p = h["priority"]) { is Number -> p.toDouble(); is String -> p.toDoubleOrNull() ?: 0.0; else -> 0.0 }
            if (host.isNotEmpty() && port in 1..65535) direct += DirectHint(host, port, priority)
        }
        val relays = if (includeRelay) RelayConnector.parseHints(hints) else emptyList()
        val tiers = LinkedHashMap<Double, MutableList<RelayConnector.RelayHint>>()
        for (hint in relays.sortedByDescending { it.priority }) tiers.getOrPut(hint.priority) { ArrayList() } += hint
        return Selection(direct, tiers.mapValues { it.value.toList() }, direct.isNotEmpty())
    }
}
