package wormhole.core.crypto.code

import wormhole.core.crypto.api.CodeCodec
import wormhole.core.crypto.api.CryptoError
import wormhole.core.crypto.api.ParsedCode
import wormhole.core.crypto.api.Password
import java.text.Normalizer

/**
 * Exact Stage 2 reimplementation of upstream code processing at pinned
 * `e2c3f35` (see `notes2/team_a/A2_code_revalidation.md`).
 *
 * All behavior is derived verbatim from:
 *   - `upstream/magic-wormhole/src/wormhole/_code.py:10-14`  (`validate_code`)
 *   - `upstream/magic-wormhole/src/wormhole/_nameplate.py:12-15` (`validate_nameplate`)
 *   - `upstream/magic-wormhole/src/wormhole/util.py:1,4,32-33` (`to_bytes`)
 *   - `upstream/magic-wormhole/src/wormhole/_key.py:9,13-14` (SPAKE2 password)
 *   - `upstream/magic-wormhole/src/wormhole/_allocator.py:74-78` (`format`)
 *
 * Grammar note (A2 §1): there is NO fixed word count in the parser/validator.
 * Code is `<nameplate>-<words>`; `validate_code` splits on the first '-' and
 * validates only `code.split("-", 2)[0]`. Any number of '-' segments (including
 * zero, `"1"`, and empty trailing words, `"0-"`) is accepted. The generator
 * default is 2 words; E1's 3-word codes were user-supplied or `allocate_code(3)`.
 * No word membership test, no case folding, no trimming, no 40-digit cap.
 *
 * Known-answer tests (verbatim expectations):
 * Upstream `test/test_wormhole.py:497-530`:
 *   set_code("4 oops spaces")      -> KeyFormatError "Code '4 oops spaces' contains spaces."
 *   set_code(" 4-oops-space")      -> KeyFormatError "Code ' 4-oops-space' contains spaces."
 *   set_code("four-oops-space")    -> KeyFormatError "Nameplate 'four' must be numeric, with no spaces."
 * Upstream `test/test_machines.py:333-361,658-673`:
 *   set_code("1-code ")            -> "Code '1-code ' contains spaces."
 *   set_code(" 1-code")            -> "Code ' 1-code' contains spaces."
 *   set_code("code-code")          -> "Nameplate 'code' must be numeric, with no spaces."
 *   set_nameplate(" 1")            -> "Nameplate ' 1' must be numeric, with no spaces."
 *   set_nameplate("one")           -> "Nameplate 'one' must be numeric, with no spaces."
 * E1 negative (`experiments/e1/e2e/badcode/send.stderr`, RC=1):
 *   --code e1-test-code-bad        -> "Nameplate 'e1' must be numeric, with no spaces."
 * Accepted (A2 §5, direct execution at pinned tree):
 *   "1-code", "1-code-extra", "1-code--x", "123-purple-elephant", "1", "0-",
 *   "1-code\t", "1-code\n", "1-Ä", "1-CODE", "١٢-code" (Unicode decimal digits).
 * NFC vector `test/test_util.py:9-17`:
 *   to_bytes("abc") == "abc"; to_bytes(A+"bc") == C3 A4 62 63
 *   to_bytes("A\u030a") == to_bytes("\u00c5") == C3 85
 * Case sensitivity (`test_wormhole.py:542-545`): "123-foo" vs "123-NOT" -> different PAKE
 * passwords (WrongPasswordError); no case folding of entered code.
 */
class CodeCodecImpl : CodeCodec {

    /**
     * NFC normalization only (`unicodedata.normalize("NFC", u)`), no NFKD,
     * no case folding. `java.text.Normalizer` is the JDK equivalent.
     */
    override fun normalize(input: String): String =
        Normalizer.normalize(input, Normalizer.Form.NFC)

    /**
     * Throws [CryptoError.InvalidInput] with the exact upstream message:
     *   "invalid input: Code '<code>' contains spaces."
     * or "invalid input: Nameplate '<nameplate>' must be numeric, with no spaces."
     *
     * The error model wraps messages with the "invalid input: " prefix per
     * `CryptoApi.kt:11`; callers needing the bare upstream string can use
     * `spaceError`/`nameplateError` helpers below. No state is mutated on failure.
     */
    private fun requireValidCode(code: String) {
        // _code.py:11-12: only literal ASCII space U+0020 is checked.
        if (' ' in code) {
            throw CryptoError.InvalidInput(spaceMessage(code))
        }
        // _code.py:13: split at first '-', maxsplit=2 -> first segment only.
        val nameplate = code.split('-', limit = 3).first()
        // _nameplate.py:12-15: re.search(r'^\d+$', nameplate). Python's \d
        // is Unicode-aware; Kotlin's Char.isDigit() matches Unicode Nd too.
        // Empty string fails; no trimming of tabs/newlines.
        if (nameplate.isEmpty() || !nameplate.all { it.isDigit() }) {
            throw CryptoError.InvalidInput(nameplateMessage(nameplate))
        }
    }

    /** Bare upstream messages, kept exact for interop/logging. */
    fun spaceMessage(code: String): String = "Code '$code' contains spaces."

    fun nameplateMessage(nameplate: String): String =
        "Nameplate '$nameplate' must be numeric, with no spaces."

    /**
     * Parse a valid code into its nameplate and remaining words.
     * Mirrors `do_set_code` (`_code.py:88-92`): nameplate = first '-' segment;
     * words = all remaining segments verbatim (may be empty, arbitrary count).
     * The code is NOT normalized or case-folded here — parsing is on the raw
     * entered string. NFC is applied only for password derivation.
     */
    override fun parse(code: String): ParsedCode {
        requireValidCode(code)
        val parts = code.split('-', limit = 2)
        val nameplate = parts[0]
        val words = if (parts.size == 2) parts[1].split('-') else emptyList()
        return ParsedCode(nameplate, words)
    }

    /** True iff [requireValidCode] does not throw; no side effects. */
    override fun validate(code: String): Boolean = try {
        requireValidCode(code)
        true
    } catch (_: CryptoError.InvalidInput) {
        false
    }

    /**
     * Password is NFC UTF-8 bytes of the FULL code string (nameplate + all
     * hyphens + words), per `util.to_bytes` and `_key.py:183-190`.
     * No case folding, no NFKD, no trimming.
     */
    override fun passwordFor(code: String): Password =
        Password(normalize(code).toByteArray(Charsets.UTF_8))

    /**
     * Format an allocated code: `nameplate + "-" + words.joinToString("-")`.
     * This is `Allocator.build_and_notify` (`_allocator.py:74-78`), where the
     * words came from `PGPWordList.choose_words(length)` (joined by '-').
     * Allocation itself (mailbox exchange, CSPRNG, word count choice) is a
     * separate layer and is intentionally NOT implemented here.
     */
    override fun format(nameplate: String, words: List<String>): String =
        nameplate + "-" + words.joinToString("-")
}
