package tests.notifications

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** JVM tests for the action allowlist and transfer-id validation (CONTRACTS §5). */
class NotificationActionValidationTest {

    private val validId = "550e8400-e29b-41d4-a716-446655440000"

    @Test
    fun `allowlist contains exactly the four contract actions`() {
        assertEquals(
            setOf("ACCEPT", "REJECT", "CANCEL", "OPEN"),
            NotificationActionValidation.ALLOWED_ACTIONS,
        )
    }

    @Test
    fun `each contract action is accepted`() {
        NotificationActionValidation.ALLOWED_ACTIONS.forEach { action ->
            assertTrue(NotificationActionValidation.isAllowedAction(action))
        }
    }

    @Test
    fun `unknown action is rejected`() {
        assertFalse(NotificationActionValidation.isAllowedAction("DELETE"))
        assertFalse(NotificationActionValidation.isAllowedAction("FORWARD"))
    }

    @Test
    fun `null and blank actions are rejected`() {
        assertFalse(NotificationActionValidation.isAllowedAction(null))
        assertFalse(NotificationActionValidation.isAllowedAction(""))
        assertFalse(NotificationActionValidation.isAllowedAction("   "))
    }

    @Test
    fun `action matching is case sensitive`() {
        assertFalse(NotificationActionValidation.isAllowedAction("accept"))
        assertFalse(NotificationActionValidation.isAllowedAction("Cancel"))
    }

    @Test
    fun `valid uuid transfer id is accepted`() {
        assertTrue(NotificationActionValidation.isValidTransferId(validId))
        assertTrue(NotificationActionValidation.isValidTransferId(validId.uppercase()))
    }

    @Test
    fun `blank null and oversized ids are rejected`() {
        assertFalse(NotificationActionValidation.isValidTransferId(null))
        assertFalse(NotificationActionValidation.isValidTransferId(""))
        assertFalse(NotificationActionValidation.isValidTransferId("   "))
        assertFalse(NotificationActionValidation.isValidTransferId(validId + "aaaaaaaaaaaaaaaa"))
    }

    @Test
    fun `path-like and uri-like ids are rejected before any coordinator call`() {
        assertFalse(NotificationActionValidation.isValidTransferId("/etc/passwd"))
        assertFalse(NotificationActionValidation.isValidTransferId("content://media/3"))
        assertFalse(NotificationActionValidation.isValidTransferId("../../secrets"))
        assertNull(NotificationActionValidation.coordinatorCall("CANCEL", "/etc/passwd"))
    }

    @Test
    fun `malformed uuid shapes are rejected`() {
        assertFalse(NotificationActionValidation.isValidTransferId("not-a-uuid"))
        assertFalse(NotificationActionValidation.isValidTransferId("550e8400e29b41d4a716446655440000"))
    }

    @Test
    fun `allowed actions map to the correct coordinator call`() {
        assertEquals(
            NotificationActionValidation.CoordinatorCall.ACCEPT_INCOMING,
            NotificationActionValidation.coordinatorCall("ACCEPT", validId),
        )
        assertEquals(
            NotificationActionValidation.CoordinatorCall.REJECT_INCOMING,
            NotificationActionValidation.coordinatorCall("REJECT", validId),
        )
        assertEquals(
            NotificationActionValidation.CoordinatorCall.CANCEL,
            NotificationActionValidation.coordinatorCall("CANCEL", validId),
        )
        assertEquals(
            NotificationActionValidation.CoordinatorCall.OPEN_COMPLETED,
            NotificationActionValidation.coordinatorCall("OPEN", validId),
        )
    }

    @Test
    fun `invalid inputs produce no coordinator call`() {
        assertNull(NotificationActionValidation.coordinatorCall("DELETE", validId))
        assertNull(NotificationActionValidation.coordinatorCall("ACCEPT", null))
        assertNull(NotificationActionValidation.coordinatorCall(null, validId))
    }
}
