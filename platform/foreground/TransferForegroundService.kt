@file:Suppress("unused")

package io.wormhole.android.platform.foreground

import androidx.annotation.RequiresApi
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.ServiceCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

/*
 * Ownership: Stage 6 swarm, agent B1 (foreground service core), exclusive file.
 *
 * GROUNDING (read before changing this class):
 *  - ANDROID/CONTRACTS.md §3: dataSync FGS, exported=false, target 35 / min 26,
 *    ServiceCompat.startForeground with the dataSync type bitmask for API 34+,
 *    ongoing notification before promotion, removed on stop, explicit
 *    task-removal policy, no BOOT_COMPLETED launch of a dataSync FGS.
 *  - ANDROID/CONTRACTS.md §2 engine rule: Stage 4/5 engines are NOT implemented;
 *    the coordinator is the ONLY publisher of BLOCKED_ENGINE_UNAVAILABLE. This
 *    service never fabricates bytes or progress.
 *  - AUDIT/STAGE6_EXECUTION_LEDGER.md §0: no device/emulator — all OS-behavior
 *    claims here are static; no runtime PASS may be inferred from this file.
 *
 * SEAMS / ASSUMPTIONS (integration lead must reconcile):
 *  1. PACKAGE: this file uses `io.wormhole.android.platform.foreground` as
 *     instructed, matching TransferServiceResources.kt, TransferCoordinatorImpl.kt
 *     and ForegroundServiceController.kt in this same directory. Team A's
 *     AndroidManifest.xml currently declares `.platform.foreground.TransferService`
 *     under namespace `com.wormhole.android`, which resolves to
 *     `com.wormhole.android.platform.foreground.TransferService`. Team A owns the
 *     manifest and the Gradle namespace; this class does NOT edit either. Either
 *     the manifest/namespace or the package of the foreground directory must be
 *     aligned by the integration lead. No alias is declared here so there is
 *     exactly one real service implementation.
 *  2. CLASS NAME: the task fixes this file as TransferForegroundService.kt; the
 *     manifest currently names the service class `TransferService`. Reconcile by
 *     updating the manifest declaration (Team A) or renaming this class — do not
 *     create a second service class.
 *  3. NOTIFICATION BUILDER: Team D landed a concrete class
 *     `io.wormhole.android.platform.notifications.TransferNotificationBuilder`
 *     whose producer is `buildActiveProgress(snapshot): Notification` (plus
 *     `NotificationSink` in NotificationUpdateManager.kt). There is no
 *     `build(List<TransferProgress>)` interface to import, so to keep this file
 *     self-contained and JVM-compilable a local functional interface with the
 *     expected name and a list-shaped `build(...)` is declared below. Wire it
 *     with the adapter in [ServiceDependencies.installFromBuilder], which takes
 *     a `(TransferProgress) -> android.app.Notification` lambda; after the
 *     integration lead unifies the foreground-local and `core.api` contract
 *     types, MainApplication can pass `dBuilder::buildActiveProgress` without
 *     this file importing Team D's package. If Team D later publishes a
 *     list-shaped interface, DELETE the local declaration and import it; no
 *     call site here changes.
 *  4. ACTION CONSTANTS: reused from ForegroundServiceController (same package),
 *     which is the single source of truth for the three action strings and the
 *     transfer-id extra. They are referenced by companion alias so this class
 *     compiles against either the sibling file or an identical contract value.
 *  5. ENGINE PUBLICATION: the frozen TransferCoordinator interface has no generic
 *     "publish blocked" method; the contract-defined publication path is
 *     `begin(id)` (see TransferCoordinatorImpl.begin, which publishes
 *     TransferStatus.BLOCKED_ENGINE_UNAVAILABLE + FailureCategory.ENGINE_UNAVAILABLE
 *     and throws/propagates EngineUnavailableException semantics). This service
 *     therefore calls `coordinator.begin(id)` on ACTION_START and never
 *     simulates a transfer. A typed EngineUnavailableException observed locally
 *     is converted into that same `begin` path via the coordinator, not into
 *     fabricated progress.
 *  6. ACTIVE-TRANSFER POLICY: a transfer "needs the FGS" only in
 *     QUEUED / CONNECTING / NEGOTIATING / WAITING_FOR_ACCEPT / ACTIVE. Terminal
 *     states (COMPLETED, FAILED, CANCELLED, INTERRUPTED,
 *     BLOCKED_ENGINE_UNAVAILABLE) do not keep the service alive. In Stage 6 the
 *     coordinator publishes BLOCKED_ENGINE_UNAVAILABLE immediately from begin(),
 *     so the collector will stop this service promptly — this is correct and is
 *     not a fake success.
 *
 * NO SECRETS IN LOGS: this class contains NO logging call at all. Neither intent
 * extras nor transfer ids, names, paths, URIs, or exception messages can reach a
 * log through this service. The TAG constant is reserved for a future caller and
 * is deliberately unused.
 */

