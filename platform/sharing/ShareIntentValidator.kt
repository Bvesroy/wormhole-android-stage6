@file:Suppress("unused")

package io.wormhole.android.platform.sharing

/*
 * Stage 6 / CONTRACTS.md §6 — inbound share-sheet validation (Team E1).
 *
 * Ownership: ONLY this file. This is the PURE core; it has no Android imports
 * and no I/O. The thin Activity/BroadcastReceiver layer constructs a
 * ShareIntentSnapshot from Intent extras (EXTRA_TEXT, EXTRA_STREAM, ClipData,
 * flags) and calls ShareIntentValidator.validate().
 *
 * Rules enforced (CONTRACTS §6, §4, §9):
 *  - Only ACTION_SEND / ACTION_SEND_MULTIPLE are accepted.
 *  - MIME type is grammar-checked; `* / *` is accepted (intent-filter) and
 *    classified as WILDCARD; payloads are classified into fixed categories.
 *  - At most 100 effective items; at most 4 GiB per item.
 *  - An empty payload (neither text nor URIs) is rejected.
 *  - Untrusted display names are REJECTED (not silently rewritten) when they
 *    contain traversal sequences, path separators, control/bidi characters or
 *    URI-like prefixes.
 *  - A revoked-grant flag (or a revoked marker on any URI) is a typed result.
 *
 * Secret-free by construction: no logging, and every diagnostic contains only
 * fixed labels or non-sensitive counts/indices. UriRef and ValidatedShareItem
 * override toString() to redact the opaque URI string.
 */

/** Action value for a single-item share, mirrored without an Android import. */
const val SHARE_ACTION_SEND: String = "android.intent.action.SEND"

/** Action value for a multi-item share, mirrored without an Android import. */
const val SHARE_ACTION_SEND_MULTIPLE: String = "android.intent.action.SEND_MULTIPLE"

/**
 * App-private flag bit marking that a previously granted URI permission was
 * revoked. Intent platform flags occupy the low 31 bits; this high sign bit is
 * reserved by this app and is never set by Android. The Android adapter sets
 * it when a `SecurityException` / `takePersistableUriPermission` revocation is
 * observed, then the pure validator turns it into [ValidationResult.Revoked].
 */
const val FLAG_URI_GRANT_REVOKED: Int = Int.MIN_VALUE // 0x8000_0000

/** Fixed label used for text-only shares; never derived from user text. */
const val TEXT_SHARE_DISPLAY_NAME: String = "shared-text"

/** CONTRACTS §6: at most 100 items per share batch (mirrors SharePolicy). */
const val INBOUND_MAX_ITEMS: Int = 100

/** CONTRACTS §6: at most 4 GiB per item (mirrors SharePolicy). */
const val INBOUND_MAX_ITEM_BYTES: Long = 4L * 1024L * 1024L * 1024L

/** CONTRACTS §6: fixed cap on display-name length. */
const val INBOUND_MAX_NAME_LENGTH: Int = 128

/**
 * Opaque URI reference plus untrusted metadata supplied by the share intent.
 * The [uriString] is treated as a handle only: no path parsing, no resolution,
 * no logging. [sizeBytes] is null when the intent carries no size hint.
 */
data class UriRef(
    val uriString: String,
    val displayName: String,
    val sizeBytes: Long? = null,
    val mimeType: String? = null,
    val grantRevoked: Boolean = false,
) {
    /** Redacted form; safe to log or render in diagnostics. */
    fun redacted(): String = "UriRef(opaque, sizeBytes=$sizeBytes)"
    override fun toString(): String = redacted()
}

/** Immutable snapshot of everything the pure validator is allowed to see. */
data class ShareIntentSnapshot(
    val action: String?,
    val type: String?,
    val text: String?,
    val uris: List<UriRef>,
    val flags: Int,
    val itemCount: Int,
)

/** Fixed MIME categories. Unknown but well-formed types are BINARY. */
enum class MimeCategory {
    WILDCARD,
    TEXT,
    IMAGE,
    VIDEO,
    DOCUMENT,
    ARCHIVE,
    BINARY,
}

/** Fixed, secret-free reason labels for [ValidationResult.Invalid]. */
enum class InvalidReason(val label: String) {
    BAD_ACTION("action"),
    BAD_MIME_TYPE("type"),
    EMPTY_PAYLOAD("payload-empty"),
    NEGATIVE_ITEM_COUNT("count-negative"),
    NEGATIVE_SIZE("size-negative"),
    UNSAFE_DISPLAY_NAME("name-unsafe"),
    EMPTY_URI("uri-empty"),
}

