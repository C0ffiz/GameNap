package io.github.c0ffiz.gamenap

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.WindowInsets
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import io.github.c0ffiz.gamenap.core.dst.KleiAccount
import io.github.c0ffiz.gamenap.core.json
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.jsonPrimitive
import kotlin.coroutines.resume

/** Klei's account page (accounts.klei.com) in a WebView: scripts build it, so there is nothing to parse over HTTP. */
object KleiPage {
    private const val KLEI = "https://accounts.klei.com"
    private const val STEAM = "https://steamcommunity.com"

    @SuppressLint("SetJavaScriptEnabled")
    fun webView(context: Context) = WebView(context).apply {
        settings.javaScriptEnabled = true
        settings.domStorageEnabled = true
        settings.allowFileAccess = false
        settings.userAgentString = settings.userAgentString.replace("; wv", "").replace(Regex("Version/\\S+ "), "")
        CookieManager.getInstance().setAcceptCookie(true)
    }

    suspend fun text(web: WebView): String = suspendCancellableCoroutine { cont ->
        web.evaluateJavascript("document.body ? document.body.innerText : ''") { answer ->
            cont.resume(runCatching { json.parseToJsonElement(answer).jsonPrimitive.content }.getOrDefault(""))
        }
    }

    /** Off-screen read with the cookies of an earlier [KleiActivity]; null when that session is gone. */
    suspend fun read(context: Context): String? = withContext(Dispatchers.Main) {
        val web = webView(context)
        try {
            web.settings.blockNetworkImage = true
            web.webViewClient = WebViewClient() // stay in this WebView
            web.loadUrl(KleiAccount.URL)
            var last = ""
            repeat(25) {
                delay(1_000)
                if (web.url.orEmpty().startsWith("$KLEI/login")) return@withContext null
                last = text(web)
                if (KleiAccount.parse(last) != null) return@withContext last
            }
            last
        } finally {
            web.destroy()
        }
    }

    /** Lends (or takes back) the Steam web session, so the page's "sign in through Steam" needs no password. */
    fun setSteamCookie(value: String?) = CookieManager.getInstance().setCookie(
        STEAM, if (value == null) "steamLoginSecure=; Path=/; Max-Age=0; Secure" else "steamLoginSecure=$value; Path=/; Secure; HttpOnly",
    )

    fun forget() = Handler(Looper.getMainLooper()).post {
        runCatching { CookieManager.getInstance().setCookie(KLEI, "session=; Path=/; Max-Age=0; Secure") }
    }
}

/** Shown once to connect the Klei account; closes itself as soon as the weekly total is on the page. */
class KleiActivity : Activity() {
    private lateinit var web: WebView
    private val handler = Handler(Looper.getMainLooper())
    private val app get() = application as MinerApplication
    private var redirected = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        web = KleiPage.webView(this).apply {
            webViewClient = object : WebViewClient() {
                /** Only the two sites this takes; anything else would be a surprise. */
                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                    val host = request.url.host.orEmpty()
                    return request.url.scheme != "https" || ALLOWED.none { host == it || host.endsWith(".$it") }
                }
            }
        }
        val root = FrameLayout(this).apply { setBackgroundColor(0xFF0B0912.toInt()); addView(web) }
        setContentView(root)
        if (Build.VERSION.SDK_INT >= 30) root.setOnApplyWindowInsetsListener { view, insets ->
            val i = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout() or WindowInsets.Type.ime())
            view.setPadding(i.left, i.top, i.right, i.bottom)
            WindowInsets.CONSUMED
        }
        app.miner.scope.launch {
            val cookie = app.miner.steamWebCookie()
            withContext(Dispatchers.Main) {
                if (isDestroyed) return@withContext
                if (cookie != null) KleiPage.setSteamCookie(cookie)
                web.loadUrl(KleiAccount.LOGIN_URL)
                handler.postDelayed(::look, 1_000)
            }
        }
    }

    private fun look() {
        if (isDestroyed) return
        // signed in, but Klei may land on another page of the account
        val url = web.url.orEmpty()
        if (!redirected && url.startsWith("https://accounts.klei.com/account/") && !url.startsWith(KleiAccount.URL)) {
            redirected = true
            web.loadUrl(KleiAccount.URL)
        }
        web.evaluateJavascript("document.body ? document.body.innerText : ''") { answer ->
            val text = runCatching { json.parseToJsonElement(answer).jsonPrimitive.content }.getOrDefault("")
            if (url.startsWith(KleiAccount.URL) && KleiAccount.parse(text) != null) {
                CookieManager.getInstance().flush()
                setResult(RESULT_OK, Intent().putExtra(TEXT, text))
                finish()
            } else handler.postDelayed(::look, 1_000)
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        @Suppress("DEPRECATION")
        if (web.canGoBack()) web.goBack() else super.onBackPressed()
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        KleiPage.setSteamCookie(null)
        web.destroy()
        super.onDestroy()
    }

    companion object {
        const val TEXT = "text"
        private val ALLOWED = listOf("klei.com", "steamcommunity.com", "steampowered.com")
    }
}
