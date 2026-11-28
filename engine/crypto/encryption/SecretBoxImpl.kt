package wormhole.core.crypto.encryption

import org.bouncycastle.crypto.engines.XSalsa20Engine
import org.bouncycastle.crypto.macs.Poly1305
import org.bouncycastle.crypto.params.KeyParameter
import org.bouncycastle.crypto.params.ParametersWithIV
import wormhole.core.crypto.api.CryptoError
import wormhole.core.crypto.api.SecretBox
import java.security.MessageDigest
import java.security.SecureRandom

/**
 * Exact NaCl SecretBox (XSalsa20-Poly1305) for the frozen Stage 2 integration
 * contract (see `core/crypto/api/CryptoApi.kt` and
 * `notes2/team_g/G3_bouncycastle.md`).
 *
 * ## Primitive choice (verified, not guessed)
 *
 * Uses the **Bouncy Castle lightweight API**, NOT a JCA provider request:
 *   - `org.bouncycastle.crypto.engines.XSalsa20Engine`
 *   - `org.bouncycastle.crypto.macs.Poly1305` (raw-key constructor)
 *   - `org.bouncycastle.crypto.params.{KeyParameter,ParametersWithIV}`
 *
 * Class names and signatures were verified with `javap` against
 * `bcprov-jdk15on-1.67.jar` and `bcprov-jdk18on-1.81.jar`, and again against the
 * pinned **1.87** jar (`artifacts/toolchain/libs/bcprov-jdk18on-1.87.jar`,
 * SHA-256 `12d2d3dd82a9ec15e92ec7c7943ee64f6097c6dc12c07e984f1693b77565b9aa`).
 * **Pin 1.87, never 1.81/1.80**: G5 (`notes2/team_g/G5_dependency_security.md`)
 * records two CRITICAL CVEs in 1.81 (CVE-2025-14813, CVE-2026-8763) and zero
 * OSV advisories in 1.87. The lightweight classes used here are unchanged
 * across those versions, but the shipped pin must be 1.87. License:
 * "Bouncy Castle Licence" (MIT-style; see G5 §2).
 *
 * ## Algorithm (libsodium `crypto_secretbox_easy`)
 *
 * 1. `XSalsa20Engine.init(true, ParametersWithIV(KeyParameter(key), nonce))`
 *    performs HSalsa20(key, nonce[0..16]) -> 32-byte subkey internally and then
 *    runs Salsa20 with the 8-byte zero counter prefix and nonce[16..24] in the
 *    IV slots. BC therefore reproduces libsodium's exact byte layout for the
 *    full 24-byte nonce; no manual HSalsa20 is needed.
 * 2. The first 32 bytes of the XSalsa20 keystream are the one-time Poly1305
 *    key: bytes 0..15 = r (clamped by BC's Poly1305 masking to the same
 *    26-bit limbs libsodium uses), bytes 16..31 = s (the mask). We generate
 *    the keystream by XOR-ing 32 zero bytes on one engine instance.
 * 3. Ciphertext = plaintext XOR keystream (starting at keystream byte 32)
 *    **on that SAME engine instance**. libsodium encrypts into `block0+32`
 *    of the first 64-byte keystream block, so the message keystream continues
 *    where the poly key left off; it does NOT restart at counter 0. (G3's
 *    "fresh engine for the message" pseudo-code note is incorrect — it fails
 *    the A4 KAT; the same-engine construction here reproduces it byte-for-byte.)
 *    Poly1305 tag = MAC over the **ciphertext** (not plaintext), with the
 *    raw-key constructor (no block cipher / no Poly1305 IV).
 * 4. Wire layout: `nonce(24) || tag(16) || ciphertext(len)` — **TAG FIRST**.
 *    This is PyNaCl 1.6.2 / libsodium combined mode (see
 *    `artifacts/layout_arbitration.md` and G3). A4's "tag last" claim was
 *    rejected by direct experiment. Total overhead = 40 bytes.
 *
 * The task brief's literal wording "`nonce||ciphertext||tag`" is incorrect for
 * interop; the arbitrated, KAT-verified layout above is implemented instead.
 *
 * ## Known-answer tests (verbatim from `experiments/a4/vectors.txt` V1,
 * `upstream/magic-wormhole/test/test_keys.py:53-68`, cross-checked live with
 * PyNaCl 1.6.2 `crypto_secretbox` and with a BC prototype)
 *
 * ```
 * key   = ddc543ef8e4629a603d39dd0307a51bb1e7adb9cb259f6b085c91d0842a18679
 * nonce = 2d5e43eb465aa42e750f991e425bee485f06abad7e04af80
 * pt    = edc089a518219ec1cee184e89d2d37af
 * out   = 2d5e43eb465aa42e750f991e425bee485f06abad7e04af80   (nonce)
 *         fe318e39d0e4ce932d2b54b300c56d2c                   (tag)
 *         da55ee5f0488d63eb1d5f76f7919a49a                   (ciphertext)
 * ```
 * (56 bytes total = 24 + 16 + 16; the full hex is the KAT string in A4 V1.)
 *
 * ## Security properties
 *
 * - Stateless and thread-safe: every call creates fresh engine/MAC instances
 *   and touches only its own local arrays. No mutable shared state.
 * - Decrypt verifies the tag with `MessageDigest.isEqual` (constant-time)
 *   **before** computing or returning any plaintext, and rejects blobs shorter
 *   than `NONCE_SIZE + TAG_SIZE` (40 bytes).
 * - No secret material is logged or included in error messages; no exception
 *   causes are chained from BC.
 */
