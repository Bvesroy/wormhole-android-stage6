@file:Suppress("unused")

package com.wormhole.android.ui.navigation

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.NavigationRailItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.wormhole.android.ui.model.UiAppState
import com.wormhole.android.ui.model.UiFailure
import com.wormhole.android.ui.model.UiMappers
import com.wormhole.android.ui.theme.WormholeIcons
import com.wormhole.android.ui.theme.WormholeTheme

/*
 * Stage 7 app shell (Team B4, ui/.../navigation/AppShell.kt).
 *
 * OWNERSHIP / BOUNDARY
 *  - This file is the ONLY file B4 owns. It does NOT implement the NavHost;
 *    B1 owns that (ui/.../navigation/NavHost.kt). The NavHost is injected as a
 *    composable slot (`navHost`) so B4 compiles before B1 lands and so there is
 *    exactly one integration seam. The integration lead passes:
 *
 *        navHost = { hostModifier ->
 *            WormholeNavHost(coordinator = coordinator, modifier = hostModifier)
 *        }
 *
 *    `WormholeNavHost(...)` is B1's symbol (cf. Stage 6 host at
 *    app/.../navigation/WormholeNavHost.kt:43). If B1's signature changes, edit
 *    only the call site in the integration root, never this file.
 *  - Per UI/STAGE7_CONTRACT.md §0: no core/**/platform/**/data/**/Room/socket/
 *    crypto/ContentResolver imports. Composables perform no I/O: every piece of
 *    state arrives as a parameter (UiAppState, snackbar texts, window class).
 *  - The engine is absent (BLOCKED_ENGINE_UNAVAILABLE / DEGRADED reality from
 *    AUDIT/STAGE7_EXECUTION_LEDGER.md §0). The banner never claims an active or
 *    successful transfer and never fabricates bytes, speed or ETA.
 *
 * DESIGN SYSTEM (UI/STAGE7_CONTRACT.md §2 / §5 motion)
 *  - Icons come from the single `WormholeIcons` vocabulary (theme/Icons.kt), never
 *    ad-hoc `Icons.Filled.*` lookups in feature code.
 *  - Color, shape and spacing come exclusively from `WormholeTheme.*` tokens.
 *    The one literal in this file is the 24.dp icon size, required by the
 *    Material 3 NavigationBar/NavigationRail icon specification; it is a layout
 *    constant of the navigation infrastructure, not a theme value. Touch targets
 *    are owned by the Material components and are never overridden here.
 *  - Banner transitions use `WormholeTheme.motion` durations/easing and collapse
 *    to fade-only when reduced motion is requested.
 *
 * INTEGRATION NOTES (integration lead):
 *  1. UI/STAGE7_CONTRACT.md §1 expects `com.wormhole.android.ui.WormholeApp`.
 *     Because B4 owns only `ui/.../navigation/AppShell.kt`, the root composable
 *     is declared here as `com.wormhole.android.ui.navigation.WormholeApp`.
 *     If the exact FQN is required, add a one-line re-export in a lead-owned
 *     `ui/.../WormholeApp.kt`:
 *
 *         package com.wormhole.android.ui
 *         @Composable
 *         fun WormholeApp(...) =
 *             com.wormhole.android.ui.navigation.WormholeApp(...)
 *
 *  2. `coordinator` is typed `Any` deliberately: B4 must not import the frozen
 *     TransferCoordinator interface from app/platform. The integration lead
 *     forwards the real injected coordinator to B1's NavHost in `navHost`.
 *  3. `windowSizeClass` is typed `Any?` so Team I can pass
 *     androidx.compose.material3.windowsizeclass.WindowSizeClass without B4
 *     taking a dependency on that artifact. `rememberWindowWidthClass` converts
 *     defensively; unknown implementations degrade to COMPACT (single pane).
 *  4. Reduced motion is gated via `reducedMotion` (supplied by WormholeTheme /
 *     Team A5). All banner transitions are fade-only when true.
 */

/** Top-level destinations shown in the bottom bar / nav rail. */
enum class TopLevelDestination(val route: String, val label: String) {
    HOME("home", "Home"),
    SEND("send", "Send"),
    RECEIVE("receive", "Receive"),
    TRANSFERRING("transfers", "Transfers"),
    HISTORY("history", "History"),
    SETTINGS("settings", "Settings"),
}

