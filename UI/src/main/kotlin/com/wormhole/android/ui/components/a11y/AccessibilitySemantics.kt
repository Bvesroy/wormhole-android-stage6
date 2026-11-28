package com.wormhole.android.ui.components.a11y

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import com.wormhole.android.ui.model.UiDirection
import com.wormhole.android.ui.model.UiFailure
import com.wormhole.android.ui.model.UiTransfer
import com.wormhole.android.ui.model.UiTransferStatus
import com.wormhole.android.ui.theme.WormholeTheme
import kotlin.math.roundToInt

/**
 * Screen-reader semantics helpers for Stage 7 (android-accessibility skill;
 * UI/STAGE7_CONTRACT.md §4).
 *
 * Design rules enforced here:
 *  - **No color-only communication.** Every transfer state has a textual label and a
 *    spoken content description, so status is never conveyed by color alone.
 *  - Honest state: [UiTransferStatus.BLOCKED] is described as "unavailable", never as
 *    a completed or successful transfer. Progress is described only from real byte
 *    counts ([UiTransfer.canShowProgress]); no fabricated percentages.
 *  - Plain builders are pure functions — unit-testable on the JVM without a device,
 *    and callable from ViewModels/tests/previews as well as Composables.
 *  - Composables perform **no I/O**: they only decorate semantics, and announcements
 *    are delivered through Compose's [LiveRegionMode] mechanism.
 *
 * The public API is grouped as:
 *  1. Pure status/failure label builders ([statusLabel], [statusContentDescription],
 *     [announcementForTransfer], [progressPercent], ...).
 *  2. A [semanticRole] modifier and thin role wrapper composables
 *     ([SemanticButton], [SemanticHeading], [SemanticAlert], [SemanticStatus],
 *     [SemanticImage], [LiveRegionText]).
 *  3. Merge/clear helpers ([mergedDescription], [decorative]).
 *  4. [rememberStateAnnouncer] / [StateAnnouncer] for announcing meaningful state
 *     changes exactly once.
 */

// ---------------------------------------------------------------------------
// Plain, pure builders — no Composition, no I/O.
// ---------------------------------------------------------------------------

/**
 * Short human-readable label for a transfer status. This is the single source of
 * truth for status wording; feature UI should prefer it over ad-hoc strings so the
 * spoken word matches the visible text (no color-only state).
 */
fun statusLabel(status: UiTransferStatus): String = when (status) {
    UiTransferStatus.PREPARING -> "Preparing"
    UiTransferStatus.WAITING -> "Waiting for peer"
    UiTransferStatus.CONNECTING -> "Connecting"
    UiTransferStatus.TRANSFERRING -> "Transferring"
    UiTransferStatus.COMPLETED -> "Completed"
    UiTransferStatus.FAILED -> "Failed"
    UiTransferStatus.CANCELLED -> "Cancelled"
    UiTransferStatus.INTERRUPTED -> "Interrupted"
    UiTransferStatus.BLOCKED -> "Unavailable"
}

/** Exception-free [UiTransferStatus] parser for deep links / saved state / tests. */
fun parseStatus(name: String?): UiTransferStatus? = name?.let { raw ->
    UiTransferStatus.entries.firstOrNull { it.name.equals(raw, ignoreCase = true) }
}

/** Exception-free [UiFailure] parser for deep links / saved state / tests. */
fun parseFailure(name: String?): UiFailure? = name?.let { raw ->
    UiFailure.entries.firstOrNull { it.name.equals(raw, ignoreCase = true) }
}

/**
 * Full spoken description of a status, including an honest hint for problem states.
 * Used to build row-level content descriptions and live-region announcements.
 */
fun statusContentDescription(status: UiTransferStatus): String = when (status) {
    UiTransferStatus.PREPARING -> "Transfer preparing"
    UiTransferStatus.WAITING -> "Waiting for the peer to accept the transfer"
    UiTransferStatus.CONNECTING -> "Connecting to the peer"
    UiTransferStatus.TRANSFERRING -> "Transfer in progress"
    UiTransferStatus.COMPLETED -> "Transfer completed successfully"
    UiTransferStatus.FAILED -> "Transfer failed"
    UiTransferStatus.CANCELLED -> "Transfer cancelled"
    UiTransferStatus.INTERRUPTED -> "Transfer interrupted"
    UiTransferStatus.BLOCKED -> "Transfer blocked: no transfer is running"
}

