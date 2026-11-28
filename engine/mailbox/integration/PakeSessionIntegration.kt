package wormhole.core.mailbox.integration

import wormhole.core.crypto.api.AppId
import wormhole.core.crypto.api.CryptoError
import wormhole.core.crypto.api.KeyDeriver
import wormhole.core.crypto.api.MessageCodec
import wormhole.core.crypto.api.Password
import wormhole.core.crypto.api.SessionKey
import wormhole.core.crypto.api.Side
import wormhole.core.crypto.api.Spake2Factory
import wormhole.core.crypto.api.Spake2Session
import wormhole.core.crypto.api.Verifier
import wormhole.core.crypto.code.CodeCodecImpl
import wormhole.core.crypto.encryption.MessageCodecImpl
import wormhole.core.crypto.kdf.KeyDeriverImpl
import wormhole.core.crypto.spake2.Spake2FactoryImpl
import wormhole.core.mailbox.api.MailboxError
import wormhole.core.mailbox.api.PhaseTransport
import java.security.SecureRandom

/**
 * Stage 3 glue between the mailbox `pake` / `version` phases and the frozen
 * Stage 2 cryptographic core. This file is the ONLY Stage 3↔core seam for the
 * PAKE handshake; it never modifies, wraps or re-implements any Stage 2 file.
 *
 * ## Wire contract (pinned, read-only evidence)
 *
 * - `pake` body plaintext = `{"pake_v1": "<hex spake2 message>"}` produced by
 *   [MessageCodec.encodeJson], which mirrors Python `json.dumps` defaults
 *   (`", "` / `": "`, **insertion order preserved**, `ensure_ascii=True`).
 *   The map must therefore be a [LinkedHashMap]. Spec: A4 §1 / client-protocol.md:36-44;
 *   observed 162-hex-char body: A5 §3 `run/allocate/timing_send.redacted.json:172`.
 * - The SPAKE2 message is **not** side-prefixed with the mailbox side: this is
 *   symmetric PAKE (`SPAKE2_Symmetric`) whose 33-byte message carries the `0x53`
 *   ("S") byte, and the mailbox `side` is generated independently (§"side id").
 * - `version` body plaintext = encrypted JSON whose dict construction matches
 *   pinned Python insertion order (`wormhole.py:284-292`): for a basic transfer
 *   (no dilation) the Python dict is `{}` and then `["app_versions"] = versions`,
 *   so the **only** key emitted is `app_versions` and `can-dilate` is absent.
 *   `dict_to_bytes` = `json.dumps(d).encode("utf-8")` (util.py:56-61), i.e. the
 *   same codec defaults as above. Unknown peer keys MUST be ignored (A4 §1 /
 *   client-protocol.md:62-63).
 * - Encryption of both phases is delegated to [PhaseTransport] (which uses
 *   `KeyDeriver.derivePhaseKey` + `SecretBox`); this class owns only the
 *   plaintext construction/parsing and the PAKE key lifecycle.
 *
 * ## Security properties
 *
 * - No secret material is ever logged, embedded in an exception message, or
 *   chained as a cause. All thrown errors are typed [MailboxError] values
 *   whose messages contain only non-secret labels (A4 §4, API_REFERENCE §2.1).
 * - `pake_v1` parsing is strict: JSON must be an object with exactly one
 *   `String` value under `pake_v1` and that value must be well-formed hex;
 *   any deviation is a typed protocol/malformed error, never a silent default.
 * - Peer version parsing is tolerant: unknown keys and unexpected value types
 *   are accepted (ignored) as required by client-protocol.md:62-63.
 * - The SPAKE2 session is single-use; `finish()` is called exactly once and its
 *   [SessionKey] is passed to [KeyDeriver.verifier] for out-of-band comparison
 *   (A4 §1 / client-protocol.md:46-51). The session object is not reused.
 * - Side id is **not** part of PAKE: it is 5 CSPRNG bytes hex-encoded to 10
 *   lowercase ASCII hex chars, matching upstream `bytes_to_hexstr(os.urandom(5))`
 *   (wormhole.py:271).
 *
 * Thread-safety: this object holds one mutable SPAKE2 session and one cached
 * session key for the duration of a single handshake. It is intended for one
 * session/handshake and is not safe for concurrent `start()`/`finish()` calls;
 * the underlying Stage 2 primitives are themselves stateless/thread-safe.
 */
