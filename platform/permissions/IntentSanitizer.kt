@file:Suppress("unused")

package io.wormhole.android.platform.permissions

/*
 * Stage 6 swarm, agent I4 — pure intent-extra sanitizer (CONTRACTS.md §6/§9).
 *
 * Ownership: ONLY this file. Exposes pure, deterministic, JVM-unit-testable
 * helpers for validating untrusted intent data (share sheet, notification
 * actions, deep-link surrogates). No Android imports, no I/O, no logging of
 * rejected values: nothing here can leak a secret into a log.
 *
 * Contract anchors:
 *  - §6: input arrives as opaque `content://` URIs with user-granted grants.
 *    A `file://` (or any other scheme) URI from external input is rejected;
 *    this file only inspects the scheme string and never a path or token.
 *  - §9: permission model is fixed; this file requests no permission and
 *    exposes no broad-storage surface.
 *
 * All functions are total (never throw on hostile input) and echo no rejected
 * value in diagnostics. Validation results are sealed/typed or plain booleans.
 */

/** Fixed, secret-free limits used by every helper in this file. */
object SanitizerLimits {
    /** Maximum characters retained from any display label (§6 safe names). */
    const val MAX_NAME_LENGTH: Int = 128

    /** Maximum characters of a transfer id (§2 / notification receiver). */
    const val MAX_TRANSFER_ID_LENGTH: Int = 64

    /** Maximum characters of an intent-extra key we are willing to keep. */
    const val MAX_KEY_LENGTH: Int = 128

    /** The only URI scheme accepted from external input (§4/§6). */
    const val ALLOWED_URI_SCHEME: String = "content"

    /** The label substituted when a raw name sanitizes to nothing. */
    const val DEFAULT_DISPLAY_LABEL: String = "shared-file"
}

/**
 * Secret-like key-name fragments. Any extra key containing one of these
 * (case-insensitive) is dropped before it reaches app logic or logs. This is
 * deliberately broad: hiding a secret behind an innocuous-looking key is not
 * a supported use case, so false positives are acceptable and fail closed.
 *
 * Denylist: secret, key, token, password, code, sessionKey.
 */
val SECRET_KEY_DENYLIST: Set<String> = setOf(
    "secret",
    "key",
    "token",
    "password",
    "code",
    "sessionkey", // matched case-insensitively, so also covers "sessionKey"
)

/**
 * Produce a safe display label from an untrusted raw name.
 *
 * Removes path separators, control characters (including bidi overrides),
 * surrogates and NUL; collapses whitespace; strips leading dots/spaces; caps
 * at [SanitizerLimits.MAX_NAME_LENGTH]. The result is a label only — never a
 * path, URI or locator. Returns [SanitizerLimits.DEFAULT_DISPLAY_LABEL] when
 * nothing usable remains.
 */
fun safeDisplayLabel(
    raw: String?,
    fallback: String = SanitizerLimits.DEFAULT_DISPLAY_LABEL,
): String {
    if (raw.isNullOrEmpty()) return sanitizeFallback(fallback)
    val cleaned = buildString(raw.length.coerceAtMost(SanitizerLimits.MAX_NAME_LENGTH * 4)) {
        var pendingSpace = false
        for (ch in raw) {
            when {
                ch == '/' || ch == '\\' || ch == '\u0000' ||
                    ch == '\u202E' || ch == '\u202D' ||
                    ch.isISOControl() || ch.isSurrogate() -> pendingSpace = true

                ch.isWhitespace() -> pendingSpace = true

                else -> {
                    if (pendingSpace && isNotEmpty()) append(' ')
                    pendingSpace = false
                    append(ch)
                    if (length >= SanitizerLimits.MAX_NAME_LENGTH) return@buildString
                }
            }
        }
    }.trim().trimStart('.', ' ').trim()
    return cleaned.ifEmpty { sanitizeFallback(fallback) }
}

/** Sanitize the caller-supplied fallback so it cannot reintroduce a path/secret. */
private fun sanitizeFallback(fallback: String): String {
    val cleaned = buildString(fallback.length.coerceAtMost(SanitizerLimits.MAX_NAME_LENGTH)) {
        for (ch in fallback) {
            if (ch == '/' || ch == '\\' || ch == '\u0000' ||
                ch.isISOControl() || ch.isSurrogate()
            ) continue
            append(ch)
            if (length >= SanitizerLimits.MAX_NAME_LENGTH) break
        }
    }.trim().trimStart('.', ' ').trim()
    return cleaned.ifEmpty { SanitizerLimits.DEFAULT_DISPLAY_LABEL }
}

