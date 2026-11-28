package wormhole.core.mailbox.websocket

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ClosedSendChannelException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import wormhole.core.mailbox.api.MailboxConfig
import wormhole.core.mailbox.api.MailboxError
import wormhole.core.mailbox.api.MailboxTransport
import wormhole.core.mailbox.api.TransportState
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import javax.net.ssl.SSLException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * OkHttp 4.12.0 implementation of [MailboxTransport] for the mailbox relay.
 *
 * Design notes (Stage 3 B1):
 *  - One [Connection] object owns one socket, one per-connection [CoroutineScope],
 *    one bounded outbound [Channel], and one ping watchdog. `connect()` tears down
 *    any previous connection before opening a new one, and no coroutine or socket
 *    outlives [close].
 *  - TLS is the OkHttp/platform default. No custom SSLSocketFactory, no
 *    HostnameVerifier override, and no `ConnectionSpec.CLEARTEXT`: certificate and
 *    hostname verification remain ON for `wss://`.
 *  - Frames are UTF-8 JSON text (`send(String)`); binary inbound frames are a
 *    protocol violation because the pinned upstream Python client sends text
 *    (`_rendezvous.py:28-36,272-283`, confirmed by A1 C8/C38).
 *  - OkHttp's `pingInterval` emits WS control pings every 30s but exposes **no**
 *    pong callback. The 60s timeout is therefore enforced at application level
 *    as "no inbound frame of any kind for pingTimeoutMillis", which is the
 *    closest available equivalent to Autobahn's autoPingTimeout=60 semantics.
 *    This is documented as a limitation, not claimed as byte-for-byte parity.
 *
 * Classpath requirement for compiling/running this file (K2 kotlinc 2.0.21,
 * explicit colon-separated CP; a literal libs glob is rejected by K2):
 *   core/mailbox/api, core/crypto/api, kotlin-stdlib 2.0.21,
 *   kotlinx-coroutines-core-jvm 1.8.1, okhttp 4.12.0, okio-jvm 3.6.0.
 */
