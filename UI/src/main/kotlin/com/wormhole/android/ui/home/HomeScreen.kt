@file:Suppress("unused")

package com.wormhole.android.ui.home

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.wormhole.android.ui.model.UiAppState
import com.wormhole.android.ui.model.UiDirection
import com.wormhole.android.ui.model.UiFailure
import com.wormhole.android.ui.model.UiMappers
import com.wormhole.android.ui.model.UiTransfer
import com.wormhole.android.ui.model.UiTransferStatus
import com.wormhole.android.ui.theme.WormholeIcons
import com.wormhole.android.ui.theme.WormholeTheme
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/*
 * ============================================================================
 * B3 CONTRACT — HomeViewModel (owned by Team B3, ui/.../home/HomeViewModel.kt)
 * ============================================================================
 *
 * This screen is stateless: it never performs I/O, never resolves a URI, never
 * touches the coordinator, Room, sockets or crypto. It consumes one immutable
 * snapshot and reports user intent through callbacks supplied by the host
 * (B1's NavHost). B3 should expose exactly this public surface so the host can
 * pass the ViewModel straight into HomeScreen without an adapter:
 *
 *   class HomeViewModel(coordinator: TransferCoordinator) : ViewModel(),
 *       HomeViewModelSource {
 *
 *       override val state: StateFlow<HomeViewState>       // built from coordinator.transfers
 *       val effects: SharedFlow<UiEffect>                   // one-shot snackbar/navigation
 *
 *       override fun onDismissNotice()                      // clears statusNotice
 *       override fun onRefresh()                            // re-reads coordinator state
 *   }
 *
 * `HomeViewState` and `HomeViewModelSource` are declared in THIS file (B2 owns
 * them) so this screen compiles before B3 lands. B3 must not declare types with
 * the same names in package com.wormhole.android.ui.home. If B3 prefers its own
 * `HomeUiState`, supply a one-line adapter in the host that maps it into
 * `HomeViewState` — never fake or synthesize fields.
 *
 * Truth rules enforced here:
 *  - `activeTransfers` / `recentTransfers` come only from coordinator snapshots
 *    mapped through UiMappers (§4). No fabricated bytes, speed, ETA or success.
 *  - Progress bars render only when UiTransfer.canShowProgress is true; ETA
 *    only when canShowEta is true; BLOCKED/ENGINE_UNAVAILABLE is disclosed using
 *    UiMappers.failureGuidance and never rendered as an active transfer.
 *  - `engineAvailable == false` means the honest Stage 6/7 reality: actions
 *    remain discoverable but the UI says transfers are unavailable.
 * ============================================================================
 */

/** Immutable snapshot consumed by [HomeScreen]. Produced by B3 from real state. */
data class HomeViewState(
    val appState: UiAppState = UiAppState.IDLE,
    val activeTransfers: List<UiTransfer> = emptyList(),
    val recentTransfers: List<UiTransfer> = emptyList(),
    /** Honest, secret-free notice (e.g. canonical ENGINE_UNAVAILABLE guidance). Null = none. */
    val statusNotice: String? = null,
    /** False in this build until the Stage 4/5 engines exist. Never assumed true. */
    val engineAvailable: Boolean = false,
)

/** Minimal surface B3's HomeViewModel implements (hilt-free; host constructs it). */
interface HomeViewModelSource {
    val state: StateFlow<HomeViewState>
    fun onDismissNotice()
    fun onRefresh()
}

// ---------------------------------------------------------------------------
// Public entry points
// ---------------------------------------------------------------------------

/**
 * Home screen — the product front door.
 *
 * Layout intent: identity → status → two unmistakable primary actions → honest
 * active-transfer summary → recent activity → quick actions. When there is
 * nothing to show, an onboarding card replaces the empty dashboard.
 *
 * Send and Receive are reachable in exactly one tap from home; every other
 * destination is one further tap through QuickActions.
 *
 * @param viewModel B3's HomeViewModel (or any [HomeViewModelSource]).
 * @param onOpenSend host callback into B1's `send` route.
 * @param onOpenReceive host callback into B1's `receive` route.
 * @param onOpenTransfers host callback into B1's `transfers` route.
 * @param onOpenHistory host callback into B1's `history` route.
 * @param onOpenSettings host callback into B1's `settings` route.
 * @param onOpenTransferDetail host callback into `transfers/{id}`.
 */
