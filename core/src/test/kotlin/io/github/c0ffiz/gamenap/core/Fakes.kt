package io.github.c0ffiz.gamenap.core

import kotlin.coroutines.ContinuationInterceptor
import kotlinx.coroutines.withContext
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import mockwebserver3.SocketEffect
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.io.File
import java.nio.file.Files
import java.time.Instant
import java.util.concurrent.CopyOnWriteArrayList

class MemorySecrets(vararg start: Pair<String, String>) : SecretStore {
    val map = start.toMap(java.util.concurrent.ConcurrentHashMap())
    override fun get(name: String): String? = map[name]
    override fun set(name: String, value: String?) { if (value == null) map.remove(name) else map[name] = value }
}

open class FakePlatform(override val secrets: SecretStore) : Platform {
    val events = CopyOnWriteArrayList<Event>()
    val activity = CopyOnWriteArrayList<Boolean>()
    override fun notify(event: Event) { events += event }
    override fun activityChanged(active: Boolean) { activity += active }
}

fun tempDir(): File = Files.createTempDirectory("gamenap-test").toFile().apply { deleteOnExit() }

/** What the screens get, read where the engines run, as the app does: from the test's thread it could catch them in the middle of a change. */
fun MinerApp.look(topic: String): JsonElement = runBlocking { withContext(scope.coroutineContext[ContinuationInterceptor]!!) { snapshot(topic) } }

/** Polls until [what] is true; the engines run on real threads and real (local) sockets. */
fun waitFor(what: String, seconds: Int = 8, check: () -> Boolean) {
    val end = System.currentTimeMillis() + seconds * 1000
    while (!check()) {
        if (System.currentTimeMillis() > end) throw AssertionError("timed out waiting for: $what")
        Thread.sleep(20)
    }
}

/** A tiny Twitch: GQL, token validation, PubSub and the video playlist, all on one local server. */
class FakeTwitch : Dispatcher() {
    private val now: Instant = Instant.now()
    private fun at(days: Long) = now.plusSeconds(days * 86_400).toString()
    private val game = obj("id" to "33214", "displayName" to "Test Game", "slug" to "test-game", "boxArtURL" to "https://static-cdn.jtvnw.net/ttv-boxart/33214-285x380.jpg")

    val minutes = java.util.concurrent.ConcurrentHashMap(mapOf("drop-1" to 5, "drop-2" to 58))
    val claimed: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()
    val operations = CopyOnWriteArrayList<String>()
    val topics = CopyOnWriteArrayList<String>()
    @Volatile var dropConnectionOn: String? = null
    @Volatile var tokenValid = true
    @Volatile var pubsub: WebSocket? = null
    @Volatile var segmentsWatched = 0
    val server = MockWebServer().apply { dispatcher = this@FakeTwitch; start() }
    val url = server.url("/").toString().trimEnd('/')

    private fun campaign(n: Int, minutesNeeded: Int): JsonObject {
        val id = "drop-$n"
        return obj(
            "id" to "camp-$n", "name" to "Campaign $n", "status" to "ACTIVE", "game" to game, "self" to obj("isAccountConnected" to true),
            "accountLinkURL" to "https://example.com", "startAt" to at(-1), "endAt" to at(3), "allow" to obj("channels" to null, "isEnabled" to false),
            "timeBasedDrops" to listOf(
                obj(
                    "id" to id, "name" to "Drop $n", "startAt" to at(-1), "endAt" to at(3), "requiredMinutesWatched" to minutesNeeded, "preconditionDrops" to null,
                    "benefitEdges" to listOf(obj("benefit" to obj("id" to "ben-$n", "name" to "Reward $n", "distributionType" to "DIRECT_ENTITLEMENT", "imageAssetURL" to "https://x/$n.png"))),
                    "self" to obj("currentMinutesWatched" to minutes[id], "dropInstanceID" to if (minutes[id]!! >= minutesNeeded) "claim-$n" else null, "isClaimed" to (id in claimed)),
                ),
            ),
        )
    }

