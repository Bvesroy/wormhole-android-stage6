@file:Suppress("unused")

package com.wormhole.android.ui.navigation

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier

/**
 * Team B1 — fixed route graph for Stage 7 (UI/STAGE7_CONTRACT.md §3).
 *
 * This file is a pure contract: it names routes and builds route patterns. It has
 * no dependency on ViewModels, the coordinator, or any platform type. Every route
 * string here is stable and may be used in deep links, saved state, and tests.
 *
 * Route graph (verbatim from the contract):
 * ```
 * home
 * send
 * receive
 * transfers                     (optional ?id= for detail)
 * transfers/{id}                (transfer detail)
 * history                       (optional ?direction=&status=)
 * settings
 * settings/{section}
 * ```
 */

/** Argument keys. Kept as constants so tests and screens share one spelling. */
object NavArgs {
    const val TRANSFER_ID = "id"
    const val HISTORY_DIRECTION = "direction"
    const val HISTORY_STATUS = "status"
    const val SETTINGS_SECTION = "section"
    /** Query parameter used by the validated deep link only. Never log its value. */
    const val RECEIVE_CODE = "code"
}

/** Sealed set of destinations. `route` is the Navigation Compose pattern. */
sealed class Route(val route: String) {
    data object Home : Route(Routes.HOME)
    data object Send : Route(Routes.SEND)
    data object Receive : Route(Routes.RECEIVE)
    data object Transfers : Route(Routes.TRANSFERS)
    data class TransferDetail(val id: String) : Route(Routes.transferDetail(id))
    data object History : Route(Routes.HISTORY)
    data object Settings : Route(Routes.SETTINGS)
    data class SettingsSection(val section: String) : Route(Routes.settingsSection(section))
}

object Routes {
    const val HOME = "home"
    const val SEND = "send"
    const val RECEIVE = "receive"
    const val TRANSFERS = "transfers"
    const val HISTORY = "history"
    const val SETTINGS = "settings"

    /** Literal pattern registered with `composable(...)`. */
    val TRANSFER_DETAIL_PATTERN = "$TRANSFERS/{${NavArgs.TRANSFER_ID}}"
    val SETTINGS_SECTION_PATTERN = "$SETTINGS/{${NavArgs.SETTINGS_SECTION}}"

    /** Optional query-parameter forms (registered in addition to the bare routes). */
    val TRANSFERS_WITH_ID = "$TRANSFERS?$NavArgs.TRANSFER_ID={${NavArgs.TRANSFER_ID}}"
    val HISTORY_FILTERED =
        "$HISTORY?$NavArgs.HISTORY_DIRECTION={${NavArgs.HISTORY_DIRECTION}}&$NavArgs.HISTORY_STATUS={${NavArgs.HISTORY_STATUS}}"

    /**
     * Deep-link URI template. The scheme/host are fixed; the `code` query is validated
     * by [parseReceiveDeepLink] before it ever reaches a ViewModel.
     */
    val RECEIVE_DEEP_LINK = "wormhole://receive?$NavArgs.RECEIVE_CODE={${NavArgs.RECEIVE_CODE}}"

    /** Top-level destinations in stable bar/rail order. */
    val topLevel: List<Route> = listOf(HomeRoute, SendRoute, ReceiveRoute, TransfersRoute, HistoryRoute, SettingsRoute)

    fun transferDetail(id: String): String = "$TRANSFERS/$id"

    fun settingsSection(section: String): String = "$SETTINGS/$section"

    fun transfersWithId(id: String): String = "$TRANSFERS?$NavArgs.TRANSFER_ID=$id"

    fun historyFiltered(direction: String?, status: String?): String {
        val parts = mutableListOf<String>()
        if (direction != null) parts += "$NavArgs.HISTORY_DIRECTION=$direction"
        if (status != null) parts += "$NavArgs.HISTORY_STATUS=$status"
        return if (parts.isEmpty()) HISTORY else "$HISTORY?${parts.joinToString("&")}"
    }
}

// Object aliases make the top-level set readable without allocating Route instances per call.
private val HomeRoute: Route = Route.Home
private val SendRoute: Route = Route.Send
private val ReceiveRoute: Route = Route.Receive
private val TransfersRoute: Route = Route.Transfers
private val HistoryRoute: Route = Route.History
private val SettingsRoute: Route = Route.Settings

/** Stable, fully-qualified composable entry-point names implemented by other teams. */
object NavDestinations {
    /** Team B2 — ui home package */
    const val HOME_SCREEN = "HomeScreen"
    /** Team C1–C5 — ui send package */
    const val SEND_SCREEN = "SendScreen"
    /** Team D1–D5 — ui receive package */
    const val RECEIVE_SCREEN = "ReceiveScreen"
    /** Team E1–E5 — ui transfers package */
    const val TRANSFERS_SCREEN = "TransfersScreen"
    /** Team E3 + F3 — detail screen (`TransferDetailScreen`) */
    const val TRANSFER_DETAIL_SCREEN = "TransferDetailScreen"
    /** Team F1–F5 — ui history package */
    const val HISTORY_SCREEN = "HistoryScreen"
    /** Team G1–G5 — ui settings package */
    const val SETTINGS_SCREEN = "SettingsScreen"

    val all: List<String> = listOf(
        HOME_SCREEN, SEND_SCREEN, RECEIVE_SCREEN, TRANSFERS_SCREEN,
        TRANSFER_DETAIL_SCREEN, HISTORY_SCREEN, SETTINGS_SCREEN,
    )
}

/**
 * Injection seam for the seven destination composables. Feature teams own their screen
 * implementations; the integration lead supplies them here. Defaults render an honest
 * "destination unavailable" state (never fabricated data) so the NavHost compiles and
 * runs before every team lands.
 */
data class NavDestinationScreens(
    val home: @Composable (onNavigate: (String) -> Unit, modifier: Modifier) -> Unit =
        { _, modifier -> NavDestinationUnavailable(modifier, "Home") },
    val send: @Composable (onNavigate: (String) -> Unit, modifier: Modifier) -> Unit =
        { _, modifier -> NavDestinationUnavailable(modifier, "Send") },
    val receive: @Composable (code: String?, onNavigate: (String) -> Unit, modifier: Modifier) -> Unit =
        { _, _, modifier -> NavDestinationUnavailable(modifier, "Receive") },
    val transfers: @Composable (onNavigate: (String) -> Unit, modifier: Modifier) -> Unit =
        { _, modifier -> NavDestinationUnavailable(modifier, "Transfers") },
    val transferDetail: @Composable (transferId: String?, onNavigate: (String) -> Unit, modifier: Modifier) -> Unit =
        { _, _, modifier -> NavDestinationUnavailable(modifier, "Transfer detail") },
    val history: @Composable (direction: String?, status: String?, onNavigate: (String) -> Unit, modifier: Modifier) -> Unit =
        { _, _, _, modifier -> NavDestinationUnavailable(modifier, "History") },
    val settings: @Composable (section: String?, onNavigate: (String) -> Unit, modifier: Modifier) -> Unit =
        { _, _, modifier -> NavDestinationUnavailable(modifier, "Settings") },
)

/**
 * Honest fallback shown when a feature team's screen has not been supplied yet.
 * It renders no data, no progress, no success — only a neutral label. This is the
 * error/empty state required by contract §3 and §0.3, not production mock content.
 */
@Composable
internal fun NavDestinationUnavailable(modifier: Modifier, label: String) {
    Box(modifier = modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Text(text = "$label is unavailable", style = MaterialTheme.typography.bodyMedium)
    }
}