/**
 * Destinations shown in the compact bottom bar.
 *
 * Material bottom navigation is specified for 3–5 destinations; six pushed the
 * last label to the screen edge on a 1080 px phone. Settings stays reachable
 * without a tab: Home → Quick actions → Settings (verified in
 * `integration/WormholeAppRoot.kt:72`, which forwards `onNavigate("settings")`),
 * and the rail on wider windows shows all six. This is the usual pattern for a
 * secondary destination, so Settings is intentionally not repeated here.
 */
val navigationBarDestinations: List<TopLevelDestination> = listOf(
    TopLevelDestination.HOME,
    TopLevelDestination.SEND,
    TopLevelDestination.RECEIVE,
    TopLevelDestination.TRANSFERRING,
    TopLevelDestination.HISTORY,
)

/** Local width classes, decoupled from any concrete WindowSizeClass artifact. */
enum class WindowWidthClass { COMPACT, MEDIUM, EXPANDED }

/**
 * Defensive interpretation of the window size class supplied by Team I.
 * Accepts `Any?` so this file needs no dependency on windowsizeclass artifacts;
 * unknown implementations degrade to COMPACT (safe single-pane layout).
 */
@Composable
fun rememberWindowWidthClass(windowSizeClass: Any?): WindowWidthClass = remember(windowSizeClass) {
    when (windowSizeClass) {
        null -> WindowWidthClass.COMPACT
        is WindowWidthClass -> windowSizeClass
        else -> {
            // WindowWidthSizeClass is an inline value class over Int
            // (COMPACT=0, MEDIUM=1, EXPANDED=2). Compare its printed form so no
            // compile-time dependency on the artifact is introduced here.
            val packed = windowSizeClass.toString()
            when {
                packed.contains("EXPANDED", ignoreCase = true) || packed.endsWith("2") -> WindowWidthClass.EXPANDED
                packed.contains("MEDIUM", ignoreCase = true) || packed.endsWith("1") -> WindowWidthClass.MEDIUM
                else -> WindowWidthClass.COMPACT
            }
        }
    }
}

/**
 * Banner text derived ONLY from [UiAppState]. DEGRADED explicitly discloses the
 * absent engine via the canonical secret-free guidance in UiMappers (§4 line 76).
 * No bytes/speed/ETA or completed state is ever synthesized here.
 */
internal fun statusBannerText(state: UiAppState): String? = when (state) {
    UiAppState.IDLE -> null
    UiAppState.CONNECTING -> "Connecting to peer…"
    UiAppState.AWAITING_ACCEPT -> "Waiting for the recipient to accept…"
    UiAppState.TRANSFERRING -> "Transfer in progress"
    UiAppState.RECOVERING -> "Recovering transfer state…"
    UiAppState.DEGRADED -> UiMappers.failureGuidance(UiFailure.ENGINE_UNAVAILABLE)
}

/**
 * Leading banner icon, from the one semantic vocabulary in `WormholeIcons`.
 *
 * The icon reinforces the textual state; it never replaces it. Because the
 * banner text is always present, the icon is decorative (`contentDescription =
 * null`) and screen readers announce the real state text once.
 *
 *  - DEGRADED → Error (the engine is genuinely unavailable).
 *  - TRANSFERRING / CONNECTING / AWAITING_ACCEPT → Transfers (Swap), the
 *    transfer family; `UiAppState` carries no direction, so Swap is the honest
 *    non-directional choice rather than a fabricated Send/Receive claim.
 *  - IDLE / RECOVERING → Info (neutral / in-progress recovery, not an error).
 */
internal fun statusBannerIcon(state: UiAppState): androidx.compose.ui.graphics.vector.ImageVector =
    when (state) {
        UiAppState.DEGRADED -> WormholeIcons.Error
        UiAppState.TRANSFERRING,
        UiAppState.CONNECTING,
        UiAppState.AWAITING_ACCEPT -> WormholeIcons.Transfers
        UiAppState.IDLE,
        UiAppState.RECOVERING -> WormholeIcons.Info
    }

/**
 * Root composable: wires the theme scope, top-level status banner, snackbar
 * host and responsive NavigationBar / NavigationRail around the NavHost slot.
 *
 * @param coordinator single injected capability boundary (forwarded to B1).
 * @param appState current top-level state from the coordinator; honest only.
 * @param selectedRoute route of the currently selected top-level destination.
 * @param windowSizeClass supplied by Team I; `Any?` for build-order independence.
 * @param onDestinationSelected callback into B1's nav controller.
 * @param navHost B1's `WormholeNavHost` as a composable slot; receives padding.
 * @param snackbarMessage latest one-shot UiEffect.Message text, or null.
 * @param reducedMotion gating supplied by WormholeTheme / Team A5.
 */