class OkHttpMailboxTransport(
    /** Supplied by the owner (e.g. Stage 3 session); Must be a non-cancelled scope. */
    private val parentScope: CoroutineScope,
) : MailboxTransport {

    private val _state = MutableStateFlow(TransportState.DISCONNECTED)
    override fun stateFlow(): StateFlow<TransportState> = _state.asStateFlow()

    @Volatile
    private var connection: Connection? = null

    @Volatile
    private var lastConfig: MailboxConfig? = null

    @Volatile
    private var frameHandler: (String) -> Unit = {}

    @Volatile
    private var terminalError: MailboxError? = null

    override suspend fun connect(
        config: MailboxConfig,
        onFrame: (String) -> Unit,
    ): MailboxConfig {
        // Tear down any prior socket before opening a new one: one live socket per transport.
        closeInternal("reconnect", TransportState.DISCONNECTED)
        terminalError = null
        frameHandler = onFrame
        lastConfig = config
        _state.value = TransportState.CONNECTING

        val url = HttpUrlCheck.parse(config.relayUrl)
        val client = OkHttpClient.Builder()
            .connectTimeout(config.connectTimeoutMillis, TimeUnit.MILLISECONDS)
            // TLS default: platform SSLSocketFactory + trust store + hostname verifier.
            // Intentionally no sslSocketFactory()/hostnameVerifier() overrides.
            .pingInterval(config.pingIntervalMillis, TimeUnit.MILLISECONDS)
            .build()

        val conn = Connection(config, client, url)
        connection = conn
        val opened = conn.openResult

        val request = Request.Builder()
            .url(url)
            .get()
            .build()

        // suspendCancellableCoroutine so cancellation before open closes the socket.
        suspendCancellableCoroutine<Unit> { cont ->
            val listener = conn.listener()
            val ws = client.newWebSocket(request, listener)
            conn.attachSocket(ws)
            // Bridge deferred result -> cancellable continuation.
            opened.invokeOnCompletion { cause ->
                if (cont.isCancelled) return@invokeOnCompletion
                if (cause != null) cont.resumeWithException(cause)
                else cont.resume(Unit)
            }
            cont.invokeOnCancellation { cause ->
                terminalError = cause?.asMailboxError("connect cancelled") ?: MailboxError.Cancelled()
                conn.tearDown(cause?.message ?: "connect cancelled", TransportState.DISCONNECTED)
            }
        }
        return config
    }

    override suspend fun send(frame: String) {
        val conn = connection ?: throw MailboxError.Internal("send before connect")
        if (_state.value != TransportState.CONNECTED) {
            throw terminalError ?: MailboxError.UnexpectedClose(reason = "not connected")
        }
        // Bounded Channel.send suspends when full -> backpressure. Cancellation of
        // the calling coroutine propagates (Channel.send is cancellable).
        try {
            conn.outbound.send(frame)
        } catch (e: ClosedSendChannelException) {
            throw terminalError ?: MailboxError.UnexpectedClose(reason = "transport closed")
        } catch (e: CancellationException) {
            throw MailboxError.Cancelled()
        }
    }

    override fun close(reason: String?) {
        closeInternal(reason, TransportState.CLOSED)
    }

    private fun closeInternal(reason: String?, finalState: TransportState) {
        val conn = connection
        connection = null
        conn?.tearDown(reason, finalState)
        frameHandler = {}
        _state.value = finalState
    }

    /** Per-connection resources; all socket access goes through the owning scope. */
    private inner class Connection(
        val config: MailboxConfig,
        val client: OkHttpClient,
        val url: String,
    ) {
        val scope = CoroutineScope(parentScope.coroutineContext + SupervisorJob())
        val outbound = Channel<String>(config.maxQueueSize.coerceAtLeast(1))
        private val lastInboundNanos = AtomicLong(System.nanoTime())
        val openResult = CompletableDeferred<Unit>()
        @Volatile private var socket: WebSocket? = null
        @Volatile private var tornDown = false

        fun attachSocket(ws: WebSocket) { socket = ws }

        fun listener(): WebSocketListener {
            return object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    if (response.code != 101) {
                        fail(webSocket, MailboxError.WebSocketHandshakeFailure(response.code))
                        return
                    }
                    touch()
                    if (_state.value == TransportState.CONNECTING) {
                        _state.value = TransportState.CONNECTED
                    }
                    openResult.complete(Unit)
                    startWriter(webSocket)
                    startWatchdog(webSocket)
                }

                override fun onMessage(webSocket: WebSocket, text: String) {
                    touch()
                    // Empty/garbage text is forwarded: JSON validation belongs to the
                    // protocol dispatcher. Transport only enforces text-vs-binary.
                    try {
                        frameHandler(text)
                    } catch (e: MailboxError) {
                        terminalError = e
                        fail(webSocket, e)
                    } catch (e: Throwable) {
                        val err = MailboxError.Internal("frame handler: ${e.message}")
                        terminalError = err
                        fail(webSocket, err)
                    }
                }

                override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                    val err = MailboxError.ProtocolViolation(detail = "binary frame on text-only mailbox socket")
                    terminalError = err
                    fail(webSocket, err)
                }

                override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                    if (!tornDown) {
                        val err = MailboxError.UnexpectedClose(reason = reason.ifEmpty { "close code $code" })
                        terminalError = err
                        openResult.completeExceptionally(err)
                        // Mirror graceful server close: send close frame back, then mark closed.
                        webSocket.close(code, reason)
                        finish(err, TransportState.CLOSED)
                    }
                }

                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                    if (!tornDown) {
                        val err = MailboxError.UnexpectedClose(reason = reason.ifEmpty { "close code $code" })
                        terminalError = err
                        openResult.completeExceptionally(err)
                        finish(err, TransportState.CLOSED)
                    }
                }

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    val err = t.asMailboxError("websocket failure", response?.code)
                    terminalError = err
                    openResult.completeExceptionally(err)
                    finish(err, TransportState.CLOSED)
                }

                private fun fail(ws: WebSocket, err: MailboxError) {
                    openResult.completeExceptionally(err)
                    ws.close(1002, err.message ?: "protocol error")
                    finish(err, TransportState.CLOSED)
                }

                private fun finish(err: MailboxError, finalState: TransportState) {
                    if (tornDown) return
                    tearDown(err.message, finalState)
                }
            }
        }

        private fun touch() { lastInboundNanos.set(System.nanoTime()) }

        private fun startWriter(ws: WebSocket) {
            scope.launch(Dispatchers.IO) {
                try {
                    for (frame in outbound) {
                        if (!tornDown && !ws.send(frame)) {
                            val err = MailboxError.Internal("okhttp send queue overflow")
                            terminalError = err
                            ws.close(1011, err.message)
                            break
                        }
                    }
                } catch (e: CancellationException) {
                    // normal teardown
                } catch (e: Throwable) {
                    val err = MailboxError.Internal("writer: ${e.message}")
                    terminalError = err
                    tearDown(err.message, TransportState.CLOSED)
                }
            }
        }

        /**
         * App-level ping timeout. OkHttp sends control pings at pingInterval but
         * does not surface pong callbacks; we therefore declare the socket dead
         * after pingTimeoutMillis of zero inbound traffic.
         */
        private fun startWatchdog(ws: WebSocket) {
            if (config.pingTimeoutMillis <= 0) return
            scope.launch(Dispatchers.Default) {
                while (isActive && !tornDown) {
                    delay(config.pingIntervalMillis.coerceAtLeast(1))
                    val idleNanos = System.nanoTime() - lastInboundNanos.get()
                    if (idleNanos >= TimeUnit.MILLISECONDS.toNanos(config.pingTimeoutMillis)) {
                        val err = MailboxError.ConnectionTimeout(
                            cause = IllegalStateException("no inbound frame for ${config.pingTimeoutMillis}ms")
                        )
                        terminalError = err
                        ws.cancel() // no pong callback -> force the socket closed
                        finishFromScope(err, TransportState.CLOSED)
                        break
                    }
                }
            }
        }

        private fun finishFromScope(err: MailboxError, finalState: TransportState) {
            if (tornDown) return
            tearDown(err.message, finalState)
        }

        /** Idempotent: cancel coroutines, close socket, drop queued frames. */
        fun tearDown(reason: String?, finalState: TransportState) {
            if (tornDown) return
            tornDown = true
            runCatching { scope.cancel() }
            val ws = socket
            socket = null
            if (ws != null) {
                runCatching {
                    if (finalState == TransportState.CLOSED || finalState == TransportState.CLOSING) {
                        ws.close(1000, reason)
                    } else {
                        ws.cancel()
                    }
                }
            }
            outbound.close()
            // Drain any frames still buffered so the channel does not retain references.
            while (outbound.tryReceive().isSuccess) { /* discard */ }
            runCatching { client.dispatcher.executorService.shutdown() }
            if (_state.value != finalState) _state.value = finalState
        }
    }

    private companion object {
        /** Guards URL shape before handing it to OkHttp (no TLS downgrade allowed). */
        object HttpUrlCheck {
            /** Validate shape with java.net.URI; Request.Builder.url(String) parses it. */
            fun parse(url: String): String {
                val uri = try {
                    java.net.URI.create(url)
                } catch (e: IllegalArgumentException) {
                    throw MailboxError.MalformedResponse(detail = "invalid relay URL: $url")
                }
                val scheme = uri.scheme?.lowercase()
                if (scheme != "wss" && scheme != "ws") {
                    throw MailboxError.MalformedResponse(detail = "relay URL must be ws:// or wss://: $url")
                }
                if (uri.host.isNullOrBlank()) {
                    throw MailboxError.MalformedResponse(detail = "relay URL has no host: $url")
                }
                // Self-hosted ws:// relays are permitted by config; the default is wss://.
                return url
            }
        }

        fun Throwable.asMailboxError(context: String, status: Int? = null): MailboxError = when {
            this is MailboxError -> this
            this is CancellationException -> MailboxError.Cancelled()
            this is UnknownHostException -> MailboxError.DnsFailure(host = hostOf(this), cause = this)
            this is SSLException -> MailboxError.TlsFailure(cause = this)
            this is SocketTimeoutException -> MailboxError.ConnectionTimeout(cause = this)
            status != null && status != 101 -> MailboxError.WebSocketHandshakeFailure(status, this)
            message?.contains("Unexpected status", ignoreCase = true) == true ->
                MailboxError.WebSocketHandshakeFailure(parseStatus(message), this)
            else -> MailboxError.Internal("$context: ${message ?: javaClass.simpleName}")
        }

        private fun hostOf(e: UnknownHostException): String =
            e.message?.substringBefore(":")?.takeIf { it.isNotBlank() } ?: "unknown"

        private fun parseStatus(msg: String?): Int? {
            val m = Regex("""\b(\d{3})\b""").find(msg ?: "") ?: return null
            return m.value.toIntOrNull()
        }
    }
}
