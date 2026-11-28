package io.wormhole.android.application

import androidx.compose.runtime.Composable
import android.content.Context
import android.content.SharedPreferences
import io.wormhole.android.application.integration.RealUiBridge
import io.wormhole.android.data.preferences.KeyValueStore
import io.wormhole.android.data.preferences.SharedPreferencesSettingsStore
import io.wormhole.android.platform.engine.AndroidSourceResolver
import io.wormhole.android.platform.engine.AppPrivateDestinationProvider
import io.wormhole.android.platform.engine.WormholeEngineRunner
import io.wormhole.android.platform.foreground.TransferCoordinatorImpl
import com.wormhole.android.ui.integration.WormholeAppRoot
import wormhole.core.mailbox.api.MailboxConfig
import wormhole.core.transit.api.TransitConfig

/*
 * Stage 7 integration — production wiring.
 *
 * One real coordinator per process, one real Stage 4/5 engine runner, one real
 * settings store. The verified Kotlin engine (`engine/`, interop-tested against the
 * original Python client) is driven only through EngineRunner; the UI observes the
 * frozen coordinator contract. No fake implementations are used in production.
 */

/** Sentinel default for MainShellSeam.content; tests may replace it with a fake root. */
val Stage7EmptyContent: @Composable () -> Unit = {}

object Stage7Runtime {
    @Volatile
    private var bridge: RealUiBridge? = null

    /** Debug/test overrides (adb reverse to a local mailbox/relay). Null = public defaults. */
    @Volatile private var mailboxUrlOverride: String? = null
    @Volatile private var transitHostOverride: String? = null
    @Volatile private var transitPortOverride: Int? = null

    /**
     * Applies optional engine endpoints before [bridge] is first created.
     * Used only for verified local interop tests (`adb reverse`); production
     * defaults to the public Magic Wormhole servers.
     */
    fun configureEngine(mailboxUrl: String?, transitHost: String?, transitPort: Int?) {
        if (bridge != null) return
        mailboxUrlOverride = mailboxUrl
        transitHostOverride = transitHost
        transitPortOverride = transitPort
    }

    fun bridge(context: Context): RealUiBridge = bridge ?: synchronized(this) {
        bridge ?: run {
            val app = context.applicationContext
            val prefs: SharedPreferences =
                app.getSharedPreferences("wormhole_settings", Context.MODE_PRIVATE)
            val kv = object : KeyValueStore {
                override fun getString(key: String, default: String) = prefs.getString(key, default) ?: default
                override fun getInt(key: String, default: Int) = prefs.getInt(key, default)
                override fun getBoolean(key: String, default: Boolean) = prefs.getBoolean(key, default)
                override fun putString(key: String, value: String) { prefs.edit().putString(key, value).apply() }
                override fun putInt(key: String, value: Int) { prefs.edit().putInt(key, value).apply() }
                override fun putBoolean(key: String, value: Boolean) { prefs.edit().putBoolean(key, value).apply() }
            }

            // Real Stage 4/5 engine: mailbox (WSS) + transit (direct/relay) + transfer.
            val mailboxConfig = MailboxConfig(
                relayUrl = mailboxUrlOverride ?: "wss://relay.magic-wormhole.io/v1",
            )
            val transitConfig = TransitConfig(
                relayHost = transitHostOverride ?: "transit.magic-wormhole.io",
                relayPort = transitPortOverride ?: 4001,
            )
            val engine = WormholeEngineRunner(
                driverFactory = { io.wormhole.android.platform.engine.WormholeMailboxDriver(mailboxConfig) },
                transitConfig = transitConfig,
            )
            val coordinator = TransferCoordinatorImpl(
                engine = engine,
                sourceResolver = AndroidSourceResolver(app),
                destinationProvider = AppPrivateDestinationProvider(app),
                startService = { /* foreground service attachment is optional for v1 */ false },
                offerGateTimeoutMs = io.wormhole.android.platform.foreground.OFFER_GATE_TIMEOUT_MS,
            )

            RealUiBridge(
                coordinator = coordinator,
                settingsStore = SharedPreferencesSettingsStore(kv),
                engineAvailable = engine.available,
            ).also { bridge = it }
        }
    }
}
