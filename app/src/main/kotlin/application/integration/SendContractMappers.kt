package io.wormhole.android.application.integration

import com.wormhole.android.ui.send.SendFailure
import com.wormhole.android.ui.send.SendSnapshot
import com.wormhole.android.ui.send.SendStatus
import io.wormhole.android.platform.foreground.FailureCategory
import io.wormhole.android.platform.foreground.TransferProgress
import io.wormhole.android.platform.foreground.TransferStatus

/*
 * Stage 7 crash fix — exhaustive contract mapping for the send flow.
 *
 * The previous binding mapped an already-collapsed presentation status back onto
 * SendStatus by enum name:
 *
 *     SendStatus.valueOf(UiMappers.transferStatus(p.status.name).name)
 *
 * UiMappers.transferStatus folds several engine states onto the general transfer
 * presentation enum (QUEUED and NEGOTIATING become PREPARING/CONNECTING), and
 * PREPARING does not exist on SendStatus. The first QUEUED snapshot — published by
 * the coordinator the moment a send is created — therefore threw
 * IllegalArgumentException on a Dispatchers.Default collector and killed the app
 * right after the user tapped Send.
 *
 * SendStatus and SendFailure are documented 1:1 mirrors of the frozen coordinator
 * enums. These mappers are exhaustive `when` expressions over the engine enums, so
 * growing either side is a compile error instead of a runtime crash, and unknown
 * names can never reach Enum.valueOf.
 */

internal fun TransferStatus.toSendStatus(): SendStatus = when (this) {
    TransferStatus.QUEUED -> SendStatus.QUEUED
    TransferStatus.CONNECTING -> SendStatus.CONNECTING
    TransferStatus.NEGOTIATING -> SendStatus.NEGOTIATING
    TransferStatus.WAITING_FOR_ACCEPT -> SendStatus.WAITING_FOR_ACCEPT
    TransferStatus.ACTIVE -> SendStatus.ACTIVE
    TransferStatus.COMPLETED -> SendStatus.COMPLETED
    TransferStatus.FAILED -> SendStatus.FAILED
    TransferStatus.CANCELLED -> SendStatus.CANCELLED
    TransferStatus.INTERRUPTED -> SendStatus.INTERRUPTED
    TransferStatus.BLOCKED_ENGINE_UNAVAILABLE -> SendStatus.BLOCKED_ENGINE_UNAVAILABLE
}

internal fun FailureCategory.toSendFailure(): SendFailure = when (this) {
    FailureCategory.NONE -> SendFailure.NONE
    FailureCategory.NETWORK -> SendFailure.NETWORK
    FailureCategory.STORAGE -> SendFailure.STORAGE
    FailureCategory.PERMISSION -> SendFailure.PERMISSION
    FailureCategory.PROTOCOL -> SendFailure.PROTOCOL
    FailureCategory.PEER_REJECTED -> SendFailure.PEER_REJECTED
    FailureCategory.INSUFFICIENT_SPACE -> SendFailure.INSUFFICIENT_SPACE
    FailureCategory.URI_REVOKED -> SendFailure.URI_REVOKED
    FailureCategory.ENGINE_UNAVAILABLE -> SendFailure.ENGINE_UNAVAILABLE
    FailureCategory.INTERNAL -> SendFailure.INTERNAL
}

/**
 * Projects a real coordinator snapshot onto the UI send contract. Failure category,
 * detail and code are carried through so the send screen can show the true outcome
 * instead of the default "something went wrong" text.
 */
internal fun TransferProgress.toSendSnapshot(): SendSnapshot = SendSnapshot(
    id = id,
    displayName = displayName,
    status = status.toSendStatus(),
    failure = failure.toSendFailure(),
    detail = detail,
    code = code,
    // Real engine counters only. The UI shows a bar strictly when bytesTotal > 0
    // and the status is ACTIVE/COMPLETED, so zero here never becomes fake progress.
    bytesTransferred = bytesTransferred.coerceAtLeast(0L),
    bytesTotal = bytesTotal.coerceAtLeast(0L),
    speedBps = speedBps.takeIf { it.isFinite() && it > 0.0 } ?: 0.0,
    destinationLabel = destinationLabel,
    verification = verification,
)