@Composable
fun HomeScreen(
    viewModel: HomeViewModelSource,
    onOpenSend: () -> Unit,
    onOpenReceive: () -> Unit,
    onOpenTransfers: () -> Unit,
    onOpenHistory: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenTransferDetail: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    HomeScreenContent(
        state = state,
        onOpenSend = onOpenSend,
        onOpenReceive = onOpenReceive,
        onOpenTransfers = onOpenTransfers,
        onOpenHistory = onOpenHistory,
        onOpenSettings = onOpenSettings,
        onOpenTransferDetail = onOpenTransferDetail,
        onDismissNotice = viewModel::onDismissNotice,
        onRefresh = viewModel::onRefresh,
        modifier = modifier,
    )
}

/**
 * Direct overload for B3's concrete [HomeViewModel]. B3 keeps its canonical
 * `StateFlow<HomeUiState>` (contract §5) and supplies the two alias intents, so
 * this adapter is the only mapping needed — no fake fields, no synthesized
 * transfer state. The host (WormholeAppRoot) passes the ViewModel straight in.
 */
@Composable
fun HomeScreen(
    viewModel: HomeViewModel,
    onOpenSend: () -> Unit,
    onOpenReceive: () -> Unit,
    onOpenTransfers: () -> Unit,
    onOpenHistory: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenTransferDetail: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val uiState by viewModel.state.collectAsStateWithLifecycle()
    val state = HomeViewState(
        appState = uiState.appState,
        // Split authoritative runs from history using only terminal state; no
        // fabricated progress. BLOCKED rows stay visible in the active summary.
        activeTransfers = uiState.transfers.filter { !it.isTerminal || it.status == UiTransferStatus.BLOCKED },
        recentTransfers = uiState.recentHistory,
        statusNotice = uiState.banner?.message,
        engineAvailable = uiState.error != UiFailure.ENGINE_UNAVAILABLE &&
            uiState.transfers.none { it.failure == UiFailure.ENGINE_UNAVAILABLE } &&
            uiState.appState != UiAppState.DEGRADED,
    )
    HomeScreenContent(
        state = state,
        onOpenSend = onOpenSend,
        onOpenReceive = onOpenReceive,
        onOpenTransfers = onOpenTransfers,
        onOpenHistory = onOpenHistory,
        onOpenSettings = onOpenSettings,
        onOpenTransferDetail = onOpenTransferDetail,
        onDismissNotice = viewModel::onDismissNotice,
        onRefresh = viewModel::onRefresh,
        modifier = modifier,
    )
}

/**
 * State-only overload for previews, Compose tests and hosts that already
 * collect the ViewModel flow themselves. No behavior differs between overloads.
 */
@Composable
fun HomeScreen(
    state: HomeViewState,
    onOpenSend: () -> Unit,
    onOpenReceive: () -> Unit,
    onOpenTransfers: () -> Unit,
    onOpenHistory: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenTransferDetail: (String) -> Unit,
    onDismissNotice: () -> Unit,
    onRefresh: () -> Unit,
    modifier: Modifier = Modifier,
) {
    HomeScreenContent(
        state = state,
        onOpenSend = onOpenSend,
        onOpenReceive = onOpenReceive,
        onOpenTransfers = onOpenTransfers,
        onOpenHistory = onOpenHistory,
        onOpenSettings = onOpenSettings,
        onOpenTransferDetail = onOpenTransferDetail,
        onDismissNotice = onDismissNotice,
        onRefresh = onRefresh,
        modifier = modifier,
    )
}

