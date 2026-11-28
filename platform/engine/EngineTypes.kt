package io.wormhole.android.platform.engine

import java.io.File
import java.io.InputStream
import java.io.OutputStream

/*
 * Stage 4/5 engine seam (integration-lead owned interface lock).
 *
 * The verified Kotlin engine lives in `engine/` (packages `wormhole.core.*`) and is
 * driven only through this interface by the coordinator. Nothing here touches
 * Android APIs; adapters in this package supply SAF/file sources and sinks.
 *
 * Honesty rule: implementations must never fabricate bytes, progress, a code, or a
 * success. If the engine is unavailable, `available` is false and every call throws.
 */

/** A locally opened input with a safe display name and a real byte size. */
interface EngineSource {
    val displayName: String
    /** Non-negative; callers must stage/measure unknown sizes before offering. */
    val size: Long
    fun open(): InputStream
}

/** A destination that stages writes and publishes only after verification. */
interface EngineSink {
    val displayName: String
    fun open(): OutputStream
    fun publish()
    fun discard()
}

/** Resolves peer-supplied relative paths to sinks under one chosen destination. */
interface EngineDestination {
    fun resolve(relativePath: String, expectedSize: Long): EngineSink
    /** Non-null only when the destination is a real local directory (enables directories). */
    fun localRoot(): File? = null
    /**
     * Opaque, user-recognizable label for where bytes are actually written (for
     * example "Wormhole"). Never a path. Null when the provider cannot name it.
     * Published in the transfer snapshot so the UI never has to guess a location
     * from a preference value such as "Ask every time".
     */
    val displayLabel: String? get() = null
}

/** Safe description of what the peer offered. */
data class RemoteFile(val name: String, val size: Long)

data class RemoteOffer(
    val files: List<RemoteFile>,
    val totalBytes: Long,
    val itemCount: Int,
    val isText: Boolean = false,
    val text: String? = null,
) {
    val summary: String
        get() = if (isText) "Text message" else when (itemCount) {
            0 -> "Incoming transfer"
            1 -> files.firstOrNull()?.name ?: "1 file"
            else -> "$itemCount files"
        }
}

/** Opaque, per-transfer session handles created by [EngineRunner]. */
interface PreparedSend { val id: String }
interface PreparedReceive { val id: String }

/**
 * Drives a real Magic Wormhole session. Implementations own mailbox/transit/transfer
 * engines and must be safe to call from a background dispatcher.
 */
interface EngineRunner {
    /** True only when a real engine is wired. False means every method must fail closed. */
    val available: Boolean

    /**
     * Sender: connect to the mailbox, allocate a nameplate, and deliver the full
     * wormhole code once (e.g. "7-crossover-clockwork"). Suspends until the session
     * is established or throws.
     */
    suspend fun prepareSend(id: String, onCode: (String) -> Unit): PreparedSend

    /** Receiver: join the mailbox with [code] and establish the session. */
    suspend fun prepareReceive(id: String, code: String): PreparedReceive

    /** Sender: publish the offer and stream [items]; returns when all bytes are sent and verified. */
    suspend fun send(
        prepared: PreparedSend,
        items: List<EngineSource>,
        onProgress: (bytesTransferred: Long, bytesTotal: Long) -> Unit,
    )

    /** Receiver: read the incoming offer without accepting it. */
    suspend fun awaitOffer(prepared: PreparedReceive): RemoteOffer

    /** Receiver: accept and stream into [destination]; returns when verified. */
    suspend fun acceptAndReceive(
        prepared: PreparedReceive,
        destination: EngineDestination,
        onProgress: (bytesTransferred: Long, bytesTotal: Long) -> Unit,
    )

    /** Receiver: reject the offer. */
    suspend fun reject(prepared: PreparedReceive)

    /** Cancel and release any session for [id]; safe to call repeatedly. */
    fun cancel(id: String)
}

/** Fail-closed runner used when no engine is configured (e.g. JVM previews/tests). */
object UnavailableEngineRunner : EngineRunner {
    override val available: Boolean = false

    override suspend fun prepareSend(id: String, onCode: (String) -> Unit): PreparedSend =
        throw EngineUnavailable("engine not wired")

    override suspend fun prepareReceive(id: String, code: String): PreparedReceive =
        throw EngineUnavailable("engine not wired")

    override suspend fun send(
        prepared: PreparedSend,
        items: List<EngineSource>,
        onProgress: (Long, Long) -> Unit,
    ): Unit = throw EngineUnavailable("engine not wired")

    override suspend fun awaitOffer(prepared: PreparedReceive): RemoteOffer =
        throw EngineUnavailable("engine not wired")

    override suspend fun acceptAndReceive(
        prepared: PreparedReceive,
        destination: EngineDestination,
        onProgress: (Long, Long) -> Unit,
    ): Unit = throw EngineUnavailable("engine not wired")

    override suspend fun reject(prepared: PreparedReceive): Unit =
        throw EngineUnavailable("engine not wired")

    override fun cancel(id: String) = Unit
}

/** Secret-free engine failure. */
class EngineUnavailable(message: String = "transfer engine unavailable") : IllegalStateException(message)
