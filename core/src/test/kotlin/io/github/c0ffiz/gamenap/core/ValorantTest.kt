package io.github.c0ffiz.gamenap.core

import io.github.c0ffiz.gamenap.core.stores.Page
import io.github.c0ffiz.gamenap.core.stores.Pages
import io.github.c0ffiz.gamenap.core.valorant.*
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import org.junit.Assert.*
import org.junit.Test
import java.time.Instant
import java.util.concurrent.CopyOnWriteArrayList

private val now = System.currentTimeMillis()
private fun at(hours: Int) = Instant.ofEpochMilli(now + hours * 3_600_000L).toString()
private const val ME = "player-me"

/** Riot's sign-in and player endpoints and valorant-api.com, on one local server. */
private class FakeRiot : Dispatcher() {
    val requests = CopyOnWriteArrayList<String>()
    @Volatile var cookies = "ssid=one"
    @Volatile var tokens = 0
    @Volatile var seconds = 7200
    @Volatile var night = false
    val wallet = java.util.concurrent.ConcurrentHashMap(mapOf(ValorantEngine.VP to 3000, ValorantEngine.RP to 85, ValorantEngine.KC to 6200))
    val bought = CopyOnWriteArrayList<String>()
    val orders = CopyOnWriteArrayList<String>()
    /** How the store answers an order: ok, refused, lost (it goes through but the answer doesn't arrive), down (nothing happens, no answer). */
    @Volatile var orderGoes = "ok"
    private val prices = mapOf("a-l1" to (ValorantEngine.VP to 2475), "bud-l1" to (ValorantEngine.KC to 3500), "night-k" to (ValorantEngine.VP to 3465))

    private fun order(body: String): MockResponse {
        val offer = json.parseToJsonElement(body).str("OfferID")!!
        orders += offer
        assertEquals(36, json.parseToJsonElement(body).str("XID")!!.length)
        // as Riot did on 2026-12-25: an accessory without its price is accepted and then fails
        val price = json.parseToJsonElement(body).obj("PurchasePrice")
        if (offer == "bud-l1" && price != obj(ValorantEngine.KC to 3500)) return MockResponse(body = """{"OrderID":"bad","Status":"ACCEPTED"}""")
        if (offer != "bud-l1") assertNull("only accessories say the price", price)
        val lost = MockResponse.Builder().onResponseStart(mockwebserver3.SocketEffect.ShutdownConnection).build()
        if (orderGoes == "refused") return MockResponse(code = 400, body = """{"errorCode":"INSUFFICIENT_FUNDS"}""")
        if (orderGoes == "down") return lost
        val (currency, cost) = prices.getValue(offer)
        wallet[currency] = wallet.getValue(currency) - cost
        bought += if (offer == "night-k") "k-l1" else offer
        return if (orderGoes == "lost") lost else MockResponse(body = """{"OrderID":"o1","Status":"ACCEPTED"}""")
    }
    val server = MockWebServer().apply { dispatcher = this@FakeRiot; start() }
    private val url = server.url("/").toString().trimEnd('/')
    val endpoints = RiotEndpoints(url, url, "$url/geo", "$url/catalog") { "$url/$it" }

