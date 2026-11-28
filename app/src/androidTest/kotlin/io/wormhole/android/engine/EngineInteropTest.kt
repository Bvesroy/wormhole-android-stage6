package io.wormhole.android.engine

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.wormhole.android.platform.engine.EngineDestination
import io.wormhole.android.platform.engine.EngineRunner
import io.wormhole.android.platform.engine.EngineSink
import io.wormhole.android.platform.engine.EngineSource
import io.wormhole.android.platform.engine.WormholeEngineRunner
import io.wormhole.android.platform.engine.WormholeMailboxDriver
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.util.Random
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * On-device proof that the REAL Magic Wormhole engine (mailbox + transit + transfer)
 * works on Android, driven only through the frozen [EngineRunner] seam.
 *
 * Tests:
 *  A. local loopback sender+receiver inside the process (real public mailbox, real transit);
 *  B. send to the original Python client acting as receiver (-e external_receive=true);
 *  C. receive from the original Python client acting as sender (-e code=<wormhole code>).
 *
 * Run with:
 *   adb shell am instrument -w \
 *     -e external_receive true \
 *     -e code 7-crossover-clockwork \
 *     com.wormhole.android.test/androidx.test.runner.AndroidJUnitRunner
 *
 * Secrets: the wormhole code is logged ONLY by test B when `external_receive=true`
 * is passed, under the WORMHOLE_ENGINE_TEST tag. No file contents are ever logged.
 */
@RunWith(AndroidJUnit4::class)
class EngineInteropTest {

    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    // ------------------------------------------------------------------
    // A. Loopback: two independent runners, real mailbox + real transit.
    // ------------------------------------------------------------------

    @Test
    fun loopbackTransferCompletesAndVerifiesHash(): Unit = runBlocking {
        val senderId = "interop-loopback-send"
        val receiverId = "interop-loopback-recv"

        val sender = WormholeEngineRunner()
        val receiver = WormholeEngineRunner()
        assertTrue("sender WormholeEngineRunner must report available", sender.available)
        assertTrue("receiver WormholeEngineRunner must report available", receiver.available)

        val payload = ByteArray(PAYLOAD_BYTES).also { Random(PAYLOAD_SEED).nextBytes(it) }
        val sourceDir = File(context.cacheDir, "engine-interop-src")
        withContext(Dispatchers.IO) { sourceDir.mkdirs() }
        val sourceFile = File(sourceDir, "interop-256k.bin")
        withContext(Dispatchers.IO) { sourceFile.writeBytes(payload) }
        assertEquals("staged source must have the generated size", PAYLOAD_BYTES.toLong(), sourceFile.length())
        val expectedSha = sha256(sourceFile)

        val receivedDir = File(context.cacheDir, "engine-interop-recv-${System.nanoTime()}")
        val receivedDirReady = withContext(Dispatchers.IO) { receivedDir.exists() || receivedDir.mkdirs() }
        assertTrue("receiver root directory must be creatable", receivedDirReady)

        val codeReady = CompletableDeferred<String>()
        val senderSent = AtomicLong(0)
        val senderTotal = AtomicLong(0)
        val receiverSent = AtomicLong(0)
        val receiverTotal = AtomicLong(0)

        try {
            val senderJob: Job = launch(Dispatchers.IO) {
                try {
                    val prepared = sender.prepareSend(senderId) { code ->
                        codeReady.complete(code)
                    }
                    sender.send(prepared, listOf(FileEngineSource(sourceFile))) { sent, total ->
                        senderSent.set(sent)
                        senderTotal.set(total)
                    }
                } catch (t: Throwable) {
                    codeReady.completeExceptionally(t)
                    throw t
                }
            }

            // The sender callback fires as soon as the nameplate/code exists; the sender
            // coroutine then stays suspended until the peer joins the mailbox session.
            val code = withTimeout(CODE_TIMEOUT_MS) { codeReady.await() }
            assertTrue("allocated wormhole code must not be blank", code.isNotBlank())
            // Never put the code in an assertion message: it is a secret.
            assertTrue(
                "allocated code must be a nameplate followed by words",
                Regex("^\\d+-[a-z]+(-[a-z]+)+$").matches(code),
            )

            val preparedReceive = withTimeout(RECEIVE_PREPARE_TIMEOUT_MS) {
                withContext(Dispatchers.IO) { receiver.prepareReceive(receiverId, code) }
            }

            val offer = withTimeout(OFFER_TIMEOUT_MS) {
                withContext(Dispatchers.IO) { receiver.awaitOffer(preparedReceive) }
            }
            assertEquals("offer must describe exactly one file", 1, offer.itemCount)
            assertEquals("offer total bytes must match the source", PAYLOAD_BYTES.toLong(), offer.totalBytes)
            assertEquals(
                "offer must advertise the source display name",
                sourceFile.name,
                offer.files.single().name,
            )
            assertEquals(
                "offer file size must match the source",
                PAYLOAD_BYTES.toLong(),
                offer.files.single().size,
            )

            withTimeout(RECEIVE_TIMEOUT_MS) {
                withContext(Dispatchers.IO) {
                    receiver.acceptAndReceive(
                        preparedReceive,
                        FileEngineDestination(receivedDir),
                    ) { received, total ->
                        receiverSent.set(received)
                        receiverTotal.set(total)
                    }
                }
            }

            withTimeout(SEND_COMPLETE_TIMEOUT_MS) { senderJob.join() }

            val received = File(receivedDir, sourceFile.name)
            assertTrue("received file must exist at ${received.name}", received.isFile)
            assertEquals("received file length must equal the source", PAYLOAD_BYTES.toLong(), received.length())

            val receivedBytes = withContext(Dispatchers.IO) { received.readBytes() }
            assertArrayEquals("received bytes must be byte-identical to the source", payload, receivedBytes)
            val receivedSha = sha256(received)
            assertEquals("received SHA-256 must equal the source SHA-256", expectedSha, receivedSha)
            assertEquals("received bytes must hash to the same content as the payload", sha256(payload), receivedSha)

            assertTrue("sender progress must not exceed the payload", senderSent.get() <= PAYLOAD_BYTES)
            assertTrue(
                "receiver progress must not exceed the payload",
                receiverTotal.get() <= PAYLOAD_BYTES && receiverSent.get() <= PAYLOAD_BYTES,
            )
            if (senderTotal.get() > 0L) {
                assertEquals("sender progress total must equal the payload", PAYLOAD_BYTES.toLong(), senderTotal.get())
            }
            if (receiverTotal.get() > 0L) {
                assertEquals("receiver progress total must equal the payload", PAYLOAD_BYTES.toLong(), receiverTotal.get())
            }

            Log.i(
                TAG,
                "LOOPBACK_RESULT=OK bytes=$PAYLOAD_BYTES sha256=$receivedSha " +
                    "senderProgress=${senderSent.get()}/${senderTotal.get()} " +
                    "receiverProgress=${receiverSent.get()}/${receiverTotal.get()}",
            )
        } finally {
            runCatching { sender.cancel(senderId) }
            runCatching { receiver.cancel(receiverId) }
        }
    }

