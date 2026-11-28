@file:Suppress("unused")

package tests.permissions

import io.wormhole.android.platform.foreground.FailureCategory
import io.wormhole.android.platform.permissions.PermissionManager
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

/**
 * Pure JVM unit tests for the Stage 6 permission policy (ANDROID/CONTRACTS.md §9 and
 * ANDROID/API_SURFACE.md §4.12).
 *
 * IMPORT POLICY — these tests exercise the REAL I1 production object
 * `io.wormhole.android.platform.permissions.PermissionManager` (file
 * `platform/permissions/PermissionManager.kt`). There is NO local reimplementation and NO
 * Android framework / device dependency: the production file itself contains no Android imports
 * and represents permission names as plain strings, so it is directly callable on a bare JVM.
 *
 * INTEGRATION SEAM (honest status):
 *  - These files live under `tests/permissions/`, outside the app module's default
 *    `src/test/kotlin` source set. No Gradle source-set wiring exists on disk at authoring time
 *    (grep for `srcDir` in *.gradle.kts returns nothing). The integration lead must add e.g.
 *    `sourceSets { test { kotlin.srcDir("$rootDir/tests/permissions"); kotlin.srcDir("$rootDir/tests/security") } }`
 *    (and a JUnit 5 engine, since app/build.gradle.kts currently declares JUnit 4 only) before
 *    `./gradlew test` will compile/run these. No test run is claimed here.
 *  - `PermissionManager.mapDenial` returns `io.wormhole.android.platform.foreground.FailureCategory`
 *    (platform/foreground/TransferCoordinatorImpl.kt); the test imports that real enum too.
 *    If Team B relocates it, only the import needs updating — assertions stay unchanged.
 *
 * Nothing here touches a device; no runtime OS behavior is asserted. All inputs are hand-computed
 * constants from CONTRACTS §9, not observed results.
 */
class PermissionPolicyTest {

    private val allowed = setOf(
        PermissionManager.INTERNET,
        PermissionManager.FOREGROUND_SERVICE,
        PermissionManager.FOREGROUND_SERVICE_DATA_SYNC,
        PermissionManager.POST_NOTIFICATIONS,
    )

    // -----------------------------------------------------------------
    // 1. Required permission set per API level
    // -----------------------------------------------------------------

    @Test
    @DisplayName("API 26 (minSdk) requires exactly the three always-on permissions")
    fun requiredSetAtMinSdk() {
        assertEquals(
            listOf(
                PermissionManager.INTERNET,
                PermissionManager.FOREGROUND_SERVICE,
                PermissionManager.FOREGROUND_SERVICE_DATA_SYNC,
            ),
            PermissionManager.requiredPermissions(26),
        )
    }

    @Test
    @DisplayName("API 32 does not include POST_NOTIFICATIONS (not a runtime permission yet)")
    fun noPostNotificationsBeforeApi33() {
        val required = PermissionManager.requiredPermissions(32)
        assertEquals(3, required.size)
        assertFalse(required.contains(PermissionManager.POST_NOTIFICATIONS))
    }

    @Test
    @DisplayName("API 33 adds POST_NOTIFICATIONS to the three always-on permissions")
    fun postNotificationsAddedAtApi33() {
        assertEquals(
            listOf(
                PermissionManager.INTERNET,
                PermissionManager.FOREGROUND_SERVICE,
                PermissionManager.FOREGROUND_SERVICE_DATA_SYNC,
                PermissionManager.POST_NOTIFICATIONS,
            ),
            PermissionManager.requiredPermissions(33),
        )
    }

    @Test
    @DisplayName("API 35 (targetSdk) requires exactly the four contract-allowed permissions")
    fun requiredSetAtTargetSdk() {
        val required = PermissionManager.requiredPermissions(35)
        assertEquals(4, required.size)
        assertEquals(allowed, required.toSet())
    }

    @Test
    @DisplayName("required set is stable across the whole supported API range 26..35")
    fun requiredSetStableAcrossRange() {
        for (api in 26..32) {
            assertEquals(3, PermissionManager.requiredPermissions(api).size, "api=$api")
        }
        for (api in 33..35) {
            assertEquals(4, PermissionManager.requiredPermissions(api).size, "api=$api")
        }
    }

    @Test
    @DisplayName("required set is ordered, duplicate-free, and the API gate is monotone")
    fun requiredSetOrderedAndMonotone() {
        val before = PermissionManager.requiredPermissions(32)
        val after = PermissionManager.requiredPermissions(33)
        assertEquals(before, after.dropLast(1))
        assertEquals(PermissionManager.POST_NOTIFICATIONS, after.last())
        assertEquals(before.toSet().size, before.size)
        assertEquals(after.toSet().size, after.size)
    }

    @Test
    @DisplayName("required set never contains any forbidden permission, at any API level")
    fun neverContainsForbidden() {
        for (api in 26..35) {
            val required = PermissionManager.requiredPermissions(api)
            for (forbidden in PermissionManager.FORBIDDEN_PERMISSIONS) {
                assertFalse(required.contains(forbidden), "api=$api forbidden=$forbidden")
            }
        }
    }

