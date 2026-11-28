package com.wormhole.android.ui.model

/**
 * Integration-lead owned. The ONLY mapping from frozen coordinator types to UI types.
 * Teams must not write their own mapping. Because the coordinator's contract types live
 * in the app module (io.wormhole.android.platform.foreground / core.api namespace seam),
 * this file uses reflection-free adapters supplied by the integration lead at wiring time.
 * Feature code consumes only UiTransfer / UiAppState.
 */

/** Pure mapping helpers from the frozen enums (matched by name to stay build-order independent). */
object UiMappers {

    fun transferStatus(name: String): UiTransferStatus = when (name) {
        "QUEUED" -> UiTransferStatus.PREPARING
        "CONNECTING" -> UiTransferStatus.CONNECTING
        "NEGOTIATING" -> UiTransferStatus.CONNECTING
        "WAITING_FOR_ACCEPT" -> UiTransferStatus.WAITING
        "ACTIVE" -> UiTransferStatus.TRANSFERRING
        "COMPLETED" -> UiTransferStatus.COMPLETED
        "FAILED" -> UiTransferStatus.FAILED
        "CANCELLED" -> UiTransferStatus.CANCELLED
        "INTERRUPTED" -> UiTransferStatus.INTERRUPTED
        "BLOCKED_ENGINE_UNAVAILABLE" -> UiTransferStatus.BLOCKED
        else -> UiTransferStatus.PREPARING
    }

    fun failure(name: String): UiFailure = when (name) {
        "NETWORK" -> UiFailure.NETWORK
        "STORAGE" -> UiFailure.STORAGE
        "PERMISSION" -> UiFailure.PERMISSION
        "PROTOCOL" -> UiFailure.PROTOCOL
        "PEER_REJECTED" -> UiFailure.PEER_REJECTED
        "INSUFFICIENT_SPACE" -> UiFailure.INSUFFICIENT_SPACE
        "URI_REVOKED" -> UiFailure.URI_REVOKED
        "ENGINE_UNAVAILABLE" -> UiFailure.ENGINE_UNAVAILABLE
        "INTERNAL" -> UiFailure.INTERNAL
        else -> UiFailure.NONE
    }

    fun direction(name: String): UiDirection =
        if (name == "SEND") UiDirection.SEND else UiDirection.RECEIVE

    fun appState(name: String): UiAppState = when (name) {
        "CONNECTING" -> UiAppState.CONNECTING
        "AWAITING_ACCEPT" -> UiAppState.AWAITING_ACCEPT
        "TRANSFERRING" -> UiAppState.TRANSFERRING
        "RECOVERING" -> UiAppState.RECOVERING
        "DEGRADED" -> UiAppState.DEGRADED
        else -> UiAppState.IDLE
    }

    /**
     * Human-readable, secret-free failure guidance. Never prints paths/URIs/keys.
     */
    fun failureGuidance(failure: UiFailure): String = when (failure) {
        UiFailure.NONE -> ""
        UiFailure.NETWORK -> "Check your internet connection and try again."
        UiFailure.STORAGE -> "The destination could not be written to. Choose another location."
        UiFailure.PERMISSION -> "A required permission is missing. Review it in Settings."
        UiFailure.PROTOCOL -> "The peer could not be understood. Confirm both clients use a compatible version."
        UiFailure.PEER_REJECTED -> "The recipient declined the transfer."
        UiFailure.INSUFFICIENT_SPACE -> "There is not enough free space at the destination."
        UiFailure.URI_REVOKED -> "A selected file is no longer available. Please choose it again."
        UiFailure.ENGINE_UNAVAILABLE ->
            "The transfer engine is not available right now. Transfers are disabled."
        UiFailure.INTERNAL -> "Something went wrong. Please try again."
    }
}
