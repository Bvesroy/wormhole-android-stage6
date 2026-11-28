package com.wormhole.android.application.dependency

import android.net.Uri
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Platform controller interfaces referenced by the task ("notification/storage/
 * network/permission controllers"). CONTRACTS does not name these interfaces, but
 * their behavior is specified:
 *  - Notification: CONTRACTS §5 (channels, throttled progress, no secrets)
 *  - Storage: CONTRACTS §4 (SAF, opaque content:// URIs, bounded buffers)
 *  - Network: CONTRACTS §8 (ConnectivityManager callback, no polling)
 *  - Permission: CONTRACTS §9 (exactly four allowed permissions)
 * ASSUMPTION: signatures are minimal seams so teams B–I can supply concrete
 * providers later without changing the container API.
 */

/** Thrown when a controller is accessed before its provider is wired. */
class NotWiredException(controller: String) :
    IllegalStateException("$controller is not wired (Stage 6 service locator)")

interface NotificationController {
    fun createChannels() // CONTRACTS §5: transfer_progress (LOW), transfer_alerts (DEFAULT)
    fun postProgress(snapshot: TransferProgress) // <=5 Hz, only on change, no secrets
    fun postIncomingOffer(offer: EngineOffer)
    fun clear(id: String)
}

interface StorageController {
    fun openInputStream(uri: Uri): java.io.InputStream?   // CONTRACTS §4: ContentResolver
    fun openOutputStream(uri: Uri): java.io.OutputStream?  // CONTRACTS §4: ContentResolver
    fun persist(uri: Uri, flags: Int)                      // takePersistableUriPermission
    fun release(uri: Uri, flags: Int)                      // releasePersistableUriPermission
}

interface NetworkController {
    val onLine: StateFlow<Boolean> // CONTRACTS §8: VALIDATED + INTERNET, no polling
    val events: Flow<PlatformEvent>
}

interface PermissionController {
    fun hasPostNotifications(): Boolean // CONTRACTS §9 / §3 (Android 13+)
    fun declaredPermissions(): List<String> // CONTRACTS §9: exactly the four allowed
}

/** Not-wired controller stubs: access is safe, invocation fails clearly. */
object NotWiredNotificationController : NotificationController {
    override fun createChannels() = throw NotWiredException("NotificationController")
    override fun postProgress(snapshot: TransferProgress) = throw NotWiredException("NotificationController")
    override fun postIncomingOffer(offer: EngineOffer) = throw NotWiredException("NotificationController")
    override fun clear(id: String) = throw NotWiredException("NotificationController")
}

object NotWiredStorageController : StorageController {
    override fun openInputStream(uri: Uri): java.io.InputStream? = throw NotWiredException("StorageController")
    override fun openOutputStream(uri: Uri): java.io.OutputStream? = throw NotWiredException("StorageController")
    override fun persist(uri: Uri, flags: Int) = throw NotWiredException("StorageController")
    override fun release(uri: Uri, flags: Int) = throw NotWiredException("StorageController")
}

object NotWiredNetworkController : NetworkController {
    override val onLine: StateFlow<Boolean> = MutableStateFlow(false)
    override val events: Flow<PlatformEvent> = kotlinx.coroutines.flow.emptyFlow()
}

object NotWiredPermissionController : PermissionController {
    override fun hasPostNotifications(): Boolean = false
    override fun declaredPermissions(): List<String> = listOf(
        "android.permission.INTERNET",
        "android.permission.FOREGROUND_SERVICE",
        "android.permission.FOREGROUND_SERVICE_DATA_SYNC",
        "android.permission.POST_NOTIFICATIONS"
    ) // CONTRACTS §9: exactly these four; no forbidden permissions.
}
