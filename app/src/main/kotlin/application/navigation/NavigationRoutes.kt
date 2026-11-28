@file:Suppress("unused")

package io.wormhole.android.application.navigation

/**
 * Routes owned by Stage 6 swarm agent F2 (exclusive ownership:
 * `app/src/main/kotlin/application/navigation directory`).
 *
 * CONTRACTS §1/§2 boundary: this file only names screens. It imports no socket,
 * crypto, database, or platform adapter types. All data reaches screens through
 * [LocalTransferCoordinator] (see CoordinatorProvider.kt).
 */

/** The six top-level destinations required by the Stage 6 navigation contract. */
sealed class NavigationRoute(val route: String, val label: String) {
    data object Home : NavigationRoute("home", "Home")
    data object Send : NavigationRoute("send", "Send")
    data object Receive : NavigationRoute("receive", "Receive")
    data object Transfers : NavigationRoute("transfers", "Transfers")
    data object History : NavigationRoute("history", "History")
    data object Settings : NavigationRoute("settings", "Settings")

    companion object {
        /** Stable iteration order for the bottom navigation bar. */
        val all: List<NavigationRoute> = listOf(Home, Send, Receive, Transfers, History, Settings)
    }
}
