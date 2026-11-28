package wormhole.core.crypto.transit

import wormhole.core.crypto.api.CryptoError
import wormhole.core.crypto.api.Direction
import wormhole.core.crypto.api.KeyDeriver
import wormhole.core.crypto.api.SecretBox
import wormhole.core.crypto.api.SessionKey
import wormhole.core.crypto.api.TransitCrypto

/**
 * Pure-Kotlin implementation of transit record cryptography (Stage 2, Wormhole Beta).
 *
 * Scope: CRYPTOGRAPHY ONLY. No sockets, no TCP stream buffering, no handshake
 * state. The transport layer feeds complete framed records and is responsible
 * for dropping the connection whenever a method here throws.
 *
 * ## Wire format (normative: pinned implementation, not the defective spec prose)
 *   record := length(4 bytes ASCII-hex, big-endian) || SecretBox blob
 *   length  = lowercase ASCII-hex of the *encrypted blob* length (8 chars);
 *             a 6-byte plaintext -> 24+6+16=46 -> bytes "0000002e"
 *   blob    = nonce(24 bytes) || tag(16 bytes) || ciphertext
 *             (tag-first, arbitrated PyNaCl/libsodium layout, see
 *             `artifacts/layout_arbitration.md`; this class stays layout-agnostic
 *             by delegating all blob construction/verification to SecretBox)
 *
 * ## Nonces (ESC-01, implementation normative)
 *   Sender:  nonce = 48 lowercase ASCII-hex chars of the counter, decoded to
 *            24 bytes; counter is BIG-ENDIAN (lives in the FINAL byte). First
 *            record n=0 is all-zero. The spec's little-endian prose diverges
 *            at record 1; pinned `f"{n:048x}"` is authoritative.
 *   Receiver: parses the blob's first 24 bytes as a big-endian integer and
 *            requires EXACT equality with the expected receive counter. Replay
 *            (lower) and skip (higher) both fail as protocol violations.
 *
 * ## Direction keys
 *   Upstream `_sender_record_key()` / `_receiver_record_key()` (transit.py:722-746)
 *   are role-relative: a sender encrypts with `transit_record_sender_key` and
 *   decrypts with `transit_record_receiver_key`; a receiver inverts both. Here
 *   that is expressed via `KeyDeriver.transitRecordKey(transitKey, direction)`:
 *     sender's SEND key = peer's RECEIVE key, and vice versa.
 *
 * ## Thread-safety
 *   Both counters are guarded by `@Synchronized` instance methods, so one send
 *   path and one receive path may call this instance concurrently. Each instance
 *   belongs to ONE connection/negotiation: [reset] resets both counters to zero.
 *   The `SecretBox` companion is treated as stateless (key passed per call).
 *
 * ## Secrets
 *   Keys, nonce bytes, and plaintext never appear in error messages, logs, or
 *   `toString()`. Errors name only the failing check.
 *
 * ## Companion interface assumptions
 *   `KeyDeriver.transitRecordKey(SessionKey, Direction)` is assumed to be upstream
 *   HKDF-SHA256 (`salt=None`, info = `transit_record_{sender,receiver}_key`).
 *   `SecretBox.encryptWithNonce` returns `nonce||tag||ct` (tag-first per
 *   `artifacts/layout_arbitration.md`) and `decrypt` verifies the tag before
 *   returning plaintext, throwing `CryptoError.AuthenticationFailed` on corruption.
 *
 * @param transitKey 32-byte key already derived by the application via
 *                   `KeyDeriver.transitKey` (BUG339 appid+"/transit-key")
 * @param isSender   true for transit sender, false for receiver
 */
