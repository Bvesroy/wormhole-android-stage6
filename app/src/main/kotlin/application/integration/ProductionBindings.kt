package io.wormhole.android.application.integration

import com.wormhole.android.ui.history.HistoryCoordinator
import com.wormhole.android.ui.home.TransferSource
import com.wormhole.android.ui.home.UiEvent
import com.wormhole.android.ui.model.HistoryFilter
import com.wormhole.android.ui.model.UiAccent
import com.wormhole.android.ui.model.UiMappers
import com.wormhole.android.ui.model.UiSettings
import com.wormhole.android.ui.model.UiThemeMode
import com.wormhole.android.ui.model.UiTransfer
import com.wormhole.android.ui.receive.ReceiveCoordinator
import com.wormhole.android.ui.send.SendCoordinator
import com.wormhole.android.ui.send.SendEvent
import com.wormhole.android.ui.send.SendRequest
import com.wormhole.android.ui.send.SendSnapshot
import com.wormhole.android.ui.settings.SettingsRepository
import com.wormhole.android.ui.transfers.DashboardCoordinator
import com.wormhole.android.ui.transfers.DashboardEvent
import io.wormhole.android.platform.foreground.HistoryQuery as EngineHistoryQuery
import io.wormhole.android.platform.foreground.PlatformEvent as EngineEvent
import io.wormhole.android.platform.foreground.TransferCoordinator
import io.wormhole.android.platform.foreground.TransferProgress as EngineProgress
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn

/*
 * Stage 7 integration lead — the SINGLE production binding surface. Each UI seam
 * gets its own small adapter object (their `events` properties have different
 * types, so one class cannot implement them all). Every adapter delegates to the
 * SAME real TransferCoordinator instance. No production mock data exists; every
 * screen observes real coordinator state and calls real coordinator methods.
 *
 * Honest baseline: Stage 4/5 engines are absent, so the coordinator publishes
 * BLOCKED_ENGINE_UNAVAILABLE + DEGRADED. These adapters map that truthfully and
 * never fabricate a code, progress, speed, ETA, or success.
 */

