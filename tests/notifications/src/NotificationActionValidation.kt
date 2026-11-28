package tests.notifications

/**
 * Pure, JVM-only reference implementation of the notification action boundary in
 * ANDROID/CONTRACTS.md §5 lines 85-86: allowlisted actions only, validated extras,
 * opaque transfer ids. No Android imports; no runtime claim.
 *
 * When platform/notifications/NotificationActions.kt lands (Team D, declared seam in
 * ANDROID/NOTIFICATION_ARCHITECTURE.md §6), replace this reference with an import of
 * the production class without changing the test cases.
 */
object NotificationActionValidation {
    /** The complete action allowlist (CONTRACTS.md §5 line 87). */
    val ALLOWED_ACTIONS: Set<String> = setOf("ACCEPT", "REJECT", "CANCEL", "OPEN")

    /** Opaque id shape produced by TransferCoordinatorImpl (UUID string, line 234). */
    private val TRANSFER_ID = Regex(
        """^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$""",
    )

    fun isAllowedAction(action: String?): Boolean = action in ALLOWED_ACTIONS

    fun isValidTransferId(id: String?): Boolean =
        id != null && id.length <= 64 && TRANSFER_ID.matches(id)

    /** Coordinator call implied by an allowed action, or null when invalid. */
    fun coordinatorCall(action: String?, transferId: String?): CoordinatorCall? {
        if (!isAllowedAction(action) || !isValidTransferId(transferId)) return null
        return when (action) {
            "ACCEPT" -> CoordinatorCall.ACCEPT_INCOMING
            "REJECT" -> CoordinatorCall.REJECT_INCOMING
            "CANCEL" -> CoordinatorCall.CANCEL
            "OPEN" -> CoordinatorCall.OPEN_COMPLETED
            else -> null
        }
    }

    enum class CoordinatorCall { ACCEPT_INCOMING, REJECT_INCOMING, CANCEL, OPEN_COMPLETED }
}
