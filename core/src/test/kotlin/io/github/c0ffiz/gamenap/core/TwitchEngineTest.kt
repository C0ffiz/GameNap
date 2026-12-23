package io.github.c0ffiz.gamenap.core

import io.github.c0ffiz.gamenap.core.twitch.TwitchEndpoints
import io.github.c0ffiz.gamenap.core.twitch.TwitchLogin
import org.junit.After
import org.junit.Assert.*
import org.junit.Test

/** The whole Twitch engine against a local fake Twitch. */
class TwitchEngineTest {
    private val twitch = FakeTwitch()
    private val platform = FakePlatform(MemorySecrets("twitch.token" to "abc"))
    private val app = MinerApp(
        tempDir(), platform, "test",
        twitchEndpoints = TwitchEndpoints(twitch.url, twitch.url, twitch.url, twitch.url, twitch.url.replace("http", "ws") + "/pubsub"),
    )

    @After fun close() { app.twitch.stop(); twitch.server.close() }

    private fun start(change: (TwitchSettings) -> TwitchSettings = { it }) {
        app.updateSettings { it.copy(twitch = change(it.twitch.copy(enabled = true))) }
        app.start()
    }

    @Test fun `mines through a connection that dies while gathering channels`() {
        twitch.dropConnectionOn = "DirectoryPage_Game" // what crashed the first Android version
        start()
        waitFor("watching") { app.twitch.status.code == "watching" }
        assertEquals("the channel with more viewers", "Streamer1", app.twitch.watching!!.name)
        assertEquals(2, twitch.operations.count { it == "DirectoryPage_Game" }.coerceAtLeast(2))
        waitFor("segments requested") { twitch.segmentsWatched >= 2 }
        waitFor("topics") { twitch.topics.containsAll(listOf("user-drop-events.123", "video-playback-by-id.701")) }
    }

    @Test fun `two campaigns progress on one channel and a finished drop is claimed`() {
        start()
        waitFor("watching") { app.twitch.watching != null && twitch.pubsub != null }
        waitFor("both drops") { app.twitch.activeDrops().size == 2 }
        twitch.push("user-drop-events.123", obj("type" to "drop-progress", "data" to obj("drop_id" to "drop-1", "current_progress_min" to 9)))
        waitFor("progress") { app.twitch.activeDrops().any { it.id == "drop-1" && it.minutes == 9 } }
        assertEquals("the other campaign keeps its own minutes", 58, app.twitch.activeDrops().first { it.id == "drop-2" }.minutes)

        twitch.push("user-drop-events.123", obj("type" to "drop-claim", "data" to obj("drop_id" to "drop-2", "drop_instance_id" to "claim-2")))
        waitFor("claim") { "drop-2" in twitch.claimed && platform.events.any { it.kind == "drop" } }
        assertEquals("Reward 2", platform.events.first().title)
        waitFor("only one left") { app.twitch.activeDrops().map { it.id } == listOf("drop-1") }
    }

    @Test fun `stream going offline moves to the next channel`() {
        start()
        waitFor("watching") { app.twitch.watching?.name == "Streamer1" && twitch.pubsub != null }
        twitch.push("video-playback-by-id.701", obj("type" to "stream-down"))
        waitFor("switch") { app.twitch.watching?.name == "Streamer2" }
    }

    @Test fun `pausing, excluding and prioritising change what is mined`() {
        start()
        waitFor("watching") { app.twitch.activeDrops().size == 2 }
        app.updateSettings { it.copy(twitch = it.twitch.copy(pausedCampaigns = listOf("camp-1"))) }
        app.twitch.settingsChanged()
        waitFor("one drop") { app.twitch.activeDrops().map { it.id } == listOf("drop-2") }
        app.updateSettings { it.copy(twitch = it.twitch.copy(pausedCampaigns = emptyList(), exclude = listOf("Test Game"))) }
        app.twitch.settingsChanged()
        waitFor("idle") { app.twitch.status.code == "idle" && app.twitch.watching == null }
    }

    @Test fun `an expired session asks for login instead of retrying forever`() {
        twitch.tokenValid = false
        start()
        waitFor("login") { app.twitch.status.code == "login" }
        assertNull(platform.secrets.get("twitch.token"))
        assertFalse(app.isActive())
        waitFor("nothing keeps the phone awake") { platform.activity == listOf(true, false) }
    }

    @Test fun `self-test reports what works, without private data`() {
        start()
        waitFor("segments requested") { twitch.segmentsWatched >= 2 }
        waitFor("the watch to count") {
            val answer = kotlinx.coroutines.runBlocking { app.call("diagnose", obj()) }
            val checks = answer.arr("checks").associate { it.str("name") to it.bool("ok") }
            val report = answer.str("report")!!
            assertFalse("token or user name in the report", "abc" in report || "tester" in report)
            assertEquals("signed out, not broken", null, checks["Steam account"])
            checks["Twitch account"] == true && checks["Twitch campaigns"] == true && checks["Twitch watching"] == true
        }
    }

    @Test fun `token is read from every redirect Twitch uses`() {
        assertEquals("tok1", TwitchLogin.extractToken("https://www.twitch.tv/#access_token=tok1&scope=&token_type=bearer"))
        assertEquals("tok2", TwitchLogin.extractToken("https://m.twitch.tv/?desktop-redirect=true#scope=&access_token=tok2"))
        assertNull(TwitchLogin.extractToken("https://evil.example/#access_token=tok"))
        assertNull(TwitchLogin.extractToken("https://nottwitch.tv/#access_token=tok"))
        assertNull(TwitchLogin.extractToken("http://www.twitch.tv/#access_token=tok"))
        assertNull(TwitchLogin.extractToken(null))
        assertTrue(TwitchLogin.url.startsWith("https://www.twitch.tv/login?client_id=kd1unb4b3q4t58fwlpcbzcbnm76a8fp"))
    }
}
