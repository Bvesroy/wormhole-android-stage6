package tests.storage

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

/**
 * Pure JVM unit tests for the Stage 6 SAF contract (`ANDROID/CONTRACTS.md` §4 and §1).
 *
 * No Android framework, no Robolectric, no emulator, no device, and no runtime results are used.
 * Everything under test is pure string/decision logic. The helper functions live in
 * `tests/storage/TestSafeName.kt` and are an explicit integration seam: see that file's header
 * for how to swap them for the production platform storage implementation.
 *
 * Verified sources (contract text, not runtime observations):
 *  - CONTRACTS §4: ACTION_OPEN_DOCUMENT / ACTION_OPEN_DOCUMENT_TREE / ACTION_CREATE_DOCUMENT;
 *    content:// URIs are opaque (never `.path`, never string-to-file conversions);
 *    takePersistableUriPermission only on user grants, release on revoke, catch SecurityException;
 *    stream via openInputStream/openOutputStream with 64 KiB bounded buffers.
 *  - CONTRACTS §1: TransferProgress.displayName is a safe display name only; destinationLabel
 *    is opaque; detail/verification are secret-free. FailureCategory enum values.
 *  - CONTRACTS §2: onProgress(bytes, total) streaming progress callback.
 */
class SafeNameAndUriPolicyTest {

    // ---------------------------------------------------------------------
    // 1. safeDisplayName — pure reimplementation / integration seam
    // ---------------------------------------------------------------------

    @Test
    @DisplayName("plain provider display name is preserved verbatim")
    fun plainNamePreserved() {
        assertEquals("report.pdf", safeDisplayName("report.pdf"))
        assertEquals("My vacation photo.jpg", safeDisplayName("My vacation photo.jpg"))
    }

    @Test
    @DisplayName("leading path components are stripped from a leaked file path")
    fun pathComponentsStripped() {
        assertEquals("report.pdf", safeDisplayName("/storage/emulated/0/Download/report.pdf"))
        assertEquals("report.pdf", safeDisplayName("C:\\Users\\bob\\Documents\\report.pdf"))
        assertEquals("note.txt", safeDisplayName("content://com.provider/document/42/note.txt"))
    }

    @Test
    @DisplayName("control characters are removed so notification text cannot be corrupted")
    fun controlCharactersRemoved() {
        assertEquals("report.pdf", safeDisplayName("report\u0000.p\u0001df"))
        assertEquals("hello world", safeDisplayName("hello\rworld\n"))
    }

    @Test
    @DisplayName("whitespace runs are collapsed and outer whitespace trimmed")
    fun whitespaceNormalized() {
        assertEquals("a b c", safeDisplayName("  a   b\t c  "))
        assertEquals("ok", safeDisplayName("\n ok \n"))
    }

    @Test
    @DisplayName("null, blank, dot and dot-dot names fall back to a safe label")
    fun degenerateNamesUseFallback() {
        assertEquals(FALLBACK_NAME, safeDisplayName(null))
        assertEquals(FALLBACK_NAME, safeDisplayName(""))
        assertEquals(FALLBACK_NAME, safeDisplayName("   "))
        assertEquals(FALLBACK_NAME, safeDisplayName("."))
        assertEquals(FALLBACK_NAME, safeDisplayName(".."))
        assertEquals(FALLBACK_NAME, safeDisplayName("/a/b/.."))
    }

    @Test
    @DisplayName("over-long names are ellipsized with a single ellipsis and never leak a path")
    fun overLongNameEllipsized() {
        val longName = "a".repeat(MAX_SAFE_NAME_LENGTH + 50)
        val result = safeDisplayName(longName)
        assertEquals(MAX_SAFE_NAME_LENGTH, result.length)
        assertTrue(result.endsWith('\u2026'))
        assertEquals(1, result.count { it == '\u2026' })
    }

    @Test
    @DisplayName("safe display names never contain a path separator, URI scheme, or control char")
    fun safeNameNeverContainsPathOrUriMarkers() {
        val inputs = listOf(
            "/etc/passwd",
            "content://com.provider/document/1/secret.txt",
            "file:///data/data/app/db.sqlite",
            "a\u0000b",
            "../../secret"
        )
        inputs.forEach { raw ->
            val name = safeDisplayName(raw)
            assertFalse(name.contains('/'), "raw=$raw -> $name")
            assertFalse(name.contains('\\'), "raw=$raw -> $name")
            assertFalse(name.contains("://"), "raw=$raw -> $name")
            assertTrue(name.none { it.isISOControl() }, "raw=$raw -> $name")
        }
    }

    // ---------------------------------------------------------------------
    // 2. URI opacity — content:// URIs are opaque handles
    // ---------------------------------------------------------------------

    @Test
    @DisplayName("well-formed content:// document and tree URIs are accepted as opaque handles")
    fun validContentUrisAccepted() {
        assertTrue(isOpaqueContentUri("content://com.android.providers.downloads.documents/document/42"))
        assertTrue(isOpaqueContentUri("content://com.example.provider/tree/root/document/msf:1"))
        assertEquals(UriVerdict.ACCEPT, classifyUri("content://authority/document/1"))
    }

