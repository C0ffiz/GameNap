package io.github.c0ffiz.tdm.dev

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import io.github.c0ffiz.tdm.*
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import java.io.File
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.system.exitProcess

/**
 * Runs the real engine without a phone.
 *
 *   --data DIR       where settings and logins live (default .tdm-dev/data, git-ignored)
 *   --ui DIR         UI files to serve (default ui)
 *   --port N         default 8787, localhost only
 *   --minutes N      stop after N minutes (for scripted live tests)
 *   --proxy-token    Twitch token injected by the environment's network secret: send a placeholder
 */
fun main(args: Array<String>) {
    fun option(name: String, default: String) = args.indexOf("--$name").let { if (it >= 0) args[it + 1] else default }
    val data = File(option("data", ".tdm-dev/data"))
    val ui = File(option("ui", "ui")).canonicalFile
    val platform = object : Platform {
        override val secrets = FileSecretStore(File(data, "secrets"))
        override fun activityChanged(active: Boolean) = println("-- farming ${if (active) "started" else "stopped"}")
    }
    Migration.run(data, platform.secrets)
    if ("--proxy-token" in args) platform.secrets.set("twitch.token", "proxy")
    val app = MinerApp(data, platform, "dev", echoLog = true)
    val streams = CopyOnWriteArrayList<LinkedBlockingQueue<String>>()
    app.listener = { topic, json -> streams.forEach { it.offer("""{"topic":"$topic","data":$json}""") } }
    if ("--proxy-token" in args) app.updateSettings { it.copy(twitch = it.twitch.copy(enabled = true)) }

    val server = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), option("port", "8787").toInt()), 0)
    server.executor = Executors.newCachedThreadPool { Thread(it).apply { isDaemon = true } }
    server.createContext("/api/") { x ->
        // same-origin only: another site open in the browser must not drive the miner
        val origin = x.requestHeaders.getFirst("Origin")
        if (origin != null && origin != "http://${x.requestHeaders.getFirst("Host")}") return@createContext x.answer(403, "{}")
        val method = x.requestURI.path.removePrefix("/api/")
        val body = x.requestBody.readBytes().decodeToString()
        val result = runCatching {
            runBlocking { app.call(method, if (body.isBlank()) obj() else json.parseToJsonElement(body) as JsonObject) }
        }
        x.answer(200, result.fold({ obj("ok" to it) }, { obj("error" to (it.message ?: it.javaClass.simpleName)) }).toString())
    }
    server.createContext("/events") { x ->
        x.responseHeaders.add("Content-Type", "text/event-stream")
        x.sendResponseHeaders(200, 0)
        val queue = LinkedBlockingQueue<String>().also { streams += it }
        app.visibilityChanged(true)
        try {
            while (true) {
                val message = queue.poll(15, TimeUnit.SECONDS)
                x.responseBody.write((if (message == null) ": ping\n\n" else "data: $message\n\n").toByteArray())
                x.responseBody.flush()
            }
        } catch (_: Exception) {
            streams -= queue
            if (streams.isEmpty()) app.visibilityChanged(false)
        }
    }
    server.createContext("/") { x ->
        val file = File(ui, x.requestURI.path.trimStart('/').ifEmpty { "index.html" }).canonicalFile
        if (!file.path.startsWith(ui.path) || !file.isFile) return@createContext x.answer(404, "not found", "text/plain")
        x.responseHeaders.add("Cache-Control", "no-store")
        x.answer(200, file.readBytes(), when (file.extension) {
            "html" -> "text/html; charset=utf-8"; "js" -> "text/javascript; charset=utf-8"; "css" -> "text/css; charset=utf-8"
            "svg" -> "image/svg+xml"; "png" -> "image/png"; "webp" -> "image/webp"; else -> "application/octet-stream"
        })
    }
    server.start()
    app.start()
    println("-- http://localhost:${server.address.port}")
    val minutes = option("minutes", "0").toDouble()
    if (minutes > 0) {
        Thread.sleep((minutes * 60_000).toLong())
        println("-- twitch: ${app.twitch.status} campaigns=${app.twitch.campaigns.size} channels=${app.twitch.channels.size}")
        println("-- drops: ${app.twitch.activeDrops().map { "${it.rewards} ${it.minutes}/${it.requiredMinutes}" }}")
        println("-- steam: ${app.steam.status}  dst: ${app.dst.status}")
        exitProcess(0)
    }
}

private fun HttpExchange.answer(code: Int, body: String, type: String = "application/json") = answer(code, body.toByteArray(), type)
private fun HttpExchange.answer(code: Int, body: ByteArray, type: String) {
    responseHeaders.add("Content-Type", type)
    sendResponseHeaders(code, body.size.toLong().let { if (it == 0L) -1 else it })
    responseBody.use { it.write(body) }
}
