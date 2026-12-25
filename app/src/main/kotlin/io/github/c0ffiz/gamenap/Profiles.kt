package io.github.c0ffiz.gamenap

import android.os.Handler
import android.os.Looper
import android.webkit.CookieManager
import android.webkit.WebView
import androidx.webkit.ProfileStore
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import io.github.c0ffiz.gamenap.core.seatId
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit

/**
 * A browser of its own for each account beyond the first (`epic@2`): sign-ins and cookies apart, as if it were
 * another person's phone. The first account stays in the WebView's ordinary browser, where it always was.
 */
object Profiles {
    /** Since WebView 111 or so; without it a second store or Riot account would sign the first one out. */
    val separate: Boolean by lazy { runCatching { WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE) }.getOrDefault(false) }
    private fun own(seat: String) = if (seatId(seat).isEmpty() || !separate) null else ProfileStore.getInstance().getOrCreateProfile(seat.replace('@', '-'))

    /** Profiles may only be touched on the main thread; their cookies, on any. The engine asks from its own. */
    private fun <T> onMain(block: () -> T): T {
        if (Looper.myLooper() == Looper.getMainLooper()) return block()
        return FutureTask(block).also { Handler(Looper.getMainLooper()).post(it) }.get(10, TimeUnit.SECONDS)
    }
    private val jars = ConcurrentHashMap<String, CookieManager>()

    /** Before anything else is done with [web]. */
    fun use(web: WebView, seat: String) { own(seat)?.let { WebViewCompat.setProfile(web, it.name) } }
    fun cookies(seat: String): CookieManager =
        if (seatId(seat).isEmpty() || !separate) CookieManager.getInstance() else jars.getOrPut(seat) { onMain { own(seat)!!.cookieManager } }

    /** Signs out of [sites]; an account with a browser of its own leaves nothing behind in it. */
    fun forget(seat: String, sites: List<String>, then: () -> Unit = {}) {
        val cookies = cookies(seat)
        own(seat)?.let { profile ->
            profile.webStorage.deleteAllData()
            return cookies.removeAllCookies { cookies.flush(); then() }
        }
        for (site in sites) for (cookie in cookies.getCookie(site).orEmpty().split(';')) {
            val name = cookie.substringBefore('=').trim().ifEmpty { continue }
            val domain = site.substringAfter("//").split('.').takeLast(2).joinToString(".")
            for (where in listOf("", "; Domain=.$domain", "; Domain=${site.substringAfter("//")}")) cookies.setCookie(site, "$name=; Path=/; Max-Age=0; Secure$where")
        }
        cookies.flush()
        then()
    }
}
