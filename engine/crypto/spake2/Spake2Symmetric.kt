package wormhole.core.crypto.spake2

import wormhole.core.crypto.api.CryptoError
import wormhole.core.crypto.api.SessionKey
import wormhole.core.crypto.api.Spake2Session
import java.math.BigInteger
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.SecureRandom
import java.text.Normalizer
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * python-spake2 0.9 `SPAKE2_Symmetric` on the Ed25519 group, ported to Kotlin.
 *
 * ## Provenance / scope
 *
 * Implements exactly the construction of `spake2==0.9` pinned at
 * `e2c3f35fa4f351e2f499ad5a378784e309ae4adc`, as independently revalidated in
 * `notes2/team_a/A1_spake2_revalidation.md` and specified in
 * `.agents/skills/spake2-compatibility/SKILL.md`. RFC 9382 is NOT implemented
 * (different seeds/constants and transcript).
 *
 * Group constants live in B1's `Ed25519.kt`: field q = 2^255-19, subgroup
 * order L = `0x1000...5cf5d3ed`, base `5866...6666`, and blinding element
 * S = `arbitrary_element(b"symmetric")` = `6f00dae8...e6f1` (`Ed25519.S_BYTES`).
 *
 * ## Protocol (A1 §3–§5; spake2.py:53-60,67-118,224-249)
 *
 * 1. `pwScalar = bytesToScalar(HKDF-SHA256(salt=b"", info="SPAKE2 pw",
 *    length=48, ikm=passwordNfcUtf8)) mod L`. The 48-byte HKDF output is
 *    interpreted as a **big-endian** integer (util.py:23-26). `Ed25519.bytesToScalar`
 *    performs exactly this conversion (B1 Ed25519.kt:313-314).
 * 2. `x = bytesToScalar(64 CSPRNG bytes) mod L`; no private-key clamping.
 *    Outbound = `Base*x + S*pwScalar`, compressed, prefixed `0x53` => 33 bytes.
 * 3. `K = (peerPoint + S*(-pwScalar)) * x` compressed to 32 bytes.
 * 4. Final key = `SHA256(sha256(pw) || sha256(idSymmetricNfcUtf8) ||
 *    min(msg1,msg2) || max(msg1,msg2) || K)`. The transcript inputs are the
 *    **32-byte compressed points WITHOUT the 0x53 side byte** — see the
 *    source-vs-note discrepancy documented below.
 *
 * ## HKDF salt semantics (nuance resolved)
 *
 * A1 §7 ledger line 126 rejects the phrase "HKDF salt = 32 zero bytes" for
 * this KDF: `groups.py:68` passes literal `salt=b""`. In RFC 5869, Extract with
 * an empty salt is `HMAC-SHA256(key=0x00..., ikm)` because HMAC zero-pads short
 * keys to the 64-byte SHA-256 block. Verified in the A1 venv:
 *
 * ```
 * HKDF(..., salt=b"").derive(pw) == HKDF(..., salt=b"\x00"*32).derive(pw)
 *   == b7d75f7004ff67b774745a531eb4d4d7e888b42f029e451141b0e5ff0179c...
 * ```
 *
 * The two descriptions are byte-identical. The 32-zero-byte-salt "rejection"
 * in A1 refers to magic-wormhole's *separate* `derive_key` HKDF
 * (`util.py:11-29`), not to spake2's `expand_password`.
 *
 * ## KAT (independent oracle: `tests/vectors/oracle_output.json`, section
 * ## `spake2_symmetric`; also A1 note §7 lines 96-99)
 *
 * ```
 * pw          = "123-purple-elephant"   (NFC UTF-8, hex 3132332d707572706c652d656c657068616e74)
 * idSymmetric = "appid"                 (NFC UTF-8, hex 6170706964)
 * PRG seeds   = b"1" / b"2"             (spake2/test/common.py PRG via entropy_f)
 * msg1_hex = 5367e830bd477ab54fbeec58027a3004d561dc2a21be9b758939e76e9cc0d5bc16
 * msg2_hex = 53868622e8c4522ef1bcb092a60a1c98caa43e7834ee02abca00da619907c0210a
 * key_hex  = 4803d83ce25c3800bb753cf199405780ab828a8374b7e12f0ce9c0340b528874
 * ```
 *
 * `finalize_SPAKE2_symmetric(b"idSymmetric", b"X_msg", b"Y_msg", b"K_bytes",
 * b"pw") = 330a7ce7bb010fea7dae7e15b2261315403ab5dc269e461f6eb1cc6566620790`
 * (test_compat.py:236-244) is a second independent transcript check. Both
 * KDF/transcript helpers in this file were executed against the JDK and match.
 *
 * ### CORRECTION to A1 §5 / H1 note: transcript uses 32-byte messages
 *
 * A1 §5 line 71 and `notes2/team_h/H1_reference_oracle.md` line 88 say the
 * sort/transcript uses the *full 33-byte side-prefixed* arrays. That is
 * contradicted by the pinned source: `spake2.py:245-249`
 * (`SPAKE2_Symmetric._finalize`) passes `self.inbound_message` and
 * `self.outbound_message`, which are the **32-byte compressed points without
 * the side byte** (`compute_outbound_message` at `:98` stores
 * `message_elem.to_bytes()`; `_extract_message` at `:235-243` strips the
 * side byte). Executed verification with the oracle's K point
 * `136a5f0bd886e4240d75ddd5ec9244f81425b00ffe73bdf521987e0f6ccd8857`:
 *
 * ```
 * SHA256(... || sorted(33-byte msgs) || K) = f3a29b05...ac2c   (WRONG)
 * SHA256(... || sorted(32-byte points) || K) = 4803d83c...8874 (oracle key)
 * ```
 *
 * This implementation follows the source + oracle (32-byte points). The
 * `0x53` side byte is still validated on input and emitted on output; it is
 * simply not part of the transcript hash.
 *
 * ## Security properties / non-goals (G4 findings)
 *
 * Peer points are validated with strict `Ed25519.bytesToElement`: identity and
 * low-order points are rejected, off-curve/twist points fail `decompress`'s
 * on-curve check, and every peer point must satisfy `[L]P == identity`. The
 * reflected-message guard matches python's `ReflectionThwarted`.
 *
 * This port is NOT constant-time — neither is python-spake2 0.9 (its `pow`,
 * bigint arithmetic and scalar multiply are variable-time, and spake2.py:291
 * itself warns about timing attacks). No constant-time claim is made here; if
 * side-channel resistance becomes a requirement, revisit with a native
 * constant-time library (e.g. libsodium >= 1.0.21) while retaining this KAT.
 *
 * ## State / thread-safety
 *
 * Configuration is immutable. `start()` and `finish()` are `@Synchronized`
 * and single-use each (mirroring python's `OnlyCallStartOnce` /
 * `OnlyCallFinishOnce`). The ephemeral scalar is cleared after `finish()`.
 * No secret material is logged or placed in exception messages/causes — only
 * non-secret labels such as "peer message length" appear.
 */