/** Human-readable direction label. */
fun directionLabel(direction: UiDirection): String = when (direction) {
    UiDirection.SEND -> "Sending"
    UiDirection.RECEIVE -> "Receiving"
}

/** Exception-free [UiDirection] parser. */
fun parseDirection(name: String?): UiDirection? = name?.let { raw ->
    UiDirection.entries.firstOrNull { it.name.equals(raw, ignoreCase = true) }
}

/**
 * Human-readable failure label (not the guidance sentence). Never reveals paths,
 * URIs or keys. [UiFailure.NONE] yields an empty string.
 */
fun failureLabel(failure: UiFailure): String = when (failure) {
    UiFailure.NONE -> ""
    UiFailure.NETWORK -> "Network error"
    UiFailure.STORAGE -> "Storage error"
    UiFailure.PERMISSION -> "Permission error"
    UiFailure.PROTOCOL -> "Protocol error"
    UiFailure.PEER_REJECTED -> "Peer rejected the transfer"
    UiFailure.INSUFFICIENT_SPACE -> "Not enough space"
    UiFailure.URI_REVOKED -> "File no longer available"
    UiFailure.ENGINE_UNAVAILABLE -> "Transfer engine unavailable"
    UiFailure.INTERNAL -> "Unexpected error"
}

/**
 * Integer percentage in [0, 100] derived only from real byte counts. Returns null
 * when no truthful progress can be computed ([UiTransfer.canShowProgress] is false),
 * so callers never render a fabricated percentage.
 */
fun progressPercent(transfer: UiTransfer): Int? =
    if (transfer.canShowProgress) (transfer.progressFraction * 100f).roundToInt().coerceIn(0, 100) else null

/**
 * Content description for a progress indicator. Null when progress is not
 * meaningful — callers should omit the progress bar entirely in that case.
 */
fun progressContentDescription(transfer: UiTransfer): String? =
    progressPercent(transfer)?.let { percent -> "$percent percent transferred" }

/**
 * Build a complete row-level content description: direction, file name, status and
 * failure. Status is always spoken as text (never color-only).
 */
fun transferRowDescription(transfer: UiTransfer): String = buildList {
    add("${directionLabel(transfer.direction)} ${transfer.displayName}")
    add(statusContentDescription(transfer.status))
    if (transfer.failure != UiFailure.NONE) add(failureLabel(transfer.failure))
    progressPercent(transfer)?.let { add("$it percent complete") }
}.joinToString(". ")

/**
 * The single announcement string for a transfer's *current* state — suitable for
 * a polite live region. Returns null for quiet states that do not warrant an
 * interruption of the screen reader (PREPARING / WAITING / CONNECTING / idle).
 *
 * TRANSFERRING announcements include the real percentage only when available;
 * terminal/failure states always announce their textual status and failure label.
 */
fun announcementForTransfer(transfer: UiTransfer): String? = when (transfer.status) {
    UiTransferStatus.PREPARING,
    UiTransferStatus.WAITING,
    UiTransferStatus.CONNECTING,
    -> null
    UiTransferStatus.TRANSFERRING ->
        progressPercent(transfer)?.let { "Transferring ${transfer.displayName}: $it percent" }
            ?: "Transferring ${transfer.displayName}"
    UiTransferStatus.COMPLETED -> "Transfer completed: ${transfer.displayName}"
    UiTransferStatus.FAILED ->
        "Transfer failed: ${transfer.displayName}. ${failureLabel(transfer.failure)}"
    UiTransferStatus.CANCELLED -> "Transfer cancelled: ${transfer.displayName}"
    UiTransferStatus.INTERRUPTED -> "Transfer interrupted: ${transfer.displayName}"
    UiTransferStatus.BLOCKED ->
        "Transfer blocked: ${transfer.displayName}. No transfer is running"
}

/**
 * Announcement for a pure status change (no transfer data available). Mirrors
 * [announcementForTransfer] quiet-state policy so callers stay consistent.
 */