    private fun list(vararg items: JsonObject) = MockResponse(body = obj("data" to items.toList()).toString())
    private fun skin(id: String, tier: String?, path: String = "Guns/$id") = obj(
        "uuid" to id, "displayName" to "Skin $id", "contentTierUuid" to tier, "assetPath" to path, "displayIcon" to "https://x/$id.png",
        "chromas" to listOf(obj("uuid" to "$id-c1", "displayName" to "Skin $id", "fullRender" to "https://x/$id-full.png")),
        "levels" to listOf(obj("uuid" to "$id-l1", "displayName" to "Skin $id"), obj("uuid" to "$id-l2", "displayName" to "Level 2", "levelItem" to "EEquippableSkinLevelItem::VFX")),
    )
    private fun offer(item: String, cost: Int, currency: String = ValorantEngine.VP) = obj("OfferID" to item, "Cost" to obj(currency to cost), "Rewards" to listOf(obj("ItemID" to item, "Quantity" to 1)))
    private fun player(id: String, team: String, agent: String, kills: Int) = obj("subject" to id, "teamId" to team, "characterId" to agent, "competitiveTier" to 16, "stats" to obj("score" to kills * 200, "kills" to kills, "deaths" to 10, "assists" to 3))
    private fun match(id: String, hoursAgo: Int) = obj(
        "matchInfo" to obj("matchId" to id, "queueID" to "competitive", "mapId" to "/Game/Maps/Ascent/Ascent", "gameStartMillis" to now - hoursAgo * 3_600_000L, "gameLengthMillis" to 2_280_000),
        "players" to listOf(player(ME, "Blue", "AGENT-1", 20), player("friend", "Blue", "agent-2", 12), player("rival", "Red", "agent-1", 25)),
        "teams" to listOf(obj("teamId" to "Red", "won" to false, "roundsWon" to 1), obj("teamId" to "Blue", "won" to true, "roundsWon" to 3)),
        "roundResults" to listOf("Blue", "Red", "Blue", "Blue").map { obj("winningTeam" to it, "playerStats" to listOf(obj("subject" to ME, "damage" to listOf(obj("headshots" to 1, "bodyshots" to 2, "legshots" to 1, "damage" to 150))))) },
    )

