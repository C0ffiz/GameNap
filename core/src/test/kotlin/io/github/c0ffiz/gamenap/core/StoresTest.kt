package io.github.c0ffiz.gamenap.core

import io.github.c0ffiz.gamenap.core.stores.*
import kotlinx.coroutines.runBlocking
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

/** Epic's account, library, catalogue and promotions on one local server. */
internal class FakeEpic : Dispatcher() {
    /** Who signs in next: id and name. */
    @Volatile var person = "acc" to "Tester"
    val requests = CopyOnWriteArrayList<String>()
    val owned = CopyOnWriteArrayList(listOf("ns-old"))
    @Volatile var refresh = "refresh-1"
    @Volatile var sessionAlive = true
    val accepted = CopyOnWriteArrayList<String>()
    val server = MockWebServer().apply { dispatcher = this@FakeEpic; start() }
    private val url = server.url("/").toString().trimEnd('/')
    val endpoints = EpicEndpoints("$url/account", "$url/library", "$url/catalog", "$url/promotions")

    private fun element(id: String, ns: String, start: Int, end: Int, upcoming: Boolean = false, percent: Int = 0) = obj(
        "id" to id, "namespace" to ns, "title" to "Game $id", "offerType" to "BASE_GAME",
        "keyImages" to listOf(obj("type" to "OfferImageWide", "url" to "https://cdn1.epicgames.com/$id wide.jpg")),
        "catalogNs" to obj("mappings" to listOf(obj("pageSlug" to "game-$id", "pageType" to "productHome"))),
        "price" to obj("totalPrice" to obj("discountPrice" to 0, "fmtPrice" to obj("originalPrice" to "R$ 99,00"))),
        "promotions" to obj((if (upcoming) "upcomingPromotionalOffers" else "promotionalOffers") to listOf(obj("promotionalOffers" to listOf(
            obj("startDate" to at(start), "endDate" to at(end), "discountSetting" to obj("discountPercentage" to percent)))))),
    )

    /** As Epic listed its 2026 holiday gifts: a namespace shared by all of them, no page mapping, slugs of all sorts. */
    @Volatile var surprises = emptyArray<JsonObject>()
    fun surprise(id: String, slug: String, start: Int) = JsonObject(element(id, "shared", start, start + 24, upcoming = start > 0) + obj("offerType" to "OTHERS", "productSlug" to slug, "urlSlug" to "mystery-$id", "catalogNs" to obj("mappings" to emptyList<Any>())))

    override fun dispatch(request: RecordedRequest): MockResponse {
        val path = request.url.encodedPath
        val body = request.body?.utf8().orEmpty()
        requests += "${request.method} $path ${request.url.encodedQuery.orEmpty()} $body"
        val signedIn = request.headers["Authorization"].orEmpty().startsWith("bearer access")
        return when {
            path == "/account/oauth/token" -> when {
                "client_credentials" in body -> MockResponse(body = """{"access_token":"app"}""")
                "refresh_token=" in body && (!sessionAlive || refresh !in body) -> MockResponse(code = 400, body = """{"errorCode":"errors.com.epicgames.account.auth_token.invalid_refresh_token"}""")
                else -> {
                    refresh = "refresh-${refresh.substringAfter('-').toInt() + 1}"
                    MockResponse(body = obj("access_token" to "access", "expires_in" to 28800, "refresh_token" to refresh, "account_id" to person.first, "displayName" to person.second).toString())
                }
            }
            path.startsWith("/account/public/corrections/") -> { accepted += "$path ${request.headers["Authorization"]} $body"; MockResponse(code = 204) }
            path == "/promotions" -> MockResponse(body = obj("data" to obj("Catalog" to obj("searchStore" to obj("elements" to listOf(
                *surprises, element("a", "ns-a", -20, 50), element("old", "ns-old", -20, 50), element("soon", "ns-soon", 50, 90, upcoming = true),
                element("sale", "ns-sale", -20, 50, percent = 50), element("gone", "ns-gone", -90, -50), obj("title" to "no promotion", "promotions" to null),
            ))))).toString())
            !signedIn -> MockResponse(code = 401, body = "{}")
            path.startsWith("/account/public/account/") -> MockResponse(body = """{"displayName":"${person.second}","email":"${person.first}@example.com","country":"BR"}""")
            path == "/account/oauth/exchange" -> MockResponse(body = """{"code":"one-time"}""")
            path == "/library/items" -> {
                val second = request.url.queryParameter("cursor") == "c2"
                val records = if (second) listOf(obj("namespace" to "ue", "catalogItemId" to "asset", "appName" to "x"), obj("namespace" to "ns-old", "catalogItemId" to "dlc", "appName" to "d"))
                else owned.map { obj("namespace" to it, "catalogItemId" to "item", "appName" to "app-$it", "sandboxType" to "PUBLIC", "acquisitionDate" to at(-500)) }
                MockResponse(body = obj("records" to records, "responseMetadata" to obj("nextCursor" to if (second) null else "c2")).toString())
            }
            path.startsWith("/library/playtime/") -> MockResponse(body = """[{"artifactId":"app-ns-old","totalTime":7200}]""")
            path.startsWith("/catalog/") -> {
                val ns = path.split('/')[3]
                MockResponse(body = JsonObject(request.url.queryParameterValues("id").associate { id ->
                    id!! to obj("title" to "Title $ns", "categories" to listOf(obj("path" to if (id == "dlc") "addons" else "games")), "keyImages" to emptyList<Any>())
                }).toString())
            }
            else -> MockResponse(code = 404)
        }
    }
}

