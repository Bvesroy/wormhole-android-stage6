package wormhole.core.transit.selection

import wormhole.core.crypto.api.KeyDeriver
import wormhole.core.crypto.kdf.KeyDeriverImpl
import wormhole.core.transit.api.TransitEngine
import wormhole.core.transit.lifecycle.TransitEngineImpl

/** Creates independent engines — no shared/global mutable state. */
class TransitEngineFactoryImpl(private val keyDeriver: KeyDeriver = KeyDeriverImpl) {
    fun create(): TransitEngine = TransitEngineImpl(keyDeriver)
}
