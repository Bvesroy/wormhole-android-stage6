package com.wormhole.android.application.dependency

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flowOf

/**
 * "Not wired" fail-fast implementations used as defaults by [ApplicationContainer].
 * CONTRACTS §2: engine calls throw [EngineUnavailableException]; coordinator publishes
 * BLOCKED_ENGINE_UNAVAILABLE / ENGINE_UNAVAILABLE. No simulated success anywhere.
 */

/** CONTRACTS §2 / §61: gateway stub that always throws the typed exception. */
object UnavailableTransferEngineGateway : TransferEngineGateway {
    override suspend fun openSession(offer: EngineOffer): EngineSession =
        throw EngineUnavailableException("openSession unavailable for offer ${offer.id}")

    override suspend fun sendFiles(
        session: EngineSession,
        items: List<StreamSource>,
        onProgress: (Long, Long) -> Unit
    ): Unit = throw EngineUnavailableException("sendFiles unavailable for session ${session.id}")

    override suspend fun receiveFiles(
        session: EngineSession,
        sink: StreamSink,
        onProgress: (Long, Long) -> Unit
    ): Unit = throw EngineUnavailableException("receiveFiles unavailable for session ${session.id}")
}

/**
 * CONTRACTS §2: coordinator stub. It publishes a single blocked snapshot and an
 * ENGINE_UNAVAILABLE error event; mutating calls fail closed (false) or throw the
 * typed exception where a String id cannot be honestly produced.
 */
class NotWiredTransferCoordinator : TransferCoordinator {
    private val blocked = TransferProgress(
        id = "engine-unavailable",
        direction = TransferDirection.SEND,
        displayName = "Engine unavailable",
        status = TransferStatus.BLOCKED_ENGINE_UNAVAILABLE,
        bytesTransferred = 0L,
        bytesTotal = 0L,
        speedBps = 0.0,
        failure = FailureCategory.ENGINE_UNAVAILABLE,
        detail = "Stage 4/5 engines not implemented (CONTRACTS §2)",
        destinationLabel = null,
        verification = null
    )

    override val transfers: StateFlow<List<TransferProgress>> =
        MutableStateFlow(listOf(blocked))

    override val events: Flow<PlatformEvent> = flowOf(
        PlatformEvent.Error(
            FailureCategory.ENGINE_UNAVAILABLE,
            EngineUnavailableException.DEFAULT_MESSAGE
        ),
        PlatformEvent.StateChanged(AppState.DEGRADED)
    )

    override fun createSend(params: SendRequest): String =
        throw EngineUnavailableException("createSend unavailable (CONTRACTS §2)")

    override fun createReceive(params: ReceiveRequest): String =
        throw EngineUnavailableException("createReceive unavailable (CONTRACTS §2)")

    override fun acceptIncoming(id: String): Boolean = false
    override fun rejectIncoming(id: String): Boolean = false
    override fun cancel(id: String): Boolean = false
    override fun begin(id: String): Boolean = false
    override fun history(query: HistoryQuery): Flow<List<TransferRecord>> = flowOf(emptyList())
    override fun deleteHistory(id: String): Boolean = false
}