private class FakeGog : Dispatcher() {
    @Volatile var giveaway = true
    @Volatile var loginPages = 1 // what an old session gets instead of an answer
    @Volatile var gift = false // the giveaway's game is in the library
    val tokenQueries = CopyOnWriteArrayList<String>()
    val server = MockWebServer().apply { dispatcher = this@FakeGog; start() }
    private val url = server.url("/").toString().trimEnd('/')
    val endpoints = GogEndpoints("$url/auth", "$url/embed", "$url/home")

    override fun dispatch(request: RecordedRequest): MockResponse = when (request.url.encodedPath) {
        "/home" -> {
            val sections = listOf(obj("sectionId" to "s1", "sectionType" to "BIG_SPOT")) + if (giveaway) listOf(obj("sectionId" to "s2", "sectionType" to "GIVEAWAY_SECTION")) else emptyList()
            val game = obj("id" to 777, "slug" to "circle_empires", "title" to "Circle Empires", "coverHorizontal" to "//images.gog-statics.com/x.jpg")
            MockResponse(body = "<html><script id=\"gogcom-store-state\" type=\"application/json\">" + obj(
                "https://sections.gog.com/v1/pages/2f?locale=en" to obj("body" to obj("sections" to sections)),
                "https://sections.gog.com/v1/pages/2f/sections/s2?locale=en" to obj("body" to obj("properties" to obj("endDate" to at(40), "product" to game))),
            ) + "</script></html>")
        }
        "/auth/token" -> { tokenQueries += request.url.encodedQuery!!; MockResponse(body = """{"access_token":"g","refresh_token":"r2","expires_in":3600,"user_id":"9"}""") }
        "/embed/userData.json" -> MockResponse(body = """{"isLoggedIn":true,"username":"gogger","email":"gog@example.com","country":"BR"}""")
        "/embed/account/getFilteredProducts" -> if (loginPages-- > 0) MockResponse(body = "<!DOCTYPE html><title>Redirecting to /en##openlogin</title>") else {
            val page = request.url.queryParameter("page")
            MockResponse(body = obj("totalPages" to 2, "products" to (if (gift && page == "1") listOf(obj("id" to 777, "title" to "Circle Empires")) else emptyList()) + obj("id" to "10$page".toInt(), "title" to "Game $page", "image" to "//images-1.gog.com/$page")).toString())
        }
        else -> MockResponse(code = 404)
    }
}

/** A page that answers with a script of steps; the last one repeats. */
internal class FakePage(vararg val steps: String) : Page {
    val opened = CopyOnWriteArrayList<String>()
    val looks = CopyOnWriteArrayList<Boolean>() // per step: whether it was allowed to press
    private var next = 0
    override suspend fun open(url: String) { opened += url }
    override suspend fun run(script: String): String { looks += script.trimEnd().endsWith("(true)"); return steps[minOf(next++, steps.size - 1)] }
}

internal class FakePages(val page: () -> Page) : Pages {
    /** The browser profile of each hidden page and each sign-out. */
    val seats = CopyOnWriteArrayList<String>()
    override fun of(seat: String): Pages = also { seats += seat }
    @Volatile var used = 0
    @Volatile var wake: Long? = null
    val forgotten = CopyOnWriteArrayList<String>()
    override suspend fun hidden(use: suspend (Page) -> Unit) { used++; use(page()) }
    override fun forget(sites: List<String>) { forgotten += sites }
    override fun wakeAt(time: Long?) { wake = time }
}

