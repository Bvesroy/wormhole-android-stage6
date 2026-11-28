package wormhole.core.transfer.integrity

import wormhole.core.transfer.api.TransferError
import wormhole.core.transfer.protocol.Json
import wormhole.core.transfer.protocol.JsonValue

/**
 * Original final ACK sent over the transit record pipe after data:
 * `{"ack": "ok", "sha256": "<64 lowercase hex>"}` (cmd_receive.py:519-526,
 * dict_to_bytes => compact JSON UTF-8). Stage 1's prose claim of a literal
 * `sha256: <hex>` line was imprecise; primary source is authoritative.
 */
object FinalHashAck {
    fun parse(bytes: ByteArray): String? {
        val root = try {
            Json.parse(bytes.toString(Charsets.UTF_8))
        } catch (e: Exception) {
            return null
        }
        if (root !is JsonValue.Obj) return null
        if (root.optString("ack") != "ok") return null
        val hex = root.optString("sha256") ?: return null
        if (hex.length != 64 || !hex.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }) return null
        return hex.lowercase()
    }

    fun format(hex: String): ByteArray = Json.stringify(
        Json.obj(
            "ack" to Json.str("ok"),
            "sha256" to Json.str(hex.lowercase()),
        )
    ).toByteArray(Charsets.UTF_8)
}