@Composable
private fun HomeScreenContent(
    state: HomeViewState,
    onOpenSend: () -> Unit,
    onOpenReceive: () -> Unit,
    onOpenTransfers: () -> Unit,
    onOpenHistory: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenTransferDetail: (String) -> Unit,
    onDismissNotice: () -> Unit,
    onRefresh: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val space = WormholeTheme.spacing
    val type = WormholeTheme.typography
    val colors = WormholeTheme.colorScheme
    val extended = WormholeTheme.extendedColors

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(colors.background)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = space.md, vertical = space.lg),
        verticalArrangement = Arrangement.spacedBy(space.md),
    ) {
        // 1. Identity ---------------------------------------------------------
        HomeHeader(engineAvailable = state.engineAvailable)

        // 2. Connection / app status -------------------------------------------
        StatusSection(
            appState = state.appState,
            notice = state.statusNotice,
            engineAvailable = state.engineAvailable,
            onDismissNotice = onDismissNotice,
            onRefresh = onRefresh,
        )

        // 3. Primary actions ---------------------------------------------------
        BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
            val twoColumns = maxWidth >= space.xxl * 9
            if (twoColumns) {
                Row(horizontalArrangement = Arrangement.spacedBy(space.md)) {
                    SendActionCard(
                        onClick = onOpenSend,
                        modifier = Modifier.weight(1f),
                    )
                    ReceiveActionCard(
                        onClick = onOpenReceive,
                        modifier = Modifier.weight(1f),
                    )
                }
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(space.sm)) {
                    SendActionCard(onClick = onOpenSend, modifier = Modifier.fillMaxWidth())
                    ReceiveActionCard(onClick = onOpenReceive, modifier = Modifier.fillMaxWidth())
                }
            }
        }

        // 4. Either onboarding, or truthful transfer content -------------------
        val hasAnyTransfer = state.activeTransfers.isNotEmpty() || state.recentTransfers.isNotEmpty()
        if (!hasAnyTransfer) {
            OnboardingCard(
                onOpenSend = onOpenSend,
                onOpenReceive = onOpenReceive,
                engineAvailable = state.engineAvailable,
            )
        } else {
            ActiveTransferSummary(
                transfers = state.activeTransfers,
                onOpenTransfers = onOpenTransfers,
                onOpenTransferDetail = onOpenTransferDetail,
            )
            RecentActivity(
                transfers = state.recentTransfers,
                onOpenHistory = onOpenHistory,
                onOpenTransferDetail = onOpenTransferDetail,
            )
        }

        // 5. Quick actions -----------------------------------------------------
        QuickActions(
            onOpenTransfers = onOpenTransfers,
            onOpenHistory = onOpenHistory,
            onOpenSettings = onOpenSettings,
        )

        // 6. Honest capability footnote ----------------------------------------
        if (!state.engineAvailable) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(space.sm),
            ) {
                Icon(
                    imageVector = WormholeIcons.Info,
                    contentDescription = null, // paired visible guidance text below
                    tint = extended.onSurfaceMuted,
                    modifier = Modifier
                        .size(space.md)
                        .clearAndSetSemantics {},
                )
                Text(
                    text = UiMappers.failureGuidance(UiFailure.ENGINE_UNAVAILABLE),
                    style = type.bodySmall,
                    color = extended.onSurfaceMuted,
                    modifier = Modifier.weight(1f),
                )
            }
        }
        Spacer(modifier = Modifier.padding(bottom = space.sm))
    }
}

// ---------------------------------------------------------------------------
// Identity
// ---------------------------------------------------------------------------

@Composable
private fun HomeHeader(engineAvailable: Boolean) {
    val space = WormholeTheme.spacing
    val type = WormholeTheme.typography
    val colors = WormholeTheme.colorScheme
    val extended = WormholeTheme.extendedColors

    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(space.md),
    ) {
        // Distinctive, dependency-free mark: a ring around a smaller ring — a
        // "wormhole" — drawn with composable primitives, not an asset or I/O.
        Box(
            modifier = Modifier
                .size(space.xl + space.md)
                .clip(CircleShape)
                .background(extended.accentContainer)
                .semantics { contentDescription = "Wormhole" },
            contentAlignment = Alignment.Center,
        ) {
            Box(
                modifier = Modifier
                    .size(space.lg)
                    .clip(CircleShape)
                    .background(extended.accent),
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    modifier = Modifier
                        .size(space.sm)
                        .clip(CircleShape)
                        .background(colors.background),
                )
            }
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = "Wormhole",
                style = type.headlineLarge,
                color = colors.onBackground,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = if (engineAvailable) {
                    "Private file transfer, end to end."
                } else {
                    "Private file transfer — engines unavailable in this build."
                },
                style = type.bodyMedium,
                color = extended.onSurfaceMuted,
            )
        }
    }
}

// ---------------------------------------------------------------------------
// Status
// ---------------------------------------------------------------------------

