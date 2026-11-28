package com.wormhole.android.ui.integration

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.compose.rememberNavController
import com.wormhole.android.ui.home.HomeScreen
import com.wormhole.android.ui.history.HistoryScreen
import com.wormhole.android.ui.model.ConnectionPhase
import com.wormhole.android.ui.model.UiAppState
import com.wormhole.android.ui.model.UiFailure
import com.wormhole.android.ui.model.UiTransferStatus
import com.wormhole.android.ui.navigation.NavDestinationScreens
import com.wormhole.android.ui.navigation.WormholeApp
import com.wormhole.android.ui.navigation.WormholeNavHost
import com.wormhole.android.ui.send.ConnectionScreen
import com.wormhole.android.ui.settings.AppearanceSettings
import com.wormhole.android.ui.theme.WormholeTheme
import com.wormhole.android.ui.transfers.DetailPhase
import com.wormhole.android.ui.transfers.TransferDetailScreen
import com.wormhole.android.ui.transfers.TransferDetailUiState
import com.wormhole.android.ui.transfers.TransfersScreen
import com.wormhole.android.ui.transfers.TransfersViewModel
import kotlinx.coroutines.flow.MutableStateFlow

/*
 * Integration lead — single production UI entry point. Every ViewModel is created
 * once and bound to the real coordinator via UiBridge. No production mock data.
 * Engine availability comes from the real runner via UiBridge.engineAvailable, so
 * screens render BLOCKED/DEGRADED only when the engine truly is unavailable.
 */
@Composable
fun WormholeAppRoot(
    bridge: UiBridge,
    modifier: Modifier = Modifier,
) {
    WormholeTheme {
        val settingsFlow = remember { bridge.settings }

        val homeVm = viewModel { com.wormhole.android.ui.home.HomeViewModel(bridge.homeSource()) }
        val sendVm = viewModel { com.wormhole.android.ui.send.SendViewModel(bridge.sendCoordinator()) }
        val receiveVm = viewModel {
            com.wormhole.android.ui.receive.ReceiveViewModel(bridge.receiveCoordinator(), settingsFlow)
        }
        val transfersVm = viewModel { TransfersViewModel(bridge.dashboardCoordinator()) }
        val historyVm = viewModel {
            com.wormhole.android.ui.history.HistoryViewModel(bridge.historyCoordinator())
        }
        val settingsVm = viewModel {
            com.wormhole.android.ui.settings.SettingsViewModel(
                bridge.settingsRepository(),
                bridge.settingsMaintenance(),
                engineAvailable = bridge.engineAvailable,
            )
        }
        val navController = rememberNavController()

        val screens = remember(homeVm, sendVm, receiveVm, transfersVm, historyVm, settingsVm) {
            NavDestinationScreens(
                home = { onNavigate, mod ->
                    HomeScreen(
                        viewModel = homeVm,
                        onOpenSend = { onNavigate("send") },
                        onOpenReceive = { onNavigate("receive") },
                        onOpenTransfers = { onNavigate("transfers") },
                        onOpenHistory = { onNavigate("history") },
                        onOpenSettings = { onNavigate("settings") },
                        onOpenTransferDetail = { id -> onNavigate("transfers/$id") },
                        modifier = mod,
                    )
                },
                send = { _, mod ->
                    SendFlowHost(viewModel = sendVm, modifier = mod)
                },
                receive = { _, onNavigate, mod ->
                    ReceiveFlowHost(
                        viewModel = receiveVm,
                        onNavigate = onNavigate,
                        modifier = mod,
                    )
                },
                transfers = { onNavigate, mod ->
                    TransfersScreen(
                        viewModel = transfersVm,
                        onDetails = { id -> onNavigate("transfers/$id") },
                        onOpenCompleted = { label, verification -> bridge.openCompleted(label, verification) },
                        modifier = mod,
                    )
                },
                transferDetail = { id, onNavigate, mod ->
                    DetailSlot(
                        id = id,
                        viewModel = transfersVm,
                        onBack = { onNavigate("transfers") },
                        onOpenCompleted = { label, verification -> bridge.openCompleted(label, verification) },
                        modifier = mod,
                    )
                },
                history = { _, _, onNavigate, mod ->
                    HistoryScreen(direction = null, status = null, onNavigate = onNavigate, modifier = mod)
                },
                settings = { _, _, mod ->
                    AppearanceSettings(
                        state = settingsVm.uiState,
                        onThemeChange = settingsVm::setTheme,
                        onAccentChange = settingsVm::setAccent,
                        modifier = mod,
                    )
                },
            )
        }

        WormholeApp(
            coordinator = bridge,
            onDestinationSelected = { route -> navController.navigate(route) },
            navHost = { mod ->
                CompositionLocalProvider(
                    com.wormhole.android.ui.history.LocalHistoryViewModel provides historyVm,
                ) {
                    WormholeNavHost(
                        modifier = mod,
                        screens = screens,
                        navController = navController,
                    )
                }
            },
            appState = if (bridge.engineAvailable) UiAppState.IDLE else UiAppState.DEGRADED,
            modifier = modifier,
        )
    }
}

/** Detail slot: derives an immutable detail state from the authoritative transfer list. */
@Composable
private fun DetailSlot(
    id: String?,
    viewModel: TransfersViewModel,
    onBack: () -> Unit,
    onOpenCompleted: (String, String?) -> Unit,
    modifier: Modifier,
) {
    val transfers = viewModel.state.collectAsStateWithLifecycle().value
    val detail = remember { MutableStateFlow(TransferDetailUiState()) }
    val found = id?.let { key -> transfers.transfers.firstOrNull { it.id == key } }
    LaunchedEffect(id, found) {
        detail.value = TransferDetailUiState(
            phase = if (found != null) DetailPhase.READY else DetailPhase.NOT_FOUND,
            transfer = found,
            transport = found?.transport,
        )
    }
    TransferDetailScreen(
        state = detail,
        onBack = onBack,
        onCopyId = { },
        onCancel = { viewModel.cancel(it) },
        onRetry = { viewModel.retry(it) },
        onOpenCompleted = onOpenCompleted,
        onDeleteHistory = { viewModel.deleteHistory(it) },
        modifier = modifier,
    )
}