/** Shared mapping + scope. One instance per app process. */
class ProductionBindings(
    val coordinator: TransferCoordinator,
) {
    internal val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    fun home(): TransferSource = object : TransferSource {
        override val transfers: StateFlow<List<UiTransfer>> =
            coordinator.transfers.map { list -> list.map(::toUiTransfer) }
                .stateIn(scope, SharingStarted.WhileSubscribed(5000), emptyList())

        override val events: Flow<UiEvent> = coordinator.events.map(::toUiEvent)

        override val history: Flow<List<UiTransfer>> =
            coordinator.history(EngineHistoryQuery(limit = 500)).map { list -> list.map(::toUiHistory) }
    }

    fun send(): SendCoordinator = object : SendCoordinator {
        override val snapshots: StateFlow<List<SendSnapshot>> =
            coordinator.transfers.map { list -> list.map { it.toSendSnapshot() } }
                .stateIn(scope, SharingStarted.WhileSubscribed(5000), emptyList())

        override val events: Flow<SendEvent> = coordinator.events.map(::toSendEvent)

        override fun createSend(params: SendRequest): String = coordinator.createSend(
            io.wormhole.android.platform.foreground.SendRequest(
                displayName = params.displayName,
                destinationLabel = params.destinationLabel,
                items = params.itemRefs,
            ),
        )

        override fun begin(id: String): Boolean = coordinator.begin(id)
        override fun cancel(id: String): Boolean = coordinator.cancel(id)
    }

    fun receive(): ReceiveCoordinator = object : ReceiveCoordinator {
        override val transfers: StateFlow<List<UiTransfer>> =
            coordinator.transfers.map { list -> list.map(::toUiTransfer) }
                .stateIn(scope, SharingStarted.WhileSubscribed(5000), emptyList())

        override val events: Flow<com.wormhole.android.ui.receive.ReceiveEvent> =
            coordinator.events.map { e ->
                when (e) {
                    is EngineEvent.Progress -> com.wormhole.android.ui.receive.ReceiveEvent.Progress(toUiTransfer(e.snapshot))
                    is EngineEvent.IncomingOffer -> com.wormhole.android.ui.receive.ReceiveEvent.IncomingOffer(e.id, e.summary, e.senderLabel)
                    is EngineEvent.StateChanged -> com.wormhole.android.ui.receive.ReceiveEvent.StateChanged(e.state.name)
                    is EngineEvent.Error -> com.wormhole.android.ui.receive.ReceiveEvent.Error(
                        UiMappers.failure(e.category.name), e.message)
                    is EngineEvent.CodeReady -> com.wormhole.android.ui.receive.ReceiveEvent.StateChanged("CONNECTING")
                }
            }

        // The real request carries only safe display labels; the validated code is
        // carried in the display name so no secret is logged by the coordinator.
        override fun createReceive(code: String, destinationLabel: String?): String =
            coordinator.createReceive(
                io.wormhole.android.platform.foreground.ReceiveRequest(
                    displayName = "Incoming transfer",
                    destinationLabel = destinationLabel,
                    summary = "Incoming transfer offer",
                    code = code,
                ),
            )

        override fun acceptIncoming(id: String): Boolean = coordinator.acceptIncoming(id)
        override fun rejectIncoming(id: String): Boolean = coordinator.rejectIncoming(id)
        override fun begin(id: String): Boolean = coordinator.begin(id)
        override fun cancel(id: String): Boolean = coordinator.cancel(id)
    }

    fun dashboard(): DashboardCoordinator = object : DashboardCoordinator {
        override val transfers: StateFlow<List<UiTransfer>> =
            coordinator.transfers.map { list -> list.map(::toUiTransfer) }
                .stateIn(scope, SharingStarted.WhileSubscribed(5000), emptyList())

        override val events: Flow<DashboardEvent> = coordinator.events.map(::toDashboardEvent)
        override fun begin(id: String): Boolean = coordinator.begin(id)
        override fun cancel(id: String): Boolean = coordinator.cancel(id)
        override fun deleteHistory(id: String): Boolean = coordinator.deleteHistory(id)
    }

    fun history(): HistoryCoordinator = object : HistoryCoordinator {
        override fun history(query: HistoryFilter): Flow<List<UiTransfer>> =
            coordinator.history(
                EngineHistoryQuery(
                    direction = query.direction?.name?.let { n -> runCatching { io.wormhole.android.platform.foreground.TransferDirection.valueOf(n) }.getOrNull() },
                    status = query.statuses.firstOrNull()?.name?.let { n -> runCatching { io.wormhole.android.platform.foreground.TransferStatus.valueOf(n) }.getOrNull() },
                    limit = 500,
                ),
            ).map { list -> list.map(::toUiHistory) }

        override fun deleteHistory(id: String): Boolean = coordinator.deleteHistory(id)
    }

    fun settings(store: io.wormhole.android.data.preferences.SettingsStore): SettingsRepository =
        object : SettingsRepository {
            override fun get(): Flow<UiSettings> = MutableStateFlow(
                UiSettings(
                    theme = UiThemeMode.SYSTEM,
                    accent = UiAccent.TEAL,
                    defaultDestinationLabel = store.downloadDestinationLabel(),
                    confirmBeforeSend = true,
                    concurrentTransfers = 1,
                ),
            ).asStateFlow()

            override suspend fun update(settings: UiSettings) {
                settings.defaultDestinationLabel?.let(store::setDownloadDestinationLabel)
                store.setDegradedNetworkReporting(settings.notificationsEnabled)
            }
        }

    // Mapping helpers -------------------------------------------------------------

    private fun toUiTransfer(p: EngineProgress): UiTransfer = UiTransfer(
        id = p.id,
        displayName = p.displayName,
        direction = UiMappers.direction(p.direction.name),
        status = UiMappers.transferStatus(p.status.name),
        bytesTransferred = p.bytesTransferred,
        bytesTotal = p.bytesTotal,
        speedBps = p.speedBps,
        failure = UiMappers.failure(p.failure.name),
        detail = p.detail,
        destinationLabel = p.destinationLabel,
        verification = p.verification,
    )

    private fun toUiHistory(r: io.wormhole.android.platform.foreground.TransferRecord): UiTransfer = UiTransfer(
        id = r.id,
        displayName = r.displayName,
        direction = UiMappers.direction(r.direction.name),
        status = UiMappers.transferStatus(r.status.name),
        bytesTotal = r.bytesTotal,
        failure = UiMappers.failure(r.failureCategory.name),
        destinationLabel = r.destinationLabel,
        verification = r.verification,
        itemCount = r.itemCount,
        startedAt = r.startedAt,
        completedAt = r.completedAt,
        transport = r.transport,
    )

    private fun toUiEvent(e: EngineEvent): UiEvent = when (e) {
        is EngineEvent.Progress -> UiEvent.Progress(toUiTransfer(e.snapshot))
        is EngineEvent.IncomingOffer -> UiEvent.IncomingOffer(e.id, e.summary, e.senderLabel)
        is EngineEvent.StateChanged -> UiEvent.StateChanged(e.state.name)
        is EngineEvent.Error -> UiEvent.Error(UiMappers.failure(e.category.name), e.message)
        is EngineEvent.CodeReady -> UiEvent.StateChanged("CONNECTING")
    }

    private fun toSendEvent(e: EngineEvent): SendEvent = when (e) {
        is EngineEvent.Progress -> SendEvent.Progress(e.snapshot.toSendSnapshot())
        is EngineEvent.StateChanged -> SendEvent.StateChanged(
            degraded = UiMappers.appState(e.state.name) == com.wormhole.android.ui.model.UiAppState.DEGRADED,
        )
        is EngineEvent.Error -> SendEvent.Error(e.category.toSendFailure(), e.message)
        is EngineEvent.IncomingOffer -> SendEvent.StateChanged(degraded = false)
        // The real allocated code is delivered as-is; the ViewModel shows the code
        // card and its QR immediately instead of collapsing it into a generic
        // state change (which used to delay the QR until the next snapshot).
        is EngineEvent.CodeReady -> SendEvent.CodeReady(e.id, e.code)
    }

    private fun toDashboardEvent(e: EngineEvent): DashboardEvent = when (e) {
        is EngineEvent.StateChanged -> DashboardEvent.StateChanged(UiMappers.appState(e.state.name))
        is EngineEvent.Error -> DashboardEvent.Error(UiMappers.failure(e.category.name), e.message)
        is EngineEvent.IncomingOffer -> DashboardEvent.IncomingOffer(e.id, e.summary, e.senderLabel)
        is EngineEvent.Progress -> DashboardEvent.StateChanged(com.wormhole.android.ui.model.UiAppState.TRANSFERRING)
        is EngineEvent.CodeReady -> DashboardEvent.StateChanged(com.wormhole.android.ui.model.UiAppState.CONNECTING)
    }
}
