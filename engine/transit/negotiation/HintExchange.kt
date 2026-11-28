package wormhole.core.transit.negotiation

import wormhole.core.crypto.api.CryptoError
import wormhole.core.crypto.encryption.MessageCodecImpl
import wormhole.core.transit.api.TransitHints

/**
 * Application-level transit hint exchange over mailbox phases.
 *
 * ## Wire shape (verified against pinned upstream `cmd_send.py:229-239`,
 * `cmd_receive.py:281-294`, `transit.py:606-641`, protocol `566ee9e`):
 *
 * The `transit` payload is NOT a dedicated mailbox phase in the CLI — it is a
 * JSON key inside a numeric-phase plaintext, alongside (possibly) `offer` and
 * `answer` keys. The value is an object with exactly two keys:
 *
 * ```
 * {"transit": {
 *    "abilities-v1": [{"type": "direct-tcp-v1"}, {"type": "relay-v1"}],
 *    "hints-v1": [
 *       {"type": "direct-tcp-v1", "hostname": "1.2.3.4", "port": 12345,
 *        "priority": 0.0},
 *       {"type": "relay-v1", "hints": [
 *          {"type": "direct-tcp-v1", "hostname": "relay.example", "port": 4001,
 *           "priority": 0.0}]}
 *    ]},
 *   "offer": {...}}            // offer/answer keys are tolerated in the same JSON
 * ```
 *
 * [TransitHints.abilitiesV1] holds a *list of ability type strings*; upstream
 * emits a list of objects `{"type": ...}`. We convert to/from both forms:
 * on the wire we emit the upstream object form (so Python peers accept it),
 * while the frozen API keeps the convenient string form.
 *
 * Parsing is deliberately permissive: unknown keys, extra hint types
 * (`tor-tcp-v1`, `websocket-v1`, `name`), numeric priorities provided as
 * Int/Long/Double, and co-located `offer`/`answer` keys are all skipped or
 * coerced rather than rejected. A phase containing no `transit` key yields
 * `null`; malformed/unreadable JSON also yields `null` so callers can keep
 * polling later phases.
 */
object HintExchange {

    private val codec = MessageCodecImpl()

    /**
     * Build the application JSON plaintext containing the `transit` key.
     * Caller merges the result with `offer`/`answer` maps as needed — this
     * function returns a map with ONLY the `transit` key so it can be merged
     * by the transfer engine without clobbering sibling keys.
     */
    fun buildTransitPayload(hints: TransitHints): Map<String, Any?> {
        val abilities = hints.abilitiesV1.map { ability ->
            // Upstream emits objects; tolerate callers that already supply maps.
            mapOf("type" to ability)
        }
        val hintsList = hints.hintsV1.map { normalizeHint(it) }
        return linkedMapOf(
            "transit" to linkedMapOf(
                "abilities-v1" to abilities,
                "hints-v1" to hintsList,
            )
        )
    }

    /** Serialize [payload] using Python `json.dumps` defaults (via verified codec). */
    fun encode(payload: Map<String, Any?>): ByteArray = codec.encodeJson(payload)

    /** Serialize a [TransitHints] directly into a complete application JSON plaintext. */
    fun encode(hints: TransitHints): ByteArray = encode(buildTransitPayload(hints))

    /**
     * Parse a phase plaintext permissively. Returns the extracted [TransitHints]
     * if a usable `transit` object is present, otherwise `null`.
     *
     * `offer`/`answer` and any other sibling keys are ignored. The entire
     * phase stays visible to the caller through the returned [ParsedPhase]
     * so the transfer engine can consume those keys independently.
     */
    fun parse(plaintext: ByteArray): ParsedPhase? = try {
        val doc = codec.decodeJson(plaintext)
        val transit = doc["transit"]
        if (transit !is Map<*, *>) {
            ParsedPhase(document = doc, transit = null)
        } else {
            ParsedPhase(document = doc, transit = parseHints(transit))
        }
    } catch (e: CryptoError) {
        null
    } catch (e: Exception) {
        null
    }

    data class ParsedPhase(
        val document: Map<String, Any?>,
        val transit: TransitHints?,
    )

    // -- internal helpers ---------------------------------------------------

    private fun normalizeHint(hint: Map<String, Any?>): Map<String, Any?> {
        val out = LinkedHashMap<String, Any?>()
        for ((k, v) in hint) {
            when (v) {
                is Float -> out[k] = v.toDouble()
                else -> out[k] = v
            }
        }
        return out
    }

    @Suppress("UNCHECKED_CAST")
    private fun parseHints(obj: Map<*, *>): TransitHints? {
        val abilitiesRaw = obj["abilities-v1"]
        val hintsRaw = obj["hints-v1"]
        val abilities = when (abilitiesRaw) {
            is List<*> -> abilitiesRaw.mapNotNull { a ->
                when (a) {
                    is String -> a
                    is Map<*, *> -> (a["type"] as? String) ?: a["type"]?.toString()
                    else -> null
                }
            }
            else -> emptyList()
        }
        val hints = when (hintsRaw) {
            is List<*> -> hintsRaw.mapNotNull { h ->
                if (h is Map<*, *>) h as Map<String, Any?> else null
            }
            else -> emptyList()
        }
        if (abilities.isEmpty() && hints.isEmpty()) return null
        return TransitHints(abilitiesV1 = abilities, hintsV1 = hints)
    }
}