/** A validated item handed to the streaming layer. URI stays opaque. */
data class ValidatedShareItem(
    val uri: UriRef,
    val displayName: String,
    val mimeCategory: MimeCategory,
    val sizeBytes: Long?,
) {
    fun redacted(): String =
        "ValidatedShareItem(name=$displayName, category=$mimeCategory, sizeBytes=$sizeBytes)"

    override fun toString(): String = redacted()
}

/**
 * Sealed outcome. Only [Valid] carries user data, and even there the URI is
 * held opaquely and redacted from toString(). All other variants carry fixed
 * labels or numbers only.
 */
sealed interface ValidationResult {
    data class Valid(val items: List<ValidatedShareItem>) : ValidationResult {
        override fun toString(): String = "Valid(itemCount=${items.size})"
    }

    data class Invalid(val reason: InvalidReason) : ValidationResult {
        override fun toString(): String = "Invalid(reason=${reason.label})"
    }

    data object Revoked : ValidationResult

    /** [itemIndex] is a zero-based position, never a URI or name. */
    data class TooLarge(val itemIndex: Int) : ValidationResult

    data class TooMany(val itemCount: Int, val limit: Int) : ValidationResult
}

/**
 * Pure MIME classification. Returns null for malformed/partial-wildcard types
 * so callers can reject them before streaming. `* / *` is accepted as WILDCARD.
 * Parameters (`; charset=...`) are ignored for classification but grammar is
 * checked by a local grammar so this file stays Android-free and JVM-only.
 */
fun classifyMime(type: String?): MimeCategory? {
    if (type.isNullOrBlank()) return null
    val base = type.substringBefore(';').trim().lowercase()
    if (base == "*/*") return MimeCategory.WILDCARD
    // Local grammar check keeps this file dependency-free (and JVM-compilable
    // on its own): the sibling outbound helper imports android classes.
    if (!isWellFormedMime(type, base)) return null
    return when {
        base.startsWith("text/") -> MimeCategory.TEXT
        base.startsWith("image/") -> MimeCategory.IMAGE
        base.startsWith("video/") -> MimeCategory.VIDEO
        isDocumentMime(base) -> MimeCategory.DOCUMENT
        isArchiveMime(base) -> MimeCategory.ARCHIVE
        else -> MimeCategory.BINARY
    }
}

/**
 * Strict MIME grammar used by [classifyMime]: `type/subtype` with optional
 * `; key=value` parameters. Partial wildcards such as an image major type with
 * a `*` subtype are rejected for payloads; only the full wildcard is accepted
 * above.
 */
private fun isWellFormedMime(raw: String, base: String): Boolean {
    if (raw.length !in 3..255) return false
    if (raw.any { it.isISOControl() || it.isWhitespace() }) return false
    val parts = base.split('/')
    if (parts.size != 2) return false
    val (major, minor) = parts
    if (major.isEmpty() || minor.isEmpty()) return false
    if (major == "*" || minor == "*") return false
    if (!isMimeToken(major) || !isMimeToken(minor)) return false
    val parameters = raw.substringAfter(';', "")
    if (parameters.isEmpty()) return true
    return parameters.split(';').all { parameter ->
        val assignment = parameter.split('=', limit = 2)
        assignment.size == 2 && isMimeToken(assignment[0]) && assignment[1].isNotEmpty()
    }
}

private fun isMimeToken(token: String): Boolean = token.all { ch ->
    ch in 'a'..'z' || ch in 'A'..'Z' || ch in '0'..'9' ||
        ch == '!' || ch == '#' || ch == '$' || ch == '&' || ch == '-' ||
        ch == '^' || ch == '_' || ch == '.' || ch == '+'
}

private fun isDocumentMime(base: String): Boolean =
    base == "application/pdf" ||
        base == "application/rtf" ||
        base == "application/msword" ||
        base.startsWith("application/vnd.openxmlformats-officedocument") ||
        base.startsWith("application/vnd.ms-") ||
        base == "application/epub+zip" ||
        base == "application/x-mobipocket-ebook"

private fun isArchiveMime(base: String): Boolean =
    base == "application/zip" ||
        base == "application/x-zip-compressed" ||
        base == "application/gzip" ||
        base == "application/x-gzip" ||
        base == "application/x-tar" ||
        base == "application/x-7z-compressed" ||
        base == "application/x-rar-compressed" ||
        base == "application/vnd.rar" ||
        base == "application/x-bzip2" ||
        base == "application/x-xz" ||
        base == "application/zstd"

/** True when the MIME type is acceptable to the share-sheet receiver. */
fun isAcceptableMime(type: String?): Boolean = classifyMime(type) != null

/** True when the app-private revoked-grant bit is set. */
fun hasRevokedGrant(flags: Int): Boolean = flags and FLAG_URI_GRANT_REVOKED != 0

