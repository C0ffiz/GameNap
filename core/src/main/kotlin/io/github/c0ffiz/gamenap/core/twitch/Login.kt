package io.github.c0ffiz.gamenap.core.twitch

import java.net.URI
import java.net.URLEncoder

/**
 * Login on Twitch's own page (implicit grant): the app opens [url] in a WebView and reads the
 * token from the redirect. Device codes don't work for this client any more ("invalid client").
 */
object TwitchLogin {
    private val TOKEN = Regex("(?:^|&)access_token=(\\w+)", RegexOption.IGNORE_CASE)

    val url: String
        get() {
            fun enc(s: String) = URLEncoder.encode(s, "UTF-8")
            val redirect = "client_id=${TwitchClient.ID}&redirect_uri=${enc("https://www.twitch.tv/")}&response_type=token"
            return "https://www.twitch.tv/login?client_id=${TwitchClient.ID}&redirect_params=${enc(redirect)}"
        }

    /** Any twitch.tv host is accepted: mobile user agents get forwarded to m.twitch.tv with the token. */
    fun extractToken(url: String?): String? {
        val uri = runCatching { URI(url!!.substringBefore('#')) }.getOrNull() ?: return null
        val host = uri.host?.lowercase() ?: return null
        if (uri.scheme != "https" || !(host == "twitch.tv" || host.endsWith(".twitch.tv"))) return null
        return TOKEN.find(url!!.substringAfter('#', ""))?.groupValues?.get(1)
    }
}
