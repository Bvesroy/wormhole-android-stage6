package tests.notifications

/**
 * Pure, JVM-only reference implementation of the notification no-secret boundary
 * described in ANDROID/NOTIFICATION_ARCHITECTURE.md §7 (CONTRACTS.md §5 line 85:
 * "no secrets/file content in text or extras"). No Android imports.
 *
 * Strategy: normalize control characters to spaces, clip length, then reject any
 * candidate that still looks like a path/URI/secret-like token by returning a fixed
 * generic label. Rejection is fail-closed: never echo the rejected input.
 */
object SafeTitle {
    const val MAX_TITLE_LENGTH = 120
    const val MAX_BODY_LENGTH = 200
    const val FALLBACK = "Transfer update"

    // Conservative token patterns. These deliberately over-reject rather than leak.
    private val ABSOLUTE_PATH = Regex("""(^|[\s=(])(/|~/)""")
    private val WINDOWS_PATH = Regex("""(?i)^[a-z]:[\\/]""")
    private val URI_SCHEME = Regex("""(?i)^[a-z][a-z0-9+.-]*://""")
    private val KEY_VALUE_SECRET = Regex("""(?i)\b(pass(word)?|token|secret|code|cookie|api[_-]?key)\s*[:=]""")
    private val LONG_HEX = Regex("""(?i)\b[0-9a-f]{16,}\b""")
    private val LONG_BASE64 = Regex("""\b[A-Za-z0-9+/]{24,}={0,2}\b""")
    private val UUID_LIKE = Regex(
        """\b[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}\b""",
    )

    /** Replace all C0/C1 controls (including \n \r \t DEL) with a single space. */
    fun stripControlChars(input: String): String = buildString(input.length) {
        input.forEach { ch ->
            val code = ch.code
            val isControl = code in 0x00..0x1F || code in 0x7F..0x9F
            append(if (isControl) ' ' else ch)
        }
    }

    /** True when the already-normalized string still looks like a path or secret. */
    fun looksLikePathOrSecret(normalized: String): Boolean =
        ABSOLUTE_PATH.containsMatchIn(normalized) ||
            WINDOWS_PATH.containsMatchIn(normalized) ||
            URI_SCHEME.containsMatchIn(normalized) ||
            KEY_VALUE_SECRET.containsMatchIn(normalized) ||
            LONG_HEX.containsMatchIn(normalized) ||
            LONG_BASE64.containsMatchIn(normalized) ||
            UUID_LIKE.containsMatchIn(normalized)

    /**
     * Sanitize a title for direct rendering in a notification. Always returns a
     * bounded, control-free, secret-free string; unsafe candidates map to [FALLBACK].
     */
    fun sanitizeTitle(raw: String, maxLength: Int = MAX_TITLE_LENGTH): String {
        require(maxLength > 0) { "maxLength must be positive" }
        val normalized = stripControlChars(raw).trim().take(maxLength)
        if (normalized.isEmpty() || looksLikePathOrSecret(normalized)) return FALLBACK
        return normalized
    }

    /** Same contract as [sanitizeTitle] for the longer notification body. */
    fun sanitizeBody(raw: String): String = sanitizeTitle(raw, MAX_BODY_LENGTH)
}