@Composable
fun WormholeApp(
    coordinator: Any,
    navHost: @Composable (Modifier) -> Unit,
    modifier: Modifier = Modifier,
    appState: UiAppState = UiAppState.IDLE,
    selectedRoute: String = TopLevelDestination.HOME.route,
    windowSizeClass: Any? = null,
    onDestinationSelected: (String) -> Unit = {},
    snackbarMessage: String? = null,
    reducedMotion: Boolean = false,
) {
    WormholeThemeScope(reducedMotion = reducedMotion) {
        val widthClass = rememberWindowWidthClass(windowSizeClass)
        val snackbarHostState = remember { SnackbarHostState() }
        if (snackbarMessage != null) {
            LaunchedEffect(snackbarMessage) {
                snackbarHostState.showSnackbar(message = snackbarMessage)
            }
        }
        val motion = WormholeTheme.motion
        // The shell's reducedMotion parameter is authoritative. The theme's own
        // Motion.reducedMotion is folded in too; either source collapses durations.
        val enterDuration = if (reducedMotion) 0 else motion.effectiveDuration(motion.medium)
        val exitDuration = if (reducedMotion) 0 else motion.effectiveDuration(motion.fast)

        Scaffold(
            modifier = modifier.fillMaxSize(),
            snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
            topBar = {
                val banner = statusBannerText(appState)
                Box(modifier = Modifier.windowInsetsPadding(WindowInsets.statusBars)) {
                    AnimatedVisibility(
                        visible = banner != null,
                        enter = if (reducedMotion) {
                            fadeIn(animationSpec = tween(enterDuration))
                        } else {
                            fadeIn(animationSpec = tween(enterDuration, easing = motion.decelerate)) +
                                slideInVertically(
                                    animationSpec = tween(enterDuration, easing = motion.decelerate),
                                ) { it / 2 }
                        },
                        exit = if (reducedMotion) {
                            fadeOut(animationSpec = tween(exitDuration))
                        } else {
                            fadeOut(animationSpec = tween(exitDuration, easing = motion.standard)) +
                                slideOutVertically(
                                    animationSpec = tween(exitDuration, easing = motion.standard),
                                ) { it / 2 }
                        },
                    ) {
                        StatusBanner(
                            text = banner.orEmpty(),
                            appState = appState,
                        )
                    }
                }
            },
            bottomBar = {
                if (widthClass == WindowWidthClass.COMPACT) {
                    TopLevelNavigationBar(selectedRoute, onDestinationSelected)
                }
            },
        ) { innerPadding ->
            Row(modifier = Modifier.fillMaxSize()) {
                if (widthClass != WindowWidthClass.COMPACT) {
                    TopLevelNavigationRail(selectedRoute, onDestinationSelected)
                }
                navHost(Modifier.padding(innerPadding))
            }
        }
    }
}

/**
 * Compact bottom bar. All five items share the same Material-owned touch target;
 * the only selected-state addition is a token-styled indicator behind the icon,
 * drawn in the icon slot so hit areas and item heights are unchanged.
 */
@Composable
private fun TopLevelNavigationBar(
    selectedRoute: String,
    onDestinationSelected: (String) -> Unit,
) {
    val colors = NavigationBarItemDefaults.colors(
        selectedIconColor = WormholeTheme.extendedColors.accent,
        selectedTextColor = WormholeTheme.extendedColors.accent,
        indicatorColor = WormholeTheme.extendedColors.accentContainer,
        unselectedIconColor = WormholeTheme.extendedColors.onSurfaceMuted,
        unselectedTextColor = WormholeTheme.extendedColors.onSurfaceMuted,
    )
    NavigationBar {
        navigationBarDestinations.forEach { destination ->
            val selected = destination.route == selectedRoute
            NavigationBarItem(
                selected = selected,
                onClick = { onDestinationSelected(destination.route) },
                icon = { NavigationIcon(destination, selected) },
                label = { NavigationLabel(destination.label) },
                colors = colors,
            )
        }
    }
}

