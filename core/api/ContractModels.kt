package io.wormhole.android.core.api

/**
 * UI-facing, platform-neutral observable transfer model.
 *
 * Invariants for every model in this file:
 *  - No secrets: no keys, tokens, passphrases, mailbox codes, file contents, or
 *    raw protocol bytes are ever represented here.
 *  - Safe display names only: [TransferProgress.displayName] is suitable for
 *    direct rendering and must never be a filesystem path or derived from a
 *    secret-bearing value.
 *  - Opaque destination labels only: [TransferProgress.destinationLabel] is a
 *    non-reversible, user-recognizable label (for example a SAF display name);
 *    it must never expose a filesystem path, URI path component, or credential.
 *  - Diagnostics only: [TransferProgress.detail] and [PlatformEvent.Error.message]
 *    are secret-free, non-sensitive strings intended for logs and UI hints.
 *
 * This file is pure Kotlin and compiles on the JVM; it has no Android imports.
 */

/** Whether the transfer is outgoing or incoming. */
enum class TransferDirection { SEND, RECEIVE }

/**
 * The externally observable lifecycle state of a transfer.
 *
 * Terminal states are [COMPLETED], [FAILED], [CANCELLED], [INTERRUPTED], and
 * [BLOCKED_ENGINE_UNAVAILABLE]. [BLOCKED_ENGINE_UNAVAILABLE] is the fail-closed
 * state used when the Stage 4 transit / Stage 5 transfer engines are absent;
 * it must never be reported as success.
 */
enum class TransferStatus {
    QUEUED,
    CONNECTING,
    NEGOTIATING,
    WAITING_FOR_ACCEPT,
    ACTIVE,
    COMPLETED,
    FAILED,
    CANCELLED,
    INTERRUPTED,
    BLOCKED_ENGINE_UNAVAILABLE
}

/**
 * Coarse, secret-free classification of a failure.
 *
 * [NONE] is used while no failure is present. [ENGINE_UNAVAILABLE] pairs with
 * [TransferStatus.BLOCKED_ENGINE_UNAVAILABLE] and must never be elided into a
 * generic [INTERNAL] error, so callers can distinguish a missing engine from a
 * real runtime failure.
 */
enum class FailureCategory {
    NONE,
    NETWORK,
    STORAGE,
    PERMISSION,
    PROTOCOL,
    PEER_REJECTED,
    INSUFFICIENT_SPACE,
    URI_REVOKED,
    ENGINE_UNAVAILABLE,
    INTERNAL
}

/**
 * An immutable snapshot of one transfer's observable state.
 *
 * Invariants:
 *  - [displayName] is a safe display name only: never a path or secret.
 *  - [detail] is secret-free diagnostics text; it must not contain keys,
 *    tokens, codes, file contents, or private network details.
 *  - [destinationLabel] is opaque and never a filesystem path.
 *  - [verification] is a result label only (for example "verified" or
 *    "unverified") and carries no secret material.
 *  - Byte counters are non-negative and [bytesTransferred] never exceeds
 *    [bytesTotal] when [bytesTotal] is non-negative.
 */
data class TransferProgress(
    val id: String,
    val direction: TransferDirection,
    val displayName: String,
    val status: TransferStatus,
    val bytesTransferred: Long,
    val bytesTotal: Long,
    val speedBps: Double,
    val failure: FailureCategory,
    val detail: String?,
    val destinationLabel: String?,
    val verification: String?,
    /** Sender-side wormhole code while waiting for the peer; display-only, never logged. */
    val code: String? = null
)

/**
 * A one-shot notification emitted by the platform layer. Events are secret-free
 * and safe to hand to UI and notification code without redaction.
 */
sealed interface PlatformEvent {
    /** A new observable transfer snapshot. */
    data class Progress(val snapshot: TransferProgress) : PlatformEvent

    /**
     * A peer offered an incoming transfer. [summary] and [senderLabel] are
     * safe display strings; neither may contain secrets or path information.
     */
    data class IncomingOffer(
        val id: String,
        val summary: String,
        val senderLabel: String?
    ) : PlatformEvent

    /** A change in the application-level state machine. */
    data class StateChanged(val state: AppState) : PlatformEvent

    /** A secret-free error with a coarse [category]. */
    data class Error(val category: FailureCategory, val message: String) : PlatformEvent

    /** Sender-side: the allocated wormhole code is ready to display. Never logged. */
    data class CodeReady(val id: String, val code: String) : PlatformEvent
}

/** Coarse application-level state, intentionally independent of engine internals. */
enum class AppState {
    IDLE,
    CONNECTING,
    AWAITING_ACCEPT,
    TRANSFERRING,
    RECOVERING,
    DEGRADED
}
