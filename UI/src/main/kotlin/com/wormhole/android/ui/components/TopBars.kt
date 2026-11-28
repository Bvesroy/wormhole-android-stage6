package com.wormhole.android.ui.components

import androidx.compose.foundation.layout.RowScope
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LargeTopAppBar
import androidx.compose.material3.MediumTopAppBar
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import com.wormhole.android.ui.theme.WormholeIcons
import com.wormhole.android.ui.theme.WormholeTheme

/** One action rendered in a top bar's trailing slot. */
data class TopBarAction(
    val icon: ImageVector,
    val contentDescription: String,
    val onClick: () -> Unit,
    val enabled: Boolean = true,
)

/** Visual variant of the standard top bar. */
enum class TopBarVariant {
    /** Single-line, compact. */
    Compact,
    /** Elevated medium bar for section headers. */
    Medium,
    /** Large bar with extra breathing room for top-level destinations. */
    Large,
}

/**
 * Standard app bar. Title and all actions use WormholeTheme tokens; navigation and
 * action icons are [IconButton]s with 48dp targets and content descriptions. Colors
 * follow tonal elevation (surface + low elevation), never heavy shadows.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun WormholeTopBar(
    title: String,
    modifier: Modifier = Modifier,
    variant: TopBarVariant = TopBarVariant.Compact,
    subtitle: String? = null,
    navigationIcon: ImageVector? = WormholeIcons.Back,
    navigationContentDescription: String = "Navigate back",
    onNavigate: (() -> Unit)? = null,
    actions: List<TopBarAction> = emptyList(),
) {
    val colors = WormholeTheme.colorScheme
    val type = WormholeTheme.typography
    val scrollBehavior = when (variant) {
        TopBarVariant.Compact -> TopAppBarDefaults.pinnedScrollBehavior()
        TopBarVariant.Medium -> TopAppBarDefaults.enterAlwaysScrollBehavior()
        TopBarVariant.Large -> TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    }
    val colorsSpec = TopAppBarDefaults.topAppBarColors(
        containerColor = colors.surface,
        scrolledContainerColor = colors.surfaceVariant,
        navigationIconContentColor = colors.onSurface,
        titleContentColor = colors.onSurface,
        actionIconContentColor = colors.onSurfaceVariant,
    )
    val nav: @Composable () -> Unit = if (navigationIcon != null && onNavigate != null) {
        {
            IconButton(
                imageVector = navigationIcon,
                contentDescription = navigationContentDescription,
                onClick = onNavigate,
                tint = colors.onSurface,
            )
        }
    } else {
        {}
    }
    val trailing: @Composable RowScope.() -> Unit = {
        actions.forEach { action ->
            IconButton(
                imageVector = action.icon,
                contentDescription = action.contentDescription,
                onClick = action.onClick,
                enabled = action.enabled,
                tint = colors.onSurfaceVariant,
            )
        }
    }
    val titleContent: @Composable () -> Unit = {
        Text(
            text = title,
            style = when (variant) {
                TopBarVariant.Large -> type.headlineMedium
                TopBarVariant.Medium, TopBarVariant.Compact -> type.titleLarge
            },
        )
        if (subtitle != null && variant != TopBarVariant.Compact) {
            Text(text = subtitle, style = type.bodySmall, color = colors.onSurfaceVariant)
        }
    }

    when (variant) {
        TopBarVariant.Compact -> TopAppBar(
            modifier = modifier,
            title = titleContent,
            navigationIcon = nav,
            actions = trailing,
            colors = colorsSpec,
            scrollBehavior = scrollBehavior,
        )
        TopBarVariant.Medium -> MediumTopAppBar(
            modifier = modifier,
            title = titleContent,
            navigationIcon = nav,
            actions = trailing,
            colors = colorsSpec,
            scrollBehavior = scrollBehavior,
        )
        TopBarVariant.Large -> LargeTopAppBar(
            modifier = modifier,
            title = titleContent,
            navigationIcon = nav,
            actions = trailing,
            colors = colorsSpec,
            scrollBehavior = scrollBehavior,
        )
    }
}

/**
 * Contextual action bar for selection/action modes. Uses the accent container token
 * so it is visually distinct from the standard bar and exposes a close action.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun WormholeContextualTopBar(
    title: String,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    actions: List<TopBarAction> = emptyList(),
) {
    val extended = WormholeTheme.extendedColors
    val onAccent = extended.onAccentContainer
    TopAppBar(
        modifier = modifier,
        title = {
            Text(
                text = title,
                style = WormholeTheme.typography.titleLarge,
                color = onAccent,
            )
        },
        navigationIcon = {
            IconButton(
                imageVector = WormholeIcons.Close,
                contentDescription = "Close selection",
                onClick = onClose,
                tint = onAccent,
            )
        },
        actions = {
            actions.forEach { action ->
                IconButton(
                    imageVector = action.icon,
                    contentDescription = action.contentDescription,
                    onClick = action.onClick,
                    enabled = action.enabled,
                    tint = onAccent,
                )
            }
        },
        colors = TopAppBarDefaults.topAppBarColors(
            containerColor = extended.accentContainer,
            scrolledContainerColor = extended.accentContainer,
            navigationIconContentColor = onAccent,
            titleContentColor = onAccent,
            actionIconContentColor = onAccent,
        ),
    )
}
