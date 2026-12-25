package io.github.c0ffiz.gamenap.core

import io.github.c0ffiz.gamenap.core.stores.Pages
import io.github.c0ffiz.gamenap.core.twitch.TwitchEndpoints
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.*
import org.junit.Test
import java.io.File

/** More than one account of the same service, all working at the same time. */
class AccountsTest {
    private val offline = okhttp3.OkHttpClient.Builder().proxy(java.net.Proxy(java.net.Proxy.Type.HTTP, java.net.InetSocketAddress("127.0.0.1", 9))).build()
    private fun MinerApp.ask(method: String, vararg args: Pair<String, Any?>) = runBlocking { call(method, obj(*args)) }
    private fun MinerApp.add(service: String) = ask("account.add", "service" to service).jsonPrimitive.content
    private val twitch = FakeTwitch()
    private val twitchUrls = twitch.url.let { TwitchEndpoints(it, it, it, it, it.replace("http", "ws") + "/pubsub") }

    @Test fun `two Twitch accounts mine at once, each with its own switch and settings`() {
        val dir = tempDir()
        val platform = FakePlatform(MemorySecrets())
        val app = MinerApp(dir, platform, "test", twitchEndpoints = twitchUrls)
        app.start()
        app.ask("twitch.token", "url" to "https://www.twitch.tv/#access_token=abc")
        assertEquals("the first account keeps the names it always had", "abc", platform.secrets.get("twitch.token"))
        val id = app.add("twitch")
        assertEquals("2", id)
        assertEquals("an empty place is used before another is made", id, app.add("twitch"))
        assertEquals("same_account", runCatching { app.ask("twitch.token", "account" to id, "token" to "abc") }.exceptionOrNull()?.message)
        app.ask("twitch.token", "account" to id, "token" to "def")
        waitFor("both watch") { listOf("twitch", "twitch@2").all { app.snapshot(it).obj("status").str("code") == "watching" } }
        assertEquals(listOf("tester", "second"), listOf("twitch", "twitch@2").map { app.snapshot(it).str("user") })
        waitFor("a socket for each") { twitch.topics.containsAll(listOf("user-drop-events.123", "user-drop-events.456")) }

        app.ask("settings.set", "account" to id, "twitch" to obj("exclude" to listOf("Test Game")))
        waitFor("only the second stops") { app.snapshot("twitch@2").obj("status").str("code") == "idle" }
        assertEquals("watching", app.snapshot("twitch").obj("status").str("code"))
        assertEquals(emptyList<String>(), app.settings.twitch.exclude)
        assertEquals("[\"Test Game\"]", app.snapshot("settings").obj("own").obj("twitch@2").obj("twitch")!!["exclude"].toString())
        app.ask("settings.spread", "account" to id)
        assertEquals(listOf("Test Game"), app.settings.twitch.exclude)
        assertTrue("on or off isn't copied", app.settings.twitch.enabled)

        app.ask("account.name", "service" to "twitch", "account" to id, "name" to "Minha irmã")
        assertTrue(app.summary(), "Twitch (Minha irmã)" in app.summary())
        app.ask("settings.set", "twitch" to obj("exclude" to emptyList<String>()))
        waitFor("a drop") { twitch.pubsub != null && app.twitch.activeDrops().size == 2 }

        // everything is still there after a restart
        val again = MinerApp(dir, platform, "test", twitchEndpoints = twitchUrls, client = offline)
        assertEquals("second", again.snapshot("twitch@2").str("user"))
        app.ask("twitch.logout", "account" to id)
        assertFalse("twitch@2" in app.topics())
        assertNull(platform.secrets.get("twitch@2.twitch.token"))
        assertFalse(File(dir, "accounts/twitch-2").exists())
        assertEquals("the other goes on", "watching", app.snapshot("twitch").obj("status").str("code"))
        app.ask("twitch.logout")
    }

    @Test fun `each Steam account has its own farming, gifts and sign-out`() {
        val platform = FakePlatform(MemorySecrets("steam.token" to "x", "steam.id" to "1", "steam@2.steam.token" to "y", "steam@2.steam.id" to "2"))
        val dir = tempDir()
        MinerApp(dir, platform, "test", client = offline).updateSettings { it.copy(accounts = listOf(AccountRef("steam", "2", "Reserva"))) }
        val app = MinerApp(dir, platform, "test", client = offline)
        app.start()
        app.ask("settings.set", "account" to "2", "dst" to obj("enabled" to true))
        waitFor("gifts of the second") { app.snapshot("dst@2").bool("running") == true }
        assertEquals(false, app.snapshot("dst").bool("running"))
        assertFalse(app.settings.dst.enabled)
        assertTrue("one is enough to keep the app awake", app.isActive())
        app.ask("steam.password", "user" to "someone", "password" to "x") // a user name is not an account of ours
        assertTrue(app.steam.signingIn)
        app.ask("steam.cancel")
        app.ask("steam.logout", "account" to "2")
        waitFor("nothing left on") { !app.isActive() }
        assertEquals("x", platform.secrets.get("steam.token"))
        assertNull(platform.secrets.get("steam@2.steam.token"))
        assertEquals(emptyList<AccountRef>(), app.settings.accounts)
    }

