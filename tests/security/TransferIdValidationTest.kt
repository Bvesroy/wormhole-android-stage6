@file:Suppress("unused")

package tests.security

import io.wormhole.android.platform.permissions.SanitizerLimits
import io.wormhole.android.platform.permissions.validateTransferId
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

/**
 * Pure JVM tests for opaque transfer-id validation (ANDROID/CONTRACTS.md §2/§5).
 *
 * Imports the REAL I4 helper `validateTransferId`. Contract rule: an id is an opaque handle,
 * never a path or locator; it must be UUID-like, bounded, and free of whitespace/control chars.
 *
 * INTEGRATION SEAM: see [IntentSanitizerPolicyTest] header. No test execution is claimed.
 */
class TransferIdValidationTest {

    @Test
    @DisplayName("canonical UUID (8-4-4-4-12 hex) is accepted")
    fun canonicalUuidAccepted() {
        val id = "123e4567-e89b-12d3-a456-426614174000"
        assertTrue(validateTransferId(id))
        assertTrue(validateTransferId(id.uppercase()))
    }

    @Test
    @DisplayName("compact 32-hex id is accepted")
    fun compactHexAccepted() {
        assertTrue(validateTransferId("123e4567e89b12d3a456426614174000"))
    }

    @Test
    @DisplayName("empty, null and non-UUID strings are rejected")
    fun malformedIdsRejected() {
        val invalid = listOf(
            null,
            "",
            "not-a-uuid",
            "transfer-42",
            "123e4567-e89b-12d3-a456-42661417400",   // too short
            "123e4567-e89b-12d3-a456-4266141740000", // too long segment
            "zzzzzzzz-e89b-12d3-a456-426614174000",  // non-hex
        )
        invalid.forEach { assertFalse(validateTransferId(it), "must reject: $it") }
    }

    @Test
    @DisplayName("whitespace and control chars are rejected (no trimming into a valid-looking id)")
    fun whitespaceAndControlRejected() {
        val base = "123e4567-e89b-12d3-a456-426614174000"
        val hostile = listOf(
            " $base",
            "$base ",
            base.replace("-", " "),
            base + "\n",
            base + "\u0000",
            base.take(8) + "\t" + base.drop(8),
        )
        hostile.forEach { assertFalse(validateTransferId(it), "must reject: $it") }
    }

    @Test
    @DisplayName("over-long ids are rejected at MAX_TRANSFER_ID_LENGTH")
    fun overLongIdRejected() {
        val long = "a".repeat(SanitizerLimits.MAX_TRANSFER_ID_LENGTH + 1)
        assertFalse(validateTransferId(long))
        assertEquals(64, SanitizerLimits.MAX_TRANSFER_ID_LENGTH)
    }

    @Test
    @DisplayName("path-like and URI-like strings are never valid transfer ids")
    fun pathLikeIdsRejected() {
        val pathLike = listOf(
            "../../etc/passwd",
            "/data/data/com.wormhole.android/files/id",
            "content://authority/document/1",
            "file:///tmp/id",
            "C:\\secret\\id",
        )
        pathLike.forEach { assertFalse(validateTransferId(it), "must reject: $it") }
    }

    @Test
    @DisplayName("validation is total on hostile unicode and surrogate input")
    fun hostileUnicodeRejected() {
        val hostile = listOf("\u202E", "\uD800", "𝄞abc", "１２３４")
        hostile.forEach { assertFalse(validateTransferId(it), "must reject: $it") }
    }
}
