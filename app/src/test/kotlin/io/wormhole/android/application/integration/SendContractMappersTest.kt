package io.wormhole.android.application.integration

import com.wormhole.android.ui.send.SendFailure
import com.wormhole.android.ui.send.SendStatus
import io.wormhole.android.platform.foreground.FailureCategory
import io.wormhole.android.platform.foreground.TransferDirection
import io.wormhole.android.platform.foreground.TransferProgress
import io.wormhole.android.platform.foreground.TransferStatus
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Regression tests for the send-flow crash ("app quits when Send is tapped after
 * selecting a file").
 *
 * The crash was `IllegalArgumentException: No enum constant
 * com.wormhole.android.ui.send.SendStatus.PREPARING` from
 * ProductionBindings.toSendSnapshot, which round-tripped an engine status through
 * the general presentation enum (QUEUED -> PREPARING) and then called
 * SendStatus.valueOf on that name. These tests pin the exhaustive 1:1 mapping.
 */
class SendContractMappersTest {

    private fun progress(
        status: TransferStatus,
        failure: FailureCategory = FailureCategory.NONE,
    ): TransferProgress = TransferProgress(
        id = "t1",
        direction = TransferDirection.SEND,
        displayName = "file.bin",
        status = status,
        bytesTransferred = 0L,
        bytesTotal = 10L,
        speedBps = 0.0,
        failure = failure,
        detail = null,
        destinationLabel = null,
        verification = null,
        code = null,
    )

    @Test
    fun `send status enum mirrors the frozen transfer status enum`() {
        assertEquals(
            TransferStatus.entries.map { it.name }.toSet(),
            SendStatus.entries.map { it.name }.toSet(),
        )
    }

    @Test
    fun `every engine status maps to its same-named send status`() {
        TransferStatus.entries.forEach { engine ->
            assertEquals(engine.name, engine.toSendStatus().name)
        }
    }

    @Test
    fun `queued snapshot stays queued and never resolves preparing`() {
        // The exact pre-fix crash: QUEUED -> PREPARING -> SendStatus.valueOf fails.
        val snapshot = progress(TransferStatus.QUEUED).toSendSnapshot()
        assertEquals(SendStatus.QUEUED, snapshot.status)
        assertEquals("QUEUED", snapshot.status.name)
    }

    @Test
    fun `snapshot construction succeeds for every engine status`() {
        TransferStatus.entries.forEach { status ->
            val snapshot = progress(status).toSendSnapshot()
            assertEquals(status.name, snapshot.status.name)
            assertEquals("t1", snapshot.id)
            assertEquals("file.bin", snapshot.displayName)
        }
    }

    @Test
    fun `failure enum mirrors the frozen failure category enum`() {
        assertEquals(
            FailureCategory.entries.map { it.name }.toSet(),
            SendFailure.entries.map { it.name }.toSet(),
        )
    }

    @Test
    fun `every failure category maps to its same-named send failure`() {
        FailureCategory.entries.forEach { category ->
            assertEquals(category.name, category.toSendFailure().name)
        }
    }

    @Test
    fun `snapshot carries real failure detail and code`() {
        val snapshot = progress(TransferStatus.FAILED, FailureCategory.URI_REVOKED).copy(
            detail = "A selected file is no longer available.",
            code = "7-valid-code",
        ).toSendSnapshot()

        assertEquals(SendFailure.URI_REVOKED, snapshot.failure)
        assertEquals("A selected file is no longer available.", snapshot.detail)
        assertEquals("7-valid-code", snapshot.code)
    }

    @Test
    fun `snapshot carries real progress counters and verification`() {
        val snapshot = progress(TransferStatus.ACTIVE).copy(
            bytesTransferred = 4L,
            bytesTotal = 10L,
            speedBps = 512.0,
            verification = "verified",
            destinationLabel = "Wormhole folder",
        ).toSendSnapshot()

        assertEquals(4L, snapshot.bytesTransferred)
        assertEquals(10L, snapshot.bytesTotal)
        assertEquals(512.0, snapshot.speedBps, 0.0)
        assertEquals("verified", snapshot.verification)
        assertEquals("Wormhole folder", snapshot.destinationLabel)
    }

    @Test
    fun `non-finite or negative progress is normalised instead of rendered`() {
        val snapshot = progress(TransferStatus.ACTIVE).copy(
            bytesTransferred = -1L,
            bytesTotal = -5L,
            speedBps = Double.NaN,
        ).toSendSnapshot()

        assertEquals(0L, snapshot.bytesTransferred)
        assertEquals(0L, snapshot.bytesTotal)
        assertEquals(0.0, snapshot.speedBps, 0.0)
    }
}