class TransitCryptoImpl(
    private val keyDeriver: KeyDeriver,
    private val box: SecretBox,
    transitKey: SessionKey,
    private val isSender: Boolean,
) : TransitCrypto {

    companion object {
        /** 48 lowercase hex chars for a 24-byte big-endian counter. */
        private const val NONCE_HEX_CHARS = SecretBox.NONCE_SIZE * 2
        /** 4 raw bytes encoding an 8-char big-endian ASCII-hex length. */
        private const val LENGTH_BYTES = 4
        /** 8 lowercase hex chars for a 4-byte big-endian length. */
        private const val LENGTH_HEX_CHARS = LENGTH_BYTES * 2
        /** SecretBox overhead inside the blob: nonce + MAC. */
        private const val BOX_OVERHEAD = SecretBox.NONCE_SIZE + SecretBox.TAG_SIZE
        /** Upstream bound: `len(plaintext) < 2**32`, minus SecretBox overhead. */
        private const val MAX_PLAINTEXT_SIZE = Int.MAX_VALUE - BOX_OVERHEAD
        /** Returned by nonceToLong when the nonce exceeds non-negative Long range. */
        private const val NONCE_NOT_SMALL = -1L

        private val HEX = "0123456789abcdef".toCharArray()
    }

    /** Key this side uses to encrypt outbound records. */
    private val outboundKey: ByteArray =
        keyDeriver.transitRecordKey(transitKey, if (isSender) Direction.SEND else Direction.RECEIVE)

    /** Key this side uses to decrypt inbound records (the peer's outbound key). */
    private val inboundKey: ByteArray =
        keyDeriver.transitRecordKey(transitKey, if (isSender) Direction.RECEIVE else Direction.SEND)

    private var sendNonce: Long = 0L
    private var nextReceiveNonce: Long = 0L

    init {
        // Fail closed against a malformed companion KeyDeriver; no secrets in messages.
        require(outboundKey.size == SecretBox.KEY_SIZE) {
            "transit outbound record key must be ${SecretBox.KEY_SIZE} bytes"
        }
        require(inboundKey.size == SecretBox.KEY_SIZE) {
            "transit inbound record key must be ${SecretBox.KEY_SIZE} bytes"
        }
    }

    /**
     * Defensive copy of this side's key for the requested logical direction.
     * `Direction.SEND` returns the key used to encrypt; `RECEIVE` the key used
     * to decrypt. The role inversion is already applied at construction.
     */
    override fun recordKey(direction: Direction): ByteArray =
        (if (direction == Direction.SEND) outboundKey else inboundKey).copyOf()

    /**
     * Encrypt a plaintext record, frame it with the ASCII-hex length prefix,
     * and advance the send counter only on success.
     */
    @Synchronized
    override fun encryptRecord(plaintext: ByteArray): ByteArray {
        if (plaintext.size > MAX_PLAINTEXT_SIZE) {
            throw CryptoError.InvalidInput("record too large")
        }
        // Longs cover 2**63 records; refuse to wrap rather than reuse a nonce.
        val counter = sendNonce
        if (counter < 0L) throw CryptoError.InvalidInput("send nonce exhausted")

        val nonce = hexToBytes(nonceHex(counter))
        val blob = try {
            box.encryptWithNonce(outboundKey, nonce, plaintext)
        } catch (e: CryptoError) {
            // Do not consume a nonce on failure; error string carries no secrets.
            throw e
        }
        if (blob.size < BOX_OVERHEAD) {
            throw CryptoError.Internal("short SecretBox output")
        }
        val length = hexToBytes(lengthHex(blob.size))
        sendNonce = counter + 1L

        val framed = ByteArray(length.size + blob.size)
        System.arraycopy(length, 0, framed, 0, length.size)
        System.arraycopy(blob, 0, framed, length.size, blob.size)
        return framed
    }

    /**
     * Parse and decrypt exactly one complete framed record.
     *
     * Validation order: prefix length -> prefix chars -> exact frame size ->
     * blob minimum size -> nonce equality -> authenticated decrypt. The receive
     * counter advances only after a successful MAC check. On any failure the
     * caller MUST drop the connection.
     */
    @Synchronized
    override fun decryptRecord(framed: ByteArray): ByteArray {
        if (framed.size < LENGTH_BYTES) {
            throw CryptoError.ProtocolViolation("truncated record length prefix")
        }
        // Upstream writes unhexlify(f"{len:08x}") = 4 raw bytes; the receiver
        // reads int(hexlify(buf[:4]), 16). Any 4 bytes form a valid hex string.
        val prefix = bytesToHex(framed.copyOfRange(0, LENGTH_BYTES))
        val blobLength = prefix.toLongOrNull(16)
            ?: throw CryptoError.ProtocolViolation("invalid record length prefix")
        if (blobLength < BOX_OVERHEAD.toLong()) {
            throw CryptoError.ProtocolViolation("record shorter than SecretBox overhead")
        }
        if (blobLength > Int.MAX_VALUE.toLong() ||
            LENGTH_BYTES.toLong() + blobLength != framed.size.toLong()
        ) {
            throw CryptoError.ProtocolViolation("record length does not match frame")
        }

        val blob = framed.copyOfRange(LENGTH_BYTES, framed.size)
        val received = nonceToLong(blob.copyOfRange(0, SecretBox.NONCE_SIZE))
        if (received != nextReceiveNonce) {
            throw CryptoError.ProtocolViolation("bad nonce")
        }

        val record = try {
            box.decrypt(inboundKey, blob)
        } catch (e: CryptoError.AuthenticationFailed) {
            throw e
        } catch (e: CryptoError) {
            throw CryptoError.AuthenticationFailed("record")
        }
        nextReceiveNonce = received + 1L
        return record
    }

    /** Expected sequence number of the next inbound record. */
    @Synchronized
    override fun expectedReceiveNonce(): Long = nextReceiveNonce

    /** Reset both counters for a fresh connection with the same bound keys. */
    @Synchronized
    override fun reset() {
        sendNonce = 0L
        nextReceiveNonce = 0L
    }

    // -- pure helpers -------------------------------------------------------

    /** `f"{n:048x}"` equivalent: 48 lowercase hex chars, big-endian. */
    private fun nonceHex(n: Long): String = fixedWidthHex(n, NONCE_HEX_CHARS)

    /** `f"{len:08x}"` equivalent: 8 lowercase hex chars, big-endian. */
    private fun lengthHex(len: Int): String = fixedWidthHex(len.toLong(), LENGTH_HEX_CHARS)

    private fun fixedWidthHex(value: Long, width: Int): String {
        val chars = CharArray(width)
        var v = value
        for (i in width - 1 downTo 0) {
            chars[i] = HEX[(v and 0xFL).toInt()]
            v = v ushr 4
        }
        return String(chars)
    }

    private fun bytesToHex(bytes: ByteArray): String {
        val chars = CharArray(bytes.size * 2)
        var i = 0
        while (i < bytes.size) {
            val v = bytes[i].toInt() and 0xFF
            chars[i * 2] = HEX[v ushr 4]
            chars[i * 2 + 1] = HEX[v and 0x0F]
            i++
        }
        return String(chars)
    }

    private fun hexToBytes(hex: String): ByteArray {
        val out = ByteArray(hex.length / 2)
        var i = 0
        while (i < out.size) {
            val hi = Character.digit(hex[i * 2], 16)
            val lo = Character.digit(hex[i * 2 + 1], 16)
            if (hi < 0 || lo < 0) throw CryptoError.Internal("hex encoding")
            out[i] = ((hi shl 4) or lo).toByte()
            i++
        }
        return out
    }

    /** Parse a 24-byte nonce as a big-endian unsigned integer (Long range). */
    private fun nonceToLong(nonce: ByteArray): Long {
        var result = 0L
        for (byte in nonce) {
            if (result > (Long.MAX_VALUE ushr 8)) return NONCE_NOT_SMALL
            result = (result shl 8) or (byte.toInt() and 0xFF).toLong()
        }
        return result
    }

}
