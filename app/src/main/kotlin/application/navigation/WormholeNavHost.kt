@file:Suppress("unused")

package io.wormhole.android.application.navigation

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import com.wormhole.android.application.dependency.TransferCoordinator
import com.wormhole.android.application.dependency.TransferProgress

/*
 * Six-route Compose navigation host (Stage 6, agent F2).
 *
 * WHY SELF-CONTAINED
 * ------------------
 * `androidx.navigation:navigation-compose` is NOT listed in app/build.gradle.kts
 * (Team A owns that file; ledger §3 line 65 limits this agent to navigation directory).
 * To keep the app compiling with the dependencies that exist today
 * (activity-compose, lifecycle-runtime-compose, material3), this host implements
 * the same NavHost contract locally: a route state, a small back stack, a bottom
 * bar, and system-back handling via BackHandler.
 *
 * UPGRADE PATH (mechanical, no screen changes)
 * --------------------------------------------
 * Once Team A adds `implementation("androidx.navigation:navigation-compose:2.8.4")`,
 * replace the state holder below with `rememberNavController()` and the content
 * switch with `NavHost(startDestination = Home.route) { composable(route) { ... } }`.
 * Every screen composable already takes plain data + callbacks, so no screen file
 * changes. The six route strings in NavigationRoutes.kt remain the contract.
 *
 * SEAM: the coordinator is supplied by [TransferCoordinatorProvider] from the
 * composition root. Screens collect `coordinator.transfers` via
 * `collectAsStateWithLifecycle()` and `coordinator.events` via an explicit
 * `repeatOnLifecycle(STARTED)` block (ObservableState.kt). No screen imports
 * socket, crypto, DB, or platform-adapter code.
 */

/**
 * Root navigation graph with routes [NavigationRoute.Home], [Send], [Receive],
 * [Transfers], [History] and [Settings].
 *
 * @param coordinator the single injected capability (see CoordinatorProvider.kt).
 */
@Composable
fun WormholeNavHost(
    coordinator: TransferCoordinator,
    modifier: Modifier = Modifier,
) {
    val currentRoute = remember { mutableStateOf<NavigationRoute>(NavigationRoute.Home) }
    val backStack = remember { mutableStateOf<List<NavigationRoute>>(emptyList()) }

    fun navigate(route: NavigationRoute) {
        if (route == currentRoute.value) return
        backStack.value = backStack.value + currentRoute.value
        currentRoute.value = route
    }

    fun navigateBack(): Boolean {
        val stack = backStack.value
        if (stack.isEmpty()) return false
        currentRoute.value = stack.last()
        backStack.value = stack.dropLast(1)
        return true
    }

    BackHandler(enabled = backStack.value.isNotEmpty()) { navigateBack() }

    val transfers: androidx.compose.runtime.State<List<TransferProgress>> = rememberVisibleTransfers()
    val events = rememberCoordinatorEvents()

    // One-shot event acknowledgement mutates only the UI holder, never the coordinator.
    val acknowledgeError = { events.value = events.value.withoutError() }
    val acceptOffer: (String) -> Unit = { id ->
        coordinator.acceptIncoming(id)
        events.value = events.value.withoutOffer(id)
    }
    val rejectOffer: (String) -> Unit = { id ->
        coordinator.rejectIncoming(id)
        events.value = events.value.withoutOffer(id)
    }
    val begin: (String) -> Unit = { id -> coordinator.begin(id) }
    val cancel: (String) -> Unit = { id -> coordinator.cancel(id) }

    Scaffold(
        modifier = modifier,
        bottomBar = {
            NavigationBar {
                NavigationRoute.all.forEach { route ->
                    NavigationBarItem(
                        selected = currentRoute.value == route,
                        onClick = { navigate(route) },
                        icon = { Text(route.label.first().toString()) },
                        label = { Text(route.label) },
                    )
                }
            }
        },
    ) { innerPadding ->
        androidx.compose.foundation.layout.Box(modifier = Modifier.padding(innerPadding)) {
            when (currentRoute.value) {
                NavigationRoute.Home -> HomeScreen(
                    transfers = transfers.value,
                    events = events.value,
                    onNavigate = { route -> navigate(route) },
                    onBegin = begin,
                    onCancel = cancel,
                    onAcceptOffer = acceptOffer,
                    onRejectOffer = rejectOffer,
                    onAcknowledgeError = acknowledgeError,
                )
                NavigationRoute.Send -> SendScreen(
                    coordinator = coordinator,
                    transfers = transfers.value,
                    events = events.value,
                    onBegin = begin,
                    onCancel = cancel,
                    onAcceptOffer = acceptOffer,
                    onRejectOffer = rejectOffer,
                    onAcknowledgeError = acknowledgeError,
                )
                NavigationRoute.Receive -> ReceiveScreen(
                    coordinator = coordinator,
                    transfers = transfers.value,
                    events = events.value,
                    onBegin = begin,
                    onCancel = cancel,
                    onAcceptOffer = acceptOffer,
                    onRejectOffer = rejectOffer,
                    onAcknowledgeError = acknowledgeError,
                )
                NavigationRoute.Transfers -> TransfersScreen(
                    transfers = transfers.value,
                    events = events.value,
                    onBegin = begin,
                    onCancel = cancel,
                    onAcceptOffer = acceptOffer,
                    onRejectOffer = rejectOffer,
                    onAcknowledgeError = acknowledgeError,
                )
                NavigationRoute.History -> HistoryScreen(
                    coordinator = coordinator,
                    events = events.value,
                    onAcceptOffer = acceptOffer,
                    onRejectOffer = rejectOffer,
                    onAcknowledgeError = acknowledgeError,
                )
                NavigationRoute.Settings -> SettingsScreen(
                    events = events.value,
                    onAcceptOffer = acceptOffer,
                    onRejectOffer = rejectOffer,
                    onAcknowledgeError = acknowledgeError,
                )
            }
        }
    }
}
