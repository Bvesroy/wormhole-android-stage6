@file:Suppress("unused")

package io.wormhole.android.application

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.core.content.ContextCompat
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner

/*
 * Stage 6 / Team F1 — application shell Activity.
 *
 * Ownership: ONLY this file (ledger §3 line 65). Do not modify the manifest
 * (Team A owns it) and do not put transport/socket/network work here:
 *  - CONTRACTS §1/§2: transfer state lives in the coordinator's flows.
 *  - ANDROID_ARCHITECTURE.md §3.3: the foreground service owns sockets/streams;
 *    the UI owns observation only. This Activity neither opens sockets nor
 *    reads ContentResolver streams, nor does it touch Room or crypto.
 *
 * Integration seam (flagged for the integration lead, NOT changed here):
 *  - The manifest (Team A) declares `.application.MainActivity` relative to
 *    namespace `com.wormhole.android`, while this class — per the Stage 6 F1
 *    contract — lives in `io.wormhole.android.application` (the same namespace
 *    used by `io.wormhole.android.core.api` / `io.wormhole.android.platform.*`).
 *    The integration lead must reconcile the namespace / activity name (e.g.
 *    set the manifest activity to the fully qualified
 *    `io.wormhole.android.application.MainActivity`, or align the Gradle
 *    namespace). No manifest edit is made by this agent.
 *
 * No secrets are logged anywhere in this file (CONTRACTS §1/§5/§7); in fact
 * this file emits no log statements at all.
 */

/**
 * Cross-team seams for the app shell.
 *
 * Team F2 owns the Compose root and all lifecycle-aware flow collection:
 * composables call `collectAsStateWithLifecycle()` / use
 * `repeatOnLifecycle(Lifecycle.State.STARTED)` from `lifecycle-runtime-compose`
 * so collection stops when the Activity leaves STARTED. F2 sets [content] and,
 * if it needs Activity-level lifecycle callbacks, [lifecycleObserver]; this
 * Activity is only the registration point. No transfer Flow is collected here.
 *
 * Team D4 owns the canonical POST_NOTIFICATIONS helper in
 * `platform/notifications`; the local helper below is a compile-safe seam that
 * D4 may replace without touching this Activity.
 */
internal object MainShellSeam {
    /** Compose root supplied by Stage 7; sentinel until a test installs a fake root. */
    var content: @Composable () -> Unit = Stage7EmptyContent

    /** Optional F2 observer (registers its own STARTED-scope collectors). */
    var lifecycleObserver: DefaultLifecycleObserver? = null

    /** Fully qualified E-team share-intake component (declared seam). */
    const val SHARE_INTAKE_ACTIVITY: String =
        "io.wormhole.android.platform.sharing.ShareIntakeActivity"
}

/**
 * POST_NOTIFICATIONS request seam (API 33+).
 *
 * The canonical implementation belongs to Team D4 (`platform/notifications`).
 * This in-file version depends only on AndroidX APIs already on the classpath,
 * so the shell compiles before D4 lands. It never logs the permission result
 * or any intent/user data.
 *
 * @return true if a request was launched, false if it was not needed/skipped.
 */
internal fun requestPostNotificationsIfNeeded(
    activity: ComponentActivity,
    launcher: ActivityResultLauncher<String>,
): Boolean {
    if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.TIRAMISU) return false
    val granted = ContextCompat.checkSelfPermission(
        activity,
        Manifest.permission.POST_NOTIFICATIONS,
    ) == PackageManager.PERMISSION_GRANTED
    if (granted) return false
    launcher.launch(Manifest.permission.POST_NOTIFICATIONS)
    return true
}

/**
 * Forward an incoming ACTION_SEND / ACTION_SEND_MULTIPLE intent to the E-team
 * share-intake seam. Only action, type, extras and ClipData are carried over,
 * with a read-only URI grant: no file paths are resolved, no URI is logged, and
 * no broad storage permission is involved (CONTRACTS §6/§9).
 *
 * @return true if the share was handed off, false if there was no share intent
 *   or the intake component is not installed yet.
 */
internal fun forwardIncomingShare(activity: ComponentActivity, incoming: Intent?): Boolean {
    val action = incoming?.action
    if (action != Intent.ACTION_SEND && action != Intent.ACTION_SEND_MULTIPLE) return false

    val forward = Intent().apply {
        setClassName(activity.applicationContext, MainShellSeam.SHARE_INTAKE_ACTIVITY)
        this.action = action
        incoming.type?.let { type = it }
        incoming.extras?.let(::putExtras)
        clipData = incoming.clipData
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    return try {
        activity.startActivity(forward)
        true
    } catch (_: ActivityNotFoundException) {
        // E-team intake component not on disk yet. Fail closed, no user data in logs.
        false
    }
}

/** Activity context helper kept out of Composables (no transport work). */
internal fun Context.isPostNotificationsGranted(): Boolean =
    android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.TIRAMISU ||
        ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.POST_NOTIFICATIONS,
        ) == PackageManager.PERMISSION_GRANTED

/**
 * Minimal Compose host. Deliberately owns no coordinator, no socket and no DB.
 * Lifecycle-aware observation of coordinator flows is implemented by F2
 * composables with `repeatOnLifecycle(STARTED)` / `collectAsStateWithLifecycle`;
 * this class only registers whatever observer F2 installs in [MainShellSeam].
 */
class MainActivity : ComponentActivity() {

    private val requestPostNotifications = registerForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { /* result is ignored here: D4/coordinator owns permission state */ }

    override fun onCreate(savedInstanceState: Bundle?) {
        // Edge-to-edge is available in activity-compose 1.9.x; guard anyway so
        // the shell stays compile/runtime safe on older transitive versions.
        // Stage 7: keep system status/navigation bars opaque so the top status
        // banner and bottom navigation never draw underneath them.

        super.onCreate(savedInstanceState)

        // Integration/debug: optional engine endpoints (ignored unless provided).
        Stage7Runtime.configureEngine(
            mailboxUrl = intent?.getStringExtra("engine_mailbox"),
            transitHost = intent?.getStringExtra("engine_transit_host"),
            transitPort = intent?.getIntExtra("engine_transit_port", 0)?.takeIf { it > 0 },
        )

        MainShellSeam.lifecycleObserver?.let { lifecycle.addObserver(it) }

        requestPostNotificationsIfNeeded(this, requestPostNotifications)
        forwardIncomingShare(this, intent)

        setContent {
            // Stage 7: the complete native UI, bound to the real coordinator.
            // MainShellSeam remains available for instrumented tests that inject a
            // fake root; production always uses the real bridge.
            val productionContent = MainShellSeam.content
            if (productionContent == Stage7EmptyContent) {
                com.wormhole.android.ui.integration.WormholeAppRoot(
                    bridge = Stage7Runtime.bridge(this@MainActivity),
                )
            } else {
                productionContent()
            }
        }
    }
}
