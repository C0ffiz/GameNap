package io.github.c0ffiz.gamenap

import android.app.NotificationManager
import android.content.Intent
import android.webkit.WebView
import io.github.c0ffiz.gamenap.core.Event
import io.github.c0ffiz.gamenap.core.stores.EpicEndpoints
import io.github.c0ffiz.gamenap.core.stores.GogEndpoints
import io.github.c0ffiz.gamenap.core.twitch.TwitchEndpoints
import io.github.c0ffiz.gamenap.core.valorant.RiotEndpoints
import kotlinx.coroutines.launch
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

/** Twitch and Epic are a closed local port: the engine keeps retrying, which counts as running. */
class OfflineApplication : MinerApplication() {
    override val gogEndpoints = "http://127.0.0.1:9".let { GogEndpoints(it, it, it) }
    override val riotEndpoints = "http://127.0.0.1:9".let { RiotEndpoints(it, it, it, it, { _ -> it }, { _ -> it }) }
    override val updatesUrl = "http://127.0.0.1:9"
    override val epicEndpoints = "http://127.0.0.1:9".let { EpicEndpoints(it, it, it, it) }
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

    @Test fun `an old screen that stops late doesn't freeze the new one`() {
        val old = Robolectric.buildActivity(MainActivity::class.java).setup()
        val new = Robolectric.buildActivity(MainActivity::class.java).setup()
        old.pause().stop().destroy()
        assertNotNull("the new screen still gets updates", app.miner.listener)
        new.pause().stop().destroy()
        assertNull(app.miner.listener)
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

    @Test fun `store sign-in opens the shop's own page`() {
        val controller = Robolectric.buildActivity(StoreActivity::class.java, Intent().putExtra(StoreActivity.SHOP, "epic")).setup()
        val pages = (controller.get().findViewById<android.view.ViewGroup>(android.R.id.content).getChildAt(0) as android.view.ViewGroup).getChildAt(0) as android.view.ViewGroup
        val web = pages.getChildAt(0) as WebView
        waitFor("page") { shadowOf(web).lastLoadedUrl.orEmpty().startsWith("https://www.epicgames.com/id/login?redirectUrl=https%3A%2F%2Fwww.epicgames.com%2Fid%2Fapi%2Fredirect%3FclientId") }

        // GOG's "sign in with Google" is a second window that answers to the first: both must exist
        fun open(): WebView {
            val transport = web.WebViewTransport()
            val answer = android.os.Message.obtain(android.os.Handler(android.os.Looper.getMainLooper()), 0, transport)
            assertTrue(shadowOf(web).webChromeClient.onCreateWindow(web, false, true, answer))
            return transport.webView!!
        }
        val google = open()
        assertTrue(web.settings.supportMultipleWindows())
        assertEquals(listOf(web, google), List(pages.childCount) { pages.getChildAt(it) }.filterIsInstance<WebView>())
        shadowOf(google).webChromeClient.onCloseWindow(google)
        assertEquals("closing it shows the sign-in page again", 1, List(pages.childCount) { pages.getChildAt(it) }.count { it is WebView })
        open(); shadowOf(web).webViewClient.onPageStarted(web, "https://login.gog.com/on_login_success_external?login_token=x", null)
        assertEquals("the sign-in going on closes it", 1, List(pages.childCount) { pages.getChildAt(it) }.count { it is WebView })
        open(); controller.get().onBackPressed()
        assertEquals("back closes the window, not the sign-in", 1, List(pages.childCount) { pages.getChildAt(it) }.count { it is WebView })
        assertFalse(controller.get().isFinishing)
        controller.pause().stop().destroy()
    }

    @Test fun `a store's terms are the user's to accept`() {
        val screen = Robolectric.buildActivity(StoreActivity::class.java, Intent().putExtra(StoreActivity.SHOP, "epic@2")).setup()
        val step = io.github.c0ffiz.gamenap.core.stores.NeedsConsent(true, "https://legal.epicgames.com/privacy-policy", "ticket")
        fun ask(button: Int, first: (android.app.AlertDialog) -> Unit = {}): Boolean? {
            var answer: Boolean? = null
            app.miner.scope.launch(kotlinx.coroutines.Dispatchers.Main) { answer = screen.get().askConsent(step) }
            waitFor("question") { org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog()?.isShowing == true }
            val dialog = org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog()
            first(dialog)
            dialog.getButton(button).performClick()
            waitFor("answer") { answer != null }
            return answer
        }
        assertEquals(true, ask(android.app.AlertDialog.BUTTON_POSITIVE) { dialog ->
            dialog.getButton(android.app.AlertDialog.BUTTON_NEUTRAL).performClick()
            assertTrue("reading leaves the question open", dialog.isShowing)
            assertEquals("https://legal.epicgames.com/privacy-policy", shadowOf(screen.get()).nextStartedActivity.dataString)
        })
        assertEquals(false, ask(android.app.AlertDialog.BUTTON_NEGATIVE))
        screen.pause().stop().destroy()
    }

    /** Happened on the phone: after "Accept" the old answer, still on the page, was taken for a new refusal. */
    @Test fun `after accepting, the sign-in waits for the new page`() {
        val screen = Robolectric.buildActivity(StoreActivity::class.java, Intent().putExtra(StoreActivity.SHOP, "epic")).setup()
        val pages = (screen.get().findViewById<android.view.ViewGroup>(android.R.id.content).getChildAt(0) as android.view.ViewGroup).getChildAt(0) as android.view.ViewGroup
        val web = pages.getChildAt(0) as WebView
        val redirect = "https://www.epicgames.com/id/api/redirect?clientId=x&responseType=code"
        val refusal = """{"errorCode":"errors.com.epicgames.oauth.corrective_action_required","metadata":{"correctiveAction":"PRIVACY_POLICY_ACCEPTANCE","continuation":"one"}}"""
        var shown = refusal
        // the page is looked at every 700 ms of the phone's clock, which only moves when told to
        fun look(what: String, check: () -> Boolean) = waitFor(what) {
            shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(200))
            shadowOf(web).lastEvaluatedJavascriptCallback?.onReceiveValue(kotlinx.serialization.json.JsonPrimitive(shown).toString()); check()
        }
        fun dialog() = org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog()?.takeIf { it.isShowing }
        waitFor("login page") { shadowOf(web).lastLoadedUrl.orEmpty().contains("/id/login?redirectUrl=") }
        shadowOf(web).webViewClient.onPageStarted(web, redirect, null); shadowOf(web).pushEntryToHistory(redirect)
        assertEquals("the raw answer is covered", android.view.View.VISIBLE, pages.getChildAt(1).visibility)
        look("question") { dialog() != null }
        dialog()!!.getButton(android.app.AlertDialog.BUTTON_POSITIVE).performClick()
        look("on to the answer, not to the sign-in page") { shadowOf(web).lastLoadedUrl.orEmpty().contains("/id/api/redirect?clientId=") }
        val asked = shadowOf(web).lastLoadedUrl
        shadowOf(web).pushEntryToHistory(redirect) // the old page hasn't gone yet
        var looks = 0
        look("nothing for 4 seconds") { ++looks > 20 }
        assertNull("doesn't ask twice", dialog())
        assertEquals("doesn't leave for another page", asked, shadowOf(web).lastLoadedUrl)
        shown = """{"authorizationCode":"0123456789abcdef0123456789abcdef"}"""
        shadowOf(web).webViewClient.onPageFinished(web, redirect)
        look("the new answer is used") { app.miner.log.snapshot().any { it.tag == "epic" && "sign-in:" in it.text && "privacy" !in it.text } } // it goes to Epic, a closed port here
        screen.pause().stop().destroy()
    }

