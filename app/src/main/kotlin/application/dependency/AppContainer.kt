package com.wormhole.android.application.dependency

import android.net.Uri
import kotlinx.coroutines.flow.StateFlow

/**
 * Stage 6 service locator (CONTRACTS §2: capability interfaces, fakeable on JVM).
 *
 * DESIGN RULES:
 *  - No `lateinit`: every getter returns a non-null value, falling back to a
 *    clearly-named "not wired" stub until a concrete provider is registered.
 *  - No fake transfer success: the default gateway throws [EngineUnavailableException]
 *    and the default coordinator publishes BLOCKED_ENGINE_UNAVAILABLE (CONTRACTS §2).
 *  - Concrete providers are supplied later by teams B–I via [wire*] methods.
 *  - ASSUMPTION: CONTRACTS does not define a DI framework; a small mutable locator
 *    keeps team A's ownership boundary (ledger §3) while remaining test-replaceable.
 */
interface AppContainer {
    val transferCoordinator: TransferCoordinator
    val transferEngineGateway: TransferEngineGateway
    val notificationController: NotificationController
    val storageController: StorageController
    val networkController: NetworkController
    val permissionController: PermissionController
}

class ApplicationContainer : AppContainer {

    // Nullable backing fields — intentionally NOT lateinit (safe access requirement).
    @Volatile private var coordinatorProvider: TransferCoordinator? = null
    @Volatile private var engineProvider: TransferEngineGateway? = null
    @Volatile private var notificationProvider: NotificationController? = null
    @Volatile private var storageProvider: StorageController? = null
    @Volatile private var networkProvider: NetworkController? = null
    @Volatile private var permissionProvider: PermissionController? = null

    override val transferCoordinator: TransferCoordinator
        get() = coordinatorProvider ?: defaultCoordinator

    override val transferEngineGateway: TransferEngineGateway
        get() = engineProvider ?: UnavailableTransferEngineGateway

    override val notificationController: NotificationController
        get() = notificationProvider ?: NotWiredNotificationController

    override val storageController: StorageController
        get() = storageProvider ?: NotWiredStorageController

    override val networkController: NetworkController
        get() = networkProvider ?: NotWiredNetworkController

    override val permissionController: PermissionController
        get() = permissionProvider ?: NotWiredPermissionController

    /** Lazily created so repeated access before wiring returns the same blocked snapshot. */
    private val defaultCoordinator: TransferCoordinator by lazy { NotWiredTransferCoordinator() }

    // --- Wiring points for teams B–I -------------------------------------------------

    fun wireCoordinator(provider: TransferCoordinator) { coordinatorProvider = provider }
    fun wireEngine(provider: TransferEngineGateway) { engineProvider = provider }
    fun wireNotifications(provider: NotificationController) { notificationProvider = provider }
    fun wireStorage(provider: StorageController) { storageProvider = provider }
    fun wireNetwork(provider: NetworkController) { networkProvider = provider }
    fun wirePermissions(provider: PermissionController) { permissionProvider = provider }

    /**
     * Convenience "factory" registration for tests (CONTRACTS §2 fakeable on JVM).
     * ASSUMPTION: factories are simple suppliers; no DI container dependency added.
     */
    fun wire(
        coordinator: () -> TransferCoordinator = { defaultCoordinator },
        engine: () -> TransferEngineGateway = { UnavailableTransferEngineGateway },
        notifications: () -> NotificationController = { NotWiredNotificationController },
        storage: () -> StorageController = { NotWiredStorageController },
        network: () -> NetworkController = { NotWiredNetworkController },
        permissions: () -> PermissionController = { NotWiredPermissionController }
    ) {
        coordinatorProvider = coordinator()
        engineProvider = engine()
        notificationProvider = notifications()
        storageProvider = storage()
        networkProvider = network()
        permissionProvider = permissions()
    }

    /** Diagnostic only: reports which providers are wired; never logs secrets (CONTRACTS §5/§8). */
    fun wiringReport(): Map<String, Boolean> = mapOf(
        "coordinator" to (coordinatorProvider != null),
        "engine" to (engineProvider != null),
        "notifications" to (notificationProvider != null),
        "storage" to (storageProvider != null),
        "network" to (networkProvider != null),
        "permissions" to (permissionProvider != null)
    )
}

/** Re-exported for convenience so consumers need no extra import for the model StateFlow. */
typealias ProgressFlow = StateFlow<List<TransferProgress>>

/** Re-exported for convenience so consumers need no extra import for SAF URIs. */
typealias DocumentUri = Uri
