package wormhole.core.transfer.integrity

import wormhole.core.transfer.api.TransferError
import java.security.MessageDigest

/**
 * Incremental SHA-256 accumulator. The digest is useful for detecting local
 * write corruption and for comparison with a trusted expected hash supplied
 * out-of-band. It is NOT end-to-end integrity unless such a trusted value
 * exists; protocol integrity comes from transit record auth tags and the
 * original final hash ACK (verified in the streaming/protocol layer).
 */
class IntegrityVerifier(private val expectedSize: Long) {
    private val digest = MessageDigest.getInstance("SHA-256")
    private var count = 0L

    fun update(bytes: ByteArray, offset: Int = 0, length: Int = bytes.size - offset) {
        require(length >= 0 && offset >= 0 && offset + length <= bytes.size) { "invalid update range" }
        digest.update(bytes, offset, length)
        count += length
    }

    /** Verify byte count matches the offered size. */
    fun verifyLength(): Long {
        if (count != expectedSize) throw TransferError.TruncatedTransfer(expectedSize, count)
        return count
    }

    /**
     * Compare with a trusted expected digest. Passing null returns the local
     * digest without claiming end-to-end verification.
     */
    fun verifyHash(trustedHex: String?): String {
        val actual = digest.digest().joinToString("") { "%02x".format(it) }
        if (trustedHex != null && !trustedHex.equals(actual, ignoreCase = true)) {
            throw TransferError.VerificationFailed("sha256 mismatch")
        }
        return actual
    }

    /** Number of bytes fed so far. */
    fun verifiedBytes(): Long = count

    fun reset() {
        digest.reset()
        count = 0L
    }
}