    override fun dispatch(request: RecordedRequest): MockResponse {
        val path = request.url.encodedPath
        requests += "${request.method} $path"
        val authorization = request.headers["Authorization"].orEmpty()
        return when {
            path == "/authorize" -> {
                assertEquals(cookies, request.headers["Cookie"])
                cookies = "ssid=${++tokens}"
                MockResponse.Builder().code(303).addHeader("Location", "https://playvalorant.com/opt_in#access_token=token-$tokens&id_token=id&expires_in=3600").addHeader("Set-Cookie", "$cookies; Path=/; Secure").build()
            }
            path == "/api/token/v1" -> MockResponse(body = """{"entitlements_token":"ent"}""")
            path == "/userinfo" -> MockResponse(body = """{"sub":"$ME","acct":{"game_name":"Coelho","tag_line":"BR1"}}""")
            path == "/geo/pas/v1/product/valorant" -> MockResponse(body = """{"affinities":{"live":"br","pbe":"pbe"}}""")
            path == "/catalog/version" -> MockResponse(body = """{"data":{"riotClientVersion":"release-13.11"}}""")
            path == "/catalog/contenttiers" -> list(obj("uuid" to "sel", "devName" to "Select", "rank" to 0, "highlightColor" to "5a9fe233"), obj("uuid" to "ult", "devName" to "Ultra", "rank" to 4, "highlightColor" to "fad66333"))
            path == "/catalog/weapons" -> list(
                obj("uuid" to "vandal", "displayName" to "Vandal", "category" to "EEquippableCategory::Rifle", "defaultSkinUuid" to "std", "skins" to listOf(skin("std", null), skin("a", "ult"), skin("b", "sel"), skin("fav", "sel", "Guns/RandomFavorite"))),
                obj("uuid" to "knife", "displayName" to "Melee", "category" to "EEquippableCategory::Melee", "defaultSkinUuid" to "x", "skins" to listOf(skin("k", "ult"))),
            )
            path == "/catalog/buddies" -> list(obj("uuid" to "bud", "displayName" to "Buddy", "levels" to listOf(obj("uuid" to "bud-l1", "displayIcon" to "https://x/b.png"))))
            path == "/catalog/seasons" -> list(obj("uuid" to "act", "displayName" to "ATO VI", "title" to "2026 // ATO VI", "startTime" to at(-100), "endTime" to at(300)), obj("uuid" to "old", "displayName" to "ATO I", "startTime" to "2021-01-01T00:00:00Z", "endTime" to "2021-03-01T00:00:00Z"))
            path == "/catalog/competitivetiers" -> list(obj("tiers" to listOf(16 to "PLATINA 2", 24 to "IMORTAL 1").map { (n, name) -> obj("tier" to n, "tierName" to name, "color" to "59a9b6ff", "largeIcon" to "https://x/$n.png") }))
            path == "/catalog/maps" -> list(obj("uuid" to "asc", "displayName" to "Ascent", "mapUrl" to "/Game/Maps/Ascent/Ascent"))
            path == "/catalog/agents" -> list(obj("uuid" to "agent-1", "displayName" to "Jett"), obj("uuid" to "agent-2", "displayName" to "Omen"))
            path == "/catalog/contracts" -> list(obj("uuid" to "bp", "displayName" to "Passe VI", "content" to obj("relationType" to "Season", "relationUuid" to "act", "chapters" to listOf(obj("levels" to listOf(
                obj("xp" to 0, "reward" to obj("type" to "EquippableSkinLevel", "uuid" to "b-l1")), obj("xp" to 2000, "reward" to obj("type" to "EquippableCharmLevel", "uuid" to "bud-l1"))))))))
            path == "/catalog/missions" -> list(obj("uuid" to "mis", "title" to "Cause dano", "type" to "EAresMissionType::Weekly", "xpGrant" to 16200, "progressToComplete" to 8000))
            path.startsWith("/catalog/") -> MockResponse(body = """{"data":[]}""")
            authorization != "Bearer token-$tokens" -> MockResponse(code = 400, body = """{"httpStatus":400,"errorCode":"BAD_CLAIMS"}""")
            request.headers["X-Riot-Entitlements-JWT"] != "ent" || request.headers["X-Riot-ClientVersion"] != "release-13.11" -> MockResponse(code = 403)
            path == "/na/store/v3/storefront/$ME" -> MockResponse(body = obj(
                "SkinsPanelLayout" to obj("SingleItemOffersRemainingDurationInSeconds" to seconds, "SingleItemStoreOffers" to listOf(offer("a-l1", 2475), offer("b-l1", 875))),
                "AccessoryStore" to obj("AccessoryStoreRemainingDurationInSeconds" to 90000, "AccessoryStoreOffers" to listOf(obj("Offer" to offer("bud-l1", 3500, ValorantEngine.KC)))),
                "FeaturedBundle" to obj("Bundles" to listOf(obj("DataAssetID" to "bun", "DurationRemainingInSeconds" to 5000, "TotalBaseCost" to obj(ValorantEngine.VP to 9000), "TotalDiscountedCost" to obj(ValorantEngine.VP to 7100), "Items" to listOf(obj("Item" to obj("ItemID" to "k-l1"), "BasePrice" to 4950, "DiscountedPrice" to 3300, "CurrencyID" to ValorantEngine.VP))))),
                "BonusStore" to if (night) obj("BonusStoreRemainingDurationInSeconds" to 600000, "BonusStoreOffers" to listOf(obj("BonusOfferID" to "night-k", "Offer" to offer("k-l1", 4950), "DiscountPercent" to 30, "DiscountCosts" to obj(ValorantEngine.VP to 3465)))) else null,
            ).toString())
            path == "/na/store/v1/wallet/$ME" -> MockResponse(body = obj("Balances" to wallet).toString())
            path == "/na/store/v1/order/" -> order(request.body!!.utf8())
            path == "/na/store/v1/order/bad" -> MockResponse(body = """{"OrderID":"bad","Status":"FAILED"}""")
            path == "/na/store/v1/order/o1" -> MockResponse(body = """{"OrderID":"o1","Status":"COMPLETE"}""")
            path == "/na/personalization/v2/players/$ME/playerloadout" -> MockResponse(body = """{"Identity":{"AccountLevel":99}}""")
            path == "/na/account-xp/v1/players/$ME" -> MockResponse(body = """{"Progress":{"Level":214}}""")
            path == "/na/mmr/v1/players/$ME" -> MockResponse(body = obj("LatestCompetitiveUpdate" to obj("SeasonID" to "act", "TierAfterUpdate" to 16, "RankedRatingAfterUpdate" to 63),
                "QueueSkills" to obj("competitive" to obj("SeasonalInfoBySeasonID" to obj("act" to obj("NumberOfWins" to 31, "NumberOfGames" to 58, "WinsByTier" to obj("16" to 9)), "old" to obj("WinsByTier" to obj("21" to 2)))))).toString())
            path == "/na/mmr/v1/players/$ME/competitiveupdates" -> MockResponse(body = obj("Matches" to listOf(obj("MatchID" to "m1", "TierAfterUpdate" to 16, "RankedRatingAfterUpdate" to 63, "RankedRatingEarned" to 21), obj("MatchID" to "m0", "TierAfterUpdate" to 16, "RankedRatingAfterUpdate" to 42, "RankedRatingEarned" to -12), obj("MatchID" to "lost", "MapID" to "/Game/Maps/Ascent/Ascent", "MatchStartTime" to now - 900 * 3_600_000L, "TierAfterUpdate" to 16, "RankedRatingAfterUpdate" to 54, "RankedRatingEarned" to 9))).toString())
            path == "/na/match-history/v1/history/$ME" -> MockResponse(body = obj("History" to listOf(obj("MatchID" to "m1"), obj("MatchID" to "broken"))).toString())
            path == "/na/match-details/v1/matches/m1" -> MockResponse(body = match("m1", 1).toString())
            path == "/na/match-details/v1/matches/m0" -> MockResponse(body = match("m0", 90).toString())
            path == "/na/name-service/v2/players" -> MockResponse(body = JsonArray(listOf(obj("Subject" to ME, "GameName" to "Coelho", "TagLine" to "BR1"), obj("Subject" to "rival", "GameName" to "Rival", "TagLine" to "X"), obj("Subject" to "friend", "GameName" to "", "TagLine" to ""))).toString())
            path == "/na/contracts/v1/contracts/$ME" -> MockResponse(body = obj("Contracts" to listOf(obj("ContractDefinitionID" to "bp", "ProgressionLevelReached" to 1, "ProgressionTowardsNextLevel" to 500)), "Missions" to listOf(obj("ID" to "mis", "Objectives" to obj("o" to 5200), "Complete" to false, "ExpirationTime" to at(60)))).toString())
            path == "/na/store/v1/entitlements/$ME/e7c63390-eda7-46e0-bb7a-a6abdacd2433" -> MockResponse(body = obj("Entitlements" to (listOf("b-l1", "b-l2", "x") + (if (night) emptyList() else listOf("k-l1")) + bought).map { obj("ItemID" to it) }).toString())
            else -> MockResponse(code = 404, body = "{}")
        }
    }
}