/**
 * Reject (rather than sanitise) untrusted display names. Traversal, path
 * separators, hidden-file prefixes, URI-like prefixes, percent-encoded
 * separators and invisible/bidi/control characters are all unsafe.
 */
fun isSafeDisplayName(raw: String): Boolean {
    if (raw.isBlank() || raw.length > INBOUND_MAX_NAME_LENGTH) return false
    val lower = raw.lowercase()
    if (lower.contains("..") || lower.contains('/') || lower.contains('\\')) return false
    if (lower.startsWith('.') || lower.startsWith('~')) return false
    if (lower.contains("%2e") || lower.contains("%2f") || lower.contains("%5c")) return false
    if (lower.startsWith("file:") || lower.startsWith("content:") ||
        lower.startsWith("http://") || lower.startsWith("https://")
    ) return false
    if (lower.length >= 2 && lower[0] in 'a'..'z' && lower[1] == ':') return false
    return raw.none { ch ->
        ch.isISOControl() || ch.isSurrogate() ||
            ch in '\u202A'..'\u202E' || ch in '\u2066'..'\u2069' ||
            ch in '\u200B'..'\u200F' || ch == '\uFEFF'
    }
}

/**
 * Pure entrypoint. Deterministic, single-pass precedence:
 *  1. revoked grant (flag or per-URI marker),
 *  2. unsupported action,
 *  3. malformed MIME,
 *  4. empty payload (no text and no URIs),
 *  5. negative itemCount,
 *  6. effective count (max of itemCount and uris.size) > 100,
 *  7. blank URI string, negative size, or size > 4 GiB,
 *  8. unsafe display name.
 * On success, one [ValidatedShareItem] is produced per URI; a text-only share
 * produces a single item with the fixed [TEXT_SHARE_DISPLAY_NAME] label and a
 * null URI string is never synthesised (text items carry an empty UriRef).
 */
fun validate(snapshot: ShareIntentSnapshot): ValidationResult {
    if (hasRevokedGrant(snapshot.flags) || snapshot.uris.any { it.grantRevoked }) {
        return ValidationResult.Revoked
    }
    if (snapshot.action != SHARE_ACTION_SEND && snapshot.action != SHARE_ACTION_SEND_MULTIPLE) {
        return ValidationResult.Invalid(InvalidReason.BAD_ACTION)
    }
    val category = classifyMime(snapshot.type) ?: return ValidationResult.Invalid(InvalidReason.BAD_MIME_TYPE)

    val hasText = !snapshot.text.isNullOrBlank()
    if (!hasText && snapshot.uris.isEmpty()) {
        return ValidationResult.Invalid(InvalidReason.EMPTY_PAYLOAD)
    }
    if (snapshot.itemCount < 0) {
        return ValidationResult.Invalid(InvalidReason.NEGATIVE_ITEM_COUNT)
    }
    val effectiveCount = maxOf(snapshot.itemCount, snapshot.uris.size)
    if (effectiveCount > INBOUND_MAX_ITEMS) {
        return ValidationResult.TooMany(effectiveCount, INBOUND_MAX_ITEMS)
    }

    snapshot.uris.forEachIndexed { index, uri ->
        if (uri.uriString.isBlank()) {
            return ValidationResult.Invalid(InvalidReason.EMPTY_URI)
        }
        val size = uri.sizeBytes
        if (size != null && size < 0) {
            return ValidationResult.Invalid(InvalidReason.NEGATIVE_SIZE)
        }
        if (size != null && size > INBOUND_MAX_ITEM_BYTES) {
            return ValidationResult.TooLarge(index)
        }
    }
    if (snapshot.uris.any { !isSafeDisplayName(it.displayName) }) {
        return ValidationResult.Invalid(InvalidReason.UNSAFE_DISPLAY_NAME)
    }

    val items = if (snapshot.uris.isEmpty()) {
        listOf(
            ValidatedShareItem(
                uri = UriRef("", TEXT_SHARE_DISPLAY_NAME, null, snapshot.type),
                displayName = TEXT_SHARE_DISPLAY_NAME,
                mimeCategory = category,
                sizeBytes = null,
            )
        )
    } else {
        snapshot.uris.map { uri ->
            val itemCategory = if (category == MimeCategory.WILDCARD) {
                classifyMime(uri.mimeType) ?: MimeCategory.BINARY
            } else {
                category
            }
            ValidatedShareItem(
                uri = uri,
                displayName = uri.displayName,
                mimeCategory = itemCategory,
                sizeBytes = uri.sizeBytes,
            )
        }
    }
    return ValidationResult.Valid(items)
}

/** Convenience alias for callers that prefer the fully named entrypoint. */
fun validateShareIntent(snapshot: ShareIntentSnapshot): ValidationResult = validate(snapshot)