@Composable
private fun StatusSection(
    appState: UiAppState,
    notice: String?,
    engineAvailable: Boolean,
    onDismissNotice: () -> Unit,
    onRefresh: () -> Unit,
) {
    val space = WormholeTheme.spacing
    val type = WormholeTheme.typography
    val extended = WormholeTheme.extendedColors

    val degraded = !engineAvailable || appState == UiAppState.DEGRADED
    val label = statusLabel(appState, degraded)
    val icon = statusIconFor(appState, degraded)

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = WormholeTheme.shapes.medium,
        colors = CardDefaults.cardColors(
            containerColor = if (degraded) extended.dangerContainer else extended.accentContainer,
            contentColor = if (degraded) extended.onDanger else extended.onAccentContainer,
        ),
        elevation = CardDefaults.cardElevation(defaultElevation = WormholeTheme.elevation.low),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = space.xxl) // >=48dp touch target for the row's buttons
                .padding(space.md)
                .semantics(mergeDescendants = true) {
                    contentDescription = listOfNotNull("Status: $label", notice)
                        .joinToString(". ")
                },
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(space.sm),
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null, // label carries the meaning inside merged node
                modifier = Modifier
                    .size(space.md)
                    .clearAndSetSemantics {},
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(text = label, style = type.titleSmall)
                if (notice != null) {
                    Text(text = notice, style = type.bodySmall)
                }
            }
        }
        HorizontalDivider(color = WormholeTheme.colorScheme.outlineVariant)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.End,
        ) {
            if (notice != null) {
                TextButton(onClick = onDismissNotice) { Text("Dismiss") }
            } else {
                TextButton(onClick = onRefresh) { Text("Refresh") }
            }
        }
    }
}

/** Text label for the status banner — always present, never color-only. */
private fun statusLabel(state: UiAppState, degraded: Boolean): String = when {
    degraded -> "Transfer engines unavailable"
    state == UiAppState.CONNECTING -> "Connecting to peer…"
    state == UiAppState.AWAITING_ACCEPT -> "Waiting for the recipient to accept…"
    state == UiAppState.TRANSFERRING -> "Transfer in progress"
    state == UiAppState.RECOVERING -> "Recovering transfer state…"
    else -> "Idle — no active session"
}

/**
 * Banner icon from the single [WormholeIcons] vocabulary, mirroring the shared
 * semantic status mapping (degraded/error → Error, in-flight → Refresh/Send,
 * idle → Info) without inventing new glyphs.
 */
private fun statusIconFor(state: UiAppState, degraded: Boolean): ImageVector = when {
    degraded -> WormholeIcons.Error
    state == UiAppState.CONNECTING -> WormholeIcons.Refresh
    state == UiAppState.AWAITING_ACCEPT -> WormholeIcons.Refresh
    state == UiAppState.TRANSFERRING -> WormholeIcons.Send
    state == UiAppState.RECOVERING -> WormholeIcons.Refresh
    else -> WormholeIcons.Info
}

// ---------------------------------------------------------------------------
// Primary actions
// ---------------------------------------------------------------------------

@Composable
private fun SendActionCard(onClick: () -> Unit, modifier: Modifier = Modifier) {
    val space = WormholeTheme.spacing
    val type = WormholeTheme.typography
    val extended = WormholeTheme.extendedColors

    Card(
        onClick = onClick,
        modifier = modifier
            .heightIn(min = space.xxl + space.lg)
            .semantics { contentDescription = "Send files. Choose files and share a one-time code." },
        shape = WormholeTheme.shapes.large,
        colors = CardDefaults.cardColors(
            containerColor = extended.accent,
            contentColor = extended.onAccent,
        ),
        elevation = CardDefaults.cardElevation(defaultElevation = WormholeTheme.elevation.medium),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(space.md),
            verticalArrangement = Arrangement.spacedBy(space.sm),
        ) {
            Icon(
                imageVector = WormholeIcons.Send,
                contentDescription = null, // card label describes the action
                modifier = Modifier
                    .size(space.lg)
                    .clearAndSetSemantics {},
            )
            Text(text = "Send files", style = type.titleLarge)
            Text(
                text = "Choose files and share a one-time code.",
                style = type.bodyMedium,
                color = extended.onAccent,
            )
        }
    }
}