class StoresTest {
    private val epic = FakeEpic()
    private val gog = FakeGog()
    private val offer = Offer("ns-a:a", "Game a", "", "", "https://store.epicgames.com/en-US/p/game-a", 0, Long.MAX_VALUE)
    private val login = """{"authorizationCode":"0123456789abcdef0123456789abcdef","exchangeCode":null}"""

    private fun app(pages: Pages?, platform: (Pages?) -> FakePlatform = { p -> object : FakePlatform(MemorySecrets()) { override val pages = p } }) =
        platform(pages).let { it to MinerApp(tempDir(), it, "test", epicEndpoints = epic.endpoints, gogEndpoints = gog.endpoints, claimSecond = 5) }

    private fun MinerApp.offerState(id: String) = snapshot("stores").arr("shops").first().arr("offers").firstOrNull { it.str("id") == "ns-$id:$id" }.str("state")
    private fun MinerApp.signIn() = runBlocking { assertTrue(this@signIn.signIn("epic", "https://www.epicgames.com/id/api/redirect?clientId=x&responseType=code", "raw $login")) }

    @Test fun `reads what is free now and next, and nothing else`() = runBlocking {
        val (_, app) = app(null)
        app.call("stores.refresh", obj())
        waitFor("offers without an account") { app.offerState("a") != null }
        assertEquals("free", app.offerState("a"))
        assertEquals("upcoming", app.offerState("soon"))
        assertNull(app.offerState("sale")); assertNull(app.offerState("gone"))
        val a = app.stores.state("epic").offers.first { it.id == "ns-a:a" }
        assertEquals("https://store.epicgames.com/en-US/p/game-a?lang=en-US", a.url)
        assertEquals("https://cdn1.epicgames.com/a%20wide.jpg?resize=1&w=640&quality=medium", a.image)
        assertEquals("R$ 99,00", a.price)
    }

    @Test fun `holiday gifts are claimed even if an older gift is owned`() {
        epic.owned += "shared"
        epic.surprises = arrayOf(epic.surprise("today", "sea-of-stars-c9cf97", -2), epic.surprise("tomorrow", "[]", 22))
        val pages = FakePages { FakePage("press:get", "done") }
        val (_, app) = app(pages)
        app.start(); app.signIn()
        fun state(id: String) = app.snapshot("stores").arr("shops").first().arr("offers").firstOrNull { it.str("id") == "shared:$id" }.str("state")
        waitFor("claim") { state("today") == "claimed" }
        assertEquals("upcoming", state("tomorrow"))
        val urls = app.stores.state("epic").offers.associate { it.id to it.url }
        assertEquals("https://store.epicgames.com/en-US/p/sea-of-stars-c9cf97?lang=en-US", urls["shared:today"])
        assertEquals("https://store.epicgames.com/en-US/p/mystery-tomorrow?lang=en-US", urls["shared:tomorrow"])
    }

    @Test fun `signs in, claims what is missing, reads the library and plans the next visit`() {
        val pages = FakePages { epic.owned += "ns-a"; FakePage("wait", "press:get", "wait", "press:order", "done") }
        val (platform, app) = app(pages)
        app.start()
        app.signIn()
        waitFor("claim") { app.offerState("a") == "claimed" }
        waitFor("library with the new game") { app.stores.state("epic").library.size == 2 }
        assertEquals("the owned one was left alone", "owned", app.offerState("old"))
        assertEquals(1, pages.used)
        assertEquals(listOf("game" to "Game a"), platform.events.map { it.kind to it.title })
        val games = app.stores.state("epic").library.associateBy { it.key }
        assertEquals("Title ns-old", games["ns-old"]!!.title)
        assertEquals(120, games["ns-old"]!!.minutes)
        assertTrue("prices of the account's country", epic.requests.any { "/promotions" in it && "country=BR" in it })
        waitFor("next visit") { (pages.wake ?: 0) > now + 3_600_000 }
        assertFalse("needs no permanent service", app.isActive())
        runBlocking { app.visits() }
        assertEquals("nothing is claimed twice", 1, pages.used)

        runBlocking { app.call("stores.logout", obj("shop" to "epic")) }
        assertFalse(app.stores.shops[0].loggedIn)
        assertTrue(pages.forgotten.contains("https://store.epicgames.com") && app.stores.state("epic").library.isEmpty() && pages.wake == null)
    }