    @Test fun `a giveaway is claimed for every Epic account, each in its own browser`() {
        val epic = FakeEpic()
        val pages = FakePages { FakePage("press:get", "press:order", "done") }
        val platform = object : FakePlatform(MemorySecrets()) { override val pages: Pages = pages }
        val app = MinerApp(tempDir(), platform, "test", epicEndpoints = epic.endpoints, claimSecond = 5, client = okhttp3.OkHttpClient())
        val answer = { code: String -> """{"authorizationCode":"${code.repeat(32)}","exchangeCode":null}""" }
        val redirect = "https://www.epicgames.com/id/api/redirect?clientId=x&responseType=code"
        runBlocking { app.signIn("epic", redirect, answer("a")) }
        val id = app.add("epic")
        assertEquals("the same person again", "same_account", runCatching { runBlocking { app.signIn("epic@$id", redirect, answer("a")) } }.exceptionOrNull()?.message)
        epic.person = "other" to "Segunda"
        runBlocking { app.signIn("epic@$id", redirect, answer("b")) }
        fun claims() = platform.events.filter { it.kind == "game" }
        waitFor("both claims") { claims().size == 2 }
        assertEquals("told whose it is", setOf("Segunda"), claims().filter { it.seat == "2" }.map { it.account }.toSet())
        assertEquals(listOf("epic", "epic"), claims().map { it.service })
        assertTrue("$pages.seats", pages.seats.containsAll(listOf("epic", "epic@2")))
        val shops = app.snapshot("stores").arr("shops")
        assertEquals(listOf("epic", "epic@2", "gog"), shops.map { it.str("id") })
        assertEquals(listOf("acc@example.com", "other@example.com", ""), shops.map { it.str("email") })
        assertFalse("addresses stay out of the log", app.log.snapshot().any { "example.com" in it.text })
        assertTrue("Epic's raw answer isn't for the eyes", app.isAnswer("epic@2", "https://www.epicgames.com/id/api/redirect?clientId=x"))
        assertFalse(app.isAnswer("epic@2", "https://www.epicgames.com/id/login")); assertTrue(app.isAnswer("valorant", "https://playvalorant.com/opt_in#access_token=x"))
        val back = app.strayed("epic@2", "https://www.epicgames.com/account/personal")!!
        assertTrue(back, back.startsWith("https://www.epicgames.com/id/api/redirect?clientId="))
        for (still in listOf("https://www.epicgames.com/id/login/mfa?x=1", back, "https://accounts.google.com/o")) assertNull(still, app.strayed("epic@2", still))
        app.ask("ui.open", "key" to "home:epic", "on" to true)
        assertEquals(true, app.snapshot("settings").obj("open").bool("home:epic"))
        app.ask("settings.set", "stores" to obj("epic@2" to obj("autoClaim" to false)))
        assertEquals(listOf(true, false), app.snapshot("stores").arr("shops").take(2).map { it.bool("auto") })
        assertEquals(setOf("epic", "epic@2"), app.snapshot("storeLibrary").let { it as kotlinx.serialization.json.JsonArray }.map { it.str("shop") }.toSet())
        app.ask("stores.logout", "shop" to "epic@2")
        assertEquals(listOf("epic", "gog"), app.snapshot("stores").arr("shops").map { it.str("id") })
        assertTrue("the first stays", app.stores.shops.first().loggedIn)
    }

    @Test fun `an old WebView can't keep two store accounts apart`() {
        val pages = object : Pages by FakePages({ FakePage("wait") }) { override val separate = false }
        val platform = object : FakePlatform(MemorySecrets("epic.token" to "x")) { override val pages: Pages = pages }
        val app = MinerApp(tempDir(), platform, "test", client = offline)
        assertEquals("old_webview", runCatching { app.add("epic") }.exceptionOrNull()?.message)
        assertEquals("nobody there yet: no problem", "", app.add("gog"))
    }
}
