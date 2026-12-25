package io.github.c0ffiz.gamenap.core

import kotlinx.coroutines.runBlocking
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okio.Buffer
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.CopyOnWriteArrayList

class UpdatesTest {
    private val apk = ByteArray(300_000) { (it * 31).toByte() }
    @Volatile private var served = apk
    @Volatile private var hasApk = true
    @Volatile private var checks = 0
    @Volatile private var downloads = 0
    private val body = "- Checks for **updates**\r\n- Store `icons`, see [here](https://x)\r\n\r\n**Português**\r\n\r\n- Procura atualizações\r\n\r\n---\r\n\r\n- Which file?"
    private val server = MockWebServer().apply {
        dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = if (request.url.encodedPath == "/latest") {
                checks++
                val sha = MessageDigest.getInstance("SHA-256").digest(apk).joinToString("") { "%02x".format(it) }
                fun asset(name: String) = obj("name" to name, "browser_download_url" to url("/$name").toString().replace("127.0.0.1", "localhost"), "size" to apk.size, "digest" to "sha256:$sha")
                MockResponse(body = obj("tag_name" to "v2.10.0", "body" to body, "assets" to if (hasApk) listOf(asset("GameNap-2.10.0-debug.apk"), asset("GameNap-2.10.0.apk")) else emptyList<Any>()).toString())
            } else { downloads++; MockResponse.Builder().body(Buffer().write(served)).build() }
        }
        start()
    }
    private val installed = CopyOnWriteArrayList<File>()
    private val platform = object : FakePlatform(MemorySecrets()) { override val installUpdate: ((File) -> Unit) = { installed += it } }
    private fun app(version: String, dir: File = tempDir(), on: Platform = platform) = MinerApp(dir, on, version, updatesUrl = server.url("/latest").toString())
    private fun MinerApp.check() = runBlocking { call("update.check", obj()).toString() }

    @Test fun `compares versions by number`() {
        assertTrue(Updates.newer("2.10.0", "2.9.9")); assertTrue(Updates.newer("3.0", "2.9.9")); assertTrue(Updates.newer("2.1.1", "2.1"))
        assertFalse(Updates.newer("2.1.0", "2.1.0")); assertFalse(Updates.newer("2.0.9", "2.1.0"))
    }

    @Test fun `finds, downloads, verifies and opens the installer`() {
        val app = app("2.9.0")
        app.visibilityChanged(true)
        waitFor("found when the app opens") { app.snapshot("update").bool("show") == true }
        val s = app.snapshot("update")
        assertEquals("2.10.0", s.str("version"))
        assertEquals("[\"Checks for updates\",\"Store icons, see here\"]", s.arr("notes").toString())
        app.updateSettings { it.copy(language = "pt-BR") }
        assertEquals("[\"Procura atualizações\"]", app.snapshot("update").arr("notes").toString())

        served = ByteArray(300_000)
        runBlocking { app.call("update.download", obj()) }
        waitFor("damaged download refused") { app.snapshot("update").str("phase") == "error" }
        assertTrue(installed.isEmpty())
        served = apk
        runBlocking { app.call("update.download", obj()) }
        waitFor("installer") { installed.size == 1 }
        assertArrayEquals(apk, installed[0].readBytes())
        app.updates.failed("") // the user said no
        assertEquals("ready", app.snapshot("update").str("phase"))
        runBlocking { app.call("update.download", obj()) }
        waitFor("installer again") { installed.size == 2 }
        assertEquals("not downloaded again", 2, downloads)
    }

    @Test fun `closing hides it, looking for it shows it, installing it ends it`() {
        val dir = tempDir()
        val app = app("2.9.0", dir)
        assertEquals("true", app.check())
        runBlocking { app.call("update.close", obj()) }
        assertEquals(false, app.snapshot("update").bool("show"))
        assertEquals("2.10.0", app.snapshot("update").str("version"))
        assertEquals("true", app.check())
        assertEquals(true, app.snapshot("update").bool("show"))
        assertEquals("false", app("2.10.0", dir).check())
        assertEquals("a computer has nothing to install", "false", app("1.0.0", on = FakePlatform(MemorySecrets())).check())
    }

    @Test fun `a release whose APK is still being built is no update yet`() {
        hasApk = false
        val app = app("2.9.0")
        assertEquals("false", app.check())
        assertEquals(false, app.snapshot("update").bool("show"))
        hasApk = true
        assertEquals("true", app.check())
    }

    /** The changelog feeds the release text and the update window: every version needs its section. */
    @Test fun `this version has notes in both languages`() {
        val version = Regex("app\\.version=(.+)").find(File("../gradle.properties").readText())!!.groupValues[1].trim()
        val section = File("../CHANGELOG.md").readText().substringAfter("\n## $version\n", "").substringBefore("\n## ")
        val (en, pt) = Updates.notes(section)
        assertTrue("CHANGELOG.md has no section for $version", en.isNotEmpty() && pt.isNotEmpty() && en != pt)
        assertTrue("keep them short", (en + pt).all { it.length <= 110 } && en.size <= 5 && pt.size <= 5)
    }
}