@Composable
private fun ReceiveActionCard(onClick: () -> Unit, modifier: Modifier = Modifier) {
    val space = WormholeTheme.spacing
    val type = WormholeTheme.typography
    val extended = WormholeTheme.extendedColors

    Card(
        onClick = onClick,
        modifier = modifier
            .heightIn(min = space.xxl + space.lg)
            .semantics { contentDescription = "Receive files. Enter a code to accept a transfer." },
        shape = WormholeTheme.shapes.large,
        colors = CardDefaults.cardColors(
            containerColor = extended.accentContainer,
            contentColor = extended.onAccentContainer,
        ),
        elevation = CardDefaults.cardElevation(defaultElevation = WormholeTheme.elevation.low),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(space.md),
            verticalArrangement = Arrangement.spacedBy(space.sm),
        ) {
            Icon(
                imageVector = WormholeIcons.Receive,
                contentDescription = null, // card label describes the action
                modifier = Modifier
                    .size(space.lg)
                    .clearAndSetSemantics {},
            )
            Text(text = "Receive files", style = type.titleLarge)
            Text(
                text = "Enter a code to accept a transfer.",
                style = type.bodyMedium,
                color = extended.onAccentContainer,
            )
        }
    }
}

// ---------------------------------------------------------------------------
// Onboarding (replaces the empty dashboard)
// ---------------------------------------------------------------------------

@Composable
private fun OnboardingCard(
    onOpenSend: () -> Unit,
    onOpenReceive: () -> Unit,
    engineAvailable: Boolean,
) {
    val space = WormholeTheme.spacing
    val type = WormholeTheme.typography
    val colors = WormholeTheme.colorScheme
    val extended = WormholeTheme.extendedColors

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = WormholeTheme.shapes.large,
        colors = CardDefaults.cardColors(
            containerColor = colors.surfaceVariant,
            contentColor = colors.onSurfaceVariant,
        ),
        elevation = CardDefaults.cardElevation(defaultElevation = WormholeTheme.elevation.none),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(space.lg),
            verticalArrangement = Arrangement.spacedBy(space.md),
        ) {
            Text(text = "How Wormhole works", style = type.headlineSmall)
            Text(
                text = "Wormhole moves files directly between devices with a short, " +
                    "one-time code. No account, no cloud upload. Pick a side to begin.",
                style = type.bodyMedium,
            )
            StepLine(number = "1", text = "One device sends files and shares a code.")
            StepLine(number = "2", text = "The other enters the code and accepts.")
            StepLine(number = "3", text = "The transfer runs peer to peer, then ends.")
            if (!engineAvailable) {
                Text(
                    text = UiMappers.failureGuidance(UiFailure.ENGINE_UNAVAILABLE),
                    style = type.bodySmall,
                    color = extended.danger,
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(space.sm)) {
                Button(onClick = onOpenSend, modifier = Modifier.weight(1f)) {
                    Text("Send a file")
                }
                FilledTonalButton(onClick = onOpenReceive, modifier = Modifier.weight(1f)) {
                    Text("Receive a file")
                }
            }
        }
    }
}

@Composable
private fun StepLine(number: String, text: String) {
    val space = WormholeTheme.spacing
    val type = WormholeTheme.typography
    val extended = WormholeTheme.extendedColors

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = space.xxl), // roomy even at 200% font scale
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(space.sm),
    ) {
        Box(
            modifier = Modifier
                .size(space.lg)
                .clip(CircleShape)
                .background(extended.accentMuted)
                .clearAndSetSemantics {}, // step number is conveyed by the visible text
            contentAlignment = Alignment.Center,
        ) {
            Text(text = number, style = type.labelMedium, color = extended.onAccent)
        }
        Text(text = text, style = type.bodyMedium, modifier = Modifier.weight(1f))
    }
}

// ---------------------------------------------------------------------------
// Active transfer summary
// ---------------------------------------------------------------------------

