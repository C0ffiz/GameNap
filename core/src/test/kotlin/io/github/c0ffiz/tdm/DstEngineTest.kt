package io.github.c0ffiz.tdm

import io.github.c0ffiz.tdm.dst.DstEngine
import io.github.c0ffiz.tdm.dst.TicketSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList

class DstEngineTest {
    private val calls = CopyOnWriteArrayList<String>()
    @Volatile private var unopened = true
    @Volatile private var acceptTicketWithoutPlaying = true
    private val server = MockWebServer().apply {
        dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val name = request.url.encodedPath.substringAfterLast('/')
                val body = runCatching { json.parseToJsonElement(request.body!!.utf8()) }.getOrDefault(obj())
                if (name != "builds.json") { calls += name; assertEquals("DontStarveTogether/222", request.headers["User-Agent"]) }
                return MockResponse(body = when (name) {
                    "builds.json" -> """{"release":["111","222"]}"""
                    "LoginViaSteam" -> if (body.str("SteamTicket") == "PLAYING" || acceptTicketWithoutPlaying) """{"Token":"klei","UserID":"KU_1","Error":false}""" else """{"Error":true,"ErrorCode":"E_INVALID_TICKET"}"""
                    "Tick" -> { assertEquals("klei", body.str("Token")); if (unopened) """{"Error":true,"ErrorCode":"E_UNOPENED_ITEMS"}""" else """{"Error":false,"GiftReceived":true,"Key":1,"ItemType":"BODY_BUTTONS_BLUE_SKY"}""" }
                    "DailyGift" -> """{"Error":false,"GiftReceived":false}"""
                    "GetAllItems" -> """{"Error":false,"Items":[{"ItemID":7,"ItemType":"HAT_X","Context":${if (unopened) 2 else 1}}]}"""
                    "SetItemOpened" -> { assertEquals(7, body.int("ItemID")); unopened = false; """{"Error":false}""" }
                    else -> "{}"
                })
            }
        }
        start()
    }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default.limitedParallelism(1))
    private val events = CopyOnWriteArrayList<Event>()
    private val host = object : Host {
        override val settings = Settings()
        override val secrets = MemorySecrets()
        override val log = Log(null)
        override val http = Http(OkHttpClient(), log)
        override fun touch(topic: String) {}
        override fun event(event: Event, notify: Boolean) { events += event }
        override fun played(seconds: Long) {}
        override fun updateSettings(change: (Settings) -> Settings) {}
    }
    private val steam = object : TicketSource {
        override var online = true
        override val loggedIn = true
        override var needed = false
        override suspend fun <T> withTicket(app: Int, showPlaying: Boolean, use: suspend (String) -> T) = use(if (showPlaying) "PLAYING" else "PLAIN")
    }
    private val dst = DstEngine(host, scope, steam, tempDir(), server.url("/LoginViaSteam").toString(), server.url("/DST/").toString(), server.url("/builds.json").toString(), tickEvery = 60)

    @After fun close() { scope.cancel(); server.close() }

    @Test fun `opens blocked boxes, collects eight gifts and then rests`() {
        dst.start()
        waitFor("a full week") { dst.state.gifts.size >= 8 }
        assertEquals("Body Buttons Blue Sky", events.first().title)
        assertTrue("SetItemOpened" in calls)
        assertEquals("one login is enough", 1, calls.count { it == "LoginViaSteam" })
        waitFor("rest") { dst.status.code == "week_done" }
        assertEquals(8, dst.state.gifts.size)
        assertFalse("Steam may disconnect", steam.needed)
    }

    @Test fun `shows the game as running only if Klei refuses the plain ticket`() {
        acceptTicketWithoutPlaying = false
        dst.start()
        waitFor("gift") { events.isNotEmpty() }
        assertEquals(2, calls.count { it == "LoginViaSteam" })
    }

    @Test fun `week starts on thursday 21h40 utc`() {
        val start = java.time.Instant.ofEpochMilli(dst.weekStart()).atZone(java.time.ZoneOffset.UTC)
        assertEquals("THURSDAY 21:40", "${start.dayOfWeek} ${start.hour}:${start.minute}")
        assertTrue(System.currentTimeMillis() - dst.weekStart() in 0 until DstEngine.WEEK)
    }
}
