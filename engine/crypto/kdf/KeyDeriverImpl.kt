package wormhole.core.crypto.kdf

import wormhole.core.crypto.api.AppId
import wormhole.core.crypto.api.CryptoError
import wormhole.core.crypto.api.Direction
import wormhole.core.crypto.api.KeyDeriver
import wormhole.core.crypto.api.KeyPurpose
import wormhole.core.crypto.api.Phase
import wormhole.core.crypto.api.SessionKey
import wormhole.core.crypto.api.Side
import wormhole.core.crypto.api.TransitRole
import wormhole.core.crypto.api.Verifier
import java.text.Normalizer

/**
 * Exact Stage 2 Wormhole key derivation at pinned SHA `e2c3f35`.
 *
 * Source of truth (read-only):
 *   - upstream/magic-wormhole/src/wormhole/_key.py:20-37 (`derive_key`,
 *     `derive_phase_key`)
 *   - upstream/magic-wormhole/src/wormhole/_receive.py:84-85 (verifier)
 *   - upstream/magic-wormhole/src/wormhole/transit.py:73-88,722-746
 *     (transit id / relay token / record keys)
 *   - upstream/magic-wormhole/src/wormhole/cli/cmd_send.py:243-248 and
 *     cmd_receive.py:283-289 (`BUG339_APPID + "/transit-key"`)
 *   - upstream/magic-wormhole/src/wormhole/util.py:11-29,32-33 (HKDF, NFC UTF-8)
 *   - notes/team_c/C2_key_derivation.md §1-§5, notes2/team_a/A1 §7 (salt note)
 *   - .agents/skills/wormhole-key-derivation/SKILL.md
 *
 * ALL derivations use [HkdfSha256], i.e. RFC5869 HKDF-SHA256 with zero salt
 * (cryptography `salt=None`) — never the spake2 pw-scalar empty-salt variant.
 *
 * Purpose strings are type-safe ([KeyPurpose]) to prevent cross-purpose reuse;
 * raw-purpose entry points are intentionally NOT exposed by [KeyDeriver].
 *
 * This object is stateless and thread-safe: all state is local to a call,
 * and each call creates fresh JCA `Mac` instances (see [HkdfSha256]).
 * No key material is ever logged or included in exception messages.
 */
object KeyDeriverImpl : KeyDeriver {

    private val PHASE_PREFIX = "wormhole:phase:".toByteArray(Charsets.US_ASCII)
    private val TRANSIT_KEY_SUFFIX = "/transit-key".toByteArray(Charsets.UTF_8)

    /** Purpose bytes (frozen in CryptoApi.kt) — aliases for readability. */
    private val VERIFIER_INFO = KeyPurpose.VERIFIER.bytes
    private val TRANSIT_SENDER_INFO = KeyPurpose.TRANSIT_SENDER.bytes
    private val TRANSIT_RECEIVER_INFO = KeyPurpose.TRANSIT_RECEIVER.bytes
    private val RELAY_TOKEN_INFO = KeyPurpose.TRANSIT_RELAY_TOKEN.bytes
    private val RECORD_SENDER_INFO = KeyPurpose.TRANSIT_RECORD_SENDER.bytes
    private val RECORD_RECEIVER_INFO = KeyPurpose.TRANSIT_RECORD_RECEIVER.bytes

    /**
     * `derive_key(key, purpose, length)` (`_key.py:20-27`), with the purpose
     * restricted to the typed [KeyPurpose] enum values.
     *
     * KAT (`test/test_keys.py:16-26`, main =
     * `588ba9eef353778b074413a0140205d90d7479e36e0dd4ee35bb729d26131ef1`,
     * exercised through the primitive with raw purpose bytes):
     *   purpose "purpose1" (default length 32) ->
     *     835b5df80ce9ca46908e8524fb308649122cfbcefbeaa7e65061c6ef08ee1b2a
     *   purpose "purpose2", length 10 -> f2238e84315b47eb6279
     */
    override fun deriveKey(ikm: SessionKey, purpose: KeyPurpose, length: Int): ByteArray =
        HkdfSha256.derive(ikm.bytes, length, info = purpose.bytes)