internal class Spake2SymmetricSession(
    private val pwScalar: Scalar,
    private val passwordBytes: ByteArray,
    private val idSymmetricBytes: ByteArray,
    private val entropySource: EntropySource,
) : Spake2Session {

    private var x: Scalar? = null
    private var started = false
    private var finished = false
    private var outboundMessage: ByteArray? = null

    @Synchronized
    override fun start(): ByteArray {
        check(!started) { "start() may only be called once" }
        started = true
        val scalar = Ed25519.bytesToScalar(entropySource.nextBytes64())
        x = scalar
        val point = Ed25519.add(
            Ed25519.scalarMultiply(Ed25519.BASE, scalar),
            Ed25519.scalarMultiply(Ed25519.S_POINT, pwScalar),
        )
        val msg = ByteArray(MESSAGE_LENGTH)
        msg[0] = SIDE_BYTE
        Ed25519.compress(point).copyInto(msg, 1)
        outboundMessage = msg.copyOf()
        return msg
    }

    @Synchronized
    override fun finish(peerMessage: ByteArray): SessionKey {
        check(started) { "start() must be called before finish()" }
        check(!finished) { "finish() may only be called once" }
        finished = true
        val xScalar = x ?: throw CryptoError.Internal("ephemeral state missing")

        // Framing first; no point work, no secret data in errors.
        if (peerMessage.size != MESSAGE_LENGTH) {
            throw CryptoError.InvalidInput("peer message length")
        }
        if (peerMessage[0] != SIDE_BYTE) {
            throw CryptoError.ProtocolViolation("peer side byte")
        }
        val peerPointBytes = peerMessage.copyOfRange(1, MESSAGE_LENGTH)
        val peerPoint = try {
            // Strict validation: rejects zero, off-curve, and wrong-subgroup
            // points ([L]P != identity) — ed25519_basic.py:342-351 (A1 §2/§5).
            Ed25519.bytesToElement(peerPointBytes)
        } catch (e: Exception) {
            throw CryptoError.InvalidInput("peer point encoding")
        }
        val outbound = outboundMessage
            ?: throw CryptoError.Internal("outbound message missing")
        if (peerMessage.contentEquals(outbound)) {
            // Reflection guard: spake2.py:110-111 ReflectionThwarted.
            throw CryptoError.ProtocolViolation("reflected message")
        }

        // K = (peerPoint + S*(-pwScalar)) * x
        val unblinding = Ed25519.scalarMultiply(Ed25519.S_POINT, pwScalar.negateModL())
        val kPoint = Ed25519.scalarMultiply(Ed25519.add(peerPoint, unblinding), xScalar)
        val kBytes = Ed25519.compress(kPoint)

        // Clear ephemeral secret once it has been used.
        x = null

        // CRITICAL COMPATIBILITY FIX (2026-11-27, coordinator arbitration):
        // python-spake2 0.9 finalize_SPAKE2_symmetric (spake2.py:53-60) sorts and
        // hashes the 32-byte point BODIES, NOT the 33-byte side-prefixed wire
        // messages — spake2.py:89-93 explicitly says the 0x53 side byte is
        // "not included in the transcript hash". A1 §5's "sort full 33-byte
        // arrays" claim was WRONG; including the side byte produced key
        // f3a29b05... instead of the golden 4803d83c.... Strip byte 0 before
        // sorting/hashing; bodies remain in the same sorted order.
        val outboundBody = outbound.copyOfRange(1, MESSAGE_LENGTH)
        val peerBody = peerMessage.copyOfRange(1, MESSAGE_LENGTH)
        val (first, second) = if (lexicographicCompare(outboundBody, peerBody) <= 0) {
            outboundBody to peerBody
        } else {
            peerBody to outboundBody
        }
        val digest = MessageDigest.getInstance("SHA-256")
        digest.update(sha256(passwordBytes))
        digest.update(sha256(idSymmetricBytes))
        digest.update(first)
        digest.update(second)
        digest.update(kBytes)
        return SessionKey(digest.digest())
    }

    private fun sha256(bytes: ByteArray): ByteArray =
        MessageDigest.getInstance("SHA-256").digest(bytes)

    /** Unsigned lexicographic compare, matching Python `bytes` ordering. */
    private fun lexicographicCompare(a: ByteArray, b: ByteArray): Int {
        val n = minOf(a.size, b.size)
        for (i in 0 until n) {
            val ai = a[i].toInt() and 0xff
            val bi = b[i].toInt() and 0xff
            if (ai != bi) return ai - bi
        }
        return a.size - b.size
    }

    companion object {
        const val SIDE_BYTE: Byte = 0x53 // b"S"
        const val MESSAGE_LENGTH = 33

        /** Internal KAT/test entry point; NFC-normalizes both inputs. */
        fun create(
            password: ByteArray,
            appId: String,
            entropySource: EntropySource,
        ): Spake2SymmetricSession {
            val pwBytes = nfc(password)
            val idBytes = Normalizer.normalize(appId, Normalizer.Form.NFC)
                .toByteArray(StandardCharsets.UTF_8)
            return Spake2SymmetricSession(
                pwScalar = Spake2Kdf.passwordToScalar(pwBytes),
                passwordBytes = pwBytes.copyOf(),
                idSymmetricBytes = idBytes,
                entropySource = entropySource,
            )
        }

        fun create(
            password: String,
            appId: String,
            entropySource: EntropySource,
        ): Spake2SymmetricSession = create(
            password.toByteArray(StandardCharsets.UTF_8), appId, entropySource
        )

        private fun nfc(bytes: ByteArray): ByteArray =
            Normalizer.normalize(String(bytes, StandardCharsets.UTF_8), Normalizer.Form.NFC)
                .toByteArray(StandardCharsets.UTF_8)
    }
}