class ValorantTest {
    private val riot = FakeRiot()
    private class Browser(private val riot: FakeRiot) : Pages {
        val kept = CopyOnWriteArrayList<String>()
        @Volatile var signedIn = true
        @Volatile var wake: Long? = null
        @Volatile var page = "https://authenticate.riotgames.com/login?client_id=play-valorant-web-prod"
        override suspend fun hidden(use: suspend (Page) -> Unit) = use(object : Page {
            override suspend fun open(url: String) = Unit
            override suspend fun run(script: String) = page
        })
        override fun forget(sites: List<String>) { signedIn = false }
        override fun cookies(site: String) = if (signedIn) riot.cookies else null
        override fun keepCookies(site: String, headers: List<String>) { kept += headers }
        override fun wakeAt(time: Long?) { wake = time }
    }
    private val browser = Browser(riot)
    private val platform = object : FakePlatform(MemorySecrets()) { override val pages: Pages = browser }
    private val app = MinerApp(tempDir(), platform, "test", riotEndpoints = riot.endpoints, claimSecond = 5)
    private val v get() = app.snapshot("valorant")

    private fun signIn() = runBlocking {
        app.start()
        assertFalse("still on Riot's page", app.signIn("valorant", "https://authenticate.riotgames.com/login#access_token=stolen", ""))
        riot.tokens = 1
        assertTrue(app.signIn("valorant", "https://playvalorant.com/opt_in#access_token=token-1&id_token=id&token_type=Bearer&expires_in=3600", ""))
        waitFor("everything") { v.obj("shop") != null && v.arr("matches").size == 3 && v.obj("pass") != null && v.arr("owned").size == 2 && v.int("level") == 214 && v.arr("busy").isEmpty() }
    }

