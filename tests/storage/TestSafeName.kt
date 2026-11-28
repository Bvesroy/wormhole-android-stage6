package tests.storage

/**
 * Pure, Android-free encoding of the SAF decision logic described by
 * `ANDROID/CONTRACTS.md` §4 ("SAF contract") and §1 (`TransferProgress` safe fields).
 *
 * INTEGRATION SEAM — READ FIRST:
 * -----------------------------
 * This file exists because the platform storage package (Team C) has not written its production
 * `safeDisplayName` / URI validator yet at the time these tests were authored (the Stage 6
 * ledger §0 records the platform layer as PENDING; no `platform/storage/` file exists on disk).
 * The helpers below are a faithful, deliberately small **reimplementation** so that the
 * contract can be verified on the JVM today. They are NOT the production implementation.
 *
 * When the integration lead wires the real implementation:
 *   1. Replace the bodies here with delegation to the production functions, or delete this
 *      file and point the tests at `platform.storage.*` directly.
 *   2. Keep the test class (`SafeNameAndUriPolicyTest.kt`) unchanged — it asserts the contract,
 *      not this helper. If any assertion fails against the production code, that is a real
 *      contract violation, not a test bug.
 *   3. These files live under `tests/storage/` (Team J/C4 ownership), outside the app module's
 *      default `src/test/kotlin` source set. The integration lead must add a Gradle source set
 *      (e.g. `sourceSets { test { kotlin.srcDir("$rootDir/tests/storage") } }`) or copy them
 *      into the app module before `./gradlew test` will see them. No such wiring is assumed here.
 *
 * No Android classes, no device, no runtime results are used anywhere in this file.
 */

/** Result of validating a URI that will be handed to ContentResolver as an opaque handle. */
enum class UriVerdict {
    /** Acceptable opaque content:// handle. */
    ACCEPT,
    /** Rejected: empty or blank. */
    EMPTY,
    /** Rejected: a filesystem path (absolute, relative, or file:// URI). */
    FILE_PATH,
    /** Rejected: content:// URI carrying traversal (../) or encoded traversal (%2e%2e) segments. */
    TRAVERSAL,
    /** Rejected: any other non-content scheme (http, https, ftp, etc.). */
    NON_CONTENT_SCHEME,
    /** Rejected: content:// URI missing an authority or a document path segment. */
    MALFORMED_CONTENT_URI,
}

/**
 * Decide whether [raw] is acceptable as an opaque content URI handle.
 *
 * Contract rules (CONTRACTS §4):
 *  - `content://` URIs are opaque: never `.path`, never string-to-file conversions.
 *  - Reject filesystem paths, `..` traversal (including percent-encoded forms), empty values,
 *    and non-content schemes.
 */
fun classifyUri(raw: String?): UriVerdict {
    if (raw == null || raw.isBlank()) return UriVerdict.EMPTY

    val value = raw.trim()
    val lower = value.lowercase()

    // Percent-encoded traversal must be caught before any structural parsing.
    if (containsTraversal(value)) return UriVerdict.TRAVERSAL

    // Explicit file scheme is always a path, never an opaque handle.
    if (lower.startsWith("file://") || lower.startsWith("file:")) return UriVerdict.FILE_PATH

    // Any other URI scheme that is not content:// is a non-opaque handle.
    if (lower.startsWith("http://") || lower.startsWith("https://")
        || lower.startsWith("ftp://") || lower.startsWith("sftp://")
        || lower.startsWith("android.resource://")
    ) return UriVerdict.NON_CONTENT_SCHEME

    // Heuristic filesystem paths: absolute POSIX, Windows drive/UNC, tilde, or bare relative
    // path containing a separator. A content URI is never one of these.
    if (looksLikeFileSystemPath(value)) return UriVerdict.FILE_PATH

    if (!lower.startsWith("content://")) return UriVerdict.NON_CONTENT_SCHEME

    val afterScheme = value.substring("content://".length)
    if (afterScheme.isEmpty()) return UriVerdict.MALFORMED_CONTENT_URI
    val authority = afterScheme.substringBefore('/')
    val remainder = afterScheme.substringAfter('/', missingDelimiterValue = "")
    if (authority.isBlank() || remainder.isBlank()) return UriVerdict.MALFORMED_CONTENT_URI

    return UriVerdict.ACCEPT
}