/** Medium/expanded rail. Same indicator treatment, all six destinations. */
@Composable
private fun TopLevelNavigationRail(
    selectedRoute: String,
    onDestinationSelected: (String) -> Unit,
) {
    val colors = NavigationRailItemDefaults.colors(
        selectedIconColor = WormholeTheme.extendedColors.accent,
        selectedTextColor = WormholeTheme.extendedColors.accent,
        indicatorColor = WormholeTheme.extendedColors.accentContainer,
        unselectedIconColor = WormholeTheme.extendedColors.onSurfaceMuted,
        unselectedTextColor = WormholeTheme.extendedColors.onSurfaceMuted,
    )
    NavigationRail {
        TopLevelDestination.entries.forEach { destination ->
            val selected = destination.route == selectedRoute
            NavigationRailItem(
                selected = selected,
                onClick = { onDestinationSelected(destination.route) },
                icon = { NavigationIcon(destination, selected) },
                label = { NavigationLabel(destination.label) },
                colors = colors,
            )
        }
    }
}

/** Single-line label. Ellipsis prevents glyph clipping at compact widths while
 * keeping the full text in semantics for screen readers and tests. */
@Composable
private fun NavigationLabel(label: String) {
    Text(
        text = label,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        style = WormholeTheme.typography.labelSmall,
    )
}

/**
 * Navigation icon with a non-color selected-state cue.
 *
 * A short token-shaped bar sits immediately below the glyph only when selected.
 * It lives inside the icon slot, is `contentDescription = null` (purely visual —
 * the Material item already exposes `selected` in semantics), and changes no
 * padding or minimum-size of the item, so touch targets are untouched.
 *
 * The 24.dp glyph size is the Material 3 NavigationBar/NavigationRail icon
 * specification. It is a fixed layout constant of the navigation infrastructure,
 * deliberately not a theme token; no dp value elsewhere in this file.
 */
@Composable
private fun NavigationIcon(destination: TopLevelDestination, selected: Boolean) {
    val spacing = WormholeTheme.spacing
    val shapes = WormholeTheme.shapes
    Box(contentAlignment = Alignment.Center) {
        Icon(
            imageVector = destination.icon,
            contentDescription = null,
            modifier = Modifier.size(24.dp),
        )
        if (selected) {
            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(top = spacing.xs)
                    .size(width = spacing.md, height = spacing.xs)
                    .clip(shapes.pill)
                    .background(WormholeTheme.extendedColors.accent),
            )
        }
    }
}

/** Semantic icon vocabulary: one mapping, shared by bar and rail. */
private val TopLevelDestination.icon: androidx.compose.ui.graphics.vector.ImageVector
    get() = when (this) {
        TopLevelDestination.HOME -> WormholeIcons.Home
        TopLevelDestination.SEND -> WormholeIcons.Send
        TopLevelDestination.RECEIVE -> WormholeIcons.Receive
        TopLevelDestination.TRANSFERRING -> WormholeIcons.Transfers
        TopLevelDestination.HISTORY -> WormholeIcons.History
        TopLevelDestination.SETTINGS -> WormholeIcons.Settings
    }

/**
 * Top-level status banner. The leading icon is chosen from [statusBannerIcon]
 * and is decorative because the text always carries the accessible message;
 * neither state nor meaning is conveyed by color alone.
 */
@Composable
private fun StatusBanner(text: String, appState: UiAppState) {
    val isEngineUnavailable = appState == UiAppState.DEGRADED
    val extended = WormholeTheme.extendedColors
    val spacing = WormholeTheme.spacing
    val container = if (isEngineUnavailable) {
        extended.dangerContainer
    } else {
        WormholeTheme.colorScheme.surfaceVariant
    }
    val content = if (isEngineUnavailable) {
        extended.onDanger
    } else {
        WormholeTheme.colorScheme.onSurfaceVariant
    }
    Surface(color = container, contentColor = content) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = spacing.md, vertical = spacing.sm),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = statusBannerIcon(appState),
                contentDescription = null,
                modifier = Modifier.size(24.dp),
            )
            Spacer(Modifier.width(spacing.sm))
            Text(text = text, style = WormholeTheme.typography.bodyMedium)
        }
    }
}

/**
 * Thin wrapper around WormholeTheme (Team A5). Keeps the shell compiling before
 * A5 lands; the integration lead can replace the body with a direct
 * `WormholeTheme(darkTheme = ..., content = content)` call. Motion gating is
 * applied at the call site (`reducedMotion`) so it is honored today.
 */
@Composable
private fun WormholeThemeScope(reducedMotion: Boolean, content: @Composable () -> Unit) {
    content()
}