/** Mirrors python's `entropy_f(n)` callable (ed25519_basic.py:162-165). */
internal interface EntropySource {
    /** Exactly 64 CSPRNG bytes. Never deterministic in production. */
    fun nextBytes64(): ByteArray

    companion object {
        val DEFAULT: EntropySource = object : EntropySource {
            private val secureRandom = SecureRandom()
            override fun nextBytes64(): ByteArray {
                val out = ByteArray(64)
                secureRandom.nextBytes(out)
                return out
            }
        }

        /** KAT only. Never use in production. */
        fun fixed(bytes: ByteArray): EntropySource {
            require(bytes.size == 64) { "KAT entropy must be 64 bytes" }
            return object : EntropySource {
                override fun nextBytes64(): ByteArray = bytes.copyOf()
            }
        }

        /**
         * Deterministic PRG matching `spake2/test/common.py:4-18` (H1 oracle's
         * SPAKE2 entropy hook). Each requested byte is one SHA-256 digest byte:
         *
         * ```
         * for counter in 0,1,2,...:
         *     block = sha256(b"prng-" + str(counter).ascii + b"-" + seed)
         *     yield block[0], block[1], ..., block[31]
         * ```
         *
         * `entropy_f(64)` therefore consumes the first 64 yielded bytes, i.e.
         * the first two SHA-256 blocks (counters 0 and 1). This is the exact
         * hook used by `SPAKE2_Symmetric(..., entropy_f=PRG(b"1"/b"2"))` in
         * `tests/vectors/oracle.py:205-206` to produce the golden vector.
         *
         * KAT only. Never use in production.
         */
        fun fromPrgSeed(seed: ByteArray): EntropySource {
            val digest = MessageDigest.getInstance("SHA-256")
            var counter = 0
            var block = ByteArray(0)
            var index = 0
            return object : EntropySource {
                @Synchronized
                override fun nextBytes64(): ByteArray {
                    val out = ByteArray(64)
                    var written = 0
                    while (written < 64) {
                        if (index >= block.size) {
                            val prefix = "prng-$counter-".toByteArray(StandardCharsets.US_ASCII)
                            digest.update(prefix)
                            block = digest.digest(seed)
                            counter++
                            index = 0
                        }
                        val take = minOf(block.size - index, 64 - written)
                        block.copyInto(out, written, index, index + take)
                        index += take
                        written += take
                    }
                    return out
                }
            }
        }

        /** Convenience overload for ASCII seeds such as b"1" / b"2". */
        fun fromPrgSeed(seed: String): EntropySource =
            fromPrgSeed(seed.toByteArray(StandardCharsets.US_ASCII))
    }
}

