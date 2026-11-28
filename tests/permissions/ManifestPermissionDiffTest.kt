@file:Suppress("unused")

package tests.permissions

import io.wormhole.android.platform.permissions.PermissionManager
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

/**
 * Pure JVM tests for manifest permission-diff violations (ANDROID/CONTRACTS.md §9).
 *
 * These tests call the REAL I1 `PermissionManager.assertManifestPolicy` production function on
 * hand-computed permission sets — they do not parse the manifest XML and they do not claim any
 * Android build/device result. The declared-permission sets below mirror what the manifest SHOULD
 * contain per CONTRACTS §9; the production function decides whether each set is compliant.
 *
 * INTEGRATION SEAM: see [PermissionPolicyTest] header — this file is outside the app module's
 * default source set and requires integration-lead Gradle wiring plus a JUnit 5 engine before it
 * can run. No test execution is claimed here.
 */
class ManifestPermissionDiffTest {

    private val compliantManifest = setOf(
        PermissionManager.INTERNET,
        PermissionManager.FOREGROUND_SERVICE,
        PermissionManager.FOREGROUND_SERVICE_DATA_SYNC,
        PermissionManager.POST_NOTIFICATIONS,
    )

    @Test
    @DisplayName("a manifest with exactly the four allowed permissions has zero violations")
    fun compliantManifestHasNoViolations() {
        assertTrue(PermissionManager.assertManifestPolicy(compliantManifest, 35).isEmpty())
        assertTrue(PermissionManager.assertManifestPolicy(compliantManifest, 26).isEmpty())
    }

    @Test
    @DisplayName("a forbidden permission in the manifest yields a FORBIDDEN violation")
    fun forbiddenPermissionIsViolation() {
        val withCamera = compliantManifest + "android.permission.CAMERA"
        val violations = PermissionManager.assertManifestPolicy(withCamera, 35)
        assertEquals(1, violations.size)
        assertTrue(violations.first().contains("FORBIDDEN"))
        assertTrue(violations.first().contains("android.permission.CAMERA"))
    }

    @Test
    @DisplayName("every forbidden permission category is reported when all are declared")
    fun allForbiddenCategoriesReported() {
        val poisoned = compliantManifest + PermissionManager.FORBIDDEN_PERMISSIONS
        val violations = PermissionManager.assertManifestPolicy(poisoned, 35)
        assertEquals(PermissionManager.FORBIDDEN_PERMISSIONS.size, violations.size)
        PermissionManager.FORBIDDEN_PERMISSIONS.forEach { forbidden ->
            assertTrue(
                violations.any { it.contains(forbidden) },
                "missing violation for $forbidden",
            )
        }
    }

    @Test
    @DisplayName("a missing required permission yields a MISSING violation")
    fun missingRequiredIsViolation() {
        val missingInternet = compliantManifest - PermissionManager.INTERNET
        val violations = PermissionManager.assertManifestPolicy(missingInternet, 35)
        assertEquals(1, violations.size)
        assertTrue(violations.first().contains("MISSING"))
        assertTrue(violations.first().contains(PermissionManager.INTERNET))
    }

    @Test
    @DisplayName("unknown/over-broad declarations are reported even when all required are present")
    fun unknownPermissionIsViolation() {
        val withUnknown = compliantManifest + "android.permission.READ_SMS"
        val violations = PermissionManager.assertManifestPolicy(withUnknown, 35)
        assertEquals(1, violations.size)
        assertTrue(violations.first().contains("UNKNOWN"))
    }

    @Test
    @DisplayName("POST_NOTIFICATIONS absent is a violation at API 35 but not at API 32")
    fun apiGatedMissingDiffersByLevel() {
        val noNotifications = compliantManifest - PermissionManager.POST_NOTIFICATIONS
        val at35 = PermissionManager.assertManifestPolicy(noNotifications, 35)
        val at32 = PermissionManager.assertManifestPolicy(noNotifications, 32)
        assertTrue(at35.any { it.contains(PermissionManager.POST_NOTIFICATIONS) })
        assertFalse(at32.any { it.contains(PermissionManager.POST_NOTIFICATIONS) })
        assertTrue(at32.isEmpty())
    }

    @Test
    @DisplayName("combined forbidden, missing, and unknown violations are all reported independently")
    fun combinedViolationsAreAdditive() {
        val bad = setOf(
            PermissionManager.INTERNET,
            "android.permission.CAMERA",
            "android.permission.READ_SMS",
        )
        val violations = PermissionManager.assertManifestPolicy(bad, 35)
        // 1 forbidden + 1 unknown + 3 missing (FGS, FGS_DATA_SYNC, POST_NOTIFICATIONS)
        assertEquals(5, violations.size)
        assertEquals(1, violations.count { it.startsWith("FORBIDDEN") })
        assertEquals(1, violations.count { it.startsWith("UNKNOWN") })
        assertEquals(3, violations.count { it.startsWith("MISSING") })
    }

    @Test
    @DisplayName("violation strings are secret-free diagnostics (permission names only)")
    fun violationsAreSecretFree() {
        val bad = compliantManifest + "android.permission.CAMERA" + "android.permission.READ_SMS"
        PermissionManager.assertManifestPolicy(bad, 35).forEach { violation ->
            assertFalse(violation.contains("token"), violation)
            assertFalse(violation.contains("password"), violation)
            assertTrue(violation.contains("android.permission."))
        }
    }

    @Test
    @DisplayName("empty manifest reports all required permissions missing, never forbidden")
    fun emptyManifestReportsOnlyMissing() {
        val violations = PermissionManager.assertManifestPolicy(emptySet(), 35)
        assertEquals(4, violations.size)
        assertTrue(violations.all { it.startsWith("MISSING") })
        assertFalse(violations.any { it.startsWith("FORBIDDEN") })
    }
}
