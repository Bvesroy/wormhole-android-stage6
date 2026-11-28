package com.wormhole.android.ui.integration

import com.wormhole.android.ui.history.HistoryCoordinator
import com.wormhole.android.ui.home.TransferSource
import com.wormhole.android.ui.model.UiSettings
import com.wormhole.android.ui.receive.ReceiveCoordinator
import com.wormhole.android.ui.send.SendCoordinator
import com.wormhole.android.ui.settings.SettingsMaintenance
import com.wormhole.android.ui.settings.SettingsRepository
import com.wormhole.android.ui.transfers.DashboardCoordinator
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow

/**
 * Integration-lead owned. The single production bridge surface. The app module
 * supplies this from the real TransferCoordinator / SettingsStore; no production
 * mock data is ever injected. It exposes the narrow seams each feature ViewModel
 * consumes, all backed by the SAME real coordinator instance.
 */
interface UiBridge {
    /** True only when the real transfer engine is wired; drives the honest banner. */
    val engineAvailable: Boolean

    val settings: Flow<UiSettings>
    fun homeSource(): TransferSource
    fun sendCoordinator(): SendCoordinator
    fun receiveCoordinator(): ReceiveCoordinator
    fun dashboardCoordinator(): DashboardCoordinator
    fun historyCoordinator(): HistoryCoordinator
    fun settingsRepository(): SettingsRepository
    fun settingsMaintenance(): SettingsMaintenance?
    val appState: Flow<String>

    /** Opens a completed transfer through SAF; no path is constructed in the UI. */
    fun openCompleted(destinationLabel: String, verification: String?)
}