    @Test fun `shows the account, shop, rank, matches, pass and skins`() {
        signIn()
        assertEquals("Coelho", v.str("name")); assertEquals("br", v.str("region"))
        val shop = v.obj("shop")
        assertEquals(listOf("Skin a" to 2475, "Skin b" to 875), shop.arr("daily").map { it.str("name") to it.int("cost") })
        assertEquals(listOf(false, true), shop.arr("daily").map { it.bool("owned") })
        assertEquals("buddy", shop.arr("accessories").single().str("kind"))
        assertEquals(7100, shop.arr("bundles").single().int("cost"))
        assertEquals("a knife costs twice a gun", 875 + 2 * 2475, v.int("value"))
        assertEquals("PLATINA 2", v.obj("rank").obj("now").str("name"))
        assertEquals("ranks before Ascendant are three higher today", "IMORTAL 1", v.obj("rank").obj("peak").str("name"))
        assertEquals("[1654,1642,1663]", v.obj("rank").arr("points").toString())
        assertEquals("ranked games missing from the history count too", listOf("m1" to 21, "m0" to -12, "lost" to 9), v.arr("matches").map { it.str("id") to it.int("rr") })
        assertEquals("without its details, a game still shows map and RR", listOf(false, false, true) to "Ascent", v.arr("matches").map { it.bool("partial") } to v.arr("matches").last().str("map"))
        val match = v.arr("matches").first()
        assertEquals(listOf("Ascent", "Jett", "3", "1", "20", "25", "21"), listOf("map", "agent", "us", "them", "kills", "headshots", "rr").map { match.str(it) })
        assertEquals("Cause dano", v.obj("pass").arr("missions").single().str("title"))
        assertEquals("Buddy", v.obj("pass").arr("next").single().str("name"))
        val skins = runBlocking { app.call("valorant.skins", obj()) } as JsonArray
        assertEquals("no standard looks, no random favorites", setOf("a", "b", "k"), skins.map { it.str("id") }.toSet())
        val board = runBlocking { app.call("valorant.match", obj("id" to "m1")) }
        assertEquals("a hidden name stays hidden", listOf("Coelho", ""), board.arr("teams")[0].arr("players").map { it.str("name") })
        assertTrue("your team first", board.arr("teams")[0].bool("mine") == true)
        assertFalse("needs no permanent service", app.isActive())
        runBlocking { app.call("valorant.logout", obj()) }
        assertFalse(v.bool("loggedIn")!!); assertFalse(browser.signedIn); assertNull(v.obj("shop"))
    }

    @Test fun `tells about the shop once, and about wished skins instead when there is one`() {
        signIn()
        waitFor("told") { platform.events.any { it.kind == "shop" } }
        assertEquals("Skin a, Skin b", platform.events.single { it.kind == "shop" }.title)
        waitFor("next look") { (browser.wake ?: 0) in now + 7_200_000..now + 8_400_000 }
        runBlocking { app.call("valorant.wish", obj("id" to "b", "on" to true)) }
        val visits = { riot.requests.count { it.startsWith("POST /na/store/v3") } }
        val before = visits()
        riot.seconds -= 3; app.valorant.refresh(force = true) // the same shop, read a moment later
        waitFor("read again") { visits() > before && v.arr("busy").isEmpty() }
        assertEquals("the same shop is announced once", 1, platform.events.size)
        riot.seconds = 90_000; riot.night = true // the next day
        app.valorant.refresh(force = true)
        waitFor("wish and night market") { platform.events.size == 3 }
        assertEquals(listOf("wish" to "Skin b", "night" to "Skin k"), platform.events.drop(1).map { it.kind to it.title })
        app.updateSettings { it.copy(valorant = ValorantSettings(false, false, false)) }
        waitFor("no more visits") { browser.wake == null }
    }

    private fun buy(id: String, cost: Int, currency: String = ValorantEngine.VP) = runCatching { runBlocking { app.call("valorant.buy", obj("item" to id, "cost" to cost, "currency" to currency)) } }

