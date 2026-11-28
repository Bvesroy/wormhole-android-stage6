package wormhole.core.crypto.kdf

import wormhole.core.crypto.api.CryptoError
import java.security.MessageDigest
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * RFC5869 HKDF-SHA256, implemented directly over JCA `HmacSHA256`.
 *
 * Source of truth (read-only, pinned SHA `e2c3f35`):
 *   - upstream/magic-wormhole/src/wormhole/util.py:11-29  (`HKDF`)
 *   - upstream/magic-wormhole/src/wormhole/_key.py:20-27  (`derive_key`)
 *   - notes/team_c/C2_key_derivation.md §1, §5 (KAT + salt semantics)
 *   - notes2/team_a/A1_spake2_revalidation.md §7 line 126 (CRITICAL salt distinction)
 *
 * SALT SEMANTICS (do not "simplify"): when `salt` is null OR empty, we use
 * 32 ZERO bytes — the `cryptography` library's `salt=None` behavior used by
 * magic-wormhole's `util.HKDF`. This is DIFFERENT from spake2 0.9's own
 * password-to-scalar HKDF, which passes literal `salt=b""` (an empty salt;
 * HMAC still pads it with zeros to the block size, but that is a separate
 * construction — see A1 §7 REJECT note). Wormhole `derive_key` ALWAYS uses
 * the zero-filled salt, never a caller-supplied secret salt.
 *
 * Expand uses `info` as the context/purpose and produces at most 255*32
 * bytes (RFC5869 §2.3 `T(i)` limit). Output length 0 is permitted (returns
 * an empty array) to mirror the upstream KAT's prefix property loop, but an
 * empty IKM is rejected as invalid input.
 *
 * This object is stateless and thread-safe: every call creates fresh
 * `Mac`/`MessageDigest` instances (JCA `Mac` is not thread-safe if shared).
 */
object HkdfSha256 {

    internal const val HASH_LEN = 32
    internal const val MAX_LENGTH = 255 * HASH_LEN // 8160 bytes (RFC5869 T limit)

    private const val HMAC_ALGORITHM = "HmacSHA256"

    /**
     * RFC5869 extract-and-expand.
     *
     * @param ikm input key material; MUST be non-empty (no secret logged).
     * @param length output length in bytes; 0..[MAX_LENGTH] inclusive.
     * @param salt optional salt; null/empty is replaced by 32 zero bytes
     *             (cryptography `salt=None` semantics — see class doc).
     * @param info context / application-specific information (the purpose).
     */
    fun derive(
        ikm: ByteArray,
        length: Int,
        salt: ByteArray? = null,
        info: ByteArray = ByteArray(0)
    ): ByteArray {
        if (ikm.isEmpty()) {
            throw CryptoError.InvalidInput("ikm must not be empty")
        }
        if (length < 0 || length > MAX_LENGTH) {
            throw CryptoError.InvalidInput("length out of range 0..$MAX_LENGTH")
        }
        if (length == 0) return ByteArray(0)

        // EXTRACT: PRK = HMAC(salt, IKM). Absent/empty salt => HashLen zero bytes.
        val effectiveSalt =
            if (salt == null || salt.isEmpty()) ByteArray(HASH_LEN) else salt.copyOf()
        val prk = hmac(effectiveSalt, ikm)

        // EXPAND: T(i) = HMAC(PRK, T(i-1) || info || [i]), i starts at 1.
        val output = ByteArray(length)
        var previous = ByteArray(0)
        var offset = 0
        var counter = 1
        while (offset < length) {
            val block = hmac(prk, previous + info + counter.toByte())
            val copyLen = minOf(block.size, length - offset)
            System.arraycopy(block, 0, output, offset, copyLen)
            offset += copyLen
            previous = block
            counter++
        }
        return output
    }

    /** SHA-256 of `bytes`, used by `derive_phase_key` for side/phase digests. */
    fun sha256(bytes: ByteArray): ByteArray =
        MessageDigest.getInstance("SHA-256").digest(bytes)

    private fun hmac(key: ByteArray, data: ByteArray): ByteArray {
        val mac = Mac.getInstance(HMAC_ALGORITHM)
        mac.init(SecretKeySpec(key, HMAC_ALGORITHM))
        return mac.doFinal(data)
    }

    /**
     * Known-answer tests from upstream `wormhole/test/test_hkdf.py:19-32` (PASS).
     * All four KATs were independently recomputed at pinned SHA (C2 §5).
     *
     * skm = "secret" (ASCII), outlen 64, full 64-byte outputs:
     *   salt="" / info=""      ->
     *     2f34e5ff91ec85d53ca9b543683174d0cf550b60d5f52b24c97b386cfcf6cbbf
     *     9cfd42fd37e1e5a214d15f03058d7fee63dc28f564b7b9fe3da514f80daad4bf
     *   salt="" / info="context" ->
     *     c24c303a1adfb4c3e2b092e6254ed481c41d8955ba8ec3f6a1473493a60c957b
     *     31b723018ca75557214d3d5c61c0c7a5315b103b21ff00cb03ebe023dc347a47
     *   salt="salt" / info=""   ->
     *     f1156507c39b0e326159e778696253122de430899a8df2484040a85a5f95ceb1
     *     dfca555d4cc603bdf7153ed1560de8cbc3234b27a6d2be8e8ca202d90649679a
     *   salt="salt" / info="context" ->
     *     61a4f201a867bcc12381ddb180d27074408d03ee9d5750855e5a12d967fa060f
     *     10336ead9370927eaabb0d60b259346ee5f57eb7ceba8c72f1ed3f2932b1bf19
     *
     * The upstream test loops `outlen` 0..63 and asserts prefix equality,
     * which our truncation loop satisfies by construction.
     */
    internal val KAT_HKDF = listOf(
        Triple("", "", "2f34e5ff91ec85d53ca9b543683174d0cf550b60d5f52b24c97b386cfcf6cbbf" +
            "9cfd42fd37e1e5a214d15f03058d7fee63dc28f564b7b9fe3da514f80daad4bf"),
        Triple("", "context", "c24c303a1adfb4c3e2b092e6254ed481c41d8955ba8ec3f6a1473493a60c957b" +
            "31b723018ca75557214d3d5c61c0c7a5315b103b21ff00cb03ebe023dc347a47"),
        Triple("salt", "", "f1156507c39b0e326159e778696253122de430899a8df2484040a85a5f95ceb1" +
            "dfca555d4cc603bdf7153ed1560de8cbc3234b27a6d2be8e8ca202d90649679a"),
        Triple("salt", "context", "61a4f201a867bcc12381ddb180d27074408d03ee9d5750855e5a12d967fa060f" +
            "10336ead9370927eaabb0d60b259346ee5f57eb7ceba8c72f1ed3f2932b1bf19")
    )
}
