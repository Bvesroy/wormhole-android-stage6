package com.wormhole.android.ui.receive

/**
 * Pure, offline Wormhole-code parsing / normalization for the receive flow.
 *
 * Boundary (UI/STAGE7_CONTRACT.md §0): this file has no Android, socket, crypto,
 * database or network imports. It performs *shape* validation only — it never
 * claims wordlist membership, never contacts a mailbox, and never logs or
 * interpolates the submitted code into a message.
 *
 * Collision note: the code-entry screen (D1, same package) already owns the
 * sealed interface `CodeValidation` and `validateWormholeCode(...)`. To keep a
 * single source of truth and avoid duplicate declarations, this file exposes
 * complementary, distinctly-named helpers used by [ReceiveViewModel]:
 *  - [WormholeCodeParser.parse] — safe nameplate/rest decomposition.
 *  - [CodeInputNormalizer.normalize] — paste / scan text normalization.
 *  - [CodeValidationMessage] — fixed, secret-free error strings.
 *
 * Secret-safety: no function here takes a logger, emits a platform event, or
 * includes the raw input in any returned [CodeValidationMessage]. Returned
 * [ParsedWormholeCode] fields are the *normalized* display form only; callers
 * must still treat them as sensitive and must not log them.
 */

/** Fixed, secret-free validation messages. Never contains user input. */
object CodeValidationMessage {
    const val EMPTY = "Enter the code your sender shared with you."
    const val CHARACTERS = "Codes use lowercase letters, numbers and hyphens only."
    const val STRUCTURE = "Use the full code, like 7-prefix-suffix."
    const val NAMEPLATE = "The number at the start of the code must be digits."
    const val WORDS = "A code needs two to four complete words after the number."
    const val TOO_LONG = "That code is too long. Check it with the sender."
}

/**
 * Result of parsing a Magic Wormhole code of the canonical shape
 * `nameplate-word-word[...]` (CONTRACTS §8 / UI grammar from D1).
 */
sealed interface CodeParseResult {
    data class Ok(val code: ParsedWormholeCode) : CodeParseResult
    data class Rejected(val message: String) : CodeParseResult
}

/**
 * Normalized, non-secret representation of a typed/pasted/scanned code.
 * [nameplate] is 1–5 digits; [rest] is the hyphen-joined word tail.
 */
data class ParsedWormholeCode(
    val nameplate: String,
    val rest: String,
) {
    /** Canonical display form (e.g. "7-prefix-suffix"). Treat as sensitive. */
    val canonical: String get() = "$nameplate-$rest"
}

/** Pure normalization of clipboard / QR / IME input. No I/O, no logging. */
object CodeInputNormalizer {

    /**
     * Trim surrounding whitespace, collapse internal whitespace runs, and fold
     * common paste artifacts:
     *  - Unicode dashes (en/em/minus) -> ASCII hyphen
     *  - full-width digits -> ASCII digits
     *  - smart quotes -> removed
     *  - "wormhole:" protocol prefix -> stripped (deep-link form)
     *  - case folded to lowercase (Wormhole codes are lowercase by grammar)
     *
     * The result is still only a *candidate*; callers must validate it with
     * [WormholeCodeParser.parse] (or D1's `validateWormholeCode`) before use.
     */
    fun normalize(raw: String): String = raw
        .trim()
        .replace('\u2013', '-') // en dash
        .replace('\u2014', '-') // em dash
        .replace('\u2212', '-') // minus sign
        .replace('\u2018', '\'')
        .replace('\u2019', '\'')
        .replace('\u201C', '"')
        .replace('\u201D', '"')
        .replace(Regex("\\s+"), "")
        .replace(Regex("^wormhole:", RegexOption.IGNORE_CASE), "")
        .lowercase()
        .map { ch ->
            when (ch) {
                in '\uFF10'..'\uFF19' -> ('0'.code + (ch.code - '\uFF10'.code)).toChar()
                else -> ch
            }
        }
        .joinToString("")
}

/** Pure grammar parser for the normalized code. Shape only, no network. */
object WormholeCodeParser {

    private const val MAX_NAMEPLATE_DIGITS = 5
    private const val MAX_WORD_LENGTH = 32
    private const val MIN_WORDS = 2
    private const val MAX_WORDS = 4

    /**
     * Parse a normalized code. Returns a fixed [CodeValidationMessage] on
     * rejection — the raw input is never echoed, logged or interpolated.
     */
    fun parse(normalized: String): CodeParseResult {
        if (normalized.isEmpty()) return CodeParseResult.Rejected(CodeValidationMessage.EMPTY)
        if (normalized.length > 160) return CodeParseResult.Rejected(CodeValidationMessage.TOO_LONG)
        if (!normalized.all { it.isDigit() || it == '-' || it in 'a'..'z' }) {
            return CodeParseResult.Rejected(CodeValidationMessage.CHARACTERS)
        }

        val parts = normalized.split('-')
        if (parts.size < MIN_WORDS + 1 || parts.size > MAX_WORDS + 1) {
            return CodeParseResult.Rejected(CodeValidationMessage.STRUCTURE)
        }
        val nameplate = parts[0]
        if (nameplate.isEmpty() || nameplate.length > MAX_NAMEPLATE_DIGITS || !nameplate.all { it.isDigit() }) {
            return CodeParseResult.Rejected(CodeValidationMessage.NAMEPLATE)
        }
        val words = parts.drop(1)
        if (words.any { it.isEmpty() || it.length > MAX_WORD_LENGTH }) {
            return CodeParseResult.Rejected(CodeValidationMessage.WORDS)
        }
        return CodeParseResult.Ok(ParsedWormholeCode(nameplate, words.joinToString("-")))
    }

    /** Convenience: normalize then parse in one pure call. */
    fun parseInput(raw: String): CodeParseResult = parse(CodeInputNormalizer.normalize(raw))
}

/** Maps a parser rejection into D1's secret-free `CodeValidation.Invalid`. */
internal fun CodeParseResult.asCodeValidation(): CodeValidation = when (this) {
    is CodeParseResult.Ok -> CodeValidation.Valid
    is CodeParseResult.Rejected -> CodeValidation.Invalid(message)
}