/**
 * Seam for Team D's notification builder (CONTRACTS §5). Local declaration is
 * intentional because Team D's landed class has a single-snapshot producer shape,
 * not the list-shaped interface named in the task; see assumption 3 above.
 *
 * Implementations MUST build an ongoing notification (setOngoing(true),
 * channel `transfer_progress`, IMPORTANCE_LOW) and apply FLAG_IMMUTABLE or
 * FLAG_UPDATE_CURRENT on every PendingIntent. The [snapshot] list contains only
 * safe display labels — never paths, URIs, file content or secrets.
 */
fun interface TransferNotificationBuilder {
    fun build(snapshots: List<TransferProgress>): android.app.Notification
}

/**
 * Started-service implementation of the dataSync foreground transfer owner.
 *
 * Lifecycle summary:
 *  - onCreate: create supervisor scope and start collecting coordinator flows.
 *  - ACTION_START: post ongoing notification first, promote with
 *    ServiceCompat.startForeground(id, notification, DATA_SYNC bitmask on 34+),
 *    then call coordinator.begin(id).
 *  - ACTION_CANCEL: coordinator.cancel(id), refresh notification.
 *  - ACTION_STOP: cancel every live transfer, stopSelf.
 *  - Flow collector: stops the service once no transfer is in an active state.
 *  - onTaskRemoved: explicit policy — cancel transfers and stopSelf.
 *  - onTimeout (API 35): stopSelf immediately (system dataSync time limit).
 *  - onDestroy: remove notification, cancel scope, null out collaborators.
 *
 * `onBind` returns null: this is a started service only.
 */
class TransferForegroundService : Service() {

    companion object {
        private const val TAG = "TransferForegroundService"

        /** Notification id for the single ongoing transfer notification. */
        const val NOTIFICATION_ID = 1

        /**
         * Stage 6 fail-closed visibility window. When the engine is unavailable the
         * coordinator immediately publishes a terminal BLOCKED_ENGINE_UNAVAILABLE state;
         * keeping the FGS up for this short interval lets the notification be seen and
         * the state be observed before the service stops. No transfer runs in this window.
         */
        private const val TERMINAL_STATE_VISIBLE_MILLIS = 5_000L

        /**
         * CONTRACTS §3: dataSync bitmask. The platform constant is a compile-time
         * int (safe to reference with minSdk 26; the value is inlined), so no
         * magic number is duplicated here.
         */
        private const val DATA_SYNC_TYPE_BITMASK = ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC

        /**
         * API 34 (UPSIDE_DOWN_CAKE) is where the type bitmask became mandatory
         * for a targeted dataSync FGS. BuildCompat.isAtLeastU() is the equivalent
         * check in androidx.core 1.13.1 but is deprecated there in favour of
         * the direct SDK_INT comparison, which is used below.
         */
        private const val FOREGROUND_TYPE_REQUIRED_API = Build.VERSION_CODES.UPSIDE_DOWN_CAKE
    }

    /** SupervisorJob keeps one failed collection from cancelling siblings. */
    private val supervisorJob = SupervisorJob()
    private val serviceScope = CoroutineScope(supervisorJob + Dispatchers.Default)

    /** Injected by MainApplication; see assumption 1 regarding package naming. */
    private var coordinator: TransferCoordinator? = null
    private var notificationBuilder: TransferNotificationBuilder? = null

    private var transfersJob: Job? = null
    private var foregroundPosted = false
    private var destroyed = false

    // -----------------------------------------------------------------------
    // Service lifecycle
    // -----------------------------------------------------------------------

    override fun onCreate() {
        super.onCreate()
        destroyed = false
        // Dependencies are supplied by the application container (Team A/D).
        // Poor man's service locator avoids a hard compile dependency on a DI
        // framework while keeping the seam explicit and replaceable in tests.
        coordinator = ServiceDependencies.coordinator
        notificationBuilder = ServiceDependencies.notificationBuilder
        startObservingTransfers()
    }

