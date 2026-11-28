package com.wormhole.android.ui.model

/**
 * Stage 7 canonical UI model. Integration-lead owned (UI/STAGE7_CONTRACT.md §4).
 * Mirrors the frozen ANDROID/CONTRACTS.md model without leaking engine/DB internals.
 * Every feature ViewModel maps coordinator snapshots into these types via UiMappers.kt.
 */

enum class UiDirection { SEND, RECEIVE }

/**
 * UI-facing transfer states. Mapping from TransferStatus is total and defined only
 * in UiMappers.kt. BLOCKED is the honest Stage 6/7 reality (engines absent) — never
 * rendered as success.
 */
enum class UiTransferStatus {
    PREPARING,
    WAITING,
    CONNECTING,
    TRANSFERRING,
    COMPLETED,
    FAILED,
    CANCELLED,
    INTERRUPTED,
    BLOCKED,
}

enum class UiFailure {
    NONE, NETWORK, STORAGE, PERMISSION, PROTOCOL, PEER_REJECTED,
    INSUFFICIENT_SPACE, URI_REVOKED, ENGINE_UNAVAILABLE, INTERNAL,
}

enum class UiAppState { IDLE, CONNECTING, AWAITING_ACCEPT, TRANSFERRING, RECOVERING, DEGRADED }

/** A single selected item in the send flow (safe display label + opaque URI string). */
data class UiSelectedItem(
    val key: String,
    val displayName: String,
    val mimeType: String?,
    val sizeBytes: Long,
    val isDirectory: Boolean = false,
)

/**
 * Connection phases for send/receive code UI.
 *
 * [TRANSFERRING] and [COMPLETED] are send-side presentation phases added so the
 * sender sees the same truthful byte progress and one-shot success tick the
 * receiver already had. Both are only ever reached from a real coordinator
 * snapshot (ACTIVE / COMPLETED); no phase is inferred from a timer.
 */
enum class ConnectionPhase {
    IDLE, GENERATING_CODE, CODE_READY, WAITING_FOR_PEER, CONNECTING,
    NEGOTIATING, CONNECTED, TRANSFERRING, COMPLETED, BLOCKED, ERROR,
}

/** QR representation of a real Wormhole code. Never a new protocol. */
data class UiWormholeCode(
    val raw: String,
    val nameplate: String,
    val rest: String,
)

/** One row rendered by the transfers dashboard / history. */
data class UiTransfer(
    val id: String,
    val displayName: String,
    val direction: UiDirection,
    val status: UiTransferStatus,
    val bytesTransferred: Long = 0L,
    val bytesTotal: Long = 0L,
    val speedBps: Double = 0.0,
    val failure: UiFailure = UiFailure.NONE,
    val detail: String? = null,
    val destinationLabel: String? = null,
    val verification: String? = null,
    val itemCount: Int = 1,
    val startedAt: Long = 0L,
    val completedAt: Long? = null,
    val transport: String? = null,
) {
    /** True only when a truthful progress bar may be shown. */
    val canShowProgress: Boolean
        get() = bytesTotal > 0L && (status == UiTransferStatus.TRANSFERRING || status == UiTransferStatus.COMPLETED)

    /** Fraction in [0,1]; clamped; never fabricated. */
    val progressFraction: Float
        get() = if (bytesTotal <= 0L) 0f else (bytesTransferred.toDouble() / bytesTotal.toDouble()).coerceIn(0.0, 1.0).toFloat()

    /** True only when an ETA is meaningful (active + positive measured speed). */
    val canShowEta: Boolean
        get() = status == UiTransferStatus.TRANSFERRING && speedBps > 0.0 && bytesTotal > bytesTransferred

    /** Seconds remaining, or null when not meaningful. */
    val etaSeconds: Long?
        get() = if (canShowEta) ((bytesTotal - bytesTransferred) / speedBps).toLong() else null

    val isTerminal: Boolean
        get() = status in setOf(
            UiTransferStatus.COMPLETED, UiTransferStatus.FAILED,
            UiTransferStatus.CANCELLED, UiTransferStatus.INTERRUPTED, UiTransferStatus.BLOCKED,
        )
}

/** History filter/sort controls. */
data class HistoryFilter(
    val direction: UiDirection? = null,
    val statuses: Set<UiTransferStatus> = emptySet(),
    val query: String = "",
    val sortNewestFirst: Boolean = true,
)

/** Settings snapshot persisted by the real SettingsRepository. */
data class UiSettings(
    val theme: UiThemeMode = UiThemeMode.SYSTEM,
    val accent: UiAccent = UiAccent.TEAL,
    val defaultDestinationLabel: String? = null,
    val incomingAutoAcceptPolicy: Boolean = false,
    val notificationsEnabled: Boolean = true,
    val confirmBeforeSend: Boolean = true,
    val concurrentTransfers: Int = 1,
)

enum class UiThemeMode { LIGHT, DARK, SYSTEM }
enum class UiAccent { TEAL, INDIGO, AMBER }

/** One-shot UI effects (snackbars, navigation, copy confirmation). */
interface UiEffect {
    data class Message(val text: String, val actionLabel: String? = null) : UiEffect
    data class Navigate(val route: String) : UiEffect
    data object Copied : UiEffect
    data object Haptic : UiEffect
}