/** True only when [raw] is a fully acceptable opaque content URI. */
fun isOpaqueContentUri(raw: String?): Boolean = classifyUri(raw) == UriVerdict.ACCEPT

/**
 * Detect `..` path traversal, including percent-encoded dot forms and backslash separators.
 * Decodes repeatedly (bounded) so double-encoded forms such as `%252e%252e` are also rejected.
 */
private fun containsTraversal(value: String): Boolean {
    var probe = value
    repeat(3) {
        if (hasDotDotSegment(probe)) return true
        val decoded = decodePercentEscapesOnce(probe)
        if (decoded == probe) return false
        probe = decoded
    }
    return hasDotDotSegment(probe)
}

private fun hasDotDotSegment(value: String): Boolean =
    value.split('/', '\\').any { segment -> segment == ".." }

/** Decode a single layer of %XX escapes (ASCII only; enough for traversal detection). */
private fun decodePercentEscapesOnce(value: String): String {
    val out = StringBuilder(value.length)
    var i = 0
    while (i < value.length) {
        if (value[i] == '%' && i + 2 < value.length) {
            val hi = hexValue(value[i + 1])
            val lo = hexValue(value[i + 2])
            if (hi != null && lo != null) {
                out.append(((hi shl 4) or lo).toChar())
                i += 3
                continue
            }
        }
        out.append(value[i])
        i++
    }
    return out.toString()
}

private fun hexValue(c: Char): Int? = when (c) {
    in '0'..'9' -> c - '0'
    in 'a'..'f' -> c - 'a' + 10
    in 'A'..'F' -> c - 'A' + 10
    else -> null
}

private fun looksLikeFileSystemPath(value: String): Boolean {
    if (value.startsWith("/") || value.startsWith("\\")) return true
    if (value.startsWith("~")) return true
    // Windows drive letter or UNC path.
    if (value.length >= 2 && value[0].isLetter() && value[1] == ':') return true
    // Any path separator in a non-URI string is treated as a filesystem path.
    if (!value.contains("://") && (value.contains('/') || value.contains('\\'))) return true
    return false
}

/** Maximum rendered display-name length; long names are ellipsized, never truncated into a path. */
const val MAX_SAFE_NAME_LENGTH = 120

/**
 * Produce a display-safe name from an untrusted provider display name.
 *
 * Contract rule (CONTRACTS §1): `displayName` is safe to render directly; never a path or secret.
 * Rules applied, in order:
 *   1. null / blank / "." / ".." -> [FALLBACK_NAME].
 *   2. Strip path separators and everything before the final one (providers sometimes expose paths).
 *   3. Strip ISO control characters (including CR/LF/NUL, which would corrupt notification text).
 *   4. Collapse whitespace runs to a single space and trim.
 *   5. Ellipsize to [MAX_SAFE_NAME_LENGTH] characters using a single U+2026 ellipsis.
 */
const val FALLBACK_NAME = "Unnamed item"

fun safeDisplayName(raw: String?): String {
    if (raw == null) return FALLBACK_NAME
    // Take only the final path segment for either separator style.
    var withoutPath = raw
    val slash = withoutPath.lastIndexOf('/')
    if (slash >= 0) withoutPath = withoutPath.substring(slash + 1)
    val backslash = withoutPath.lastIndexOf('\\')
    if (backslash >= 0) withoutPath = withoutPath.substring(backslash + 1)

    // CR/LF/TAB become spaces; other ISO controls are dropped entirely.
    val stripped = buildString(withoutPath.length) {
        for (c in withoutPath) {
            when {
                c == '\r' || c == '\n' || c == '\t' -> append(' ')
                !c.isISOControl() -> append(c)
            }
        }
    }
    val normalized = stripped.trim().replace(Regex("\\s+"), " ")
    if (normalized.isEmpty() || normalized == "." || normalized == "..") return FALLBACK_NAME
    return if (normalized.length <= MAX_SAFE_NAME_LENGTH) {
        normalized
    } else {
        normalized.take(MAX_SAFE_NAME_LENGTH - 1) + '\u2026'
    }
}

/**
 * Decision table input for `takePersistableUriPermission` (CONTRACTS §4):
 *  - Only call on user-granted grants.
 *  - Release on revocation.
 *  - Catch SecurityException.
 */
