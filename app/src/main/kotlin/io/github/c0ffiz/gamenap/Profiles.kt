package io.github.c0ffiz.gamenap

import android.webkit.CookieManager
import android.webkit.WebView
import androidx.webkit.ProfileStore
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import io.github.c0ffiz.gamenap.core.seatId

/**
 * A browser of its own for each account beyond the first (`epic@2`): sign-ins and cookies apart, as if it were
 * another person's phone. The first account stays in the WebView's ordinary browser, where it always was.
 */
object Profiles {
    /** Since WebView 111 or so; without it a second store or Riot account would sign the first one out. */
    val separate: Boolean by lazy { runCatching { WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE) }.getOrDefault(false) }
    private fun own(seat: String) = if (seatId(seat).isEmpty() || !separate) null else ProfileStore.getInstance().getOrCreateProfile(seat.replace('@', '-'))

    /** Before anything else is done with [web]. */
    fun use(web: WebView, seat: String) { own(seat)?.let { WebViewCompat.setProfile(web, it.name) } }
    fun cookies(seat: String): CookieManager = own(seat)?.cookieManager ?: CookieManager.getInstance()

    fun forget(seat: String, sites: List<String>) {
        val cookies = cookies(seat)
        for (site in sites) for (cookie in cookies.getCookie(site).orEmpty().split(';')) {
            val name = cookie.substringBefore('=').trim().ifEmpty { continue }
            val domain = site.substringAfter("//").split('.').takeLast(2).joinToString(".")
            for (where in listOf("", "; Domain=.$domain", "; Domain=${site.substringAfter("//")}")) cookies.setCookie(site, "$name=; Path=/; Max-Age=0; Secure$where")
        }
        cookies.flush()
    }
}
