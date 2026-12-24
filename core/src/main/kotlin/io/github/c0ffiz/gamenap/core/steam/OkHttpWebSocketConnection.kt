package io.github.c0ffiz.gamenap.core.steam

import `in`.dragonbra.javasteam.networking.steam3.Connection
import `in`.dragonbra.javasteam.networking.steam3.NetMsgEventArgs
import `in`.dragonbra.javasteam.networking.steam3.ProtocolTypes
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import okio.ByteString.Companion.toByteString
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * Steam CM connection over an OkHttp WebSocket (JavaSteam 1.8.0 ships a ktor one, which ignores
 * system proxies and adds ~2 MB). Modelled after the OkHttp connection on JavaSteam's master (MIT).
 */
class OkHttpWebSocketConnection(
    private val http: OkHttpClient,
    private val onProblem: (String) -> Unit = {},
    private val onOpened: () -> Unit = {},
    /** Once per connection, however it ended. */
    private val onClosed: () -> Unit = {},
) : Connection() {
    private val current = AtomicReference<Attempt?>(null)

    @Volatile private var endpoint: InetSocketAddress? = null

    override fun connect(endPoint: InetSocketAddress, timeout: Int) {
        val attempt = Attempt()
        current.getAndSet(attempt)?.let {
            it.release(false)
            onDisconnected(false)
        }
        endpoint = endPoint
        val client = http.newBuilder()
            .connectTimeout(timeout.toLong(), TimeUnit.MILLISECONDS)
            .callTimeout(timeout.toLong(), TimeUnit.MILLISECONDS)
            .readTimeout(0, TimeUnit.MILLISECONDS) // the CM client's heartbeat decides when silence means dead
            .pingInterval(0, TimeUnit.MILLISECONDS) // CMs never answer websocket pings
            .build()
        val url = HttpUrl.Builder().scheme("https").host(endPoint.hostString).port(endPoint.port)
            .addPathSegment("cmsocket").addPathSegment("").build()
        attempt.socket = client.newWebSocket(Request.Builder().url(url).build(), attempt)
    }

    override fun disconnect(userInitiated: Boolean) = drop(null, userInitiated, true)

    private fun drop(only: Attempt?, userInitiated: Boolean, close: Boolean) {
        val old = if (only == null) current.getAndSet(null)
        else if (current.compareAndSet(only, null)) only else null
        if (old == null) return
        old.release(close)
        onDisconnected(userInitiated)
        endpoint = null
        onClosed()
    }

    override fun send(data: ByteArray) {
        val attempt = current.get() ?: return
        if (attempt.socket?.send(data.toByteString()) != true) drop(attempt, false, false)
    }

    override fun getLocalIP(): InetAddress = InetAddress.getByAddress(ByteArray(4))
    override fun getCurrentEndPoint(): InetSocketAddress? = endpoint
    override fun getProtocolTypes(): ProtocolTypes = ProtocolTypes.WEB_SOCKET

    private inner class Attempt : WebSocketListener() {
        @Volatile var socket: WebSocket? = null
        @Volatile private var opened = false

        fun release(close: Boolean) {
            if (close && opened) socket?.close(1000, null) else socket?.cancel()
        }

        override fun onOpen(webSocket: WebSocket, response: Response) {
            socket = webSocket
            if (current.get() !== this) return webSocket.cancel()
            opened = true
            onConnected()
            onOpened()
        }

        override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
            if (current.get() === this && bytes.size > 0) {
                runCatching { onNetMsgReceived(NetMsgEventArgs(bytes.toByteArray(), endpoint)) }
            }
        }

        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) = drop(this, false, true)
        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) = drop(this, false, false)
        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            // cancelled sockets end up here too: only the live one is news
            if (current.get() === this) onProblem("${endpoint?.hostString}:${endpoint?.port} ${t.javaClass.simpleName}: ${t.message}")
            drop(this, false, false)
        }
    }
}