    @Test
    @DisplayName("filesystem paths are rejected — never converted into a URI handle")
    fun filesystemPathsRejected() {
        val paths = listOf(
            "/storage/emulated/0/Download/invoice.pdf",
            "file:///sdcard/photo.jpg",
            "file:/tmp/x",
            "C:\\secret\\key.txt",
            "relative/path/file.txt",
            "~/notes.txt"
        )
        paths.forEach { path ->
            assertEquals(UriVerdict.FILE_PATH, classifyUri(path), "path=$path")
            assertFalse(isOpaqueContentUri(path), "path=$path")
        }
    }

    @Test
    @DisplayName("content URIs containing .. traversal are rejected")
    fun contentUriTraversalRejected() {
        val uris = listOf(
            "content://com.provider/document/../secret",
            "content://com.provider/../document/1",
            "content://com.provider/document/1/..%2Fsecret",
            "content://com.provider/document/%2e%2e/secret",
            "content://com.provider/document/%252e%252e/secret"
        )
        uris.forEach { uri ->
            assertEquals(UriVerdict.TRAVERSAL, classifyUri(uri), "uri=$uri")
            assertFalse(isOpaqueContentUri(uri), "uri=$uri")
        }
    }

    @Test
    @DisplayName("empty, blank and null URI inputs are rejected")
    fun emptyUrisRejected() {
        assertEquals(UriVerdict.EMPTY, classifyUri(null))
        assertEquals(UriVerdict.EMPTY, classifyUri(""))
        assertEquals(UriVerdict.EMPTY, classifyUri("   \t\n"))
        listOf(null, "", "  ").forEach { assertFalse(isOpaqueContentUri(it)) }
    }

    @Test
    @DisplayName("non-content schemes and malformed content URIs are rejected")
    fun nonContentAndMalformedRejected() {
        assertEquals(UriVerdict.NON_CONTENT_SCHEME, classifyUri("https://example.com/file"))
        assertEquals(UriVerdict.NON_CONTENT_SCHEME, classifyUri("android.resource://com.app/raw/secret"))
        assertEquals(UriVerdict.MALFORMED_CONTENT_URI, classifyUri("content://"))
        assertEquals(UriVerdict.MALFORMED_CONTENT_URI, classifyUri("content:///document/1"))
        assertEquals(UriVerdict.MALFORMED_CONTENT_URI, classifyUri("content://authority"))
    }

    @Test
    @DisplayName("verdict enum covers every rejection reason and no others")
    fun verdictEnumIsClosed() {
        assertEquals(6, enumValues<UriVerdict>().size)
        assertTrue(enumValues<UriVerdict>().toList().containsAll(
            listOf(
                UriVerdict.ACCEPT,
                UriVerdict.EMPTY,
                UriVerdict.FILE_PATH,
                UriVerdict.TRAVERSAL,
                UriVerdict.NON_CONTENT_SCHEME,
                UriVerdict.MALFORMED_CONTENT_URI
            )
        ))
    }

    // ---------------------------------------------------------------------
    // 3. persistable-grant decision table
    // ---------------------------------------------------------------------

    @Test
    @DisplayName("full persistable-grant decision table: only explicit user grants are taken")
    fun persistableGrantDecisionTable() {
        val table = mapOf(
            GrantState.USER_GRANTED_PERSISTABLE to GrantAction.TAKE_PERSISTABLE,
            GrantState.REVOKED to GrantAction.SURFACE_URI_REVOKED,
            GrantState.TEMPORARY_ONLY to GrantAction.DO_NOTHING,
            GrantState.UNKNOWN to GrantAction.DO_NOTHING
        )
        enumValues<GrantState>().forEach { state ->
            assertEquals(table[state], grantDecision(state), "state=$state")
        }
        assertEquals(4, enumValues<GrantState>().size)
        assertEquals(4, enumValues<GrantAction>().size)
    }

    @Test
    @DisplayName("temporary grants never trigger takePersistableUriPermission")
    fun temporaryGrantIsNotTaken() {
        assertEquals(GrantAction.DO_NOTHING, grantDecision(GrantState.TEMPORARY_ONLY))
        assertFalse(grantDecision(GrantState.TEMPORARY_ONLY) == GrantAction.TAKE_PERSISTABLE)
    }

    @Test
    @DisplayName("revocation surfaces URI_REVOKED and never silently re-takes the grant")
    fun revocationMapsToUriRevoked() {
        assertEquals(GrantAction.SURFACE_URI_REVOKED, grantDecision(GrantState.REVOKED))
        val category = mapFailureCategory(StorageFailure.USER_REVOKED_GRANT)
        assertEquals(ContractFailureCategory.URI_REVOKED, category)
    }

    // ---------------------------------------------------------------------
    // 4. streaming progress invariants
    // ---------------------------------------------------------------------

    @Test
    @DisplayName("monotone progress below or at total has zero violations")
    fun monotoneProgressIsValid() {
        val samples = listOf(
            ProgressSample(0, 100),
            ProgressSample(25, 100),
            ProgressSample(60, 100),
            ProgressSample(100, 100)
        )
        assertTrue(progressViolations(samples).isEmpty())
    }

