package io.github.c0ffiz.twitchdropsminer

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.graphics.Bitmap
import android.os.Build
import android.os.Bundle
import android.view.WindowInsets
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import io.github.c0ffiz.tdm.twitch.TwitchLogin

/**
 * Twitch's own login page. Finishes as soon as a navigation carries `#access_token=`; every
 * navigation callback is checked because Twitch redirects differently across WebView versions.
 */
class TwitchLoginActivity : Activity() {
    private lateinit var web: WebView
    private var finished = false

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        web = WebView(this).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            // the page refuses user agents that identify an embedded WebView ("; wv")
            settings.userAgentString = settings.userAgentString.replace("; wv", "").replace(Regex("Version/\\S+ "), "")
            CookieManager.getInstance().setAcceptCookie(true)
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) = check(request.url.toString())
                override fun onPageStarted(view: WebView, url: String?, favicon: Bitmap?) { check(url) }
                override fun doUpdateVisitedHistory(view: WebView, url: String?, isReload: Boolean) { check(url) }
                override fun onPageFinished(view: WebView, url: String?) { check(url) }
            }
        }
        val root = FrameLayout(this).apply { setBackgroundColor(0xFF0B0912.toInt()); addView(web) }
        setContentView(root)
        if (Build.VERSION.SDK_INT >= 30) root.setOnApplyWindowInsetsListener { view, insets ->
            val i = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout() or WindowInsets.Type.ime())
            view.setPadding(i.left, i.top, i.right, i.bottom)
            WindowInsets.CONSUMED
        }
        val load = { web.loadUrl(intent.getStringExtra(URL)!!) }
        if (intent.getBooleanExtra(FRESH, false)) CookieManager.getInstance().removeAllCookies { if (!isDestroyed) load() } else load()
    }

    private fun check(url: String?): Boolean {
        if (finished || TwitchLogin.extractToken(url) == null) return finished
        finished = true
        web.stopLoading()
        setResult(RESULT_OK, Intent().putExtra(TOKEN_URL, url))
        finish()
        return true
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        @Suppress("DEPRECATION")
        if (web.canGoBack()) web.goBack() else super.onBackPressed()
    }

    override fun onDestroy() {
        web.destroy()
        super.onDestroy()
    }

    companion object {
        const val URL = "url"
        const val FRESH = "fresh"
        const val TOKEN_URL = "token_url"
    }
}