enum class GrantState {
    /** User explicitly granted persistable access via a SAF picker / share sheet. */
    USER_GRANTED_PERSISTABLE,
    /** Temporary grant only (FLAG_GRANT_READ_URI_PERMISSION without persistable flag). */
    TEMPORARY_ONLY,
    /** Grant was revoked by the user / provider. */
    REVOKED,
    /** No grant information available. */
    UNKNOWN,
}

/** The action a SAF adapter must take for a given grant state. */
enum class GrantAction {
    TAKE_PERSISTABLE,
    RELEASE,
    DO_NOTHING,
    SURFACE_URI_REVOKED,
}

fun grantDecision(state: GrantState): GrantAction = when (state) {
    GrantState.USER_GRANTED_PERSISTABLE -> GrantAction.TAKE_PERSISTABLE
    GrantState.REVOKED -> GrantAction.SURFACE_URI_REVOKED
    GrantState.TEMPORARY_ONLY -> GrantAction.DO_NOTHING
    GrantState.UNKNOWN -> GrantAction.DO_NOTHING
}

/**
 * Result of one progress update, mirroring the `onProgress(bytes, total)` callback in
 * `TransferEngineGateway` (CONTRACTS §2) and the fields of `TransferProgress` (§1).
 */
data class ProgressSample(val bytes: Long, val total: Long)

/**
 * Check the streaming progress invariants (CONTRACTS §1/§2):
 *  - bytes are never negative and never exceed total;
 *  - total is never negative;
 *  - bytes are monotonically non-decreasing across successive samples.
 *
 * Returns the list of human-readable violations (empty when valid).
 */
fun progressViolations(samples: List<ProgressSample>): List<String> {
    val violations = mutableListOf<String>()
    var previous = 0L
    samples.forEachIndexed { index, sample ->
        if (sample.total < 0) violations += "sample[$index]: negative total ${sample.total}"
        if (sample.bytes < 0) violations += "sample[$index]: negative bytes ${sample.bytes}"
        if (sample.total >= 0 && sample.bytes > sample.total) {
            violations += "sample[$index]: bytes ${sample.bytes} > total ${sample.total}"
        }
        if (sample.bytes < previous) {
            violations += "sample[$index]: bytes ${sample.bytes} regressed from $previous"
        }
        previous = sample.bytes
    }
    return violations
}

/** Typed storage failure kinds used by the SAF adapter, mapped to contract categories. */
enum class StorageFailure {
    SECURITY_EXCEPTION,
    FILE_NOT_FOUND,
    READ_ONLY_PROVIDER,
    INSUFFICIENT_SPACE,
    USER_REVOKED_GRANT,
    NETWORK_STALL,
    PROTOCOL_MISMATCH,
    ENGINE_UNAVAILABLE,
    UNKNOWN,
}

/** FailureCategory names copied verbatim from CONTRACTS §1 (no Android imports). */
enum class ContractFailureCategory {
    NONE, NETWORK, STORAGE, PERMISSION, PROTOCOL, PEER_REJECTED,
    INSUFFICIENT_SPACE, URI_REVOKED, ENGINE_UNAVAILABLE, INTERNAL,
}

/** Map a typed storage failure to the public, secret-free FailureCategory. */
fun mapFailureCategory(failure: StorageFailure): ContractFailureCategory = when (failure) {
    StorageFailure.SECURITY_EXCEPTION -> ContractFailureCategory.PERMISSION
    StorageFailure.FILE_NOT_FOUND -> ContractFailureCategory.STORAGE
    StorageFailure.READ_ONLY_PROVIDER -> ContractFailureCategory.STORAGE
    StorageFailure.INSUFFICIENT_SPACE -> ContractFailureCategory.INSUFFICIENT_SPACE
    StorageFailure.USER_REVOKED_GRANT -> ContractFailureCategory.URI_REVOKED
    StorageFailure.NETWORK_STALL -> ContractFailureCategory.NETWORK
    StorageFailure.PROTOCOL_MISMATCH -> ContractFailureCategory.PROTOCOL
    StorageFailure.ENGINE_UNAVAILABLE -> ContractFailureCategory.ENGINE_UNAVAILABLE
    StorageFailure.UNKNOWN -> ContractFailureCategory.INTERNAL
}
