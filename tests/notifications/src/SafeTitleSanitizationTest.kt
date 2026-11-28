package tests.notifications

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** JVM tests for the no-secret / safe-title boundary (CONTRACTS.md §5 line 85). */
class SafeTitleSanitizationTest {

    @Test
    fun `control characters are removed not echoed`() {
        val result = SafeTitle.sanitizeTitle("Hello\nWorld\r\t\u0000End")
        assertEquals("Hello World   End", result)
        assertFalse(result.any { it.code in 0x00..0x1F || it.code in 0x7F..0x9F })
    }

    @Test
    fun `DEL and C1 controls are removed`() {
        val result = SafeTitle.sanitizeTitle("A\u007FB\u0085C\u009FD")
        assertFalse(result.any { it.code in 0x7F..0x9F })
    }

    @Test
    fun `title is bounded to 120 characters`() {
        val result = SafeTitle.sanitizeTitle("x".repeat(500))
        assertEquals(SafeTitle.MAX_TITLE_LENGTH, result.length)
    }

    @Test
    fun `body is bounded to 200 characters`() {
        val result = SafeTitle.sanitizeBody("y".repeat(1000))
        assertEquals(SafeTitle.MAX_BODY_LENGTH, result.length)
    }

    @Test
    fun `blank title falls back to generic label`() {
        assertEquals(SafeTitle.FALLBACK, SafeTitle.sanitizeTitle("   \n\r  "))
    }

    @Test
    fun `unix absolute path is rejected to fallback`() {
        assertEquals(SafeTitle.FALLBACK, SafeTitle.sanitizeTitle("/home/alice/secret.txt"))
    }

    @Test
    fun `windows drive path is rejected to fallback`() {
        assertEquals(SafeTitle.FALLBACK, SafeTitle.sanitizeTitle("C:\\Users\\al\\private.docx"))
    }

    @Test
    fun `content and file uris are rejected to fallback`() {
        assertEquals(SafeTitle.FALLBACK, SafeTitle.sanitizeTitle("content://com.android.providers/media/3"))
        assertEquals(SafeTitle.FALLBACK, SafeTitle.sanitizeTitle("file:///sdcard/key.bin"))
    }

    @Test
    fun `key value secret patterns are rejected to fallback`() {
        assertEquals(SafeTitle.FALLBACK, SafeTitle.sanitizeTitle("password=hunter2"))
        assertEquals(SafeTitle.FALLBACK, SafeTitle.sanitizeTitle("token: abc123"))
        assertEquals(SafeTitle.FALLBACK, SafeTitle.sanitizeTitle("api_key=abcd"))
    }

    @Test
    fun `long hex and base64 tokens are rejected to fallback`() {
        assertEquals(SafeTitle.FALLBACK, SafeTitle.sanitizeTitle("deadbeefdeadbeefdeadbeef"))
        assertEquals(SafeTitle.FALLBACK, SafeTitle.sanitizeTitle("QUJDREVGR0hJSktMTU5PUFFSU1RVVldYWVo"))
    }

    @Test
    fun `uuid like token is rejected to fallback`() {
        assertEquals(
            SafeTitle.FALLBACK,
            SafeTitle.sanitizeTitle("550e8400-e29b-41d4-a716-446655440000"),
        )
    }

    @Test
    fun `ordinary safe display name is preserved`() {
        val safe = "Vacation photos.zip"
        assertEquals(safe, SafeTitle.sanitizeTitle(safe))
        assertTrue(SafeTitle.sanitizeTitle(safe).isNotBlank())
    }

    @Test
    fun `sanitize helper reports path and secret tokens`() {
        assertTrue(SafeTitle.looksLikePathOrSecret(SafeTitle.stripControlChars("~/notes")))
        assertTrue(SafeTitle.looksLikePathOrSecret("secret=abc"))
        assertFalse(SafeTitle.looksLikePathOrSecret("Meeting notes"))
    }
}
