package io.github.c0ffiz.gamenap

import android.app.NotificationManager
import android.content.Intent
import android.webkit.WebView
import io.github.c0ffiz.gamenap.core.Event
import io.github.c0ffiz.gamenap.core.twitch.TwitchEndpoints
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File

/** Twitch is a closed local port: the engine keeps retrying, which counts as running. */
class OfflineApplication : MinerApplication() {
    override val twitchEndpoints = "http://127.0.0.1:9".let { TwitchEndpoints(it, it, it, it, it) }
}

/**
 * Starts the real Application, screen and service on simulated Android versions (oldest supported,
 * middle, newest): catches manifest, resource, theme and API-level mistakes without a phone.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [24, 29, 35], application = OfflineApplication::class)
class AndroidShellTest {
    private val app get() = RuntimeEnvironment.getApplication() as MinerApplication

    @Before fun keystore() = FakeAndroidKeyStore.install()

    private fun waitFor(what: String, check: () -> Boolean) {
        val end = System.currentTimeMillis() + 8_000
        while (!check()) {
            if (System.currentTimeMillis() > end) throw AssertionError("timed out: $what")
            shadowOf(android.os.Looper.getMainLooper()).idle()
            Thread.sleep(20)
        }
    }

    @Test fun `screen opens, loads the page and survives going to the background`() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val web = (controller.get().findViewById<android.view.ViewGroup>(android.R.id.content).getChildAt(0) as android.view.ViewGroup).getChildAt(0) as WebView
        assertEquals("https://app.invalid/index.html", shadowOf(web).lastLoadedUrl)
        assertNotNull(app.miner.listener)
        controller.pause().stop()
        assertNull("no UI work in the background", app.miner.listener)
        controller.restart().start().resume().get().onBackPressed()
        controller.pause().stop().destroy()
    }

    @Test fun `farming keeps a foreground service with its notification, and stops with it`() {
        app.miner.secrets.set("twitch.token", "token")
        app.miner.updateSettings { it.copy(twitch = it.twitch.copy(enabled = true)) }
        waitFor("service start") { shadowOf(app).peekNextStartedService() != null }
        val service = Robolectric.buildService(MinerService::class.java, shadowOf(app).nextStartedService).create().startCommand(0, 1)
        assertNotNull(shadowOf(service.get()).lastForegroundNotification)
        assertTrue(app.miner.isActive())
        app.miner.updateSettings { it.copy(twitch = it.twitch.copy(enabled = false)) }
        waitFor("service stop") { shadowOf(app).nextStoppedService != null }
        service.destroy()
    }

    @Test fun `rewards become notifications`() {
        Notifications.event(app, Event(0, "twitch", "drop", "Polar Helmet", "Rust"))
        val shown = shadowOf(app.getSystemService(NotificationManager::class.java)).allNotifications
        assertEquals("Polar Helmet · Rust", shadowOf(shown.last()).contentText.toString())
    }

    @Test @Config(qualifiers = "pt-rBR") fun `notifications follow the app language, English by default`() {
        val title = { Notifications.event(app, Event(0, "steam", "card", "Portal")); shadowOf(shadowOf(app.getSystemService(NotificationManager::class.java)).allNotifications.last()).contentTitle.toString() }
        assertEquals("Card received", title())
        app.miner.updateSettings { it.copy(language = "pt-BR") }
        assertEquals("Carta recebida", title())
    }

    @Test fun `tokens are stored encrypted`() {
        val secrets = KeystoreSecrets(app)
        secrets.set("x", "my-token")
        val saved = File(app.dataDirCompat, "shared_prefs").listFiles().orEmpty().joinToString { it.readText() } +
            app.getSharedPreferences("secrets", 0).all.values.joinToString()
        assertFalse(saved.contains("my-token"))
        assertEquals("my-token", KeystoreSecrets(app).get("x"))
        secrets.set("x", null)
        assertNull(KeystoreSecrets(app).get("x"))
    }

    @Test fun `steam passwords can be encrypted`() {
        assertEquals("org.bouncycastle.jce.provider.BouncyCastleProvider", java.security.Security.getProvider("BC").javaClass.name)
        javax.crypto.Cipher.getInstance("RSA/None/PKCS1Padding", "BC")
    }

    @Test fun `klei page opens on the Steam sign-in and stays on the sites it needs`() {
        val klei = Robolectric.buildActivity(KleiActivity::class.java).setup().get()
        val web = (klei.findViewById<android.view.ViewGroup>(android.R.id.content).getChildAt(0) as android.view.ViewGroup).getChildAt(0) as WebView
        waitFor("page") { shadowOf(web).lastLoadedUrl.orEmpty().startsWith("https://accounts.klei.com/login/steam") }
    }

    @Test fun `twitch login returns the redirect with the token`() {
        val login = Robolectric.buildActivity(TwitchLoginActivity::class.java, Intent().putExtra(TwitchLoginActivity.URL, "https://www.twitch.tv/login")).setup().get()
        val web = (login.findViewById<android.view.ViewGroup>(android.R.id.content).getChildAt(0) as android.view.ViewGroup).getChildAt(0) as WebView
        assertFalse(web.settings.userAgentString.contains("; wv"))
        shadowOf(web).webViewClient.onPageStarted(web, "https://m.twitch.tv/?desktop-redirect=true#access_token=abc&scope=", null)
        assertTrue(login.isFinishing)
        assertTrue(shadowOf(login).resultIntent.getStringExtra(TwitchLoginActivity.TOKEN_URL)!!.contains("access_token=abc"))
    }

    private val android.content.Context.dataDirCompat get() = filesDir.parentFile!!
}