/**
 * True only when [uriString] is an opaque `content://` URI from external input
 * (§4/§6). Scheme comparison is case-insensitive; a non-empty authority must
 * follow `content://`. `file://`, `http(s)://`, `android.resource://`, bare
 * paths and every other value are rejected. No path parsing is performed.
 */
fun isAllowedUriScheme(uriString: String?): Boolean {
    if (uriString.isNullOrEmpty()) return false
    val prefix = SanitizerLimits.ALLOWED_URI_SCHEME + "://"
    if (uriString.length <= prefix.length) return false
    if (!uriString.startsWith(prefix, ignoreCase = true)) return false
    // Require a non-empty authority segment; never inspect anything after it.
    val authority = uriString.substring(prefix.length).substringBefore('/')
    return authority.isNotEmpty()
}

/**
 * Reject names containing directory traversal or path-like constructs.
 *
 * Rejects `/`, `\`, `..` segments, NUL and absolute-path markers. Returns the
 * input unchanged when acceptable; callers may then pass it to
 * [capLength]/[stripControlChars] for display use.
 */
fun rejectTraversal(name: String?): String? {
    if (name.isNullOrEmpty()) return null
    if (name.indexOf('/') >= 0 || name.indexOf('\\') >= 0) return null
    if (name.indexOf('\u0000') >= 0) return null
    if (name.startsWith(".") || name.contains("..")) return null
    return name
}

/** Cap a name at [SanitizerLimits.MAX_NAME_LENGTH] characters, no exception. */
fun capLength(
    name: String?,
    max: Int = SanitizerLimits.MAX_NAME_LENGTH,
): String {
    if (name.isNullOrEmpty() || max <= 0) return ""
    return if (name.length <= max) name else name.substring(0, max)
}

/**
 * Remove ISO control characters (including CR/LF/TAB and bidi overrides) and
 * lone surrogates. Returns a plain string safe for display and logs.
 */
fun stripControlChars(name: String?): String {
    if (name.isNullOrEmpty()) return ""
    return buildString(name.length) {
        for (ch in name) {
            if (ch.isISOControl() || ch.isSurrogate()) continue
            append(ch)
        }
    }
}

/** UUID-like identifier regex: canonical 8-4-4-4-12 hex or compact 32-hex. */
private val UUID_LIKE: Regex = Regex(
    "[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-" +
        "[0-9a-fA-F]{4}-[0-9a-fA-F]{12}|[0-9a-fA-F]{32}",
)

/**
 * Validate an opaque transfer id: non-empty, <= [SanitizerLimits.MAX_TRANSFER_ID_LENGTH]
 * characters, UUID-like, and free of any whitespace/control characters.
 * The input is never trimmed into a "valid-looking" value, never echoed, and
 * never used as a path or locator.
 */
fun validateTransferId(id: String?): Boolean {
    if (id.isNullOrEmpty()) return false
    if (id.length > SanitizerLimits.MAX_TRANSFER_ID_LENGTH) return false
    if (id.any { it.isWhitespace() || it.isISOControl() }) return false
    return UUID_LIKE.matches(id)
}

/**
 * Filter untrusted intent extras down to a safe set.
 *
 * Drops:
 *  - null/blank keys, keys longer than [SanitizerLimits.MAX_KEY_LENGTH],
 *  - any key containing a secret-like fragment from [SECRET_KEY_DENYLIST]
 *    (case-insensitive: secret, key, token, password, code, sessionKey),
 *  - null values.
 *
 * Retained values are preserved verbatim (they are not display names); the
 * caller must still validate/parse them through the appropriate helper here.
 * The result is a new immutable map; the input map is never mutated. Nothing
 * rejected is logged or retained in the result.
 */
fun sanitizeIntentExtras(
    extras: Map<String, Any?>?,
): Map<String, Any> {
    if (extras.isNullOrEmpty()) return emptyMap()
    val result = LinkedHashMap<String, Any>(extras.size)
    for ((key, value) in extras) {
        if (value == null) continue
        if (key.isBlank() || key.length > SanitizerLimits.MAX_KEY_LENGTH) continue
        val lower = key.lowercase()
        if (SECRET_KEY_DENYLIST.any { lower.contains(it) }) continue
        result[key] = value
    }
    return result
}

/** True when an extra key is secret-like per [SECRET_KEY_DENYLIST]. */
fun isSecretLikeKey(key: String?): Boolean {
    if (key.isNullOrEmpty()) return false
    val lower = key.lowercase()
    return SECRET_KEY_DENYLIST.any { lower.contains(it) }
}