    /**
     * Started service only — no binding surface. Returns null by contract.
     */
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val action = intent?.action
        when (action) {
            ForegroundServiceController.ACTION_START -> {
                val id = intent.getStringExtra(ForegroundServiceController.EXTRA_TRANSFER_ID)
                if (id.isNullOrBlank()) {
                    stopSelf(startId)
                } else {
                    onStartTransfer(id, startId)
                }
            }

            ForegroundServiceController.ACTION_CANCEL -> {
                val id = intent.getStringExtra(ForegroundServiceController.EXTRA_TRANSFER_ID)
                if (!id.isNullOrBlank()) {
                    coordinator?.cancel(id)
                    refreshNotification()
                }
                if (coordinator?.hasActiveTransfers() != true) stopSelf(startId)
            }

            ForegroundServiceController.ACTION_STOP -> {
                cancelAllTransfers()
                stopSelf(startId)
            }

            else -> {
                // Unknown/missing action: never keep a started FGS alive with no
                // declared work (CONTRACTS §3: no implicit work, no boot path).
                stopSelf(startId)
            }
        }
        // START_NOT_STICKY: the coordinator/history is the source of truth; a
        // killed FGS must not be silently recreated by the platform (and a
        // dataSync FGS must never be relaunched from BOOT_COMPLETED).
        return START_NOT_STICKY
    }

    /**
     * API 35 (VANILLA_ICE_CREAM) dataSync timeout. The system grants only a
     * short grace period; stopping here avoids an ANR/process kill. No user
     * data is logged. BuildCompat.isAtLeastV() is the deprecated equivalent in
     * androidx.core 1.13.1; Build.VERSION.SDK_INT is the recommended form.
     */
    @RequiresApi(Build.VERSION_CODES.VANILLA_ICE_CREAM)
    override fun onTimeout(startId: Int, fgsType: Int) {
        cancelAllTransfers()
        stopSelf(startId)
    }

    /**
     * Explicit task-removal policy (CONTRACTS §3): the task was removed by the
     * user / recents, so ongoing transfers cannot be trusted to continue. Cancel
     * every live transfer and stop the service. No "resume in place" claim.
     */
    override fun onTaskRemoved(rootIntent: Intent?) {
        cancelAllTransfers()
        stopSelf()
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        destroyed = true
        removeNotification()
        transfersJob?.cancel()
        transfersJob = null
        serviceScope.cancel()
        supervisorJob.cancel()
        coordinator = null
        notificationBuilder = null
        super.onDestroy()
    }

    // -----------------------------------------------------------------------
    // Core behavior
    // -----------------------------------------------------------------------

    /**
     * Promotion order is contractual: post the ongoing notification BEFORE
     * calling startForeground (CONTRACTS §3 / android-foreground-services skill).
     * `coordinator.begin(id)` is the contract-defined point that enforces the
     * engine-unavailable rule — it publishes BLOCKED_ENGINE_UNAVAILABLE and
     * returns false while Stage 4/5 engines are absent. No fake progress.
     */
    private fun onStartTransfer(id: String, startId: Int) {
        val current = coordinator?.transfers?.value.orEmpty()
        postForegroundNotification(current)

        val started = try {
            coordinator?.begin(id) == true
        } catch (_: EngineUnavailableException) {
            // Authoritative typed signal from the Stage 4/5 gateway. The
            // coordinator already publishes the blocked state through begin();
            // never log the exception message (may contain internal detail).
            false
        } catch (_: Throwable) {
            // Defensive containment: do not let a coordinator failure crash the
            // FGS, and do not leak any exception text into logs.
            false
        }

        if (!started && coordinator?.hasActiveTransfers() != true) {
            // Stage 6 fail-closed path: begin() publishes BLOCKED_ENGINE_UNAVAILABLE
            // (a terminal state) because the Stage 4/5 engines are not buildable.
            // Keep the service up just long enough for the notification to be seen
            // and for the user to act, then stop via a delayed callback. This is
            // NOT a simulated transfer: no bytes move and no socket is opened.
            serviceScope.launch {
                kotlinx.coroutines.delay(TERMINAL_STATE_VISIBLE_MILLIS)
                if (!destroyed && coordinator?.hasActiveTransfers() != true) {
                    stopSelf(startId)
                }
            }
        }
    }

    /** Collects the coordinator flow and stops when no transfer needs the FGS. */
    private fun startObservingTransfers() {
        val coordinator = this.coordinator ?: return
        transfersJob?.cancel()
        transfersJob = serviceScope.launch {
            coordinator.transfers.collectLatest { snapshots ->
                if (destroyed) return@collectLatest
                refreshNotification(snapshots)
                if (snapshots.none { it.status.isActiveForForeground() }) {
                    // Empty / all-terminal list: no reason to hold foreground.
                    // Stage 6 fail-closed exception: a freshly published ENGINE_UNAVAILABLE
                    // notification is still visible; let the delayed stop in onStartTransfer
                    // win, otherwise defer briefly so the user can see the state.
                    kotlinx.coroutines.delay(TERMINAL_STATE_VISIBLE_MILLIS)
                    if (!destroyed && coordinator?.hasActiveTransfers() != true) stopSelf()
                }
            }
        }
    }

    /** Posts (or updates) the ongoing notification without leaving the main thread. */
    private fun postForegroundNotification(snapshots: List<TransferProgress>) {
        val builder = notificationBuilder ?: return
        val notification = builder.build(snapshots)
        if (Build.VERSION.SDK_INT >= FOREGROUND_TYPE_REQUIRED_API) {
            ServiceCompat.startForeground(
                this,
                NOTIFICATION_ID,
                notification,
                DATA_SYNC_TYPE_BITMASK,
            )
        } else {
            // ServiceCompat's 3-arg overload forwards to startForeground(id,
            // notification) below API 29; dataSync type is declared in the
            // manifest and is not yet mandatory on these versions.
            ServiceCompat.startForeground(
                this,
                NOTIFICATION_ID,
                notification,
                0, // FOREGROUND_SERVICE_TYPE_NONE / MANIFEST on pre-34
            )
        }
        foregroundPosted = true
    }

    private fun refreshNotification(snapshots: List<TransferProgress> = coordinator?.transfers?.value.orEmpty()) {
        // Re-posting via startForeground replaces the ongoing notification in
        // place. Team D's builder throttles progress to <=5 Hz and posts only on
        // change, so this call is cheap when nothing moved.
        if (!foregroundPosted) return
        postForegroundNotification(snapshots)
    }

    /** Removes the ongoing notification when the service leaves foreground. */
    private fun removeNotification() {
        if (!foregroundPosted) return
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        foregroundPosted = false
    }

    /** Cancels every id currently in an active state through the coordinator. */
    private fun cancelAllTransfers() {
        val coordinator = this.coordinator ?: return
        coordinator.transfers.value
            .filter { it.status.isActiveForForeground() }
            .forEach { snapshot ->
                runCatching { coordinator.cancel(snapshot.id) }
            }
    }

    // -----------------------------------------------------------------------
    // Dependency seam (set by MainApplication; no reflection, no service locator globals)
    // -----------------------------------------------------------------------

    /**
     * Application-owned registry for the two injected collaborators. Kept in
     * this file so the service has no compile dependency on Team A's DI module
     * while it is still being landed. MainApplication calls `install(...)` once
     * during onCreate. Values are cleared defensively on service destroy only
     * through the instance fields above, never here.
     */
    object ServiceDependencies {
        @Volatile
        var coordinator: TransferCoordinator? = null

        @Volatile
        var notificationBuilder: TransferNotificationBuilder? = null

        fun install(
            coordinator: TransferCoordinator,
            notificationBuilder: TransferNotificationBuilder,
        ) {
            this.coordinator = coordinator
            this.notificationBuilder = notificationBuilder
        }

        /**
         * Adapter for Team D's real builder. The caller supplies a single-snapshot
         * producer (once `core.api` and the foreground-local contract types are
         * unified, `dBuilder::buildActiveProgress` is the natural argument); this
         * service needs only one ongoing notification, built from the first
         * snapshot (or a caller-supplied fallback when the list is empty). No
         * import of Team D's package and no `core.api` type dependency is
         * introduced here.
         */
        fun installFromBuilder(
            coordinator: TransferCoordinator,
            buildActive: (TransferProgress) -> android.app.Notification,
            fallback: () -> android.app.Notification,
        ) {
            install(
                coordinator,
                TransferNotificationBuilder { snapshots ->
                    snapshots.firstOrNull()?.let(buildActive) ?: fallback()
                },
            )
        }
    }
}

/** True for states that justify keeping a dataSync FGS alive. */
private fun TransferStatus.isActiveForForeground(): Boolean = when (this) {
    TransferStatus.QUEUED,
    TransferStatus.CONNECTING,
    TransferStatus.NEGOTIATING,
    TransferStatus.WAITING_FOR_ACCEPT,
    TransferStatus.ACTIVE,
    -> true

    TransferStatus.COMPLETED,
    TransferStatus.FAILED,
    TransferStatus.CANCELLED,
    TransferStatus.INTERRUPTED,
    TransferStatus.BLOCKED_ENGINE_UNAVAILABLE,
    -> false
}

/** Non-throwing active-count helper; never inspects ids or user data. */
private fun TransferCoordinator.hasActiveTransfers(): Boolean =
    transfers.value.any { it.status.isActiveForForeground() }
