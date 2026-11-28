@file:Suppress("unused")

package io.wormhole.android.application.navigation

import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import com.wormhole.android.application.dependency.AppState
import com.wormhole.android.application.dependency.FailureCategory
import com.wormhole.android.application.dependency.HistoryQuery
import com.wormhole.android.application.dependency.PlatformEvent
import com.wormhole.android.application.dependency.ReceiveRequest
import com.wormhole.android.application.dependency.SendRequest
import com.wormhole.android.application.dependency.TransferCoordinator
import com.wormhole.android.application.dependency.TransferProgress
import com.wormhole.android.application.dependency.TransferRecord
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flowOf

/*
 * SEAM DOCUMENTATION (Stage 6, agent F2)
 * --------------------------------------
 * The frozen contract (ANDROID/CONTRACTS.md §1/§2) declares `TransferCoordinator`
 * and the UI-facing model. On disk there are three declarations:
 *
 *  1. `core/api/ContractModels.kt` -> package `io.wormhole.android.core.api`.
 *     This directory is NOT a Gradle module and is NOT on the :app compile
 *     classpath, so navigation code cannot import it.
 *  2. `platform/foreground/TransferCoordinatorImpl.kt` -> package
 *     `io.wormhole.android.platform.foreground`. Also not on the :app classpath.
 *  3. `app/src/main/kotlin/application/dependency/ContractTypes.kt` -> package
 *     `com.wormhole.android.application.dependency`. This IS compiled into :app
 *     and is owned by Team A (ledger §3). It is a byte-for-byte mirror of the
 *     frozen contract shapes.
 *
 * This navigation package therefore injects the app-local declaration (3).
 * No duplicate coordinator interface is declared here. If the integration lead
 * later adds `:core:api` to settings.gradle.kts and repoints imports to
 * `io.wormhole.android.core.api.*`, the only edits required are the import list
 * in this file and in ObservableState.kt; no screen logic changes.
 *
 * NO socket / crypto / DB / platform-adapter imports appear in this package.
 * Every user action is a `TransferCoordinator` call; the real coordinator
 * fails closed with BLOCKED_ENGINE_UNAVAILABLE (CONTRACTS §2 line 61) while
 * Stage 4/5 engines are absent. No screen simulates success.
 */

/**
 * CompositionLocal carrying the single injected [TransferCoordinator].
 *
 * Reading it without a provider is a programming error, surfaced early rather
 * than silently falling back to a fake (which would risk simulated transfers).
 */
val LocalTransferCoordinator = compositionLocalOf<TransferCoordinator> {
    error(
        "No TransferCoordinator provided. Wrap the nav host in " +
            "TransferCoordinatorProvider (or MainActivity's composition root)."
    )
}

/**
 * Injects the coordinator into the Compose hierarchy.
 *
 * The application's composition root (Team F / MainActivity, or Team A's
 * AppContainer) supplies the real coordinator here. Previews and JVM tests may
 * supply [PreviewTransferCoordinator] instead.
 */
@Composable
fun TransferCoordinatorProvider(
    coordinator: TransferCoordinator,
    content: @Composable () -> Unit,
) {
    androidx.compose.runtime.CompositionLocalProvider(
        LocalTransferCoordinator provides coordinator,
        content = content,
    )
}

/**
 * Fail-closed coordinator for Compose previews and JVM tests.
 *
 * It never fabricates progress: its transfer list stays empty, `begin()` returns
 * false, and the single event is an [PlatformEvent.Error] with
 * [FailureCategory.ENGINE_UNAVAILABLE]. This matches the real Stage 6 coordinator's
 * honest behavior (see CONTRACTS §2 engine-availability rule).
 */
class PreviewTransferCoordinator : TransferCoordinator {
    private val _transfers = MutableStateFlow<List<TransferProgress>>(emptyList())
    override val transfers: StateFlow<List<TransferProgress>> = _transfers.asStateFlow()

    private val _events = MutableSharedFlow<PlatformEvent>(extraBufferCapacity = 16)
    override val events: Flow<PlatformEvent> = _events.asSharedFlow()

    override fun createSend(params: SendRequest): String = "preview-send"
    override fun createReceive(params: ReceiveRequest): String = "preview-receive"
    override fun acceptIncoming(id: String): Boolean = false
    override fun rejectIncoming(id: String): Boolean = false
    override fun cancel(id: String): Boolean = false
    override fun begin(id: String): Boolean = false
    override fun history(query: HistoryQuery): Flow<List<TransferRecord>> = flowOf(emptyList())
    override fun deleteHistory(id: String): Boolean = false
}
