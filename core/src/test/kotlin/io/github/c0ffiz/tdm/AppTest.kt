package io.github.c0ffiz.tdm

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class AppTest {
    /** Everything goes through a proxy that isn't there: these tests never reach the real Steam. */
    private val offline = okhttp3.OkHttpClient.Builder()
        .proxy(java.net.Proxy(java.net.Proxy.Type.HTTP, java.net.InetSocketAddress("127.0.0.1", 9))).build()

    @Test fun `settings patches merge and survive a restart`() = runBlocking {
        val dir = tempDir()
        val app = MinerApp(dir, FakePlatform(MemorySecrets()), "test")
        app.call("settings.set", obj("theme" to "light", "steam" to obj("hoursApps" to listOf(620, 440))))
        app.call("settings.set", obj("steam" to obj("persona" to "online")))
        val again = MinerApp(dir, FakePlatform(MemorySecrets()), "test").settings
        assertEquals("light", again.theme)
        assertEquals(listOf(620, 440), again.steam.hoursApps)
        assertEquals("online", again.steam.persona)
    }

    @Test fun `login and preferences of the 1_x app are migrated once`() {
        val dir = tempDir()
        File(dir, "settings.json").writeText(
            """{"oauth_token":"oauth:secret","username":"someone","priority":["Rust"],"exclude":{"__type":"set","data":["Tarkov"]},
               "priority_mode":{"__type":"PriorityMode","data":1},"enable_badges_emotes":true,"mobile_data_allowed":false}""",
        )
        val secrets = MemorySecrets()
        Migration.run(dir, secrets)
        assertEquals("secret", secrets.get("twitch.token"))
        val s = MinerApp(dir, FakePlatform(secrets), "test").settings
        assertEquals(listOf("Rust"), s.twitch.priority)
        assertEquals(listOf("Tarkov"), s.twitch.exclude)
        assertEquals(PriorityMode.ENDING_SOONEST, s.twitch.priorityMode)
        assertTrue(s.twitch.badges && s.twitch.enabled && s.wifiOnly)
        assertFalse("the plain-text token must not stay on disk", File(dir, "settings.json").exists())
    }

    @Test fun `a screen that comes back gets everything it missed`() {
        val app = MinerApp(tempDir(), FakePlatform(MemorySecrets()), "test")
        app.updateSettings { it.copy(theme = "light") } // nobody is listening
        val seen = java.util.concurrent.ConcurrentHashMap<String, String>()
        app.listener = { topic, data -> seen[topic] = data }
        waitFor("every topic") { seen.keys.containsAll(MinerApp.TOPICS) }
        assertTrue("\"theme\":\"light\"" in seen["settings"]!!)
    }

    @Test fun `DST farming needs Steam and stops with the sign-out`() {
        val app = MinerApp(tempDir(), FakePlatform(MemorySecrets()), "test", client = offline)
        app.updateSettings { it.copy(dst = it.dst.copy(enabled = true)) }
        app.start()
        Thread.sleep(200)
        assertFalse("no Steam account", app.dst.running)
        app.secrets.set("steam.token", "x")
        app.updateSettings { it.copy(theme = "light") }
        waitFor("start") { app.dst.running }
        runBlocking { app.call("steam.logout", obj()) }
        waitFor("stop") { !app.dst.running }
        assertFalse(app.settings.dst.enabled)
        assertFalse(app.isActive())
    }

    @Test fun `history keeps totals and a day-by-day log`() {
        var h = History()
        repeat(250) { h = h.add(Event(it.toLong(), "steam", "card", "Game")) }
        assertEquals(250, h.cards)
        assertEquals(200, h.events.size)
        assertEquals(90, h.played(60).played(30).secondsByDay.values.single())
    }

    /** ui_sample.mjs feeds the UI tests: every key it uses must exist in the real snapshots. */
    @Test fun `ui sample data has the shape of the real snapshots`() {
        val sample = File("../tools/ui_sample.json").takeIf { it.exists() } ?: return // written by tools/dev.sh
        val app = MinerApp(tempDir(), FakePlatform(MemorySecrets()), "test")
        val expected = json.parseToJsonElement(sample.readText()) as JsonObject
        val missing = ArrayList<String>()
        fun compare(path: String, want: JsonElement, have: JsonElement?) {
            if (want is JsonObject && have is JsonObject) for ((k, v) in want) {
                if (k !in have) missing += "$path.$k" else compare("$path.$k", v, have[k])
            }
        }
        for ((topic, value) in expected) if (value !is JsonArray) compare(topic, value, app.snapshot(topic))
        assertEquals(emptyList<String>(), missing.filterNot { it.startsWith("history.secondsByDay") })
    }
}
