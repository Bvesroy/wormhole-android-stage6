package tests.notifications

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * No-secret assertion over representative notification payloads.
 *
 * The payloads below mirror the frozen TransferProgress / IncomingOffer shapes from
 * core/api/ContractModels.kt lines 79-116, but are declared locally so these JVM
 * tests stay self-contained until Team D lands platform/notifications/**.
 */
class NoSecretPayloadTest {

    data class SamplePayload(
        val transferId: String,
        val displayName: String,
        val detail: String?,
        val destinationLabel: String?,
        val verification: String?,
        val senderLabel: String?,
        val summary: String,
    )

    /** Markers that must never survive into notification text or extras. */
    private val secretMarkers = listOf(
        "/home/", "/Users/", "C:\\", "content://", "file://",
        "password=", "token:", "secret=", "api_key=",
        "550e8400-e29b-41d4-a716-446655440000", // used here as a stand-in secret token
        "deadbeefdeadbeefdeadbeef",
    )

    private fun providedTexts(p: SamplePayload): List<String> = listOfNotNull(
        p.displayName, p.detail, p.destinationLabel, p.verification, p.senderLabel, p.summary,
    )

    /** Mirrors the sanitizer the notification builder must apply to every text field. */
    private fun sanitizedPayload(p: SamplePayload): List<String> = providedTexts(p).map {
        SafeTitle.sanitizeBody(it)
    }

    private fun sampleSafe() = SamplePayload(
        transferId = "550e8400-e29b-41d4-a716-446655440000", // opaque id, allowed as id extra
        displayName = "Vacation photos.zip",
        detail = "Waiting for peer",
        destinationLabel = "Downloads",
        verification = "verified",
        senderLabel = "Alice",
        summary = "Incoming transfer offer",
    )

    @Test
    fun `safe sample passes no secret assertion`() {
        val texts = sanitizedPayload(sampleSafe())
        assertTrue(texts.isNotEmpty())
        texts.forEach { text ->
            assertTrue(text.isNotBlank())
            assertFalse(text.any { it.code in 0x00..0x1F || it.code in 0x7F..0x9F })
        }
    }

    @Test
    fun `path in display name never reaches notification text`() {
        val payload = sampleSafe().copy(displayName = "/Users/alice/Private/key.pem")
        val texts = sanitizedPayload(payload)
        assertFalse(texts.any { it.contains("/Users/") })
        assertTrue(texts.contains(SafeTitle.FALLBACK))
    }

    @Test
    fun `secret bearing detail is redacted to fallback`() {
        val payload = sampleSafe().copy(detail = "token: abc123def456ghi789jkl012")
        val texts = sanitizedPayload(payload)
        assertFalse(texts.any { it.contains("token:") })
        assertTrue(texts.contains(SafeTitle.FALLBACK))
    }

    @Test
    fun `uri in destination label never reaches notification text`() {
        val payload = sampleSafe().copy(destinationLabel = "content://com.android.providers/media/3")
        val texts = sanitizedPayload(payload)
        assertFalse(texts.any { it.startsWith("content://") })
        assertTrue(texts.contains(SafeTitle.FALLBACK))
    }

    @Test
    fun `sender label with control characters is normalized`() {
        val payload = sampleSafe().copy(senderLabel = "Alice\n\u0000Bob")
        val normalized = SafeTitle.sanitizeBody(payload.senderLabel!!)
        assertFalse(normalized.any { it.code in 0x00..0x1F || it.code in 0x7F..0x9F })
    }

    @Test
    fun `no secret marker appears in any sanitized field of hostile payload`() {
        val hostile = SamplePayload(
            transferId = "not-a-uuid",
            displayName = "C:\\Users\\al\\secret.txt",
            detail = "password=hunter2",
            destinationLabel = "file:///sdcard/key.bin",
            verification = "code=123456",
            senderLabel = "deadbeefdeadbeefdeadbeef",
            summary = "/home/alice/notes\nsecret=abc",
        )
        val texts = sanitizedPayload(hostile)
        texts.forEach { text ->
            secretMarkers.forEach { marker ->
                assertFalse("leaked marker '$marker'", text.contains(marker, ignoreCase = true))
            }
        }
    }

    @Test
    fun `transfer id used as an extra is validated independently of text fields`() {
        val safe = sampleSafe()
        assertTrue(NotificationActionValidation.isValidTransferId(safe.transferId))
        assertFalse(NotificationActionValidation.isValidTransferId("not-a-uuid"))
        // The id extra is opaque; it is never rendered as notification text.
        assertEquals("Vacation photos.zip", SafeTitle.sanitizeTitle(safe.displayName))
    }

    @Test
    fun `all sanitized fields respect length bounds`() {
        val payload = sampleSafe().copy(
            displayName = "z".repeat(1_000),
            summary = "q".repeat(1_000),
        )
        sanitizedPayload(payload).forEach { text ->
            assertTrue(text.length <= SafeTitle.MAX_BODY_LENGTH)
        }
    }
}