    // ------------------------------------------------------------------
    // B. Send to an external (Python) receiver; prints the code for the peer.
    // ------------------------------------------------------------------

    @Test
    fun sendToExternalPythonReceiverIfCodeRequested(): Unit = runBlocking {
        val args = InstrumentationRegistry.getArguments()
        assumeTrue(
            "requires -e external_receive=true",
            args.getString(ARG_EXTERNAL_RECEIVE)?.equals("true", ignoreCase = true) == true,
        )

        // Optional local endpoints for deterministic interop against the pinned
        // Python client; public defaults are used when no args are supplied.
        val mailboxUrl = args.getString("engine_mailbox") ?: "wss://relay.magic-wormhole.io/v1"
        val transitHost = args.getString("engine_transit_host") ?: "transit.magic-wormhole.io"
        val transitPort = args.getString("engine_transit_port")?.toIntOrNull() ?: 4001
        val sender = WormholeEngineRunner(
            driverFactory = {
                WormholeMailboxDriver(
                    wormhole.core.mailbox.api.MailboxConfig(relayUrl = mailboxUrl),
                )
            },
            transitConfig = wormhole.core.transit.api.TransitConfig(
                relayHost = transitHost,
                relayPort = transitPort,
            ),
        )
        assertTrue("WormholeEngineRunner must report available", sender.available)

        val sendId = "interop-external-send"
        val payload = ByteArray(PAYLOAD_BYTES).also { Random(PAYLOAD_SEED + 1).nextBytes(it) }
        val sourceDir = File(context.cacheDir, "engine-interop-external-src")
        withContext(Dispatchers.IO) { sourceDir.mkdirs() }
        val sourceFile = File(sourceDir, "interop-external.bin")
        withContext(Dispatchers.IO) { sourceFile.writeBytes(payload) }
        val expectedSha = sha256(sourceFile)

        val codeLogged = AtomicBoolean(false)
        try {
            Log.i(TAG, "EXTERNAL_SEND=WAITING_FOR_PEER source=${sourceFile.name} bytes=$PAYLOAD_BYTES sha256=$expectedSha")
            val prepared = withTimeout(EXTERNAL_PEER_TIMEOUT_MS) {
                withContext(Dispatchers.IO) {
                    sender.prepareSend(sendId) { code ->
                        // The ONLY place a wormhole code may be logged, and only when
                        // external_receive=true was passed on the instrumentation args.
                        if (codeLogged.compareAndSet(false, true)) {
                            Log.i(TAG, "CODE=$code")
                        }
                    }
                }
            }
            Log.i(TAG, "EXTERNAL_SEND=PEER_CONNECTED")

            withTimeout(EXTERNAL_SEND_TIMEOUT_MS) {
                withContext(Dispatchers.IO) {
                    sender.send(prepared, listOf(FileEngineSource(sourceFile))) { sent, total ->
                        if (total > 0L && sent == total) {
                            Log.i(TAG, "EXTERNAL_SEND_PROGRESS=$sent/$total")
                        }
                    }
                }
            }
            Log.i(TAG, "SEND_RESULT=OK")
            Log.i(TAG, "SEND_VERIFIED_SOURCE_SHA256=$expectedSha bytes=$PAYLOAD_BYTES")
        } catch (t: Throwable) {
            // Secret-free diagnosis for the orchestration log (never includes the code).
            Log.e(TAG, "SEND_RESULT=FAIL ${t.javaClass.simpleName}: ${t.message}")
            throw t
        } finally {
            runCatching { sender.cancel(sendId) }
        }
    }