class SecretBoxImpl : SecretBox {

    private val secureRandom = SecureRandom()

    override fun encrypt(key: ByteArray, plaintext: ByteArray): ByteArray {
        requireKey(key)
        // Fresh CSPRNG nonce per message: upstream uses nacl.utils.random(24).
        val nonce = ByteArray(SecretBox.NONCE_SIZE)
        secureRandom.nextBytes(nonce)
        return encryptWithNonce(key, nonce, plaintext)
    }

    override fun encryptWithNonce(
        key: ByteArray,
        nonce: ByteArray,
        plaintext: ByteArray
    ): ByteArray {
        requireKey(key)
        if (nonce.size != SecretBox.NONCE_SIZE) {
            throw CryptoError.InvalidInput("nonce must be 24 bytes")
        }

        // One engine for the whole operation: the message keystream continues
        // at offset 32 of the same stream that supplied the poly key.
        val cipher = freshCipher(key, nonce)
        val polyKey = ByteArray(POLY_KEY_SIZE)
        cipher.processBytes(ZEROS, 0, POLY_KEY_SIZE, polyKey, 0)

        val ciphertext = ByteArray(plaintext.size)
        cipher.processBytes(plaintext, 0, plaintext.size, ciphertext, 0)

        val tag = computeTag(polyKey, ciphertext)
        polyKey.fill(0)

        // nonce || tag || ciphertext (PyNaCl / libsodium combined mode).
        val out = ByteArray(SecretBox.NONCE_SIZE + SecretBox.TAG_SIZE + ciphertext.size)
        System.arraycopy(nonce, 0, out, 0, SecretBox.NONCE_SIZE)
        System.arraycopy(tag, 0, out, SecretBox.NONCE_SIZE, SecretBox.TAG_SIZE)
        System.arraycopy(ciphertext, 0, out, SecretBox.NONCE_SIZE + SecretBox.TAG_SIZE, ciphertext.size)
        return out
    }

    override fun decrypt(key: ByteArray, boxed: ByteArray): ByteArray {
        requireKey(key)
        if (boxed.size < SecretBox.NONCE_SIZE + SecretBox.TAG_SIZE) {
            throw CryptoError.AuthenticationFailed("secretbox blob is truncated")
        }

        val nonce = boxed.copyOfRange(0, SecretBox.NONCE_SIZE)
        val suppliedTag = boxed.copyOfRange(
            SecretBox.NONCE_SIZE,
            SecretBox.NONCE_SIZE + SecretBox.TAG_SIZE
        )
        val ciphertext = boxed.copyOfRange(
            SecretBox.NONCE_SIZE + SecretBox.TAG_SIZE,
            boxed.size
        )

        // Same-engine keystream: poly key first, then message decryption at
        // offset 32 (see class docs).
        val cipher = freshCipher(key, nonce)
        val polyKey = ByteArray(POLY_KEY_SIZE)
        cipher.processBytes(ZEROS, 0, POLY_KEY_SIZE, polyKey, 0)
        val expectedTag = computeTag(polyKey, ciphertext)
        polyKey.fill(0)

        // Authenticate BEFORE decrypting or exposing any plaintext.
        if (!MessageDigest.isEqual(expectedTag, suppliedTag)) {
            throw CryptoError.AuthenticationFailed("poly1305 tag mismatch")
        }

        val plaintext = ByteArray(ciphertext.size)
        cipher.processBytes(ciphertext, 0, ciphertext.size, plaintext, 0)
        return plaintext
    }

    private fun computeTag(polyKey: ByteArray, ciphertext: ByteArray): ByteArray {
        val mac = Poly1305()
        mac.init(KeyParameter(polyKey)) // raw one-time key; no block cipher, no IV
        mac.update(ciphertext, 0, ciphertext.size)
        val tag = ByteArray(SecretBox.TAG_SIZE)
        mac.doFinal(tag, 0)
        return tag
    }

    private fun freshCipher(key: ByteArray, nonce: ByteArray): XSalsa20Engine =
        XSalsa20Engine().apply {
            init(true, ParametersWithIV(KeyParameter(key), nonce))
        }

    private fun requireKey(key: ByteArray) {
        if (key.size != SecretBox.KEY_SIZE) {
            throw CryptoError.InvalidInput("key must be 32 bytes")
        }
    }

    private companion object {
        const val POLY_KEY_SIZE = 32
        val ZEROS = ByteArray(POLY_KEY_SIZE)
    }
}
