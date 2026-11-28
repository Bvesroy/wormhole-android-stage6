@file:Suppress("unused")

package com.wormhole.android.ui.components.a11y

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.Surface
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.wormhole.android.ui.theme.WormholeTheme

/**
 * Responsive layout primitives for Stage 7 (android-responsive-design skill,
 * UI/STAGE7_CONTRACT.md §2–§3).
 *
 * Rules enforced here:
 *  - Every horizontal gutter and pane gap comes from [WormholeTheme.spacing]; no feature
 *    composable needs to invent a dp value. [MaxContentWidth] is the one infrastructure
 *    constant: Material 3's documented 600dp "readable line length" cap, applied here so
 *    text never stretches unreadably on tablets/foldables/landscape.
 *  - Compact -> single pane (list OR detail). Medium -> single pane by default, but opt-in
 *    two-pane via [AdaptiveTwoPane]'s `forceTwoPane` for large phones/landscape. Expanded ->
 *    list + detail side by side. Widths use `weight` + `widthIn`, never fixed fills that
 *    would clip or overflow.
 *  - Dialogs: [ResponsiveDialogSurface] caps width and pads with theme spacing so a dialog
 *    is usable on a 320dp phone and on an 840dp+ tablet.
 *  - No I/O, no ViewModel access, no production mock data. All content arrives as slots.
 */

/** Material 3 readable-line-length cap, applied to all content panes. */
val MaxContentWidth: Dp = 600.dp

/** Minimum width of the list pane in a two-pane layout (keeps text legible). */
private val MinListPaneWidth: Dp = 240.dp
/** Minimum width of the detail pane in a two-pane layout. */
private val MinDetailPaneWidth: Dp = 280.dp

/**
 * Centres content with a readable max width and safe horizontal padding.
 *
 * Use as the root of a screen (inside the Scaffold content padding) so long text and forms
 * stay comfortable on wide/landscape/foldable windows. Vertical padding is deliberately
 * not applied here — the caller's Scaffold/ScaffoldPadding owns it.
 */
@Composable
fun ResponsiveContent(
    modifier: Modifier = Modifier,
    maxWidth: Dp = MaxContentWidth,
    content: @Composable () -> Unit,
) {
    val spacing = WormholeTheme.spacing
    Box(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = spacing.md),
        contentAlignment = Alignment.TopCenter,
    ) {
        Box(modifier = Modifier.widthIn(max = maxWidth)) {
            content()
        }
    }
}

/**
 * Slot-based adaptive two-pane layout.
 *
 * - [WindowSize.EXPANDED]: list and detail side by side, separated by a hairline divider.
 * - [WindowSize.MEDIUM]: two panes only when [forceTwoPane] is true (e.g. a wide landscape
 *   phone or an unfolded small foldable); otherwise the single visible pane is chosen by
 *   [showDetail].
 * - [WindowSize.COMPACT]: always one pane, chosen by [showDetail].
 *
 * Panes use `weight(1f)` with `widthIn(min = ...)`, so they shrink/grow without clipping.
 */
@Composable
fun AdaptiveTwoPane(
    listPane: @Composable () -> Unit,
    detailPane: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    showDetail: Boolean = false,
    forceTwoPane: Boolean = false,
    windowSize: WindowSize = rememberWindowSizeClass(),
    listWeight: Float = 0.4f,
    detailWeight: Float = 0.6f,
) {
    val twoPane = windowSize == WindowSize.EXPANDED ||
        (windowSize == WindowSize.MEDIUM && forceTwoPane)
    if (!twoPane) {
        Box(modifier = modifier.fillMaxSize()) {
            if (showDetail) detailPane() else listPane()
        }
        return
    }

    val spacing = WormholeTheme.spacing
    Row(modifier = modifier.fillMaxSize(), verticalAlignment = Alignment.Top) {
        Box(
            modifier = Modifier
                .weight(listWeight)
                .widthIn(min = MinListPaneWidth)
                .padding(end = spacing.sm),
        ) { listPane() }
        VerticalDivider(modifier = Modifier.fillMaxHeight().padding(horizontal = spacing.xs))
        Box(
            modifier = Modifier
                .weight(detailWeight)
                .widthIn(min = MinDetailPaneWidth)
                .padding(start = spacing.sm),
        ) { detailPane() }
    }
}

/**
 * Generic convenience wrapper: a lazy list with selection plus a detail slot.
 * Uses `itemsIndexed` so no `key` function is required from callers.
 *
 * On compact/medium the detail pane replaces the list once an item is selected; on expanded
 * both are shown. Selection is owned by the caller (a ViewModel), never stored here:
 * [listItem] should wire its own click to the caller's selection callback.
 */
@Composable
fun <T> AdaptiveTwoPane(
    items: List<T>,
    selectedItem: T?,
    listItem: @Composable (T) -> Unit,
    detail: @Composable (T) -> Unit,
    modifier: Modifier = Modifier,
    emptyContent: @Composable () -> Unit = {},
    forceTwoPane: Boolean = false,
    windowSize: WindowSize = rememberWindowSizeClass(),
) {
    val showDetail = selectedItem != null
    AdaptiveTwoPane(
        modifier = modifier,
        showDetail = showDetail,
        forceTwoPane = forceTwoPane,
        windowSize = windowSize,
        listPane = {
            if (items.isEmpty()) {
                emptyContent()
            } else {
                LazyColumn(modifier = Modifier.fillMaxSize()) {
                    itemsIndexed(items) { _, item ->
                        listItem(item)
                        Spacer(Modifier.height(WormholeTheme.spacing.xs))
                    }
                }
            }
        },
        detailPane = {
            val item = selectedItem
            if (item != null) detail(item) else emptyContent()
        },
    )
}

/**
 * Width-capped, thematically padded surface for dialogs and bottom sheets.
 *
 * Place inside `Dialog { ... }` / `ModalBottomSheet { ... }`. The cap keeps dialogs usable
 * on all window sizes and the theme spacing keeps tap targets and gutters consistent.
 */
@Composable
fun ResponsiveDialogSurface(
    modifier: Modifier = Modifier,
    maxWidth: Dp = MaxContentWidth,
    content: @Composable () -> Unit,
) {
    val spacing = WormholeTheme.spacing
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .widthIn(max = maxWidth),
        shape = WormholeTheme.shapes.medium,
        tonalElevation = WormholeTheme.elevation.high,
        color = WormholeTheme.colorScheme.surface,
    ) {
        Column(modifier = Modifier.padding(horizontal = spacing.lg, vertical = spacing.md)) {
            content()
        }
    }
}