    // ------------------------------------------------------------------
    // C. Receive from an external (Python) sender; the code comes from args.
    // ------------------------------------------------------------------

    @Test
    fun receiveFromExternalPythonSenderIfCodeProvided(): Unit = runBlocking {
        val args = InstrumentationRegistry.getArguments()
        val code = args.getString(ARG_CODE)?.trim()?.takeIf { it.isNotEmpty() }
        assumeTrue("requires -e code=<wormhole code>", code != null)
        val wormholeCode = requireNotNull(code) { "instrumentation arg 'code' is required" }

        val receiveId = "interop-external-recv"
        val mailbox = args.getString("engine_mailbox") ?: "wss://relay.magic-wormhole.io/v1"
        val transitHost = args.getString("engine_transit_host") ?: "transit.magic-wormhole.io"
        val transitPort = args.getString("engine_transit_port")?.toIntOrNull() ?: 4001
        val receiver = WormholeEngineRunner(
            driverFactory = {
                WormholeMailboxDriver(
                    wormhole.core.mailbox.api.MailboxConfig(relayUrl = mailbox),
                )
            },
            transitConfig = wormhole.core.transit.api.TransitConfig(
                relayHost = transitHost,
                relayPort = transitPort,
            ),
        )
        assertTrue("WormholeEngineRunner must report available", receiver.available)

        val receivedDir = File(context.cacheDir, "engine-interop-external-recv-${System.nanoTime()}")
        val receivedDirReady = withContext(Dispatchers.IO) { receivedDir.exists() || receivedDir.mkdirs() }
        assertTrue("receiver root directory must be creatable", receivedDirReady)

        try {
            Log.i(TAG, "EXTERNAL_RECEIVE=CONNECTING")
            val prepared = withTimeout(EXTERNAL_PEER_TIMEOUT_MS) {
                withContext(Dispatchers.IO) { receiver.prepareReceive(receiveId, wormholeCode) }
            }

            Log.i(TAG, "EXTERNAL_RECEIVE=AWAITING_OFFER")
            val offer = withTimeout(EXTERNAL_PEER_TIMEOUT_MS) {
                withContext(Dispatchers.IO) { receiver.awaitOffer(prepared) }
            }
            assertTrue("offer must contain at least one item", offer.itemCount > 0)
            assertTrue("offer must not be a text-only offer for this test", !offer.isText)
            assertTrue("offer total bytes must be positive", offer.totalBytes > 0L)
            Log.i(
                TAG,
                "EXTERNAL_RECEIVE=OFFER items=${offer.itemCount} bytes=${offer.totalBytes}",
            )

            Log.i(TAG, "EXTERNAL_RECEIVE=ACCEPTING")
            withTimeout(EXTERNAL_PEER_TIMEOUT_MS) {
                withContext(Dispatchers.IO) {
                    receiver.acceptAndReceive(prepared, FileEngineDestination(receivedDir)) { received, total ->
                        if (total > 0L && received == total) {
                            Log.i(TAG, "EXTERNAL_RECEIVE_PROGRESS=$received/$total")
                        }
                    }
                }
            }

            val files = withContext(Dispatchers.IO) {
                receivedDir.walkTopDown().filter { it.isFile }.toList()
            }
            assertTrue("receiver must have written at least one file", files.isNotEmpty())
            val received = files.singleOrNull()
            assertNotNull(
                "external receive test expects exactly one file (found ${files.size})",
                received,
            )
            val target = received!!
            assertTrue("received file must be non-empty", target.length() > 0L)
            assertEquals(
                "received file size must equal the size advertised in the offer",
                offer.totalBytes,
                target.length(),
            )
            val receivedSha = sha256(target)
            assertTrue(
                "SHA-256 digest must be lowercase hex",
                Regex("^[0-9a-f]{64}$").matches(receivedSha),
            )
            Log.i(TAG, "RECEIVE_RESULT=OK SHA256=$receivedSha")
            Log.i(TAG, "EXTERNAL_RECEIVE_FILE name=${target.name} size=${target.length()}")
        } finally {
            runCatching { receiver.cancel(receiveId) }
        }
    }

