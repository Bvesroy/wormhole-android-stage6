package com.wormhole.android.application.dependency

/**
 * Typed failure required by CONTRACTS §2 / ledger §0: the Stage 4 transit engine
 * and Stage 5 transfer engine are NOT implemented on disk, so every gateway call
 * MUST fail fast with this exception. No fake success, no simulated transfer.
 *
 * CONTRACTS §2 also requires the coordinator to publish
 * [TransferStatus.BLOCKED_ENGINE_UNAVAILABLE] with
 * [FailureCategory.ENGINE_UNAVAILABLE] — see NotWiredTransferCoordinator.
 */
class EngineUnavailableException(
    message: String = DEFAULT_MESSAGE,
    cause: Throwable? = null
) : RuntimeException(message, cause) {
    companion object {
        const val DEFAULT_MESSAGE =
            "Transfer engine unavailable: Stage 4 transit and Stage 5 transfer engines " +
                "are not implemented (CONTRACTS §2 / AUDIT/STAGE6_EXECUTION_LEDGER.md §0)."
    }
}