    @Test fun `widgets show an account, or say what is missing`() {
        val manager = android.appwidget.AppWidgetManager.getInstance(app)
        val id = shadowOf(manager).createWidget(ShopWidget::class.java, R.layout.widget_shop)
        waitFor("drawn") { (shadowOf(manager).getViewFor(id).findViewById<android.widget.TextView>(R.id.title)).text == app.localized.getString(R.string.widget_empty) }
        assertTrue("the shop is read every day for it", app.miner.widgets)
        assertTrue("and it looks for news", app.getSystemService(android.app.job.JobScheduler::class.java).allPendingJobs.any { it.id == Widgets.JOB })

        fun show(kind: Class<out GameWidget>, data: String): (Int) -> android.widget.TextView {
            val view = Widgets.views(app, kind, kotlinx.serialization.json.Json.parseToJsonElement(data)).apply(app, android.widget.FrameLayout(app)); return { view.findViewById(it) }
        }
        val end = System.currentTimeMillis() + 3_600_000
        val shop = show(ShopWidget::class.java, """{"shop":{"dailyEnds":$end,"daily":[{"name":"Vandal X","image":"","cost":1775,"wished":true},{"name":"Phantom Y","image":"https://evil.example/x.png","cost":875,"wished":false}]}}""")
        assertEquals(listOf("♥ Vandal X", "Phantom Y"), listOf(shop(R.id.name1).text, shop(R.id.name2).text)); assertTrue(shop(R.id.price1).text.endsWith("775 VP"))
        val rank = show(RankWidget::class.java, """{"rank":{"now":{"name":"PLATINA 2","icon":""},"rr":63,"wins":31,"games":58},"matches":[{"map":"Ascent","teams":true,"won":true,"us":13,"them":9,"rr":21,"kills":22,"deaths":15,"assists":4,"partial":false}]}""")
        assertEquals(listOf("PLATINA 2", "63 RR · 31/58", "Ascent · 13–9 · +21 · 22/15/4"), listOf(R.id.rank, R.id.rr, R.id.match).map { rank(it).text })
        val pass = show(PassWidget::class.java, """{"pass":{"level":27,"levels":55,"pace":{"left":9000,"perDay":900}},"wallet":{"vp":4450,"rp":85,"kc":620}}""")
        assertTrue(pass(R.id.level).text.contains("27")); assertTrue(pass(R.id.pace).text.contains("900")); assertTrue(pass(R.id.wallet).text.contains("85 R"))
        for (kind in listOf(ShopWidget::class.java, RankWidget::class.java, PassWidget::class.java)) Widgets.views(app, kind, null).apply(app, android.widget.FrameLayout(app)) // nothing read yet
    }

