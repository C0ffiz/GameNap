package io.github.c0ffiz.gamenap.core

import io.github.c0ffiz.gamenap.core.dst.DstEngine
import io.github.c0ffiz.gamenap.core.dst.KleiAccount
import io.github.c0ffiz.gamenap.core.dst.TicketSource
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
    @Volatile private var giveGifts = true
    private val server = MockWebServer().apply {
        dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val name = request.url.encodedPath.substringAfterLast('/')
                val body = runCatching { json.parseToJsonElement(request.body!!.utf8()) }.getOrDefault(obj())
                if (name != "builds.json") { calls += name; assertEquals("DontStarveTogether/222", request.headers["User-Agent"]) }
                return MockResponse(body = when (name) {
                    "builds.json" -> """{"release":["111","222"]}"""
                    "LoginViaSteam" -> if (body.str("SteamTicket") == "PLAYING" || acceptTicketWithoutPlaying) """{"Token":"klei","UserID":"KU_1","Error":false}""" else """{"Error":true,"ErrorCode":"E_INVALID_TICKET"}"""
                    "Tick" -> { assertEquals("klei", body.str("Token")); if (unopened) """{"Error":true,"ErrorCode":"E_UNOPENED_ITEMS"}""" else if (!giveGifts) """{"Error":false,"GiftReceived":false}""" else """{"Error":false,"GiftReceived":true,"Key":1,"ItemType":"BODY_BUTTONS_BLUE_SKY"}""" }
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
        override fun event(event: Event, notify: Boolean, record: Boolean) { events += event }
        override fun played(seconds: Long) {}
        override fun updateSettings(change: (Settings) -> Settings) {}
    }
    private val steam = object : TicketSource {
        override var online = true
        override val loggedIn = true
        override var needed = false
        @Volatile var gameOpen = false
        override suspend fun openElsewhere(app: Int) = gameOpen
        override suspend fun <T> withTicket(app: Int, showPlaying: Boolean, use: suspend (String) -> T) = use(if (showPlaying) "PLAYING" else "PLAIN")
    }
    private val dst = DstEngine(host, scope, steam, tempDir(), loginUrl = server.url("/LoginViaSteam").toString(), itemsUrl = server.url("/DST/").toString(), buildsUrl = server.url("/builds.json").toString(), tickEvery = 60)

    /** The visible text of accounts.klei.com/account/transactions, as in a real account. */
    private fun page(earned: Int) = """
        KLEI WEEK 2973 DROPS
        Earn the currently available drops by playing the respective games throughout the drop period.
        Don't Starve Together drops earned
        $earned / 8
        Oxygen Not Included drops earned
        0 / 6
        ENDS IN 1 DAY, 13 HOURS, 24 MINUTES, 30 SECONDS
        USER TRANSACTIONS
        Silky Frosting Beard
        Don't Starve Together Daily Gift Item Tuesday, December 22, 2026
        Festive Mini Sign
        Don't Starve Together Unlock Item Tuesday, December 22, 2026
    """.trimIndent()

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

    @Test fun `reads the total from the Klei page in any language`() {
        val total = KleiAccount.parse(page(8))!!
        assertEquals(8 to 8, total.earned to total.limit)
        assertEquals("2026-12-22T12:00:00Z", java.time.Instant.ofEpochMilli(total.lastDaily).toString())
        val pt = KleiAccount.parse("Don't Starve Together drops recebidos\n3 / 8\nx\nDon't Starve Together\nPresente Diário\nterça-feira, 22 de dezembro de 2026")!!
        assertEquals(3 to 8, pt.earned to pt.limit)
        assertEquals(total.lastDaily, pt.lastDaily)
        assertNull("other game only", KleiAccount.parse("Oxygen Not Included drops earned 0 / 6"))
        assertNull(KleiAccount.parse("Klei Account Log In"))
    }

    @Test fun `gifts earned in the game count - a full week on Klei's page stops the farming`() {
        assertTrue(dst.kleiPage(page(8)))
        dst.start()
        waitFor("rest") { dst.status.code == "week_done" || calls.contains("DailyGift") }
        Thread.sleep(300)
        assertFalse("nothing left to earn, so no signals", "Tick" in calls)
        assertEquals(8, dst.snapshot().int("timed"))
        assertEquals(true, dst.snapshot().bool("official"))
    }

    @Test fun `later gifts add to Klei's total`() {
        unopened = false
        assertTrue(dst.kleiPage(page(6)))
        dst.start()
        waitFor("the last two") { dst.snapshot().int("timed") == 8 && dst.status.code == "week_done" }
        assertEquals(2, dst.state.gifts.size)
    }

    @Test fun `shows the game as running only if Klei refuses the plain ticket`() {
        acceptTicketWithoutPlaying = false
        dst.start()
        waitFor("gift") { events.isNotEmpty() }
        assertEquals(2, calls.count { it == "LoginViaSteam" })
    }

    @Test fun `says nothing to Klei while the game is open on the PC, and goes on when it closes`() {
        unopened = false
        steam.gameOpen = true
        dst.start()
        waitFor("the pause") { dst.status.code == "game_open" }
        Thread.sleep(300)
        assertEquals("a sign-in would end the game's", emptyList<String>(), calls.toList())
        assertTrue("connected, to know when it closes", steam.needed || steam.online)
        steam.gameOpen = false
        dst.poke()
        waitFor("gift") { events.isNotEmpty() }
    }

    @Test fun `opening the game in the middle of the farming stops the signals`() {
        unopened = false
        giveGifts = false
        dst.start()
        waitFor("signals") { calls.count { it == "Tick" } >= 2 }
        steam.gameOpen = true
        waitFor("the pause") { dst.status.code == "game_open" }
        val before = calls.size
        Thread.sleep(300)
        assertEquals(before, calls.size)
        steam.gameOpen = false
        dst.poke()
        waitFor("a new sign-in") { calls.count { it == "LoginViaSteam" } == 2 && calls.last() == "Tick" }
    }

    @Test fun `with only the daily gift missing, an open game frees the connection`() {
        assertTrue(dst.kleiPage(page(8)))
        steam.gameOpen = true
        dst.start()
        waitFor("the pause") { dst.status.code == "game_open" }
        assertFalse(steam.needed)
        assertEquals(emptyList<String>(), calls.toList())
    }

    @Test fun `week starts on thursday 21h40 utc`() {
        val start = java.time.Instant.ofEpochMilli(dst.weekStart()).atZone(java.time.ZoneOffset.UTC)
        assertEquals("THURSDAY 21:40", "${start.dayOfWeek} ${start.hour}:${start.minute}")
        assertTrue(System.currentTimeMillis() - dst.weekStart() in 0 until DstEngine.WEEK)
    }
}