    private fun answer(op: JsonElement): JsonObject {
        val name = op.str("operationName")!!
        val vars = op.obj("variables")
        operations += name
        val campaigns = listOf(campaign(1, 60), campaign(2, 60))
        return obj("data" to when (name) {
            "Inventory" -> obj("currentUser" to obj("inventory" to obj("dropCampaignsInProgress" to campaigns, "gameEventDrops" to emptyList<Any>())))
            "ViewerDropsDashboard" -> obj("currentUser" to obj("dropCampaigns" to campaigns.map { obj("id" to it.str("id"), "status" to "ACTIVE", "game" to game) }))
            "DropCampaignDetails" -> obj("user" to obj("dropCampaign" to campaigns.first { it.str("id") == vars.str("dropID") }))
            "DirectoryPage_Game" -> obj("game" to obj("streams" to obj("edges" to listOf(1500 to 1, 300 to 2).map { (viewers, i) ->
                obj("node" to obj("id" to "500$i", "title" to "drops!", "viewersCount" to viewers, "game" to game, "broadcaster" to obj("id" to "70$i", "login" to "streamer$i", "displayName" to "Streamer$i")))
            })))
            "DropCurrentSessionContext" -> obj("currentUser" to obj("dropCurrentSession" to null))
            "PlaybackAccessToken" -> obj("streamPlaybackAccessToken" to obj("value" to "{}", "signature" to "x"))
            "DropsPage_ClaimDropRewards" -> { claimed += "drop-" + vars.obj("input").str("dropInstanceID")!!.takeLast(1); obj("claimDropRewards" to obj("status" to "ELIGIBLE_FOR_ALL")) }
            else -> obj()
        })
    }

    override fun dispatch(request: RecordedRequest): MockResponse {
        val path = request.url.encodedPath
        return when {
            path == "/gql" -> {
                val body = json.parseToJsonElement(request.body!!.utf8())
                val ops = (body as? JsonArray) ?: listOf(body)
                val victim = dropConnectionOn
                if (victim != null && ops.any { it.str("operationName") == victim }) {
                    dropConnectionOn = null
                    return MockResponse.Builder().onResponseStart(SocketEffect.ShutdownConnection).build()
                }
                val answers = ops.map(::answer)
                MockResponse(body = (if (body is JsonArray) toJson(answers) else answers.first()).toString())
            }
            path == "/oauth2/validate" -> if (tokenValid) {
                val second = request.headers["Authorization"].orEmpty().endsWith("def")
                MockResponse(body = """{"user_id":"${if (second) 456 else 123}","login":"${if (second) "second" else "tester"}","client_id":"kd1unb4b3q4t58fwlpcbzcbnm76a8fp"}""")
            } else MockResponse(code = 401, body = "{}")
            path.startsWith("/api/channel/hls/") -> MockResponse(body = "#EXTM3U\n$url/playlist.m3u8")
            path == "/playlist.m3u8" -> MockResponse(body = "#EXTM3U\n$url/segment1.ts\n$url/segment2.ts\n")
            path.startsWith("/segment") -> { segmentsWatched++; MockResponse() }
            path == "/pubsub" -> MockResponse.Builder().webSocketUpgrade(object : WebSocketListener() {
                override fun onMessage(webSocket: WebSocket, text: String) {
                    val m = json.parseToJsonElement(text)
                    if (m.str("type") == "LISTEN") { topics += m.obj("data").arr("topics").map { it.toString().trim('"') }; pubsub = webSocket }
                }
            }).build()
            else -> MockResponse(body = "")
        }
    }

    fun push(topic: String, message: JsonObject) {
        pubsub!!.send(obj("type" to "MESSAGE", "data" to obj("topic" to topic, "message" to message.toString())).toString())
    }
}