@Composable
private fun ActiveTransferSummary(
    transfers: List<UiTransfer>,
    onOpenTransfers: () -> Unit,
    onOpenTransferDetail: (String) -> Unit,
) {
    val space = WormholeTheme.spacing
    val type = WormholeTheme.typography
    val colors = WormholeTheme.colorScheme
    val extended = WormholeTheme.extendedColors

    if (transfers.isEmpty()) return

    SectionHeader(
        title = "Active transfers",
        actionLabel = "View all",
        onAction = onOpenTransfers,
    )
    // At most two rows: a summary, never a second dashboard.
    transfers.take(2).forEach { transfer ->
        Card(
            onClick = { onOpenTransferDetail(transfer.id) },
            modifier = Modifier
                .fillMaxWidth()
                .semantics {
                    contentDescription = "Transfer ${transfer.displayName}, " +
                        "${statusLabelFor(transfer.status)}. Open details."
                },
            shape = WormholeTheme.shapes.medium,
            colors = CardDefaults.cardColors(
                containerColor = colors.surface,
                contentColor = colors.onSurface,
            ),
            elevation = CardDefaults.cardElevation(defaultElevation = WormholeTheme.elevation.low),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(space.md),
                verticalArrangement = Arrangement.spacedBy(space.sm),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(space.sm),
                ) {
                    Text(
                        text = directionArrow(transfer.direction),
                        style = type.titleMedium,
                        color = colors.onSurface,
                        modifier = Modifier.clearAndSetSemantics {},
                    )
                    Text(
                        text = transfer.displayName,
                        style = type.titleMedium,
                        modifier = Modifier.weight(1f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    StatusChip(status = transfer.status, failure = transfer.failure)
                }
                Text(
                    text = truthfulDetail(transfer),
                    style = type.bodySmall,
                    color = extended.onSurfaceMuted,
                )
                if (transfer.canShowProgress) {
                    LinearProgressIndicator(
                        progress = { transfer.progressFraction },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("Details", style = type.labelMedium, color = colors.onSurfaceVariant)
                    Icon(
                        imageVector = WormholeIcons.Open,
                        contentDescription = null, // "Details" text + card semantics carry meaning
                        tint = colors.onSurfaceVariant,
                        modifier = Modifier
                            .size(space.md)
                            .clearAndSetSemantics {},
                    )
                }
            }
        }
    }
}

// ---------------------------------------------------------------------------
// Recent activity
// ---------------------------------------------------------------------------

@Composable
private fun RecentActivity(
    transfers: List<UiTransfer>,
    onOpenHistory: () -> Unit,
    onOpenTransferDetail: (String) -> Unit,
) {
    val space = WormholeTheme.spacing
    val type = WormholeTheme.typography
    val colors = WormholeTheme.colorScheme
    val extended = WormholeTheme.extendedColors

    if (transfers.isEmpty()) return

    SectionHeader(
        title = "Recent activity",
        actionLabel = "History",
        onAction = onOpenHistory,
    )
    transfers.take(3).forEach { transfer ->
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = space.xxl)
                .clickable(
                    role = Role.Button,
                    onClick = { onOpenTransferDetail(transfer.id) },
                )
                .padding(vertical = space.sm)
                .semantics {
                    contentDescription = "${transfer.displayName}, " +
                        "${statusLabelFor(transfer.status)}. Open details."
                },
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(space.sm),
        ) {
            // Direction arrow is meaningful: announced via the row's semantics and
            // paired with the "Sent"/"Received" text below, so keep it decorative.
            Text(
                text = directionArrow(transfer.direction),
                style = type.titleMedium,
                color = colors.onSurface,
                modifier = Modifier.clearAndSetSemantics {},
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = transfer.displayName,
                    style = type.titleSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = listOfNotNull(
                        if (transfer.direction == UiDirection.SEND) "Sent" else "Received",
                        shortDate(transfer.startedAt),
                    ).joinToString(" · "),
                    style = type.bodySmall,
                    color = extended.onSurfaceMuted,
                )
            }
            StatusChip(status = transfer.status, failure = transfer.failure)
            Icon(
                imageVector = WormholeIcons.Open,
                contentDescription = null, // row semantics already announce "Open details"
                tint = colors.onSurfaceVariant,
                modifier = Modifier
                    .size(space.md)
                    .clearAndSetSemantics {},
            )
        }
    }
}

// ---------------------------------------------------------------------------
// Quick actions
// ---------------------------------------------------------------------------

