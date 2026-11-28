package wormhole.core.crypto.api

/**
 * Frozen Stage 2 integration contract for the Wormhole cryptographic core.
 * All byte encodings are explicit; implementers must not change signatures
 * without integration-lead approval (see kotlin-protocol-integration skill).
 */

/** Error model: sealed, no secret material in messages or causes. */
sealed class CryptoError(message: String) : Exception(message) {
    class InvalidInput(what: String) : CryptoError("invalid input: $what")
    class AuthenticationFailed(what: String) : CryptoError("authentication failed: $what")
    class ProtocolViolation(what: String) : CryptoError("protocol violation: $what")
    class Unsupported(what: String) : CryptoError("unsupported: $what")
    class Internal(what: String) : CryptoError("internal error: $what")
}

/** Result wrapper for explicit failure handling. */
sealed class CryptoResult<out T> {
    data class Success<T>(val value: T) : CryptoResult<T>()
    data class Failure(val error: CryptoError) : CryptoResult<Nothing>()
}

/**
 * Byte-encoded values with explicit length contracts.
 * SECURITY (J3 finding): value classes wrapping ByteArray do NOT copy the array
 * and auto-generated toString() prints its bytes. Callers MUST treat wrapped
 * arrays as secret-bearing: never log these values, prefer copy-on-construction
 * at trust boundaries, and zero caller buffers when feasible. Kotlin/JVM cannot
 * guarantee erasure of immutable string/array copies — see KNOWN_LIMITATIONS.md.
 */
@JvmInline
value class Password(val bytes: ByteArray) {
    override fun toString(): String = "Password(<redacted ${bytes.size} bytes>)"
}
@JvmInline
value class AppId(val value: String)
@JvmInline
value class SessionKey(val bytes: ByteArray) {
    init { require(bytes.size == 32) { "session key must be 32 bytes" } }
    override fun toString(): String = "SessionKey(<redacted>)"
}
@JvmInline
value class Verifier(val bytes: ByteArray) {
    override fun toString(): String = "Verifier(<redacted ${bytes.size} bytes>)"
}
@JvmInline
value class Side(val value: String)
@JvmInline
value class Phase(val value: String)

/** SPAKE2 symmetric session: both peers use identical construction. */
interface Spake2Session {
    fun start(): ByteArray           // 33-byte side-prefixed message
    fun finish(peerMessage: ByteArray): SessionKey
    companion object
}

interface Spake2Factory {
    fun create(password: Password, idSymmetric: AppId): Spake2Session
}

/** Code parsing/encoding and password derivation. */
interface CodeCodec {
    fun normalize(input: String): String          // NFC
    fun parse(code: String): ParsedCode
    fun validate(code: String): Boolean
    fun passwordFor(code: String): Password       // NFC UTF-8 of full code
    fun format(nameplate: String, words: List<String>): String
}

data class ParsedCode(val nameplate: String, val words: List<String>)

/** Key derivation with typed purposes to prevent cross-purpose reuse. */
interface KeyDeriver {
    fun deriveKey(ikm: SessionKey, purpose: KeyPurpose, length: Int = 32): ByteArray
    fun derivePhaseKey(key: SessionKey, side: Side, phase: Phase): ByteArray
    fun verifier(key: SessionKey): Verifier
    fun transitKey(key: SessionKey, appId: AppId): SessionKey
    fun transitId(key: SessionKey, role: TransitRole): String   // 64 hex chars
    fun transitRelayToken(key: SessionKey): String              // 64 hex chars
    fun transitRecordKey(key: SessionKey, direction: Direction): ByteArray
}

enum class KeyPurpose(val bytes: ByteArray) {
    VERIFIER("wormhole:verifier".toByteArray()),
    TRANSIT_SENDER("transit_sender".toByteArray()),
    TRANSIT_RECEIVER("transit_receiver".toByteArray()),
    TRANSIT_RELAY_TOKEN("transit_relay_token".toByteArray()),
    TRANSIT_RECORD_SENDER("transit_record_sender_key".toByteArray()),
    TRANSIT_RECORD_RECEIVER("transit_record_receiver_key".toByteArray())
}

enum class TransitRole { SENDER, RECEIVER }
enum class Direction { SEND, RECEIVE }

/** Authenticated encryption: never returns unauthenticated plaintext. */
interface SecretBox {
    fun encrypt(key: ByteArray, plaintext: ByteArray): ByteArray   // nonce||ct||tag
    fun encryptWithNonce(key: ByteArray, nonce: ByteArray, plaintext: ByteArray): ByteArray
    fun decrypt(key: ByteArray, boxed: ByteArray): ByteArray
    companion object { const val KEY_SIZE = 32; const val NONCE_SIZE = 24; const val TAG_SIZE = 16 }
}

/** Message serialization/deserialization for mailbox phases. */
interface MessageCodec {
    fun encodeJson(fields: Map<String, Any?>): ByteArray
    fun decodeJson(bytes: ByteArray): Map<String, Any?>
    fun encodeHex(bytes: ByteArray): String
    fun decodeHex(hex: String): ByteArray
}

/** Transit record framing and sequence state. */
interface TransitCrypto {
    fun recordKey(direction: Direction): ByteArray
    fun encryptRecord(plaintext: ByteArray): ByteArray   // 4-hex-length + nonce24 + ct + tag
    fun decryptRecord(framed: ByteArray): ByteArray
    fun expectedReceiveNonce(): Long
    fun reset()
}

/** Factory for transit crypto bound to a session. */
interface TransitCryptoFactory {
    fun create(transitKey: SessionKey, isSender: Boolean): TransitCrypto
}
