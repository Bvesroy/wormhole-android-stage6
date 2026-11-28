@file:Suppress("unused")

package io.wormhole.android.application.navigation

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.wormhole.android.application.dependency.AppState
import com.wormhole.android.application.dependency.FailureCategory
import com.wormhole.android.application.dependency.PlatformEvent
import com.wormhole.android.application.dependency.TransferCoordinator
import com.wormhole.android.application.dependency.TransferProgress

/*
 * CONTRACTS §1/§2 + android-lifecycle-management skill §2 line 2:
 *   "Collect flows with repeatOnLifecycle(Lifecycle.State.STARTED) in Compose."
 *
 * - `transfers` is a StateFlow: `collectAsStateWithLifecycle()` already applies
 *   repeatOnLifecycle(STARTED) internally (lifecycle-runtime-compose 2.8.6,
 *   already in app/build.gradle.kts line 73). We still expose it through a
 *   dedicated helper so every screen follows one path.
 * - `events` is a one-shot Flow: it is collected in a LaunchedEffect with an
 *   explicit `repeatOnLifecycle(Lifecycle.State.STARTED)` block. Collection stops
 *   when the UI is backgrounded and resumes on STARTED without duplicate jobs.
 *
 * Nothing here opens sockets, streams, or databases. Only coordinator flows are
 * observed, and all rendered fields are contract-guaranteed secret-free.
 */

/** A single incoming offer surfaced by [PlatformEvent.IncomingOffer], safe to render. */
data class VisibleOffer(
    val id: String,
    val summary: String,
    val senderLabel: String?,
)

/** A secret-free, one-shot error notice derived from [PlatformEvent.Error]. */
data class VisibleError(
    val category: FailureCategory,
    val message: String,
)

/** One-shot UI effects distilled from [PlatformEvent]; never used as durable state. */
data class CoordinatorEventState(
    val appState: AppState = AppState.IDLE,
    val offers: List<VisibleOffer> = emptyList(),
    val error: VisibleError? = null,
    val latestProgress: TransferProgress? = null,
)

/**
 * Collects [TransferCoordinator.transfers] with lifecycle-aware Compose state.
 *
 * Returns an immutable snapshot. The coordinator's StateFlow lives outside the
 * Activity, so Activity recreation simply re-subscribes to current truth.
 */
@Composable
fun rememberVisibleTransfers(): androidx.compose.runtime.State<List<TransferProgress>> {
    val coordinator = LocalTransferCoordinator.current
    return coordinator.transfers.collectAsStateWithLifecycle(initialValue = emptyList())
}

/**
 * Collects one-shot [TransferCoordinator.events] while the lifecycle is at least
 * STARTED and exposes them as a mutable [CoordinatorEventState] holder.
 *
 * `appState` is updated by [PlatformEvent.StateChanged], offers are appended by
 * [PlatformEvent.IncomingOffer], errors by [PlatformEvent.Error], and the most
 * recent [PlatformEvent.Progress] snapshot is retained for transient UI hints.
 * The list `transfers` remains the authoritative source for row rendering.
 *
 * The holder is mutable so the host can acknowledge/dismiss a one-shot error or
 * offer without feeding state back into the coordinator (events are signals, not
 * durable state).
 */
@Composable
fun rememberCoordinatorEvents(): MutableState<CoordinatorEventState> {
    val coordinator = LocalTransferCoordinator.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val state = remember { mutableStateOf(CoordinatorEventState()) }

    LaunchedEffect(coordinator, lifecycleOwner) {
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            coordinator.events.collect { event ->
                val current = state.value
                state.value = when (event) {
                    is PlatformEvent.StateChanged -> current.copy(appState = event.state)
                    is PlatformEvent.IncomingOffer -> current.copy(
                        offers = current.offers + VisibleOffer(
                            id = event.id,
                            summary = event.summary,
                            senderLabel = event.senderLabel,
                        ),
                    )
                    is PlatformEvent.Error -> current.copy(
                        error = VisibleError(event.category, event.message),
                    )
                    is PlatformEvent.Progress -> current.copy(latestProgress = event.snapshot)
                    is PlatformEvent.CodeReady -> current
                }
            }
        }
    }
    return state
}

/** Removes one offer after the user accepts or rejects it. */
fun CoordinatorEventState.withoutOffer(id: String): CoordinatorEventState =
    copy(offers = offers.filterNot { it.id == id })

/** Clears the current error notice (e.g. after the user acknowledges it). */
fun CoordinatorEventState.withoutError(): CoordinatorEventState = copy(error = null)