@Composable
private fun QuickActions(
    onOpenTransfers: () -> Unit,
    onOpenHistory: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    val space = WormholeTheme.spacing

    SectionHeader(title = "Quick actions", actionLabel = null, onAction = {})
    // Equal-width chips wrap naturally at narrow widths because each chip's
    // content is compact; a Row with weights keeps one-tap access on all sizes.
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(space.sm),
    ) {
        QuickChip(
            label = "Transfers",
            icon = WormholeIcons.Transfers,
            onClick = onOpenTransfers,
            modifier = Modifier.weight(1f),
        )
        QuickChip(
            label = "History",
            icon = WormholeIcons.History,
            onClick = onOpenHistory,
            modifier = Modifier.weight(1f),
        )
        QuickChip(
            label = "Settings",
            icon = WormholeIcons.Settings,
            onClick = onOpenSettings,
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
private fun QuickChip(
    label: String,
    icon: ImageVector,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val space = WormholeTheme.spacing
    val type = WormholeTheme.typography
    val colors = WormholeTheme.colorScheme

    OutlinedButton(
        onClick = onClick,
        modifier = modifier
            .heightIn(min = space.xxl + space.sm) // >=48dp; extra room for 200% font scale
            .semantics { contentDescription = "Open $label" },
        shape = WormholeTheme.shapes.medium,
    ) {
        Column(
            verticalArrangement = Arrangement.spacedBy(space.xs),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null, // label below names the destination
                modifier = Modifier
                    .size(space.md)
                    .clearAndSetSemantics {},
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = label,
                    style = type.labelMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Icon(
                    imageVector = WormholeIcons.Open,
                    contentDescription = null, // "Open $label" semantics carry meaning
                    tint = colors.onSurfaceVariant,
                    modifier = Modifier
                        .size(space.sm)
                        .clearAndSetSemantics {},
                )
            }
        }
    }
}

// ---------------------------------------------------------------------------
// Shared small pieces
// ---------------------------------------------------------------------------

@Composable
private fun SectionHeader(title: String, actionLabel: String?, onAction: () -> Unit) {
    val space = WormholeTheme.spacing
    val type = WormholeTheme.typography

    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(space.sm),
        ) {
            Text(text = title, style = type.titleMedium, modifier = Modifier.weight(1f))
            if (actionLabel != null) {
                TextButton(onClick = onAction) { Text(actionLabel) }
            }
        }
        HorizontalDivider(color = WormholeTheme.colorScheme.outlineVariant)
    }
}

@Composable
private fun StatusChip(status: UiTransferStatus, failure: UiFailure) {
    val space = WormholeTheme.spacing
    val type = WormholeTheme.typography
    val colors = WormholeTheme.colorScheme
    val extended = WormholeTheme.extendedColors

    val (label, container, content) = when {
        status == UiTransferStatus.BLOCKED || failure == UiFailure.ENGINE_UNAVAILABLE ->
            Triple("Unavailable", extended.dangerContainer, extended.onDanger)
        status == UiTransferStatus.COMPLETED ->
            Triple("Completed", extended.successContainer, extended.onSuccess)
        status == UiTransferStatus.FAILED || status == UiTransferStatus.INTERRUPTED ->
            Triple("Failed", extended.dangerContainer, extended.onDanger)
        status == UiTransferStatus.CANCELLED ->
            Triple("Cancelled", extended.warningContainer, extended.onWarning)
        status == UiTransferStatus.TRANSFERRING ->
            Triple("Transferring", extended.accentContainer, extended.onAccentContainer)
        status == UiTransferStatus.CONNECTING || status == UiTransferStatus.PREPARING ->
            Triple("Connecting", extended.accentContainer, extended.onAccentContainer)
        else -> Triple("Waiting", colors.surfaceVariant, colors.onSurfaceVariant)
    }
    Surface(
        shape = WormholeTheme.shapes.pill,
        color = container,
        contentColor = content,
        modifier = Modifier.semantics(mergeDescendants = true) {
            contentDescription = "Status: $label"
        },
    ) {
        Text(
            text = label,
            style = type.labelSmall,
            modifier = Modifier.padding(horizontal = space.sm, vertical = space.xs),
        )
    }
}

private fun directionArrow(direction: UiDirection): String =
    if (direction == UiDirection.SEND) "↑" else "↓"

/** Short status label used in merged row semantics. */
private fun statusLabelFor(status: UiTransferStatus): String = when (status) {
    UiTransferStatus.BLOCKED -> "unavailable"
    UiTransferStatus.COMPLETED -> "completed"
    UiTransferStatus.FAILED -> "failed"
    UiTransferStatus.INTERRUPTED -> "interrupted"
    UiTransferStatus.CANCELLED -> "cancelled"
    UiTransferStatus.TRANSFERRING -> "transferring"
    UiTransferStatus.CONNECTING -> "connecting"
    UiTransferStatus.PREPARING -> "preparing"
    UiTransferStatus.WAITING -> "waiting"
}