    // -----------------------------------------------------------------
    // 2. No forbidden permissions even if requested
    // -----------------------------------------------------------------

    @Test
    @DisplayName("FORBIDDEN_PERMISSIONS covers every category named in CONTRACTS §9")
    fun forbiddenSetCoversAllContractCategories() {
        val categories = listOf(
            "android.permission.READ_CONTACTS",       // contacts
            "android.permission.ACCESS_FINE_LOCATION", // location
            "android.permission.RECORD_AUDIO",        // microphone
            "android.permission.CAMERA",              // camera
            "android.permission.BIND_ACCESSIBILITY_SERVICE", // accessibility
            "android.permission.READ_EXTERNAL_STORAGE",
            "android.permission.WRITE_EXTERNAL_STORAGE",
            "android.permission.MANAGE_EXTERNAL_STORAGE",
        )
        categories.forEach {
            assertTrue(PermissionManager.FORBIDDEN_PERMISSIONS.contains(it), "must forbid $it")
        }
    }

    @Test
    @DisplayName("isRequired returns false for every forbidden permission even if supplied explicitly")
    fun isRequiredRejectsForbidden() {
        for (api in listOf(26, 33, 35)) {
            for (forbidden in PermissionManager.FORBIDDEN_PERMISSIONS) {
                assertFalse(PermissionManager.isRequired(forbidden, api), "api=$api $forbidden")
            }
        }
    }

    @Test
    @DisplayName("isRequired accepts exactly the required permissions for the API level")
    fun isRequiredAcceptsOnlyRequired() {
        for (api in listOf(26, 33, 35)) {
            val required = PermissionManager.requiredPermissions(api)
            for (permission in allowed) {
                assertEquals(
                    required.contains(permission),
                    PermissionManager.isRequired(permission, api),
                    "api=$api permission=$permission",
                )
            }
        }
    }

    @Test
    @DisplayName("case-variant of a forbidden permission is still rejected (no casing bypass)")
    fun forbiddenCaseInsensitive() {
        val variants = listOf(
            "ANDROID.PERMISSION.CAMERA",
            "Android.Permission.Read_Contacts",
            "android.permission.manage_external_storage",
        )
        variants.forEach {
            assertTrue(PermissionManager.FORBIDDEN_PERMISSIONS.any { f -> f.equals(it, ignoreCase = true) })
            assertFalse(PermissionManager.isRequired(it, 35), "variant=$it")
        }
    }

    @Test
    @DisplayName("unknown permissions are never required")
    fun unknownPermissionsNotRequired() {
        val unknown = listOf(
            "android.permission.BLUETOOTH_CONNECT",
            "android.permission.VIBRATE",
            "com.example.MY_PERMISSION",
            "",
        )
        unknown.forEach { assertFalse(PermissionManager.isRequired(it, 35), "unknown=$it") }
    }

    // -----------------------------------------------------------------
    // 3. Denial mapping
    // -----------------------------------------------------------------

    @Test
    @DisplayName("every denial maps to the frozen FailureCategory.PERMISSION")
    fun denialMapsToPermissionCategory() {
        val denied = PermissionManager.FORBIDDEN_PERMISSIONS + allowed + listOf("unknown.permission")
        denied.forEach {
            assertEquals(FailureCategory.PERMISSION, PermissionManager.mapDenial(it), "denied=$it")
        }
    }

    @Test
    @DisplayName("mapDenial never returns a success or engine-unavailable category")
    fun denialIsNeverMasked() {
        val result = PermissionManager.mapDenial(PermissionManager.POST_NOTIFICATIONS)
        assertFalse(result == FailureCategory.NONE)
        assertFalse(result == FailureCategory.ENGINE_UNAVAILABLE)
        assertFalse(result == FailureCategory.INTERNAL)
    }

    @Test
    @DisplayName("missingFor ignores forbidden extras and never introduces them into output")
    fun missingForIgnoresForbiddenGrants() {
        val granted = setOf(
            PermissionManager.INTERNET,
            "android.permission.CAMERA",
            "android.permission.READ_CONTACTS",
            "android.permission.MANAGE_EXTERNAL_STORAGE",
        )
        val missing = PermissionManager.missingFor(granted, 35)
        assertEquals(
            listOf(
                PermissionManager.FOREGROUND_SERVICE,
                PermissionManager.FOREGROUND_SERVICE_DATA_SYNC,
                PermissionManager.POST_NOTIFICATIONS,
            ),
            missing,
        )
        PermissionManager.FORBIDDEN_PERMISSIONS.forEach {
            assertFalse(missing.contains(it), "must never surface forbidden $it as missing-required")
        }
    }

    @Test
    @DisplayName("missingFor is empty when all required permissions are granted")
    fun noMissingWhenAllGranted() {
        assertTrue(PermissionManager.missingFor(allowed, 35).isEmpty())
        assertTrue(PermissionManager.missingFor(allowed, 26).isEmpty())
        // Granting the API-32 subset at API 33 leaves exactly POST_NOTIFICATIONS missing.
        assertEquals(
            listOf(PermissionManager.POST_NOTIFICATIONS),
            PermissionManager.missingFor(allowed - PermissionManager.POST_NOTIFICATIONS, 33),
        )
    }
}