fun announcementForStatus(status: UiTransferStatus): String? = when (status) {
    UiTransferStatus.PREPARING,
    UiTransferStatus.WAITING,
    UiTransferStatus.CONNECTING,
    -> null
    else -> statusContentDescription(status)
}

/** Announcement for an error/failure category, prefixed so it is distinguishable. */
fun announcementForFailure(failure: UiFailure): String? =
    if (failure == UiFailure.NONE) null else "Error: ${failureLabel(failure)}"

/** Spoken description for a verification code; digits are read clearly by screen readers. */
fun verificationDescription(verification: String?): String? =
    verification?.takeIf { it.isNotBlank() }?.let { "Verification code: $it" }

// ---------------------------------------------------------------------------
// Semantic role wrappers — Compose-only, no I/O.
// ---------------------------------------------------------------------------

/**
 * Attach a semantic [Role] (and optional description/state) to any element.
 *
 * Call on the element that owns the behavior, e.g.
 * `Box(Modifier.semanticRole(Role.Button, "Send file")) { ... }`.
 */
fun Modifier.semanticRole(
    role: Role,
    description: String? = null,
    state: String? = null,
): Modifier = semantics(mergeDescendants = true) {
    this.role = role
    if (description != null) contentDescription = description
    if (state != null) stateDescription = state
}

/**
 * Mark a composable as a semantic heading so TalkBack heading navigation works.
 * Visual styling must be supplied separately by feature code (WormholeTheme typography).
 */
fun Modifier.semanticHeading(): Modifier = semantics(mergeDescendants = true) { heading() }

/**
 * Mark a container as an alert/important status region. Prefer [LiveRegionText]
 * when the content changes dynamically and should be announced.
 */
fun Modifier.semanticAlert(description: String? = null): Modifier = semantics(mergeDescendants = true) {
    if (description != null) contentDescription = description
}

/** Mark an icon/graphic with a description, or as decorative when [description] is null. */
fun Modifier.semanticImage(description: String?): Modifier = semantics(mergeDescendants = true) {
    if (description != null) {
        role = Role.Image
        contentDescription = description
    }
    // Null description => decorative: no role, no description; TalkBack skips it.
}

/** Mark a control's current on/off/expanded state in spoken form. */
fun Modifier.semanticState(state: String): Modifier = semantics { stateDescription = state }

/**
 * Mark an element as a progress bar with an honest, real description.
 * Pass null when no truthful progress exists (the indicator should be hidden then).
 */
fun Modifier.semanticProgress(description: String?): Modifier = semantics(mergeDescendants = true) {
    if (description != null) contentDescription = description
}

/**
 * Polite live-region wrapper: text changes inside are announced once by the screen
 * reader without interrupting. Use for status/progress/completion/error messages.
 * This is the primary "no color-only communication" channel for state changes.
 */
@Composable
fun LiveRegionText(
    text: String,
    modifier: Modifier = Modifier,
    important: Boolean = false,
) {
    androidx.compose.material3.Text(
        text = text,
        modifier = modifier.semantics {
            liveRegion = if (important) LiveRegionMode.Assertive else LiveRegionMode.Polite
        },
    )
}

/** Alias for an assertive (interruptive) live region — use sparingly, e.g. errors only. */
@Composable
fun AssertiveLiveRegionText(text: String, modifier: Modifier = Modifier) =
    LiveRegionText(text = text, modifier = modifier, important = true)

/**
 * Generic live-region modifier for callers that already build their own content.
 * Prefer [LiveRegionText] when plain text is sufficient.
 */
fun Modifier.liveRegionPolite(): Modifier = semantics { liveRegion = LiveRegionMode.Polite }
fun Modifier.liveRegionAssertive(): Modifier = semantics { liveRegion = LiveRegionMode.Assertive }

/** Combine a role, a merged description and a live region in one modifier. */
fun Modifier.announcingRole(
    role: Role,
    description: String,
    assertive: Boolean = false,
): Modifier = semantics(mergeDescendants = true) {
    this.role = role
    contentDescription = description
    liveRegion = if (assertive) LiveRegionMode.Assertive else LiveRegionMode.Polite
}