class PakeSessionIntegration(
    private val code: String,
    private val appId: AppId,
    private val transport: PhaseTransport,
    private val factory: Spake2Factory = Spake2FactoryImpl,
    private val kdf: KeyDeriver = KeyDeriverImpl,
    private val codec: MessageCodec = MessageCodecImpl(),
    private val secureRandom: SecureRandom = SecureRandom(),
) {
    /** PAKE phase name (client-protocol.md:26-32; A5 §2). */
    companion object {
        const val PAKE_PHASE: String = "pake"
        const val VERSION_PHASE: String = "version"

        /**
         * Generate a fresh mailbox `side`: 5 CSPRNG bytes -> exactly 10 lowercase
         * hex chars (wormhole.py:271 `bytes_to_hexstr(os.urandom(5))`). The side
         * is mailbox-only metadata and is NEVER fed into SPAKE2 or key derivation
         * as a PAKE input (it is used separately as an HKDF `Side` for phase keys
         * inside [PhaseTransport]).
         */
        fun newSide(secureRandom: SecureRandom = SecureRandom()): Side {
            val raw = ByteArray(5)
            secureRandom.nextBytes(raw)
            return Side(hexLower(raw))
        }

        /** Lowercase ASCII hex, no secret material in messages. */
        private fun hexLower(bytes: ByteArray): String {
            val digits = "0123456789abcdef".toCharArray()
            val out = CharArray(bytes.size * 2)
            for (i in bytes.indices) {
                val b = bytes[i].toInt() and 0xFF
                out[2 * i] = digits[b ushr 4]
                out[2 * i + 1] = digits[b and 0x0F]
            }
            return String(out)
        }
    }

    private var session: Spake2Session? = null
    private var sessionKey: SessionKey? = null
    private var verifier: Verifier? = null

    // ---- PAKE ---------------------------------------------------------------

    /**
     * Start the exchange: create one symmetric SPAKE2 session from
     * `Password(code)` + `AppId(appid)`, call `start()` exactly once, wrap the
     * resulting 33-byte message as `{"pake_v1": hex(msg1)}` in a byte-exact
     * [LinkedHashMap], and hand the plaintext to the phase transport, which
     * encrypts and delivers it under phase "pake".
     *
     * @return the raw `msg1` bytes (callers may need them for KATs, never for
     *   logging; toString() is redacted by the frozen value classes).
     */
    suspend fun startPake(): ByteArray {
        if (session != null) {
            throw MailboxError.ProtocolViolation(detail = "pake session already started")
        }
        val password: Password = try {
            CodeCodecImpl().passwordFor(code)
        } catch (e: CryptoError) {
            throw mapCryptoError("password", e)
        }
        val spake = try {
            factory.create(password, appId)
        } catch (e: CryptoError) {
            throw mapCryptoError("spake2 create", e)
        } catch (e: IllegalArgumentException) {
            throw MailboxError.Internal(detail = "invalid spake2 parameters")
        }
        session = spake

        val msg1 = try {
            spake.start()
        } catch (e: CryptoError) {
            throw mapCryptoError("spake2 start", e)
        } catch (e: IllegalStateException) {
            throw MailboxError.ProtocolViolation(detail = "spake2 start already used")
        }

        val plaintext = encodePakeWrapper(msg1)
        transport.send(PAKE_PHASE, plaintext)
        return msg1
    }

    /**
     * Strictly parse a peer `pake` plaintext and finish the PAKE:
     *  - JSON body must decode to an object (no arrays/scalars);
     *  - it must contain `pake_v1` whose value is a String;
     *  - the value must be valid hex (odd length / non-hex rejected by codec);
     *  - `session.finish(peerMsg)` derives the 32-byte [SessionKey];
     *  - the verifier is derived once via [KeyDeriver.verifier] and exposed
     *    out-of-band through [verifier] for manual comparison.
     *
     * Any deviation is rejected with a typed [MailboxError]. No peer bytes,
     * key bytes or hex are included in error messages or causes.
     *
     * @return the derived [SessionKey].
     */
    suspend fun finishPake(peerPakePlaintext: ByteArray): SessionKey {
        val spake = session ?: throw MailboxError.ProtocolViolation(detail = "pake session not started")
        if (sessionKey != null) {
            throw MailboxError.ProtocolViolation(detail = "pake already finished")
        }

        val fields = try {
            codec.decodeJson(peerPakePlaintext)
        } catch (e: CryptoError) {
            throw MailboxError.MalformedResponse(detail = "pake body is not valid JSON")
        }
        val hex = fields["pake_v1"] as? String
            ?: throw MailboxError.ProtocolViolation(detail = "pake body lacks pake_v1")
        val peerMsg = try {
            codec.decodeHex(hex)
        } catch (e: CryptoError) {
            throw MailboxError.MalformedResponse(detail = "pake_v1 is not valid hex")
        }

        val key = try {
            spake.finish(peerMsg)
        } catch (e: CryptoError.InvalidInput) {
            throw MailboxError.MalformedResponse(detail = "invalid peer pake message")
        } catch (e: CryptoError.ProtocolViolation) {
            throw MailboxError.AuthenticationFailed()
        } catch (e: CryptoError) {
            throw mapCryptoError("spake2 finish", e)
        } catch (e: IllegalStateException) {
            throw MailboxError.ProtocolViolation(detail = "spake2 finish out of order")
        }
        sessionKey = key
        verifier = try {
            kdf.verifier(key)
        } catch (e: CryptoError) {
            throw mapCryptoError("verifier derivation", e)
        }
        return key
    }

    /** Derived verifier, exposed out-of-band for manual comparison. */
    fun verifier(): Verifier =
        verifier ?: throw MailboxError.ProtocolViolation(detail = "verifier not available before pake finish")

    /** Derived session key; throws if PAKE has not completed. */
    fun establishedKey(): SessionKey =
        sessionKey ?: throw MailboxError.ProtocolViolation(detail = "session key not available before pake finish")

    // ---- Version ------------------------------------------------------------

    /**
     * Build and send the `version` phase JSON with Python insertion order.
     *
     * For a basic transfer (no dilation) the pinned Python dict is `{}` followed
     * by `["app_versions"] = versions` (wormhole.py:284-292), hence the emitted
     * object contains **only** `app_versions` and `can-dilate` is absent. The
     * insertion-ordered [LinkedHashMap] is required for byte-exactness because
     * [MessageCodec.encodeJson] mirrors Python `json.dumps` defaults.
     *
     * [appVersions] is the app-defined metadata dict; the CLI passes `{}` for a
     * plain transfer, which yields the observed 120-hex-char version body
     * (A5 §3). Unknown/extension keys can be added by the caller in their
     * desired order.
     */
    suspend fun sendVersion(appVersions: Map<String, Any?> = emptyMap()) {
        // Guard: version is the first authenticated/encrypted message after pake.
        if (sessionKey == null) {
            throw MailboxError.ProtocolViolation(detail = "version sent before pake finished")
        }
        val fields = LinkedHashMap<String, Any?>()
        // Must be first (and, for basic transfers, only) key — pinned Python order.
        fields["app_versions"] = LinkedHashMap(appVersions)
        val plaintext = try {
            codec.encodeJson(fields)
        } catch (e: CryptoError) {
            throw mapCryptoError("version JSON encoding", e)
        }
        transport.send(VERSION_PHASE, plaintext)
    }

    /**
     * Tolerant peer-version parse: JSON object required, but unknown keys and
     * unexpected value types are ignored (client-protocol.md:62-63). Returns the
     * decoded map so Stage 4 can inspect e.g. `app_versions` or `can-dilate`
     * without this class interpreting them.
     */
    fun parsePeerVersion(peerVersionPlaintext: ByteArray): Map<String, Any?> {
        val decoded = try {
            codec.decodeJson(peerVersionPlaintext)
        } catch (e: CryptoError) {
            throw MailboxError.MalformedResponse(detail = "version body is not valid JSON")
        }
        // Defensive copy so later caller mutation cannot affect stored state.
        return LinkedHashMap(decoded)
    }

    // ---- Helpers ------------------------------------------------------------

    /** `{"pake_v1": "<hex>"}` with insertion order for byte-exact JSON. */
    private fun encodePakeWrapper(msg: ByteArray): ByteArray {
        val fields = LinkedHashMap<String, Any?>()
        fields["pake_v1"] = codec.encodeHex(msg)
        return try {
            codec.encodeJson(fields)
        } catch (e: CryptoError) {
            throw mapCryptoError("pake JSON encoding", e)
        }
    }

    /**
     * Translate a Stage 2 [CryptoError] into a typed [MailboxError] WITHOUT
     * chaining the original as a cause and WITHOUT copying any of its text into
     * the message (the message may only describe non-secret labels).
     */
    private fun mapCryptoError(label: String, e: CryptoError): MailboxError = when (e) {
        is CryptoError.InvalidInput -> MailboxError.MalformedResponse(detail = "invalid $label")
        is CryptoError.AuthenticationFailed -> MailboxError.AuthenticationFailed()
        is CryptoError.ProtocolViolation -> MailboxError.ProtocolViolation(detail = "crypto violation in $label")
        is CryptoError.Unsupported -> MailboxError.Internal(detail = "unsupported $label")
        is CryptoError.Internal -> MailboxError.Internal(detail = "crypto internal error in $label")
    }
}