    @Test
    @DisplayName("bytes exceeding total is reported as a violation")
    fun bytesNeverExceedTotal() {
        val violations = progressViolations(listOf(ProgressSample(101, 100)))
        assertEquals(1, violations.size)
        assertTrue(violations.first().contains("> total"))
    }

    @Test
    @DisplayName("regressing byte counts are reported as a violation")
    fun progressIsMonotonic() {
        val violations = progressViolations(
            listOf(ProgressSample(50, 100), ProgressSample(49, 100))
        )
        assertEquals(1, violations.size)
        assertTrue(violations.first().contains("regressed"))
    }

    @Test
    @DisplayName("negative bytes/total and empty sequences are handled without inventing data")
    fun negativeAndEmptyProgress() {
        assertTrue(progressViolations(emptyList()).isEmpty())
        val violations = progressViolations(
            listOf(ProgressSample(-1, 10), ProgressSample(0, -5), ProgressSample(0, 0))
        )
        assertEquals(3, violations.size)
        assertTrue(violations.any { it.contains("negative bytes") })
        assertTrue(violations.any { it.contains("negative total") })
        assertTrue(violations.any { it.contains("regressed") })
    }

    @Test
    @DisplayName("progress model uses bounded 64 KiB streaming step semantics")
    fun boundedStreamingStepSemantics() {
        // Contract §4: bounded 64 KiB buffers. Simulate a stream in 64 KiB chunks; the
        // cumulative counters must stay monotone and never exceed the declared total.
        val bufferSize = 64 * 1024L
        val total = bufferSize * 3 + 17
        var transferred = 0L
        val samples = mutableListOf<ProgressSample>()
        while (transferred < total) {
            transferred = minOf(transferred + bufferSize, total)
            samples += ProgressSample(transferred, total)
        }
        assertEquals(4, samples.size)
        assertEquals(total, samples.last().bytes)
        assertTrue(progressViolations(samples).isEmpty())
        var previousBytes = 0L
        samples.forEach { sample ->
            assertTrue(sample.bytes - previousBytes <= bufferSize, "chunk exceeded 64 KiB")
            previousBytes = sample.bytes
        }
    }

    // ---------------------------------------------------------------------
    // 5. failure-category mapping (secret-free labels only)
    // ---------------------------------------------------------------------

    @Test
    @DisplayName("every typed storage failure maps to a frozen FailureCategory value")
    fun failureMappingIsTotal() {
        val expected = mapOf(
            StorageFailure.SECURITY_EXCEPTION to ContractFailureCategory.PERMISSION,
            StorageFailure.FILE_NOT_FOUND to ContractFailureCategory.STORAGE,
            StorageFailure.READ_ONLY_PROVIDER to ContractFailureCategory.STORAGE,
            StorageFailure.INSUFFICIENT_SPACE to ContractFailureCategory.INSUFFICIENT_SPACE,
            StorageFailure.USER_REVOKED_GRANT to ContractFailureCategory.URI_REVOKED,
            StorageFailure.NETWORK_STALL to ContractFailureCategory.NETWORK,
            StorageFailure.PROTOCOL_MISMATCH to ContractFailureCategory.PROTOCOL,
            StorageFailure.ENGINE_UNAVAILABLE to ContractFailureCategory.ENGINE_UNAVAILABLE,
            StorageFailure.UNKNOWN to ContractFailureCategory.INTERNAL
        )
        enumValues<StorageFailure>().forEach { failure ->
            assertEquals(expected[failure], mapFailureCategory(failure), "failure=$failure")
        }
        assertEquals(9, enumValues<StorageFailure>().size)
    }

    @Test
    @DisplayName("failure category enum matches the frozen contract exactly (10 values)")
    fun failureCategoryEnumMatchesContract() {
        assertEquals(
            listOf(
                "NONE", "NETWORK", "STORAGE", "PERMISSION", "PROTOCOL", "PEER_REJECTED",
                "INSUFFICIENT_SPACE", "URI_REVOKED", "ENGINE_UNAVAILABLE", "INTERNAL"
            ),
            enumValues<ContractFailureCategory>().map { it.name }
        )
    }

    @Test
    @DisplayName("SecurityException on revoke maps to PERMISSION, not URI_REVOKED")
    fun securityExceptionIsPermissionCategory() {
        assertEquals(
            ContractFailureCategory.PERMISSION,
            mapFailureCategory(StorageFailure.SECURITY_EXCEPTION)
        )
    }

    @Test
    @DisplayName("engine-unavailable failure is never masked as success or INTERNAL")
    fun engineUnavailableIsExplicit() {
        val category = mapFailureCategory(StorageFailure.ENGINE_UNAVAILABLE)
        assertEquals(ContractFailureCategory.ENGINE_UNAVAILABLE, category)
        assertTrue(category != ContractFailureCategory.INTERNAL)
        assertTrue(category != ContractFailureCategory.NONE)
    }
}
