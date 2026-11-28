package wormhole.core.crypto.transit

import wormhole.core.crypto.api.CryptoError
import wormhole.core.crypto.api.KeyDeriver
import wormhole.core.crypto.api.SessionKey
import wormhole.core.crypto.api.TransitRole

/**
 * Byte-exact builders and constants for the transit wire handshake.
 *
 * CRYPTOGRAPHY ONLY: this object computes handshake bytes from a derived key;
 * it performs no socket I/O, no state machine, and no message matching. The
 * transport layer writes/reads these exact byte strings.
 *
 * Sources (pinned SHAs; see notes2/team_a/A5_transit_revalidation.md):
 *  - sender/receiver IDs: transit.py:73-80 (`HKDF(key,32,b"transit_sender")`,
 *    `b"transit_receiver"`), hexlify lowercase, wrapped in exact ASCII frames.
 *  - relay token: transit.py:83-88 (`HKDF(key,32,b"transit_relay_token")`),
 *    sided form asserted by relay regex `^please relay (\w{64}) for side (\w{16})$`
 *    (transit_server.py:90-95); the legacy unsided form is still accepted by the
 *    relay but the pinned client emits only the sided form.
 *  - `go\n`, `nevermind\n`: transit.py:57,63,67-70,183-193.
 *  - `ok\n`, `bad handshake\n`, `impatient\n`: relay server_state.py:274-277.
 *
 * ## Companion interface assumptions
 *  - `KeyDeriver.transitId(key, TransitRole)` returns the lowercase 64-hex
 *    HKDF output for `transit_sender` / `transit_receiver`.
 *  - `KeyDeriver.transitRelayToken(key)` returns lowercase 64-hex HKDF output
 *    for `transit_relay_token`.
 *  - No secret is logged; only already-public handshake bytes are returned.
 */
object TransitHandshake {

    const val TOKEN_HEX_CHARS = 64
    const val SIDE_HEX_CHARS = 16

    /** Sent by the sender on the winning connection; receiver then enters record mode. */
    val GO: ByteArray = "go\n".toByteArray(Charsets.US_ASCII)
    /** Sent by the sender on losing connections before hanging up. */
    val NEVERMIND: ByteArray = "nevermind\n".toByteArray(Charsets.US_ASCII)
    /** Relay reply on successful token/side pairing. */
    val OK: ByteArray = "ok\n".toByteArray(Charsets.US_ASCII)
    /** Relay reply on a bad token handshake. */
    val BAD_HANDSHAKE: ByteArray = "bad handshake\n".toByteArray(Charsets.US_ASCII)
    /** Relay reply in the impatience state. */
    val IMPATIENT: ByteArray = "impatient\n".toByteArray(Charsets.US_ASCII)

    /**
     * `b"transit sender " + <64 hex> + b" ready\n\n"`.
     * The hex id is obtained from [KeyDeriver.transitId] (SENDER role).
     */
    fun senderHandshake(keyDeriver: KeyDeriver, transitKey: SessionKey): ByteArray =
        roleHandshake("transit sender ", keyDeriver.transitId(transitKey, TransitRole.SENDER))

    /**
     * `b"transit receiver " + <64 hex> + b" ready\n\n"`.
     * The hex id is obtained from [KeyDeriver.transitId] (RECEIVER role).
     */
    fun receiverHandshake(keyDeriver: KeyDeriver, transitKey: SessionKey): ByteArray =
        roleHandshake("transit receiver ", keyDeriver.transitId(transitKey, TransitRole.RECEIVER))

    /** Legacy relay form: `b"please relay " + <64 hex> + b"\n"`. */
    fun relayHandshake(keyDeriver: KeyDeriver, transitKey: SessionKey): ByteArray {
        val token = validatedToken(keyDeriver.transitRelayToken(transitKey))
        return ascii("please relay " + token + "\n")
    }

    /**
     * Sided relay form (the pinned client's emitted form):
     * `b"please relay " + <64 hex> + b" for side " + <16 hex> + b"\n"`.
     *
     * @param sideHex exactly 16 lowercase ASCII-hex chars (8 random bytes,
     *   `bytes_to_hexstr(os.urandom(8))` upstream).
     */
    fun sidedRelayHandshake(
        keyDeriver: KeyDeriver,
        transitKey: SessionKey,
        sideHex: String,
    ): ByteArray {
        if (sideHex.length != SIDE_HEX_CHARS || !isLowerHex(sideHex)) {
            throw CryptoError.InvalidInput("relay side must be 16 lowercase hex chars")
        }
        val token = validatedToken(keyDeriver.transitRelayToken(transitKey))
        return ascii("please relay " + token + " for side " + sideHex + "\n")
    }

    // -- pure helpers -------------------------------------------------------

    private fun roleHandshake(prefix: String, idHex: String): ByteArray {
        if (idHex.length != TOKEN_HEX_CHARS || !isLowerHex(idHex)) {
            throw CryptoError.InvalidInput("transit id must be 64 lowercase hex chars")
        }
        return ascii(prefix + idHex + " ready\n\n")
    }

    private fun validatedToken(token: String): String {
        if (token.length != TOKEN_HEX_CHARS || !isLowerHex(token)) {
            throw CryptoError.InvalidInput("relay token must be 64 lowercase hex chars")
        }
        return token
    }

    private fun ascii(s: String): ByteArray = s.toByteArray(Charsets.US_ASCII)

    private fun isLowerHex(s: String): Boolean {
        for (c in s) if (!(c in '0'..'9' || c in 'a'..'f')) return false
        return true
    }
}
