@file:Suppress("unused")

package tests.security

import io.wormhole.android.platform.permissions.SanitizerLimits
import io.wormhole.android.platform.permissions.SECRET_KEY_DENYLIST
import io.wormhole.android.platform.permissions.isSecretLikeKey
import io.wormhole.android.platform.permissions.sanitizeIntentExtras
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

/**
 * Pure JVM tests for secret-key dropping from untrusted intent extras (CONTRACTS §5/§6/§9).
 *
 * Imports the REAL I4 helpers from `platform/permissions/IntentSanitizer.kt`. The contract is
 * that secret-like keys are dropped before values reach app logic or logs; nothing rejected is
 * echoed into diagnostics. No Android Intent, no device.
 *
 * INTEGRATION SEAM: see [IntentSanitizerPolicyTest] header. No test execution is claimed.
 */
class SecretExtraFilteringTest {

    @Test
    @DisplayName("secret-like extra keys are dropped from the sanitized map")
    fun secretKeysDropped() {
        val extras = linkedMapOf<String, Any?>(
            "filename" to "report.pdf",
            "api_secret" to "s3cr3t-value",
            "sessionKey" to "abc123",
            "token" to "bearer-xyz",
            "password" to "hunter2",
            "code" to "123456",
            "account_key" to "pk_live_x",
        )
        val result = sanitizeIntentExtras(extras)
        assertEquals(setOf("filename"), result.keys)
        assertEquals("report.pdf", result["filename"])
    }

    @Test
    @DisplayName("denylist fragments are matched case-insensitively")
    fun denylistCaseInsensitive() {
        val variants = listOf("SECRET", "Secret", "ToKeN", "PASSWORD", "sessionKEY", "API_CODE")
        variants.forEach { key ->
            assertTrue(isSecretLikeKey(key), "must be secret-like: $key")
            assertFalse(sanitizeIntentExtras(mapOf(key to "value")).containsKey(key))
        }
    }

    @Test
    @DisplayName("isSecretLikeKey agrees with the denylist for every fragment")
    fun denylistAgreement() {
        SECRET_KEY_DENYLIST.forEach { fragment ->
            assertTrue(isSecretLikeKey(fragment), "fragment=$fragment")
            assertTrue(isSecretLikeKey("prefix_${fragment}_suffix"))
        }
        assertEquals(
            setOf("secret", "key", "token", "password", "code", "sessionkey"),
            SECRET_KEY_DENYLIST,
        )
    }

    @Test
    @DisplayName("ordinary extra keys and their values are preserved verbatim")
    fun ordinaryExtrasPreserved() {
        val extras = mapOf<String, Any?>(
            "action" to "accept",
            "uri" to "content://authority/document/1",
            "count" to 3,
            "enabled" to true,
        )
        assertEquals(extras, sanitizeIntentExtras(extras))
    }

    @Test
    @DisplayName("null, blank, over-long keys and null values are dropped")
    fun malformedKeysAndNullValuesDropped() {
        val extras = linkedMapOf<String, Any?>(
            "" to "empty",
            "   " to "blank",
            "a".repeat(SanitizerLimits.MAX_KEY_LENGTH + 1) to "toolong",
            "valid" to null,
            "kept" to "value",
        )
        val result = sanitizeIntentExtras(extras)
        assertEquals(mapOf("kept" to "value"), result)
    }

    @Test
    @DisplayName("sanitize is total on null/empty input and never mutates the input map")
    fun totalAndNonMutating() {
        assertTrue(sanitizeIntentExtras(null).isEmpty())
        assertTrue(sanitizeIntentExtras(emptyMap()).isEmpty())
        val original = linkedMapOf<String, Any?>("token" to "x", "ok" to "y")
        val snapshot = original.toMap()
        val result = sanitizeIntentExtras(original)
        assertEquals(snapshot, original, "input map must be unchanged")
        assertEquals(mapOf("ok" to "y"), result)
    }

    @Test
    @DisplayName("isSecretLikeKey is total: null and empty keys are not secret-like")
    fun isSecretLikeKeyTotal() {
        assertFalse(isSecretLikeKey(null))
        assertFalse(isSecretLikeKey(""))
        assertFalse(isSecretLikeKey("filename"))
    }

    @Test
    @DisplayName("sanitized result contains no secret-like key and no rejected value")
    fun resultIsSecretFree() {
        val extras = mapOf(
            "auth_token" to "supersecretvalue",
            "filename" to "report.pdf",
            "private_key" to "pemdata",
        )
        val result = sanitizeIntentExtras(extras)
        result.keys.forEach { assertFalse(isSecretLikeKey(it)) }
        assertFalse(result.values.any { it == "supersecretvalue" || it == "pemdata" })
    }
}