    @Test fun `buys what the user saw, once, and tells what it cost`() {
        riot.night = true
        riot.tokens = 1
        runBlocking { app.start(); app.signIn("valorant", "https://playvalorant.com/opt_in#access_token=token-1&id_token=id&expires_in=3600", "") }
        val done = buy("a", 2475).getOrThrow()
        assertEquals(2475 to 525, done.int("paid") to done.int("left"))
        assertTrue("shown as owned at once", v.obj("shop").arr("daily").first { it.str("id") == "a" }.bool("owned") == true)
        assertEquals("Skin a", app.snapshot("history").arr("events").first { it.str("kind") == "bought" }.str("title"))
        assertEquals("accessories cost Kingdom Credits", 3500, buy("bud-l1", 3500, ValorantEngine.KC).getOrThrow().int("paid"))
        riot.wallet[ValorantEngine.VP] = 4000
        assertEquals("the night market's own order number, or it would cost the full price", 3465, buy("k", 3465).getOrThrow().int("paid"))
        assertEquals(listOf("a-l1", "bud-l1", "night-k"), riot.orders)
    }

    @Test fun `never orders something else than what the user saw`() {
        signIn()
        for ((why, attempt) in listOf(
            "buy_price" to { buy("a", 1775) }, "buy_price" to { buy("a", 2475, ValorantEngine.KC) }, "buy_gone" to { buy("nothing", 2475) },
            "buy_owned" to { buy("b", 875) }, "buy_gone" to { buy("k", 3300) }, // bundles: their order number may charge the full price
        )) assertEquals(why, attempt().exceptionOrNull()?.message)
        riot.wallet[ValorantEngine.VP] = 2474
        assertEquals("buy_balance", buy("a", 2475).exceptionOrNull()?.message)
        assertEquals(emptyList<String>(), riot.orders)
    }

    @Test fun `an order without an answer is never repeated, the balance tells what happened`() {
        signIn()
        riot.orderGoes = "down"
        assertEquals("buy_unknown", buy("a", 2475).exceptionOrNull()?.message)
        riot.orderGoes = "refused"
        assertEquals("buy_refused", buy("a", 2475).exceptionOrNull()?.message)
        riot.orderGoes = "lost"
        assertEquals(2475, buy("a", 2475).getOrThrow().int("paid"))
        assertEquals("one order per tap", 3, riot.orders.size)
    }

    @Test fun `the same Riot account can't be added twice`() {
        signIn()
        val id = runBlocking { app.call("account.add", obj("service" to "valorant")) }.toString().trim('"')
        assertEquals("2", id)
        val again = runCatching { runBlocking { app.signIn("valorant@2", "https://playvalorant.com/opt_in#access_token=token-1&id_token=id&expires_in=3600", "") } }
        assertTrue(again.exceptionOrNull() is SameAccount)
        assertEquals(false, app.snapshot("valorant@2").bool("loggedIn")); assertEquals(true, v.bool("loggedIn"))
    }

    @Test fun `renews the session with the browser's cookies and keeps the new ones`() {
        signIn()
        riot.tokens = 7 // Riot forgot the token we have
        val before = riot.requests.count { it == "GET /authorize" }
        app.valorant.refresh(force = true)
        waitFor("one renewal for everybody") { riot.requests.count { it == "GET /authorize" } == before + 1 && v.arr("busy").isEmpty() }
        assertEquals("ssid=8; Path=/; Secure", browser.kept.last())
        assertNull(v.str("problem"))
    }

    @Test fun `says when the session is over`() {
        signIn()
        browser.signedIn = false; riot.tokens = 7
        app.valorant.refresh(force = true)
        waitFor("signed out") { v.str("problem") == "signed_out" && v.bool("loggedIn") == false }
        assertEquals(1, platform.events.count { it.kind == "signed_out" })
    }

    @Test fun `takes the tokens only from Riot's own address`() {
        assertNull(RiotSession.fragment("https://evil.example/#access_token=x"))
        assertNull(RiotSession.fragment("https://playvalorant.com/opt_in#error=login_required"))
        assertEquals("a+b", RiotSession.fragment("https://playvalorant.com/opt_in#access_token=a%2Bb&id_token=i")!!["access_token"])
    }
}