// ---------------------------------------------------------------------------
// Thin role wrapper composables.
// These intentionally have no default visuals/style — teams supply content and
// WormholeTheme tokens; the wrappers only add semantics.
// ---------------------------------------------------------------------------

/** Wrap content with button semantics and a spoken label. */
@Composable
fun SemanticButton(
    label: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    content: @Composable () -> Unit,
) {
    androidx.compose.foundation.layout.Box(
        modifier = modifier.semantics(mergeDescendants = true) {
            role = Role.Button
            contentDescription = label
            stateDescription = if (enabled) "Enabled" else "Disabled"
        },
        content = { content() },
    )
}

/** Wrap content with heading semantics. */
@Composable
fun SemanticHeading(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    androidx.compose.foundation.layout.Box(modifier = modifier.semanticHeading(), content = { content() })
}

/** Wrap content with alert semantics (status/error callouts). */
@Composable
fun SemanticAlert(
    description: String? = null,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    androidx.compose.foundation.layout.Box(modifier = modifier.semanticAlert(description), content = { content() })
}

/** Wrap an image/icon with a description, or mark it decorative when null. */
@Composable
fun SemanticImage(
    description: String?,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    androidx.compose.foundation.layout.Box(modifier = modifier.semanticImage(description), content = { content() })
}

/** Wrap a status row so its children are read as one descriptive unit. */
@Composable
fun SemanticStatus(
    description: String,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    androidx.compose.foundation.layout.Box(
        modifier = modifier.semantics(mergeDescendants = true) { contentDescription = description },
        content = { content() },
    )
}

// ---------------------------------------------------------------------------
// Merge / clear helpers.
// ---------------------------------------------------------------------------

/**
 * Replace an entire subtree's semantics with a single spoken description. Use on
 * compound rows/cards whose children would otherwise be read one-by-one.
 */
fun Modifier.mergedDescription(description: String): Modifier =
    clearAndSetSemantics { contentDescription = description }

/**
 * Mark a subtree as decorative: hide its individual semantics from TalkBack after
 * an ancestor has provided a combined description. No I/O.
 */
fun Modifier.decorative(): Modifier = clearAndSetSemantics { }

/**
 * Merge descendants and expose only [description] plus a role — the standard
 * "one focus stop" pattern for icon+text rows.
 */
fun Modifier.mergedRole(role: Role, description: String): Modifier =
    clearAndSetSemantics {
        this.role = role
        contentDescription = description
    }

// ---------------------------------------------------------------------------
// StateAnnouncer — announce meaningful state changes exactly once.
// ---------------------------------------------------------------------------

/** A pure dedupe key for "what should be announced", used by [StateAnnouncer]. */
data class AnnouncementKey(val kind: String, val id: String = "")

/**
 * Remembered helper that remembers the last announced key and returns the text to
 * announce (or null) when [key]/[text] change meaningfully. Pure with respect to
 * I/O; safe to call from a Composable.
 *
 * Callers render the returned text through [LiveRegionText]. Because state is
 * remembered across recompositions, a stable key is announced once — repeated
 * recompositions with the same key/text produce null.
 *
 * Example:
 * ```
 * val announcer = rememberStateAnnouncer()
 * val key = AnnouncementKey("status", transfer.id)
 * val text = announcer.next(key, announcementForTransfer(transfer))
 * if (text != null) LiveRegionText(text)
 * ```
 */
class StateAnnouncer internal constructor() {
    private var lastKey: AnnouncementKey? = null
    private var lastText: String? = null

    /** Consume a candidate announcement; returns [text] only on a meaningful change. */
    fun next(key: AnnouncementKey, text: String?): String? {
        if (text.isNullOrBlank()) {
            lastKey = null
            lastText = null
            return null
        }
        if (key == lastKey && text == lastText) return null
        lastKey = key
        lastText = text
        return text
    }

    /** Reset dedupe state (e.g. when leaving a screen). */
    fun reset() {
        lastKey = null
        lastText = null
    }
}

/** Create and remember a [StateAnnouncer] tied to this composition. */
@Composable
fun rememberStateAnnouncer(): StateAnnouncer = remember { StateAnnouncer() }