    @Test fun `asks the user once, and only finishes on screen`() {
        val pages = FakePages { FakePage("press:get", "user:captcha") }
        val (platform, app) = app(pages)
        app.start(); app.signIn()
        waitFor("needs the user") { app.offerState("a") == "needs_user" }
        waitFor("notified") { platform.events.size == 1 }
        assertEquals("finish", platform.events[0].kind)
        app.updateSettings { it.copy(theme = "light") }
        runBlocking { app.visits() }
        assertEquals(1, pages.used)
        val end = runBlocking { app.claimOnScreen(FakePage("press:get", "user:captcha", "user:captcha", "press:order", "done"), "epic", "ns-a:a") {} }
        assertEquals(ClaimEnd.CLAIMED, end)
        assertEquals("claimed", app.stores.state("epic").claims["ns-a:a"]!!.state)
    }

    @Test fun `GOG signs in from the address, claims the giveaway and lists every page of the library`() {
        val pages = FakePages { FakePage("wait", "press:claim", "done") }
        val (platform, app) = app(pages)
        app.start()
        fun offer() = app.snapshot("stores").arr("shops").first { it.str("id") == "gog" }.arr("offers").firstOrNull()
        runBlocking {
            assertFalse(app.signIn("gog", "https://login.gog.com/auth?code=abc", ""))
            assertTrue(app.signIn("gog", "https://embed.gog.com/on_login_success?origin=client&code=" + "aB3_-".repeat(9), ""))
        }
        waitFor("claim") { offer().str("state") == "claimed" }
        assertEquals("Circle Empires", offer().str("title"))
        assertEquals("https://images.gog-statics.com/x.jpg", offer().str("image"))
        waitFor("told") { platform.events.isNotEmpty() }
        assertEquals("gog" to "game", platform.events.single().let { it.service to it.kind })
        assertEquals(listOf("Game 1", "Game 2"), app.stores.state("gog").library.map { it.title })
        assertEquals("https://images-1.gog.com/1_392.jpg", app.stores.state("gog").library[0].image)
        assertTrue("an old session is renewed", gog.tokenQueries.any { "grant_type=refresh_token" in it && "refresh_token=r2" in it })
        assertEquals("gogger", app.stores.shops[1].user)
        assertTrue(gog.tokenQueries[0], "redirect_uri=https%3A%2F%2Fembed.gog.com%2Fon_login_success%3Forigin%3Dclient" in gog.tokenQueries[0])
        assertEquals("one shop's sign-out leaves the other", false, app.stores.shops[0].loggedIn)
        gog.giveaway = false
        runBlocking { app.stores.check(force = true) }
        assertNull(offer())
        assertTrue("a changed page is an error, not an empty list", runCatching { GogShop.parseOffers("<html></html>", now) }.isFailure)
    }

    /** Happened on the phone: the claim looked like an error, the page then said "owned", and the library stayed without the game. */
    @Test fun `a game that turns out to be in the account shows up in the library`() {
        val (_, app) = app(FakePages { FakePage("press:claim", "user:error") })
        app.start()
        runBlocking { app.signIn("gog", "https://embed.gog.com/on_login_success?origin=client&code=" + "aB3_-".repeat(9), "") }
        waitFor("needs the user") { app.stores.state("gog").claims.values.singleOrNull()?.state == "needs_user" }
        gog.gift = true
        assertEquals(ClaimEnd.OWNED, runBlocking { app.claimOnScreen(FakePage("owned"), "gog", app.stores.state("gog").offers.single().id) {} })
        waitFor("library") { app.stores.state("gog").library.any { it.title == "Circle Empires" } }
    }

    @Test fun `with automatic claims off it only tells`() {
        val pages = FakePages { throw AssertionError("must not open pages") }
        val (platform, app) = app(pages)
        app.updateSettings { it.copy(stores = mapOf("epic" to StoreSettings(autoClaim = false))) }
        app.start(); app.signIn()
        waitFor("told") { platform.events.any { it.kind == "new_game" && it.title == "Game a" } }
        assertEquals("free", app.offerState("a"))
        assertEquals(0, pages.used)
    }

