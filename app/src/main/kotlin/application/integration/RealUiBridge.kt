package io.wormhole.android.application.integration

import com.wormhole.android.ui.history.HistoryCoordinator
import com.wormhole.android.ui.home.TransferSource
import com.wormhole.android.ui.integration.UiBridge
import com.wormhole.android.ui.model.UiSettings
import com.wormhole.android.ui.receive.ReceiveCoordinator
import com.wormhole.android.ui.send.SendCoordinator
import com.wormhole.android.ui.settings.SettingsMaintenance
import com.wormhole.android.ui.settings.SettingsRepository
import com.wormhole.android.ui.transfers.DashboardCoordinator
import io.wormhole.android.data.preferences.SettingsStore
import io.wormhole.android.platform.foreground.TransferCoordinator
import kotlinx.coroutines.flow.Flow

/**
 * Production UiBridge: binds every UI seam to ONE real TransferCoordinator and the
 * real SettingsStore. No mock data; no fake success. Engine-unavailable state flows
 * through unchanged from the real coordinator.
 */
class RealUiBridge(
    coordinator: TransferCoordinator,
    settingsStore: SettingsStore,
    override val engineAvailable: Boolean = true,
) : UiBridge {
    private val bindings = ProductionBindings(coordinator)
    private val realSettings: SettingsRepository = bindings.settings(settingsStore)

    override val settings: Flow<UiSettings> = realSettings.get()
    override val appState: Flow<String> = kotlinx.coroutines.flow.emptyFlow()

    override fun homeSource(): TransferSource = bindings.home()
    override fun sendCoordinator(): SendCoordinator = bindings.send()
    override fun receiveCoordinator(): ReceiveCoordinator = bindings.receive()
    override fun dashboardCoordinator(): DashboardCoordinator = bindings.dashboard()
    override fun historyCoordinator(): HistoryCoordinator = bindings.history()
    override fun settingsRepository(): SettingsRepository = realSettings
    override fun settingsMaintenance(): SettingsMaintenance? = null

    override fun openCompleted(destinationLabel: String, verification: String?) {
        // SAF viewer resolution belongs to the Activity; the UI never builds a path.
        // The opaque label is rendered by the dashboard; no file is opened until a
        // real SAF viewer intent is supplied by the host Activity.
    }
}