/**
 * Convenience composable that announces a one-shot message through a polite live
 * region whenever [message] changes to a new, non-blank value.
 *
 * Internally uses [StateAnnouncer] so identical consecutive messages are not
 * re-announced. [key] distinguishes independent message sources. No I/O.
 */
@Composable
fun StateAnnouncer(
    message: String?,
    key: String,
    modifier: Modifier = Modifier,
    important: Boolean = false,
) {
    val announcer = rememberStateAnnouncer()
    val text = announcer.next(AnnouncementKey("state", key), message)
    if (!text.isNullOrBlank()) {
        LiveRegionText(text = text, modifier = modifier, important = important)
    }
    // Clear remembered state when the composable leaves the composition.
    DisposableEffect(Unit) { onDispose { announcer.reset() } }
}

/**
 * Announce transfer status transitions exactly once. Pass the current [UiTransfer];
 * quiet states (PREPARING/WAITING/CONNECTING) yield no announcement. Uses the
 * transfer id to scope announcements per row. No I/O.
 */
@Composable
fun TransferStatusAnnouncer(
    transfer: UiTransfer,
    modifier: Modifier = Modifier,
) {
    val message = announcementForTransfer(transfer)
    val announcer = rememberStateAnnouncer()
    val text = announcer.next(AnnouncementKey("transfer", transfer.id), message)
    if (!text.isNullOrBlank()) LiveRegionText(text = text, modifier = modifier)
    DisposableEffect(Unit) { onDispose { announcer.reset() } }
}

/**
 * Announce a status + failure pair once, for error banners and blocked screens.
 * Both pieces are combined into a single spoken sentence (no color-only error).
 */
@Composable
fun StatusErrorAnnouncer(
    status: UiTransferStatus,
    failure: UiFailure,
    modifier: Modifier = Modifier,
) {
    val parts = listOfNotNull(announcementForStatus(status), announcementForFailure(failure))
    val message = parts.joinToString(". ").takeIf { it.isNotBlank() }
    val announcer = rememberStateAnnouncer()
    val key = AnnouncementKey("error", "${status.name}:${failure.name}")
    val text = announcer.next(key, message)
    if (!text.isNullOrBlank()) LiveRegionText(text = text, modifier = modifier, important = true)
    DisposableEffect(Unit) { onDispose { announcer.reset() } }
}

/**
 * Launched-effect variant for callers that need a side channel (e.g. raising a
 * snackbar via a ViewModel effect) instead of an in-tree live region. It emits the
 * message only once per meaningful change and never performs I/O itself.
 */
@Composable
fun AnnounceEffect(
    message: String?,
    key: String,
    onAnnounce: (String) -> Unit,
) {
    val announcer = rememberStateAnnouncer()
    val text = announcer.next(AnnouncementKey("effect", key), message)
    LaunchedEffect(text) {
        if (!text.isNullOrBlank()) onAnnounce(text)
    }
}

/**
 * Accessible label for a status chip that also conveys the state in text — use
 * this instead of a colored dot alone.
 */
fun statusChipDescription(status: UiTransferStatus): String = statusLabel(status)

/** True when a status is terminal; useful to decide whether to announce assertively. */
fun isTerminalStatus(status: UiTransferStatus): Boolean = when (status) {
    UiTransferStatus.COMPLETED,
    UiTransferStatus.FAILED,
    UiTransferStatus.CANCELLED,
    UiTransferStatus.INTERRUPTED,
    UiTransferStatus.BLOCKED,
    -> true
    else -> false
}

/**
 * Build an extended-colors-backed spoken hint for a status token. The description
 * is textual (no color reliance); the color tokens are exposed here only so callers
 * can pair the visible token with its matching spoken label from one place.
 */
@Composable
fun statusColorHint(status: UiTransferStatus): androidx.compose.ui.graphics.Color {
    val colors = WormholeTheme.extendedColors
    return when (status) {
        UiTransferStatus.COMPLETED -> colors.success
        UiTransferStatus.FAILED -> colors.danger
        UiTransferStatus.CANCELLED,
        UiTransferStatus.INTERRUPTED,
        UiTransferStatus.BLOCKED,
        -> colors.warning
        else -> colors.accent
    }
}