/** Honest one-line detail. No ETA or bytes when the model forbids them. */
private fun truthfulDetail(transfer: UiTransfer): String {
    if (transfer.status == UiTransferStatus.BLOCKED ||
        transfer.failure == UiFailure.ENGINE_UNAVAILABLE
    ) {
        return UiMappers.failureGuidance(UiFailure.ENGINE_UNAVAILABLE)
    }
    transfer.detail?.let { return it }
    return when (transfer.status) {
        UiTransferStatus.TRANSFERRING -> if (transfer.canShowEta) {
            "${formatBytes(transfer.bytesTransferred)} of ${formatBytes(transfer.bytesTotal)} · " +
                "${transfer.etaSeconds}s left"
        } else {
            "${formatBytes(transfer.bytesTransferred)} of ${formatBytes(transfer.bytesTotal)}"
        }
        UiTransferStatus.COMPLETED -> "Transfer complete"
        UiTransferStatus.WAITING -> "Waiting for peer"
        UiTransferStatus.CONNECTING -> "Establishing connection"
        UiTransferStatus.PREPARING -> "Preparing transfer"
        UiTransferStatus.FAILED -> UiMappers.failureGuidance(transfer.failure)
            .ifBlank { "Transfer failed" }
        UiTransferStatus.CANCELLED -> "Transfer cancelled"
        UiTransferStatus.INTERRUPTED -> "Transfer interrupted"
        UiTransferStatus.BLOCKED -> UiMappers.failureGuidance(UiFailure.ENGINE_UNAVAILABLE)
    }
}

private fun formatBytes(bytes: Long): String {
    if (bytes <= 0L) return "0 B"
    val units = arrayOf("B", "KB", "MB", "GB", "TB")
    var value = bytes.toDouble()
    var unit = 0
    while (value >= 1024.0 && unit < units.lastIndex) {
        value /= 1024.0
        unit++
    }
    return String.format(Locale.getDefault(), "%.1f %s", value, units[unit])
}

private val shortDateFormatter: DateTimeFormatter = DateTimeFormatter.ofPattern("MMM d", Locale.getDefault())

private fun shortDate(epochMillis: Long): String = if (epochMillis <= 0L) {
    ""
} else {
    try {
        LocalDate.ofInstant(java.time.Instant.ofEpochMilli(epochMillis), ZoneId.systemDefault())
            .format(shortDateFormatter)
    } catch (_: Exception) {
        ""
    }
}

// ---------------------------------------------------------------------------
// Previews (fake data allowed here only)
// ---------------------------------------------------------------------------

private class PreviewViewModel(initial: HomeViewState) : HomeViewModelSource {
    override val state: StateFlow<HomeViewState> = MutableStateFlow(initial).asStateFlow()
    override fun onDismissNotice() = Unit
    override fun onRefresh() = Unit
}

@Preview(showBackground = true, name = "Home — onboarding")
@Composable
private fun HomeOnboardingPreview() {
    WormholeTheme {
        HomeScreen(
            viewModel = PreviewViewModel(HomeViewState()),
            onOpenSend = {},
            onOpenReceive = {},
            onOpenTransfers = {},
            onOpenHistory = {},
            onOpenSettings = {},
            onOpenTransferDetail = {},
        )
    }
}

@Preview(showBackground = true, name = "Home — degraded with activity")
@Composable
private fun HomeActivityPreview() {
    WormholeTheme {
        HomeScreen(
            state = HomeViewState(
                appState = UiAppState.DEGRADED,
                engineAvailable = false,
                activeTransfers = listOf(
                    UiTransfer(
                        id = "fake-1",
                        displayName = "trip-photos.zip",
                        direction = UiDirection.SEND,
                        status = UiTransferStatus.BLOCKED,
                        failure = UiFailure.ENGINE_UNAVAILABLE,
                    ),
                ),
                recentTransfers = listOf(
                    UiTransfer(
                        id = "fake-2",
                        displayName = "notes.pdf",
                        direction = UiDirection.RECEIVE,
                        status = UiTransferStatus.COMPLETED,
                        startedAt = System.currentTimeMillis(),
                    ),
                ),
            ),
            onOpenSend = {},
            onOpenReceive = {},
            onOpenTransfers = {},
            onOpenHistory = {},
            onOpenSettings = {},
            onOpenTransferDetail = {},
            onDismissNotice = {},
            onRefresh = {},
        )
    }
}
