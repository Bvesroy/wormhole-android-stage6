@file:Suppress("unused")

package com.wormhole.android.ui.navigation

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import androidx.navigation.navDeepLink
import com.wormhole.android.ui.motion.rememberScreenTransitions

/**
 * Team B1 — Navigation Compose host (UI/STAGE7_CONTRACT.md §3).
 *
 * Registers every contract route. All arguments pass through validators in
 * [Arguments.kt]: unknown/malformed values produce null/error-friendly inputs, never
 * a crash. This host holds no coordinator, socket, Room, crypto, or file-stream code —
 * navigation only.
 *
 * DESTINATION INTEGRATION SEAM: feature screens are supplied as composable slots in
 * [NavDestinationScreens]. The integration lead wires each team's real entry point there:
 * ```
 *  WormholeNavHost(
 *      screens = NavDestinationScreens(
 *          home = { onNavigate, mod -> com.wormhole.android.ui.home.HomeScreen(...) },
 *          ...
 *      ),
 *  )
 * ```
 * Defaults render [NavDestinationUnavailable] — an honest empty/error state with no
 * fabricated data — so the graph compiles and is navigable while teams land in parallel.
 * This avoids guessing the exact ViewModel-driven signatures each team chose (for
 * example HomeScreen currently takes a HomeViewModelSource, not a navigate lambda).
 *
 * STATE RESTORATION: [rememberNavController] is remembered by Compose, so the back stack
 * and per-destination saved state survive configuration changes. One-shot navigation
 * effects use [LaunchedEffect] with a stable key. Motion comes from Team H's canonical
 * [rememberScreenTransitions] bundle, which reads WormholeTheme.motion and is already
 * gated on reduced motion.
 */
@Composable
fun WormholeNavHost(
    modifier: Modifier = Modifier,
    screens: NavDestinationScreens = NavDestinationScreens(),
    navController: NavHostController = rememberNavController(),
) {
    val transitions = rememberScreenTransitions()

    // Stable navigate callback; no secrets travel through navigation args except the
    // deeply-linked code, which is validated before it reaches the receive slot.
    val navigate: (String) -> Unit = remember(navController) { { route -> navController.navigate(route) } }

    NavHost(
        navController = navController,
        startDestination = Routes.HOME,
        modifier = modifier,
        enterTransition = { transitions.enter },
        exitTransition = { transitions.exit },
        popEnterTransition = { transitions.popEnter },
        popExitTransition = { transitions.popExit },
    ) {
        // ---- home ----------------------------------------------------------------
        composable(Routes.HOME) { entry ->
            screens.home(navigate, Modifier)
        }

        // ---- send -----------------------------------------------------------------
        composable(Routes.SEND) {
            screens.send(navigate, Modifier)
        }

        // ---- receive (validated deep link wormhole://receive?code=...) ------------
        composable(
            route = Routes.RECEIVE,
            deepLinks = listOf(navDeepLink { uriPattern = Routes.RECEIVE_DEEP_LINK }),
        ) { entry ->
            val result = remember(entry) {
                parseReceiveDeepLink(entry.arguments?.getString(NavArgs.RECEIVE_CODE))
            }
            // The validated secret is passed to the feature slot only; it is never
            // logged, stored in saved state, or included in an error label.
            val code = (result as? ValidationResult.Valid)?.value?.code
            screens.receive(code, navigate, Modifier)
        }

        // ---- transfers: bare list + optional ?id= detail hop -----------------------
        composable(Routes.TRANSFERS) {
            screens.transfers(navigate, Modifier)
        }
        composable(
            route = Routes.TRANSFERS_WITH_ID,
            arguments = listOf(
                navArgument(NavArgs.TRANSFER_ID) {
                    type = NavType.StringType
                    nullable = true
                    defaultValue = null
                },
            ),
        ) { entry ->
            val id = transfersDetailIdOf(entry)
            // One-shot: reflect ?id= as a detail destination. launchSingleTop makes
            // the hop idempotent on recomposition/config changes.
            LaunchedEffect(id) {
                if (id != null) {
                    navController.navigate(Routes.transferDetail(id)) {
                        launchSingleTop = true
                        restoreState = true
                    }
                }
            }
            screens.transfers(navigate, Modifier)
        }

        // ---- transfer detail ------------------------------------------------------
        composable(
            route = Routes.TRANSFER_DETAIL_PATTERN,
            arguments = listOf(navArgument(NavArgs.TRANSFER_ID) { type = NavType.StringType }),
        ) { entry ->
            screens.transferDetail(transferIdOf(entry), navigate, Modifier)
        }

        // ---- history: bare + ?direction=&status= ----------------------------------
        composable(Routes.HISTORY) {
            screens.history(null, null, navigate, Modifier)
        }
        composable(
            route = Routes.HISTORY_FILTERED,
            arguments = listOf(
                navArgument(NavArgs.HISTORY_DIRECTION) {
                    type = NavType.StringType
                    nullable = true
                    defaultValue = null
                },
                navArgument(NavArgs.HISTORY_STATUS) {
                    type = NavType.StringType
                    nullable = true
                    defaultValue = null
                },
            ),
        ) { entry ->
            screens.history(
                validDirection(entry.arguments?.getString(NavArgs.HISTORY_DIRECTION))?.name,
                validStatus(entry.arguments?.getString(NavArgs.HISTORY_STATUS))?.name,
                navigate,
                Modifier,
            )
        }

        // ---- settings: index + /{section} -----------------------------------------
        composable(Routes.SETTINGS) {
            screens.settings(null, navigate, Modifier)
        }
        composable(
            route = Routes.SETTINGS_SECTION_PATTERN,
            arguments = listOf(navArgument(NavArgs.SETTINGS_SECTION) { type = NavType.StringType }),
        ) { entry ->
            screens.settings(settingsSectionOf(entry), navigate, Modifier)
        }
    }
}