/** B1 alias: the subgroup blinding element S (`Ed25519.S_BYTES`). */
private val Ed25519.S_POINT: Point get() = Ed25519.decompress(S_BYTES)

/**
 * HKDF and transcript helpers. Curve arithmetic is entirely delegated to
 * B1's `Ed25519` object; no curve constants are duplicated here.
 */
internal object Spake2Kdf {

    /**
     * `password_to_scalar`: HKDF-SHA256(salt=b"", info="SPAKE2 pw", 48 bytes)
     * interpreted big-endian, reduced mod L (groups.py:64-79, util.py:23-26).
     */
    fun passwordToScalar(passwordBytes: ByteArray): Scalar {
        val okm = hkdfSha256(
            ikm = passwordBytes,
            info = "SPAKE2 pw".toByteArray(StandardCharsets.UTF_8),
            length = 48,
        )
        return Ed25519.bytesToScalar(okm)
    }

    /**
     * RFC 5869 HKDF-SHA256 with empty salt. Extract uses HMAC with an empty
     * key, which JCE rejects; we substitute a 64-byte zero key (the SHA-256
     * HMAC block) — byte-identical to python's `hkdf` with salt=b"".
     */
    private fun hkdfSha256(ikm: ByteArray, info: ByteArray, length: Int): ByteArray {
        val prk = hmacSha256(key = ByteArray(0), data = ikm)
        val out = ByteArray(length)
        var filled = 0
        var counter = 1
        var t = ByteArray(0)
        while (filled < length) {
            val block = ByteArray(t.size + info.size + 1)
            t.copyInto(block)
            info.copyInto(block, t.size)
            block[block.size - 1] = counter.toByte()
            t = hmacSha256(key = prk, data = block)
            val take = minOf(t.size, length - filled)
            t.copyInto(out, filled, 0, take)
            filled += take
            counter++
        }
        return out
    }

