@file:Suppress("unused")

package tests.security

import io.wormhole.android.platform.permissions.SanitizerLimits
import io.wormhole.android.platform.permissions.isAllowedUriScheme
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

/**
 * Pure JVM tests for the URI scheme allowlist (ANDROID/CONTRACTS.md §4/§6).
 *
 * Imports the REAL I4 helper `isAllowedUriScheme` from
 * `platform/permissions/IntentSanitizer.kt`. No Android imports, no device, no path inspection by
 * the test: the allowlist contract is that ONLY `content://` with a non-empty authority is an
 * acceptable opaque handle from external input.
 *
 * INTEGRATION SEAM: see [IntentSanitizerPolicyTest] header (source-set wiring + JUnit 5 engine).
 * No test execution is claimed here.
 */
class UriSchemePolicyTest {

    @Test
    @DisplayName("well-formed content:// document and tree URIs are accepted")
    fun contentUrisAccepted() {
        val valid = listOf(
            "content://com.android.providers.downloads.documents/document/42",
            "content://com.example.provider/tree/root/document/msf:1",
            "content://authority/document/1",
        )
        valid.forEach { assertTrue(isAllowedUriScheme(it), "must accept: $it") }
    }

    @Test
    @DisplayName("scheme comparison is case-insensitive per I4 implementation")
    fun schemeCaseInsensitive() {
        assertTrue(isAllowedUriScheme("CONTENT://authority/document/1"))
        assertTrue(isAllowedUriScheme("Content://authority/document/1"))
    }

    @Test
    @DisplayName("file:// and bare filesystem paths are rejected")
    fun filePathsRejected() {
        val rejected = listOf(
            "file:///sdcard/photo.jpg",
            "file:/tmp/x",
            "/storage/emulated/0/Download/invoice.pdf",
            "C:\\secret\\key.txt",
            "relative/path/file.txt",
        )
        rejected.forEach { assertFalse(isAllowedUriScheme(it), "must reject: $it") }
    }

    @Test
    @DisplayName("every non-content URI scheme is rejected")
    fun nonContentSchemesRejected() {
        val rejected = listOf(
            "http://example.com/file",
            "https://example.com/file",
            "ftp://host/file",
            "android.resource://com.app/raw/secret",
            "market://details?id=com.example",
        )
        rejected.forEach { assertFalse(isAllowedUriScheme(it), "must reject: $it") }
    }

    @Test
    @DisplayName("empty, null, and malformed content URIs are rejected")
    fun emptyAndMalformedRejected() {
        assertFalse(isAllowedUriScheme(null))
        assertFalse(isAllowedUriScheme(""))
        assertFalse(isAllowedUriScheme("content://"))
        assertFalse(isAllowedUriScheme("content:///document/1"))
        assertFalse(isAllowedUriScheme("content"))
        assertFalse(isAllowedUriScheme("content:/authority"))
    }

    @Test
    @DisplayName("the allowlist constant is exactly 'content' — no other scheme is admitted")
    fun allowlistIsSingleScheme() {
        assertTrue(SanitizerLimits.ALLOWED_URI_SCHEME == "content")
        assertFalse(isAllowedUriScheme("file://authority/x"))
        assertFalse(isAllowedUriScheme("android.resource://authority/x"))
    }

    @Test
    @DisplayName("traversal-bearing content URIs still pass the scheme gate (scheme != path validation)")
    fun schemeGateIsSchemeOnly() {
        // The scheme gate is deliberately dumb about paths: rejectTraversal / the SAF adapter own
        // path safety. This test pins that separation of responsibilities, not a security bypass.
        assertTrue(isAllowedUriScheme("content://authority/document/../secret"))
    }
}