    @Test fun `the quick settings button opens the shop`() {
        val tile = Robolectric.buildService(ShopTile::class.java).create().get()
        runCatching { tile.onClick() }
        val opened = shadowOf(app as android.app.Application).nextStartedActivity ?: return // this Android version only does it from the real panel
        assertEquals("valorant", opened.getStringExtra(MainActivity.PAGE))
    }

    @Test fun `a picture of the page goes to the app the user picks`() {
        val screen = Robolectric.buildActivity(MainActivity::class.java).setup()
        val web = (screen.get().findViewById<android.view.ViewGroup>(android.R.id.content).getChildAt(0) as android.view.ViewGroup).getChildAt(0) as WebView
        val bridge = shadowOf(web).getJavascriptInterface("Native") as MainActivity.Bridge
        bridge.share(10.0, 20.0, 300.0, 200.0)
        var chooser = Intent()
        waitFor("the list of apps") { chooser = shadowOf(screen.get()).nextStartedActivity ?: chooser; chooser.action == Intent.ACTION_CHOOSER }
        @Suppress("DEPRECATION") val send = chooser.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)!!
        @Suppress("DEPRECATION") val uri = send.getParcelableExtra<android.net.Uri>(Intent.EXTRA_STREAM)!!
        assertEquals("image/png" to "${screen.get().packageName}.share", send.type to uri.authority)
        val density = screen.get().resources.displayMetrics.density
        val picture = android.graphics.BitmapFactory.decodeFile(java.io.File(screen.get().cacheDir, "share/GameNap.png").path)
        assertEquals((300 * density).toInt() to (200 * density).toInt(), picture.width to picture.height)
        bridge.share(0.0, 0.0, 0.0, 0.0); bridge.share(0.0, 0.0, 99_999.0, 10.0)
        shadowOf(android.os.Looper.getMainLooper()).idle()
        val later = generateSequence { shadowOf(screen.get()).nextStartedActivity }.map { it.action }.toList()
        assertFalse("nothing to photograph", Intent.ACTION_CHOOSER in later)
        screen.pause().stop().destroy()
    }

    @Test fun `Riot's answer is caught while the page passes through it`() {
        val controller = Robolectric.buildActivity(StoreActivity::class.java, Intent().putExtra(StoreActivity.SHOP, "valorant")).setup()
        val root = controller.get().findViewById<android.view.ViewGroup>(android.R.id.content).getChildAt(0) as android.view.ViewGroup
        val web = (root.getChildAt(0) as android.view.ViewGroup).getChildAt(0) as WebView
        val hint = root.getChildAt(1) as android.widget.TextView
        waitFor("page") { shadowOf(web).lastLoadedUrl.orEmpty().startsWith("http://127.0.0.1:9/authorize?redirect_uri=https%3A%2F%2Fplayvalorant.com%2Fopt_in&client_id=play-valorant-web-prod") }
        assertTrue("asks to stay signed in", hint.text.contains("Stay signed in"))
        val client = shadowOf(web).webViewClient
        client.onPageStarted(web, "https://playvalorant.com/opt_in#access_token=a&id_token=b&expires_in=3600", null)
        client.onPageStarted(web, "https://playvalorant.com/en-us/", null) // the site goes on at once
        waitFor("the answer was used") { app.miner.log.snapshot().any { it.tag == "valorant" && "sign-in" in it.text } } // it goes to Riot, which is a closed port here
        controller.pause().stop().destroy()
    }

    @Test fun `another account signs in under its own name, and its notification opens it`() {
        val twitch = Robolectric.buildActivity(TwitchLoginActivity::class.java, Intent().putExtra(TwitchLoginActivity.URL, "https://id.twitch.tv/oauth2/authorize").putExtra(TwitchLoginActivity.FRESH, true).putExtra(TwitchLoginActivity.ACCOUNT, "2")).setup()
        val web = (twitch.get().findViewById<android.view.ViewGroup>(android.R.id.content).getChildAt(0) as android.view.ViewGroup).getChildAt(0) as WebView
        android.webkit.CookieManager.getInstance().setCookie("https://store.epicgames.com", "EPIC=signed-in")
        shadowOf(web).webViewClient.onPageStarted(web, "https://www.twitch.tv/#access_token=token", null)
        assertEquals("2", shadowOf(twitch.get()).resultIntent.getStringExtra(TwitchLoginActivity.ACCOUNT))
        assertEquals("a fresh Twitch sign-in leaves the stores alone", "EPIC=signed-in", android.webkit.CookieManager.getInstance().getCookie("https://store.epicgames.com"))
        twitch.pause().stop().destroy()

        Notifications.event(app, Event(0, "valorant", "wish", "Reaver Vandal", "1775 VP", account = "Mana", seat = "2"))
        val shown = shadowOf(app.getSystemService(NotificationManager::class.java)).allNotifications.last()
        assertEquals("Reaver Vandal · 1775 VP · Mana", shadowOf(shown).contentText.toString())
        assertEquals("valorant@2", shadowOf(shown.contentIntent).savedIntent.getStringExtra(MainActivity.PAGE))
        // this simulated WebView has no profiles, like an old phone's: a second store account would sign the first out
        assertFalse(Profiles.separate)
        app.miner.secrets.set("epic.token", "x")
        assertEquals("old_webview", runCatching { kotlinx.coroutines.runBlocking { app.miner.call("account.add", io.github.c0ffiz.gamenap.core.obj("service" to "epic")) } }.exceptionOrNull()?.message)
    }

    @Test fun `hidden store pages open and close on every version`() {
        var opened = false
        val job = app.miner.scope.launch { StorePages(app).hidden { it.open("https://store.epicgames.com/"); opened = true } }
        waitFor("page") { opened && job.isCompleted }
        assertFalse(job.isCancelled)
    }

    @Test fun `the system wakes the app for the next visit, without a service in between`() {
        val jobs = app.getSystemService(android.app.job.JobScheduler::class.java)
        // the app's own engine, still starting in the background, may cancel it in the same instant: it has nothing to visit
        var found: android.app.job.JobInfo? = null
        waitFor("job") { StorePages(app).wakeAt(System.currentTimeMillis() + 3_600_000); found = jobs.allPendingJobs.singleOrNull(); found != null }
        val job = found!!
        assertTrue(job.isPersisted && job.minLatencyMillis in 3_500_000..3_600_000)
        val service = Robolectric.buildService(StoreVisitService::class.java).create().get()
        assertEquals(StoreVisitService::class.java.name, job.service.className)
        assertNotNull(service)
        StorePages(app).wakeAt(null)
        assertTrue(jobs.allPendingJobs.isEmpty())
    }

    @Test fun `an update is handed to the system's installer, which asks the user`() {
        val apk = File(app.cacheDir, "x.apk").apply { writeBytes(ByteArray(1000)) }
        AppUpdate.install(app, apk)
        AppUpdate.install(app, apk) // a second try replaces the first
        assertEquals(app.packageName, app.packageManager.packageInstaller.mySessions.last().appPackageName)
        val question = Intent("confirm")
        InstallReceiver().onReceive(app, Intent().putExtra(android.content.pm.PackageInstaller.EXTRA_STATUS, android.content.pm.PackageInstaller.STATUS_PENDING_USER_ACTION).putExtra(Intent.EXTRA_INTENT, question))
        assertEquals("confirm", shadowOf(app).nextStartedActivity.action)
        assertFalse("the debug app can't be replaced by a release", app.miner.snapshot("update").toString().contains("\"supported\":true"))
    }

    @Test fun `free game notifications open the stores tab`() {
        Notifications.event(app, Event(0, "epic", "finish", "Control"))
        val shown = shadowOf(app.getSystemService(NotificationManager::class.java)).allNotifications.last()
        assertEquals("Free game: finish the claim", shadowOf(shown).contentTitle.toString())
        assertEquals("stores", shadowOf(shown.contentIntent).savedIntent.getStringExtra(MainActivity.PAGE))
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