    // ------------------------------------------------------------------
    // Test doubles for the platform seam (private to this test).
    // ------------------------------------------------------------------

    /** [EngineSource] over a local file (name, real size, lazy stream). */
    private class FileEngineSource(private val file: File) : EngineSource {
        override val displayName: String = file.name
        override val size: Long = file.length()

        override fun open(): InputStream {
            if (!file.isFile) throw IOException("source unavailable: ${file.name}")
            return file.inputStream()
        }
    }

    /**
     * [EngineDestination] rooted at a real local directory: writes a sibling temp file
     * and publishes by rename only when the engine calls [EngineSink.publish].
     * Relative paths are validated for containment, mirroring FileSystemDestinationResolver.
     */
    private class FileEngineDestination(private val root: File) : EngineDestination {

        init {
            if (!root.exists() && !root.mkdirs()) throw IOException("destination unavailable: ${root.name}")
        }

        override fun resolve(relativePath: String, expectedSize: Long): EngineSink {
            val safe = safeRelativePath(relativePath)
            val target = File(root, safe)
            val canonicalRoot = root.canonicalFile
            val canonicalTarget = target.canonicalFile
            val rootPrefix = canonicalRoot.path + File.separator
            if (canonicalTarget.path != canonicalRoot.path && !canonicalTarget.path.startsWith(rootPrefix)) {
                throw IOException("unsafe path rejected: $relativePath")
            }
            return FileEngineSink(canonicalTarget)
        }

        override fun localRoot(): File = root.canonicalFile

        private fun safeRelativePath(relativePath: String): String {
            if (relativePath.isBlank()) throw IOException("empty relative path")
            if (relativePath.startsWith("/")) throw IOException("absolute path rejected")
            val segments = relativePath.split('/')
            if (segments.any { it.isEmpty() || it == "." || it == ".." }) {
                throw IOException("unsafe path rejected: $relativePath")
            }
            return segments.joinToString(File.separator)
        }
    }

    private class FileEngineSink(private val target: File) : EngineSink {
        override val displayName: String = target.name
        private var temp: File? = null

        override fun open(): OutputStream {
            val parent = target.parentFile ?: throw IOException("no parent for ${target.name}")
            if (!parent.exists() && !parent.mkdirs()) throw IOException("destination unavailable: ${parent.name}")
            val staged = File.createTempFile(".${target.name}.", ".wormhole-part", parent)
            temp = staged
            return staged.outputStream()
        }

        override fun publish() {
            val staged = temp ?: return
            if (!staged.renameTo(target)) {
                staged.delete()
                temp = null
                throw IOException("cannot publish ${target.name}")
            }
            temp = null
        }

        override fun discard() {
            temp?.delete()
            temp = null
        }
    }

    // ------------------------------------------------------------------
    // Helpers
    // ------------------------------------------------------------------

    private suspend fun sha256(file: File): String = withContext(Dispatchers.IO) {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(HASH_BUFFER_BYTES)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                if (read > 0) digest.update(buffer, 0, read)
            }
        }
        digest.digest().toHex()
    }

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).toHex()

    private fun ByteArray.toHex(): String {
        val out = StringBuilder(size * 2)
        for (b in this) {
            val v = b.toInt() and 0xFF
            out.append(HEX[v ushr 4]).append(HEX[v and 0x0F])
        }
        return out.toString()
    }

    private companion object {
        const val TAG = "WORMHOLE_ENGINE_TEST"

        const val ARG_EXTERNAL_RECEIVE = "external_receive"
        const val ARG_CODE = "code"

        const val PAYLOAD_BYTES = 256 * 1024
        const val PAYLOAD_SEED = 0x5EED_2026L
        const val HASH_BUFFER_BYTES = 64 * 1024

        // Generous timeouts: the mailbox/transit servers are public infrastructure.
        const val CODE_TIMEOUT_MS = 60_000L
        const val RECEIVE_PREPARE_TIMEOUT_MS = 90_000L
        const val OFFER_TIMEOUT_MS = 90_000L
        const val RECEIVE_TIMEOUT_MS = 120_000L
        const val SEND_COMPLETE_TIMEOUT_MS = 120_000L

        // Cross-platform interop against the original Python client.
        const val EXTERNAL_PEER_TIMEOUT_MS = 180_000L
        const val EXTERNAL_SEND_TIMEOUT_MS = 120_000L

        val HEX = "0123456789abcdef".toCharArray()
    }
}