    /**
     * `derive_phase_key(key, side, phase)` (`_key.py:30-37`):
     * `purpose = b"wormhole:phase:" + sha256(side_ascii) + sha256(phase_ascii)`
     * (79 bytes, BINARY digests — not hex), then `derive_key(key, purpose)`.
     *
     * KAT (`test/test_keys.py:28-50`, same main key as above):
     *   side1/phase1 -> 3af6a61d1a111225cc8968c6ca6265efe892065c3ab46de79dda21306b062990
     *   side1/phase2 -> 88a1dd12182d989ff498022a9656d1e2806f17328d8bf5d8d0c9753e4381a752
     *   side2/phase1 -> a306627b436ec23bdae3af8fa90c9ac927780d86be1831003e7f617c518ea689
     *   side2/phase2 -> bf99e3e16420f2dad33f9b1ccb0be1462b253d639dacdb50ed9496fa528d8758
     */
    override fun derivePhaseKey(key: SessionKey, side: Side, phase: Phase): ByteArray {
        val sideBytes = ascii(side.value, "side")
        val phaseBytes = ascii(phase.value, "phase")
        val purpose = PHASE_PREFIX + HkdfSha256.sha256(sideBytes) + HkdfSha256.sha256(phaseBytes)
        return HkdfSha256.derive(key.bytes, HkdfSha256.HASH_LEN, info = purpose)
    }

    /**
     * Verifier = `derive_key(key, b"wormhole:verifier")` (`_receive.py:84-85`).
     */
    override fun verifier(key: SessionKey): Verifier =
        Verifier(HkdfSha256.derive(key.bytes, HkdfSha256.HASH_LEN, info = VERIFIER_INFO))

    /**
     * Transit key = `w.derive_key(BUG339_APPID + "/transit-key", 32)` from the
     * PAKE/session key (`cmd_send.py:243-248`, `cmd_receive.py:283-289`).
     *
     * IMPORTANT upstream quirk: the purpose is the hard-coded CLI appid
     * `lothar.com/wormhole/text-or-file-xfer`, NOT the runtime appid; the
     * [AppId] passed here is supplied by the integration layer with that value
     * for CLI interop. Encoded as NFC UTF-8 (`util.py:32-33`), then ASCII bytes
     * of the literal suffix. Output is a 32-byte [SessionKey].
     */
    override fun transitKey(key: SessionKey, appId: AppId): SessionKey {
        val appIdBytes = Normalizer.normalize(appId.value, Normalizer.Form.NFC)
            .toByteArray(Charsets.UTF_8)
        if (appIdBytes.isEmpty()) {
            throw CryptoError.InvalidInput("appId must not be empty")
        }
        val purpose = appIdBytes + TRANSIT_KEY_SUFFIX
        return SessionKey(
            HkdfSha256.derive(key.bytes, HkdfSha256.HASH_LEN, info = purpose)
        )
    }

    /**
     * Transit handshake ID = `hexlify(HKDF(transit_key, 32, CTXinfo=purpose))`
     * (`transit.py:73-80`). Sender uses `transit_sender`; receiver uses
     * `transit_receiver`. Returns exactly 64 lowercase hex chars.
     *
     * KAT (`test/test_transit.py`, transit key = b"123", C2 §5):
     *   sender   -> 559bdeae4b49fa6a23378d2b68f4c7e69378615d4af049c371c6a26e82391089
     *   receiver -> ed447528194bac4c00d0c854b12a97ce51413d89aa74d6304475f516fdc23a1b
     */
    override fun transitId(key: SessionKey, role: TransitRole): String {
        val info = when (role) {
            TransitRole.SENDER -> TRANSIT_SENDER_INFO
            TransitRole.RECEIVER -> TRANSIT_RECEIVER_INFO
        }
        return toHex(HkdfSha256.derive(key.bytes, HkdfSha256.HASH_LEN, info = info))
    }

    /**
     * Relay token = `hexlify(HKDF(key, 32, CTXinfo=b"transit_relay_token"))`
     * (`transit.py:83-88`). Returns exactly 64 lowercase hex chars.
     * KAT (transit key = b"123", C2 §5):
     *   823098c472ad4bbade3b9f191c298e847717dde24b1522477d28270f37827ec6
     */
    override fun transitRelayToken(key: SessionKey): String =
        toHex(HkdfSha256.derive(key.bytes, HkdfSha256.HASH_LEN, info = RELAY_TOKEN_INFO))

