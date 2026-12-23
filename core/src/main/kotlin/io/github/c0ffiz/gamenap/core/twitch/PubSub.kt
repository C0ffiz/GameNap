package io.github.c0ffiz.gamenap.core.twitch

import io.github.c0ffiz.gamenap.core.*
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.onTimeout
import kotlinx.coroutines.selects.select
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import kotlinx.serialization.json.JsonObject
import java.io.IOException

/**
 * Twitch PubSub: up to 8 sockets with 50 topics each. [setTopics] declares everything we want to
 * listen to; sockets are opened, resubscribed and closed to match. All state is confined to [scope]'s
 * single-threaded dispatcher.
 */
class PubSub(
    private val scope: CoroutineScope,
    private val client: OkHttpClient,
    private val url: String,
    private val log: Log,
    private val token: () -> String?,
    private val onMessage: (topic: String, message: JsonObject) -> Unit,
) {
    private val sockets = mutableListOf<Socket>()

    fun setTopics(wanted: Collection<String>) {
        val missing = LinkedHashSet(wanted)
        for (s in sockets) {
            if (s.topics.retainAll(missing)) s.wake.trySend(Unit)
            missing.removeAll(s.topics)
        }
        for (s in sockets.filter { it.topics.isEmpty() }) { s.job.cancel(); sockets.remove(s) }
        while (missing.isNotEmpty()) {
            val s = sockets.firstOrNull { it.topics.size < TOPICS } ?: run {
                if (sockets.size >= SOCKETS) return log.warn("twitch", "Too many PubSub topics, ignoring ${missing.size}")
                Socket(sockets.size).also { sockets += it }
            }
            val batch = missing.take(TOPICS - s.topics.size)
            s.topics += batch
            missing.removeAll(batch.toSet())
            s.wake.trySend(Unit)
        }
    }

    private inner class Socket(val index: Int) {
        val topics = LinkedHashSet<String>()
        val wake = Channel<Unit>(Channel.CONFLATED)
        val job = scope.launch {
            val backoff = Backoff()
            while (true) {
                val started = System.currentTimeMillis()
                try {
                    session()
                } catch (e: IOException) {
                    log.debug("twitch", "PubSub $index: ${e.message}, reconnecting")
                }
                if (System.currentTimeMillis() - started > 60_000) backoff.reset()
                delay(backoff.nextMillis())
            }
        }

        @OptIn(ExperimentalCoroutinesApi::class)
        private suspend fun session() {
            val inbox = Channel<Result<String?>>(Channel.UNLIMITED) // null = opened
            val ws = client.newWebSocket(Request.Builder().url(url).build(), object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) { inbox.trySend(Result.success(null)) }
                override fun onMessage(webSocket: WebSocket, text: String) { inbox.trySend(Result.success(text)) }
                override fun onClosing(webSocket: WebSocket, code: Int, reason: String) { fail("closed by the server ($code)") }
                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) { fail(t.message ?: "connection lost") }
                private fun fail(why: String) { inbox.trySend(Result.failure(IOException(why))) }
            })
            try {
                inbox.receive().getOrThrow()
                val submitted = HashSet<String>()
                sync(ws, submitted)
                var nextPing = System.currentTimeMillis() + PING_EVERY
                var pongBy = Long.MAX_VALUE
                while (true) {
                    val wait = (minOf(nextPing, pongBy) - System.currentTimeMillis()).coerceAtLeast(0)
                    select {
                        inbox.onReceive { result ->
                            val message = runCatching { json.parseToJsonElement(result.getOrThrow() ?: "{}") }
                                .getOrElse { if (it is IOException) throw it else obj() }
                            when (message.str("type")) {
                                "MESSAGE" -> dispatch(message.obj("data"))
                                "PONG" -> pongBy = Long.MAX_VALUE
                                "RECONNECT" -> throw IOException("server asked to reconnect")
                                "RESPONSE" -> message.str("error")?.takeIf { it.isNotEmpty() }
                                    ?.let { log.warn("twitch", "PubSub refused a topic: $it") }
                            }
                        }
                        wake.onReceive { sync(ws, submitted) }
                        onTimeout(wait) {
                            val now = System.currentTimeMillis()
                            if (now >= pongBy) throw IOException("no PONG")
                            if (now >= nextPing) {
                                ws.send("""{"type":"PING"}""")
                                nextPing = now + PING_EVERY
                                pongBy = now + 10_000
                            }
                        }
                    }
                }
            } finally {
                ws.cancel()
            }
        }

        private fun dispatch(data: JsonObject?) {
            val topic = data.str("topic") ?: return
            val body = runCatching { json.parseToJsonElement(data.str("message")!!) as JsonObject }.getOrNull() ?: return
            if (topic in topics) onMessage(topic, body)
        }

        private fun sync(ws: WebSocket, submitted: MutableSet<String>) {
            fun send(type: String, list: List<String>) = list.chunked(20).forEach {
                ws.send(obj("type" to type, "nonce" to Gql.hex(30), "data" to obj("topics" to it, "auth_token" to token().orEmpty())).toString())
            }
            send("UNLISTEN", submitted.filter { it !in topics })
            send("LISTEN", topics.filter { it !in submitted })
            submitted.clear()
            submitted += topics
        }
    }

    private companion object {
        const val SOCKETS = 8
        const val TOPICS = 50
        const val PING_EVERY = 180_000L
    }
}
