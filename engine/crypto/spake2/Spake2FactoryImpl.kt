package wormhole.core.crypto.spake2

import wormhole.core.crypto.api.AppId
import wormhole.core.crypto.api.Password
import wormhole.core.crypto.api.Spake2Factory
import wormhole.core.crypto.api.Spake2Session

/**
 * Production factory for symmetric SPAKE2 sessions.
 *
 * Each `create()` yields a fresh, independent session. The password and app id
 * are copied at creation time so later mutation of the caller's arrays cannot
 * change a live session. NFC normalization follows
 * `upstream/magic-wormhole/src/wormhole/util.py:32-33` (`to_bytes(u)` =
 * `unicodedata.normalize("NFC", u).encode("utf-8")`), confirmed by A1 §6 for
 * both password (the full code string) and appid.
 *
 * Thread-safety: this factory is stateless and safe for concurrent use. Each
 * returned [Spake2Session] guards its own single-use `start()`/`finish()`
 * state with `@Synchronized`. No secrets are logged.
 *
 * ## Deterministic test hook (H1 oracle)
 *
 * The frozen [Spake2Factory] interface is unchanged. For KATs, use
 * [createWithEntropySource] (or [createWithPrgSeed]) to inject the same
 * `entropy_f` callable that `tests/vectors/oracle.py:205-206` passes to
 * python-spake2 0.9. `EntropySource.fromPrgSeed` reproduces
 * `spake2/test/common.py:4-18` byte-for-byte.
 *
 * ```
 * val a = Spake2FactoryImpl.createWithPrgSeed("123-purple-elephant", "appid", "1")
 * val b = Spake2FactoryImpl.createWithPrgSeed("123-purple-elephant", "appid", "2")
 * val m1 = a.start()   // 5367e830...bc16 (33 bytes, 0x53 prefix)
 * val m2 = b.start()   // 53868622...210a
 * val k1 = a.finish(m2)
 * val k2 = b.finish(m1)
 * // k1 == k2 == 4803d83c...8874
 * ```
 *
 * Expected values come from `tests/vectors/oracle_output.json` section
 * `spake2_symmetric` (msg1_hex, msg2_hex, key_hex), generated from pinned
 * Python sources and asserted by H1 — never from this Kotlin code.
 */
object Spake2FactoryImpl : Spake2Factory {

    override fun create(password: Password, idSymmetric: AppId): Spake2Session =
        createWithEntropySource(password, idSymmetric, EntropySource.DEFAULT)

    /** Production path with an explicit entropy source (used by [create]). */
    internal fun createWithEntropySource(
        password: Password,
        idSymmetric: AppId,
        entropySource: EntropySource,
    ): Spake2Session = Spake2SymmetricSession.create(
        password = password.bytes,
        appId = idSymmetric.value,
        entropySource = entropySource,
    )

    /** Convenience overload taking raw password bytes / app id string. */
    internal fun createWithEntropySource(
        password: ByteArray,
        appId: String,
        entropySource: EntropySource,
    ): Spake2Session = Spake2SymmetricSession.create(password, appId, entropySource)

    /**
     * KAT-only factory: inject the python-spake2 test PRG seeded with [seed]
     * (ASCII, e.g. "1" / "2"). Never use for real sessions.
     */
    internal fun createWithPrgSeed(
        password: String,
        appId: String,
        seed: String,
    ): Spake2Session = Spake2SymmetricSession.create(
        password = password,
        appId = appId,
        entropySource = EntropySource.fromPrgSeed(seed),
    )
}