    /**
     * Transit record key for the given [Direction] (`transit.py:722-746`):
     *   SEND    -> `transit_record_sender_key`
     *   RECEIVE -> `transit_record_receiver_key`
     *
     * The `Direction` names what this key is used FOR (outbound vs inbound);
     * each peer derives both keys and uses them with opposite roles, matching
     * upstream `_sender_record_key` / `_receiver_record_key` swapping.
     *
     * KAT (`test_transit.py:285-310`, transit key = b"123", C2 §5):
     *   sender record key   -> 5a2fba3a9e524ab2e2823ff53b05f946896f6e4ce4e282ffd8e3ac0e5e9e0cda
     *   receiver record key -> eedb143117249f45b39da324decf6bd9aae33b7ccd58487436de611a3c6b871d
     */
    override fun transitRecordKey(key: SessionKey, direction: Direction): ByteArray {
        val info = when (direction) {
            Direction.SEND -> RECORD_SENDER_INFO
            Direction.RECEIVE -> RECORD_RECEIVER_INFO
        }
        return HkdfSha256.derive(key.bytes, HkdfSha256.HASH_LEN, info = info)
    }

    /** Strict ASCII encoding: upstream calls `.encode("ascii")` (asserts str). */
    private fun ascii(value: String, what: String): ByteArray {
        if (value.isEmpty()) {
            throw CryptoError.InvalidInput("$what must not be empty")
        }
        if (value.any { it.code > 0x7F }) {
            throw CryptoError.InvalidInput("$what must be ASCII")
        }
        return value.toByteArray(Charsets.US_ASCII)
    }

    /** Lowercase hex, no secret material in messages. */
    private fun toHex(bytes: ByteArray): String {
        val chars = "0123456789abcdef".toCharArray()
        val out = CharArray(bytes.size * 2)
        for (i in bytes.indices) {
            val b = bytes[i].toInt() and 0xFF
            out[2 * i] = chars[b ushr 4]
            out[2 * i + 1] = chars[b and 0x0F]
        }
        return String(out)
    }

    /**
     * KAT cross-check matrix (verbatim, all reproduced at pinned SHA — C2 §5):
     *
     * Primitive-level (raw purpose bytes, via HkdfSha256.derive):
     *   main = 588ba9eef353778b074413a0140205d90d7479e36e0dd4ee35bb729d26131ef1
     *   "purpose1"/32     = 835b5df80ce9ca46908e8524fb308649122cfbcefbeaa7e65061c6ef08ee1b2a
     *   "purpose2"/10     = f2238e84315b47eb6279
     *   phase(side1,ph1)  = 3af6a61d1a111225cc8968c6ca6265efe892065c3ab46de79dda21306b062990
     *   phase(side1,ph2)  = 88a1dd12182d989ff498022a9656d1e2806f17328d8bf5d8d0c9753e4381a752
     *   phase(side2,ph1)  = a306627b436ec23bdae3af8fa90c9ac927780d86be1831003e7f617c518ea689
     *   phase(side2,ph2)  = bf99e3e16420f2dad33f9b1ccb0be1462b253d639dacdb50ed9496fa528d8758
     *
     * Transit-level (key = b"123" — below 32 bytes, so exercised at the
     * primitive layer rather than through the SessionKey value class):
     *   transit_sender           = 559bdeae4b49fa6a23378d2b68f4c7e69378615d4af049c371c6a26e82391089
     *   transit_receiver         = ed447528194bac4c00d0c854b12a97ce51413d89aa74d6304475f516fdc23a1b
     *   transit_relay_token      = 823098c472ad4bbade3b9f191c298e847717dde24b1522477d28270f37827ec6
     *   transit_record_sender_key   = 5a2fba3a9e524ab2e2823ff53b05f946896f6e4ce4e282ffd8e3ac0e5e9e0cda
     *   transit_record_receiver_key = eedb143117249f45b39da324decf6bd9aae33b7ccd58487436de611a3c6b871d
     *
     * These comments are documentation only; the authoritative Kotlin-side
     * assertions belong in the KAT test task (Agent D2/test team).
     */
}
