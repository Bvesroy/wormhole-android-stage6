@file:Suppress("unused")

package tests.security

import io.wormhole.android.platform.permissions.SanitizerLimits
import io.wormhole.android.platform.permissions.safeDisplayLabel
import io.wormhole.android.platform.permissions.stripControlChars
import io.wormhole.android.platform.permissions.capLength
import io.wormhole.android.platform.permissions.rejectTraversal
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

/**
 * Pure JVM unit tests for the I4 intent sanitizer (ANDROID/CONTRACTS.md §6/§9, §1 safe fields).
 *
 * These tests import the REAL production helpers from
 * `platform/permissions/IntentSanitizer.kt` (package `io.wormhole.android.platform.permissions`).
 * No local fixtures, no Android framework, no device. Every function under test is pure and
 * total by construction (see that file's header).
 *
 * INTEGRATION SEAM: files live under `tests/security/`, outside the app module's default
 * `src/test/kotlin` source set; integration-lead must wire a source set and a JUnit 5 engine
 * (app/build.gradle.kts declares JUnit 4 only at authoring time). No test execution is claimed.
 */
class IntentSanitizerPolicyTest {

    // -----------------------------------------------------------------
    // 1. Safe label sanitization
    // -----------------------------------------------------------------

    @Test
    @DisplayName("plain display labels are preserved verbatim")
    fun plainLabelPreserved() {
        assertEquals("report.pdf", safeDisplayLabel("report.pdf"))
        assertEquals("My vacation photo.jpg", safeDisplayLabel("My vacation photo.jpg"))
    }

    @Test
    @DisplayName("path separators from a leaked path are removed, leaving only a label")
    fun leakedPathBecomesLabel() {
        val label = safeDisplayLabel("/storage/emulated/0/Download/report.pdf")
        assertFalse(label.contains('/'))
        assertFalse(label.contains('\\'))
        assertTrue(label.contains("report"))
    }

    @Test
    @DisplayName("control characters, NUL and bidi overrides are removed from labels")
    fun controlCharsRemovedFromLabel() {
        val label = safeDisplayLabel("report\u0000.pd\u000Af\u202Eevil")
        assertTrue(label.none { it.isISOControl() })
        assertFalse(label.contains('\u0000'))
        assertFalse(label.contains('\u202E'))
        assertFalse(label.contains('\n'))
    }

    @Test
    @DisplayName("null, empty, dot-only and separator-only names fall back to a safe default")
    fun degenerateLabelsFallBack() {
        val fallback = SanitizerLimits.DEFAULT_DISPLAY_LABEL
        assertEquals(fallback, safeDisplayLabel(null))
        assertEquals(fallback, safeDisplayLabel(""))
        assertEquals(fallback, safeDisplayLabel("."))
        assertEquals(fallback, safeDisplayLabel(".."))
        assertEquals(fallback, safeDisplayLabel("\\"))
        assertEquals(fallback, safeDisplayLabel("/"))
        assertEquals(fallback, safeDisplayLabel("\u0000"))
    }

    @Test
    @DisplayName("leading dots are stripped so a dotfile name cannot masquerade as a path marker")
    fun leadingDotsStripped() {
        // I4's sanitizer uses trimStart('.', ' '): a leading-dot name is reduced to a plain label.
        val label = safeDisplayLabel("..hidden")
        assertEquals("hidden", label)
        assertFalse(label.startsWith("."))
    }

    @Test
    @DisplayName("labels are capped at MAX_NAME_LENGTH and never longer")
    fun labelLengthCapped() {
        val long = "a".repeat(SanitizerLimits.MAX_NAME_LENGTH * 3)
        val label = safeDisplayLabel(long)
        assertEquals(SanitizerLimits.MAX_NAME_LENGTH, label.length)
        assertTrue(label.all { it == 'a' })
    }

    @Test
    @DisplayName("caller-supplied fallback is sanitized too (cannot smuggle a path)")
    fun fallbackIsSanitized() {
        val label = safeDisplayLabel(null, "/etc/passwd")
        assertFalse(label.contains('/'))
        assertTrue(label.none { it.isISOControl() })
        assertTrue(label.isNotEmpty())
    }

    @Test
    @DisplayName("stripControlChars removes ISO controls and surrogates; safeDisplayLabel also removes bidi overrides")
    fun stripControlCharsRemovesDangerousCodepoints() {
        // I4 seam: stripControlChars filters Char.isISOControl() / isSurrogate() only.
        // U+202E is a Unicode FORMAT character, not ISO control, so it survives here — but
        // safeDisplayLabel checks U+202E/U+202D explicitly and removes them (tested above).
        assertEquals("abc\u202E", stripControlChars("a\r\nb\tc\u202E\uD800"))
        assertEquals("", stripControlChars(null))
        assertEquals("plain", stripControlChars("plain"))
        assertFalse(safeDisplayLabel("abc\u202E").contains('\u202E'))
    }

    @Test
    @DisplayName("capLength is total: null, empty and non-positive max produce empty string")
    fun capLengthIsTotal() {
        assertEquals("", capLength(null))
        assertEquals("", capLength("abc", 0))
        assertEquals("", capLength("abc", -1))
        assertEquals("ab", capLength("abcdef", 2))
        assertEquals("abc", capLength("abc", 10))
    }

    // -----------------------------------------------------------------
    // 2. Traversal / control-char rejection
    // -----------------------------------------------------------------

    @Test
    @DisplayName("rejectTraversal rejects both slash styles, dot segments, and NUL")
    fun traversalRejected() {
        val hostile = listOf(
            "../secret",
            "..\\secret",
            "a/b/c",
            "a\\b\\c",
            "/absolute/path",
            "..",
            "a..b",
            "bad\u0000name",
            ".hidden",
        )
        hostile.forEach { assertNull(rejectTraversal(it), "must reject: $it") }
    }

    @Test
    @DisplayName("rejectTraversal accepts ordinary safe names unchanged")
    fun safeNamesAccepted() {
        assertEquals("report.pdf", rejectTraversal("report.pdf"))
        assertEquals("my file (1).txt", rejectTraversal("my file (1).txt"))
        assertNull(rejectTraversal(null))
        assertNull(rejectTraversal(""))
    }

    @Test
    @DisplayName("sanitized label never contains a path separator, even from hostile input")
    fun sanitizedLabelHasNoPathSeparator() {
        val inputs = listOf("../../secret", "..\\secret", "/etc/passwd", "C:\\secret", "a..b")
        inputs.forEach { raw ->
            val label = safeDisplayLabel(raw)
            assertFalse(label.contains('/'), "raw=$raw -> $label")
            assertFalse(label.contains('\\'), "raw=$raw -> $label")
        }
        // Names containing dot-dot segments are rejected by the dedicated traversal gate.
        assertNull(rejectTraversal("a..b"))
    }
}
