package wormhole.core.crypto.transit

import wormhole.core.crypto.api.KeyDeriver
import wormhole.core.crypto.api.SecretBox
import wormhole.core.crypto.api.SessionKey
import wormhole.core.crypto.api.TransitCrypto
import wormhole.core.crypto.api.TransitCryptoFactory
import wormhole.core.crypto.encryption.SecretBoxImpl
import wormhole.core.crypto.kdf.KeyDeriverImpl

/**
 * Production factory for per-connection transit record crypto.
 *
 * Closes the gap flagged by J1/J2: `TransitCryptoFactory` was declared in the
 * frozen API but had no implementing class. Each [create] call returns a fresh,
 * independent [TransitCrypto] bound to the supplied transit key and role, so
 * Stage 3 can allocate ONE instance per winning connection (a `TransitCrypto`
 * holds sequence counters and must never be shared across sockets).
 *
 * ## Dependencies (no DI container exists in this core)
 *  - [KeyDeriver]: defaults to [KeyDeriverImpl] (BC/platform-free pure Kotlin,
 *    RFC5869 HKDF-SHA256, zero salt; record keys derived from the already-
 *    derived transit key, whose BUG339 `appid+"/transit-key"` derivation is
 *    performed by the caller before `create`).
 *  - [SecretBox]: defaults to [SecretBoxImpl] (BC 1.87 lightweight
 *    XSalsa20-Poly1305, **tag-first** `nonce||tag||ciphertext` per
 *    `artifacts/layout_arbitration.md`; no Android imports).
 *
 * Override both with [createWith] for JVM KATs/differential tests, mirroring
 * `Spake2FactoryImpl.createWithEntropySource`.
 *
 * Thread-safety: stateless and safe for concurrent use; it holds no mutable
 * state. The returned instances guard their own counters with `@Synchronized`.
 * No secrets are logged or stored in this object.
 */
object TransitCryptoFactoryImpl : TransitCryptoFactory {

    /** Production path using the frozen core implementations. */
    override fun create(transitKey: SessionKey, isSender: Boolean): TransitCrypto =
        createWith(transitKey, isSender, KeyDeriverImpl, SecretBoxImpl())

    /**
     * Injectable path for tests or a Stage 3-provided primitive/DI graph.
     * The [keyDeriver] must implement the frozen HKDF purpose strings and the
     * [box] must use the arbitrated tag-first SecretBox layout for wire interop.
     */
    fun createWith(
        transitKey: SessionKey,
        isSender: Boolean,
        keyDeriver: KeyDeriver,
        box: SecretBox,
    ): TransitCrypto = TransitCryptoImpl(
        keyDeriver = keyDeriver,
        box = box,
        transitKey = transitKey,
        isSender = isSender,
    )
}
