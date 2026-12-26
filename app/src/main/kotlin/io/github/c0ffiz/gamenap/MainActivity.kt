package io.github.c0ffiz.gamenap

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import androidx.core.content.FileProvider
import io.github.c0ffiz.gamenap.core.json
import io.github.c0ffiz.gamenap.core.obj
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** The screen: /ui in a WebView, wired to the engine through [Bridge]. */
class MainActivity : Activity() {
    private val app get() = application as MinerApplication
    private lateinit var web: WebView
    private lateinit var root: FrameLayout

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        web = WebView(this).apply {
            setBackgroundColor(0) // the splash stays visible until the page paints
            overScrollMode = View.OVER_SCROLL_NEVER
            settings.javaScriptEnabled = true
            settings.textZoom = (resources.configuration.fontScale * 100).toInt().coerceIn(85, 130)
            settings.allowFileAccess = false
            settings.allowContentAccess = false
            webViewClient = AssetClient()
            webChromeClient = WebChromeClient() // confirm()
            addJavascriptInterface(Bridge(), "Native")
        }
        root = FrameLayout(this).apply { addView(web) }
        setContentView(root)
        // targetSdk 35 draws behind the system bars and the keyboard: keep the page clear of them
        if (Build.VERSION.SDK_INT >= 30) root.setOnApplyWindowInsetsListener { view, insets ->
            val i = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout() or WindowInsets.Type.ime())
            view.setPadding(i.left, i.top, i.right, i.bottom)
            WindowInsets.CONSUMED
        }
        web.loadUrl("$ORIGIN/index.html")
        openPage(intent)
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        }
    }

    private val screen: (String, String) -> Unit = { topic, data -> show(topic, data) }
    private var wantedPage: String? = null

    /** From a notification: straight to its tab, now or as soon as the page is there. */
    private fun openPage(intent: Intent?) {
        wantedPage = intent?.getStringExtra(PAGE) ?: return
        if (web.progress == 100) showWantedPage()
    }
    private fun showWantedPage() { wantedPage?.let { script("window.App && App.open(${JsonPrimitive(it)})") }; wantedPage = null }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        openPage(intent)
    }

    override fun onStart() {
        super.onStart()
        web.onResume()
        app.miner.listener = screen
        app.miner.resume()
        app.miner.visibilityChanged(true)
        applyTheme()
        // covers starts Android refused while the app was in the background
        if (app.miner.isActive()) MinerService.sync(this, true)
    }

    override fun onResume() {
        super.onResume()
        pushBattery() // also after the system's battery dialog, which only pauses us
    }

    override fun onStop() {
        // nothing is rendered while the app is not on screen; but another instance (opened by a notification) may
        // have started before this one stops, and then the screen is that one's
        if (app.miner.listener === screen) {
            app.miner.listener = null
            app.miner.visibilityChanged(false)
        }
        web.onPause()
        super.onStop()
    }

    override fun onDestroy() {
        root.removeAllViews()
        web.destroy()
        super.onDestroy()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        web.evaluateJavascript("window.App ? App.back() : false") { handled -> if (handled != "true") moveTaskToBack(true) }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        val page = data?.getStringExtra(KleiActivity.TEXT)
        if (requestCode == KLEI && resultCode == RESULT_OK && page != null) {
            app.miner.scope.launch { app.miner.call("dst.kleiPage", obj("text" to page, "account" to data.getStringExtra(KleiActivity.ACCOUNT))) }
            return
        }
        val url = data?.getStringExtra(TwitchLoginActivity.TOKEN_URL)
        if (requestCode == LOGIN && resultCode == RESULT_OK && url != null) {
            app.miner.scope.launch {
                runCatching { app.miner.call("twitch.token", obj("url" to url, "account" to data.getStringExtra(TwitchLoginActivity.ACCOUNT))) }
                    .onFailure { e -> runOnUiThread { script("failed(${obj("m" to (e.message ?: "?"))}.m)") } }
            }
        }
    }

    private fun show(topic: String, data: String) = runOnUiThread {
        script("App.push('$topic',$data)")
        if (topic == "settings") { applyTheme(); app.createChannels() }
    }

    /** JSON is valid JavaScript except for these two line separators in old WebViews. */
    private fun script(code: String) =
        web.evaluateJavascript(code.replace("\u2028", "\\u2028").replace("\u2029", "\\u2029"), null)

    private fun applyTheme() {
        val light = app.miner.settings.theme == "light"
        val color = if (light) 0xFFF4F1FA.toInt() else 0xFF0B0912.toInt()
        root.setBackgroundColor(if (web.progress == 100) color else 0)
        @Suppress("DEPRECATION")
        if (Build.VERSION.SDK_INT < 35) {
            window.statusBarColor = color
            window.navigationBarColor = if (light && Build.VERSION.SDK_INT < 26) 0xFF000000.toInt() else color
        }
        if (Build.VERSION.SDK_INT >= 30) {
            val bars = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
            window.insetsController?.setSystemBarsAppearance(if (light) bars else 0, bars)
        } else @Suppress("DEPRECATION") {
            window.decorView.systemUiVisibility = if (!light) 0
            else View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or if (Build.VERSION.SDK_INT >= 26) View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR else 0
        }
    }

    private fun pushBattery() {
        val exempt = (getSystemService(POWER_SERVICE) as PowerManager).isIgnoringBatteryOptimizations(packageName)
        app.miner.batteryExempt = exempt
    }

    private inner class AssetClient : WebViewClient() {
        /** Serves the APK's assets on an https origin, so the page gets a normal origin and CSP. */
        override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
            val url = request.url
            if ("${url.scheme}://${url.host}" != ORIGIN) return null
            val path = url.path.orEmpty().trimStart('/')
            val type = when (path.substringAfterLast('.')) { "html" -> "text/html"; "js" -> "text/javascript"; "css" -> "text/css"; else -> "application/octet-stream" }
            return runCatching { WebResourceResponse(type, "utf-8", assets.open(path)) }
                .getOrElse { WebResourceResponse("text/plain", "utf-8", 404, "Not Found", emptyMap(), null) }
        }

        /** This WebView never leaves the app's own page: links go to the browser. */
        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
            openUrl(request.url.toString())
            return true
        }

        override fun onPageFinished(view: WebView, url: String) { applyTheme(); showWantedPage() }
    }

    private fun openUrl(url: String) {
        val uri = Uri.parse(url)
        if (uri.scheme != "https") return
        runCatching { startActivity(Intent(Intent.ACTION_VIEW, uri)) }
    }

    /** window.Native in the page (see ui/lib.js). Called on a WebView thread. */
    @Suppress("unused")
    inner class Bridge {
        @JavascriptInterface
        fun ready() = Unit

        @JavascriptInterface
        fun call(id: Int, method: String, args: String) {
            app.miner.scope.launch {
                val answer = try {
                    obj("ok" to app.miner.call(method, json.parseToJsonElement(args) as JsonObject))
                } catch (e: CancellationException) {
                    obj("error" to "cancelled")
                } catch (e: Exception) {
                    obj("error" to (e.message ?: e.javaClass.simpleName))
                }
                runOnUiThread { script("App.reply($id,$answer)") }
            }
        }

        @JavascriptInterface
        fun openUrl(url: String) = runOnUiThread { this@MainActivity.openUrl(url) }

        @JavascriptInterface
        fun twitchLogin(url: String, account: String) = runOnUiThread {
            @Suppress("DEPRECATION")
            startActivityForResult(
                Intent(this@MainActivity, TwitchLoginActivity::class.java).putExtra(TwitchLoginActivity.URL, url)
                    // after an explicit sign-out: don't slip back into the same account
                    .putExtra(TwitchLoginActivity.FRESH, account.isNotEmpty() || app.miner.twitch.userName == null)
                    .putExtra(TwitchLoginActivity.ACCOUNT, account),
                LOGIN,
            )
        }

        @Suppress("DEPRECATION")
        @JavascriptInterface
        fun connectKlei(account: String) = runOnUiThread { startActivityForResult(Intent(this@MainActivity, KleiActivity::class.java).putExtra(KleiActivity.ACCOUNT, account), KLEI) }

        /** [shop]: with its account (`epic@2`); [offer] empty: the shop's sign-in. */
        @JavascriptInterface
        fun openStore(shop: String, offer: String) = runOnUiThread {
            startActivity(Intent(this@MainActivity, StoreActivity::class.java).putExtra(StoreActivity.SHOP, shop).putExtra(StoreActivity.OFFER, offer.ifEmpty { null }))
        }

        @JavascriptInterface
        fun openSteam() = runOnUiThread {
            val app = packageManager.getLaunchIntentForPackage(STEAM_APP)
            if (app != null) startActivity(app) else openUrl("https://play.google.com/store/apps/details?id=$STEAM_APP")
        }

        @JavascriptInterface
        fun copy(text: String) = runOnUiThread {
            (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("log", text))
        }

        /** A part of the page (in its own pixels) as a picture, handed to the app the user picks. */
        @JavascriptInterface
        fun share(x: Double, y: Double, width: Double, height: Double) = runOnUiThread {
            val scale = resources.displayMetrics.density.toDouble()
            if (width * scale < 1 || height * scale < 1 || width * scale > 4096 || height * scale > 4096) return@runOnUiThread
            val picture = Bitmap.createBitmap((width * scale).toInt(), (height * scale).toInt(), Bitmap.Config.ARGB_8888)
            Canvas(picture).apply { translate((-x * scale).toFloat() - web.scrollX, (-y * scale).toFloat() - web.scrollY) }.let(web::draw)
            app.miner.scope.launch {
                val uri = withContext(Dispatchers.IO) {
                    val file = File(cacheDir, "share").apply { deleteRecursively(); mkdirs() }.let { File(it, "GameNap.png") }
                    file.outputStream().use { picture.compress(Bitmap.CompressFormat.PNG, 100, it) }
                    FileProvider.getUriForFile(this@MainActivity, "$packageName.share", file)
                }
                val send = Intent(Intent.ACTION_SEND).setType("image/png").putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION).apply { clipData = ClipData.newRawUri(null, uri) }
                runOnUiThread { if (!isDestroyed) startActivity(Intent.createChooser(send, null)) }
            }
        }

        @SuppressLint("BatteryLife")
        @JavascriptInterface
        fun batteryExemption() = runOnUiThread {
            runCatching { startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName"))) }
                .onFailure { runCatching { startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) } }
        }
    }

    companion object {
        const val PAGE = "page"
        private const val ORIGIN = "https://app.invalid" // reserved name: never resolves, always answered from assets
        private const val LOGIN = 1
        private const val KLEI = 2
        private const val STEAM_APP = "com.valvesoftware.android.steam.community"
    }
}