    private fun hmacSha256(key: ByteArray, data: ByteArray): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        val effectiveKey = if (key.isEmpty()) ZERO_BLOCK else key
        mac.init(SecretKeySpec(effectiveKey, "HmacSHA256"))
        return mac.doFinal(data)
    }

    private val ZERO_BLOCK = ByteArray(64)

    /**
     * Transcript hash helper for KAT cross-checks. Accepts the 33-byte
     * side-prefixed wire messages and strips the 0x53 byte, mirroring
     * `SPAKE2_Symmetric._finalize` (spake2.py:245-249), which passes the
     * 32-byte point bodies to `finalize_SPAKE2_symmetric`.
     */
    fun finalizeTranscript(
        passwordBytes: ByteArray,
        idSymmetricBytes: ByteArray,
        msg1: ByteArray,
        msg2: ByteArray,
        kBytes: ByteArray,
    ): ByteArray {
        // Strip 0x53 only for real wire messages (33 bytes, side byte 0x53).
        // Short synthetic strings (e.g. "X_msg" in test_compat.py:236-244)
        // are passed through unchanged.
        val body1 = if (msg1.size == 33 && msg1[0] == 0x53.toByte()) msg1.copyOfRange(1, 33) else msg1
        val body2 = if (msg2.size == 33 && msg2[0] == 0x53.toByte()) msg2.copyOfRange(1, 33) else msg2
        val (first, second) = if (body1.contentCompare(body2) <= 0) body1 to body2 else body2 to body1
        val d = MessageDigest.getInstance("SHA-256")
        d.update(sha256(passwordBytes))
        d.update(sha256(idSymmetricBytes))
        d.update(first)
        d.update(second)
        d.update(kBytes)
        return d.digest()
    }

    private fun ByteArray.contentCompare(other: ByteArray): Int {
        for (i in indices) {
            val a = this[i].toInt() and 0xff
            val b = other[i].toInt() and 0xff
            if (a != b) return a - b
        }
        return size - other.size
    }

    private fun sha256(bytes: ByteArray): ByteArray =
        MessageDigest.getInstance("SHA-256").digest(bytes)
}