    @Test fun `an expired session signs out and says so, a busy server doesn't`() {
        val (platform, app) = app(null)
        app.secrets.set("epic.token", "refresh-1")
        app.start()
        waitFor("library") { app.stores.state("epic").library.isNotEmpty() }
        assertEquals("the new refresh token is kept", epic.refresh, app.secrets.get("epic.token"))
        epic.sessionAlive = false
        val again = MinerApp(tempDir(), platform, "test", epicEndpoints = epic.endpoints, gogEndpoints = gog.endpoints, claimSecond = 5)
        again.start()
        waitFor("signed out") { again.secrets.get("epic.token") == null && platform.events.any { it.kind == "signed_out" } }
    }

    private fun claim(page: FakePage, interactive: Boolean = false) = runBlocking {
        val platform = FakePlatform(MemorySecrets("epic.token" to "refresh-1", "epic.id" to "acc"))
        val shop = MinerApp(tempDir(), platform, "test", epicEndpoints = epic.endpoints, gogEndpoints = gog.endpoints, claimSecond = 5).stores.shops[0]
        Claimer(shop, page, second = 1).claim(offer, interactive)
    }

    @Test fun `renews the browser session once`() {
        val page = FakePage("signed_out", "signed_out", "signed_out", "press:get", "done")
        assertEquals(ClaimEnd.CLAIMED, claim(page).end)
        assertTrue(page.opened[1], page.opened[1].startsWith("https://www.epicgames.com/id/exchange?exchangeCode=one-time&redirectUrl=https%3A%2F%2Fstore"))
        epic.refresh = "refresh-1"
        assertEquals(ClaimEnd.SIGNED_OUT, claim(FakePage("signed_out")).end)
    }

    @Test fun `never orders twice, never pays`() {
        val silent = FakePage(*(listOf("press:get", "press:order") + List(80) { "wait" }).toTypedArray(), "see:get")
        val result = claim(silent)
        assertEquals("unconfirmed", result.detail)
        assertEquals(ClaimEnd.NEEDS_USER, result.end)
        assertEquals("reloaded to look", 2, silent.opened.size)
        assertFalse("looking only", silent.looks.last())
        val late = FakePage(*(listOf("press:get", "press:order") + List(80) { "wait" }).toTypedArray(), "owned")
        assertEquals(ClaimEnd.CLAIMED, claim(late).end)
        assertEquals(ClaimEnd.NOT_FREE, claim(FakePage("press:get", "hold:pay now")).end)
        assertEquals(ClaimEnd.UNAVAILABLE, claim(FakePage("unavailable")).end)
        assertEquals(ClaimEnd.FAILED, claim(FakePage("wait")).end)
        val check = List(12) { "user:security" }.toTypedArray()
        assertEquals("a browser check that passes by itself", ClaimEnd.CLAIMED, claim(FakePage(*check, "press:get", "done")).end)
        assertEquals("security", claim(FakePage("user:security")).detail)
    }

    @Test fun `explains a sign-in the shop didn't finish`() = runBlocking {
        val (_, app) = app(null)
        val redirect = "https://www.epicgames.com/id/api/redirect?clientId=x"
        assertFalse("still on the form", app.signIn("epic", "https://www.epicgames.com/id/login", login))
        assertFalse(app.signIn("epic", redirect, "loading"))
        val terms = runCatching { app.signIn("epic", redirect, """{"errorCode":"errors.com.epicgames.oauth.corrective_action_required","metadata":{"correctiveAction":"EULA_ACCEPTANCE"}}""") }
        assertEquals("EULA_ACCEPTANCE", terms.exceptionOrNull()?.message)

        // as Epic answered a second account on 2026-12-25
        val asked = runCatching { app.signIn("epic", redirect, """{"errorCode":"errors.com.epicgames.oauth.corrective_action_required","message":"Corrective action is required to continue.","metadata":{"correctiveAction":"PRIVACY_POLICY_ACCEPTANCE","continuation":"ac903517"}}""") }
        val step = asked.exceptionOrNull() as NeedsConsent
        assertTrue(step.privacy)
        assertEquals("nothing is accepted without the user", emptyList<String>(), epic.accepted)
        app.agree("epic", step)
        assertEquals(listOf("""/account/public/corrections/acceptPrivacyPolicy bearer app {"continuation":"ac903517"}"""), epic.accepted)
        assertEquals("bad_code", runCatching { app.call("stores.code", obj("shop" to "epic", "code" to "hello")) }.exceptionOrNull()?.message)
        app.call("stores.code", obj("shop" to "epic", "code" to login))
        assertEquals("Tester", app.stores.shops[0].user)
    }
}
