package io.github.c0ffiz.gamenap.core.steam

import io.github.c0ffiz.gamenap.core.Http
import io.github.c0ffiz.gamenap.core.HttpResponse
import io.github.c0ffiz.gamenap.core.twitch.Gql
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import org.jsoup.Jsoup
import org.jsoup.nodes.Element

data class CardGame(val appId: Int, val name: String, val cards: Int, val hours: Double)

class WebSessionExpired : Exception("Steam web session expired")

/** The only thing Steam's network protocol doesn't offer: how many card drops each game has left. */
class SteamWeb(private val http: Http, private val baseUrl: String = "https://steamcommunity.com") {
    private val sessionId = Gql.hex(24)

    private suspend fun page(path: String, steamId: Long, accessToken: String): HttpResponse {
        val answer = http.request(
            "GET", "$baseUrl/profiles/$steamId/$path",
            mapOf(
                "Cookie" to "sessionid=$sessionId; steamLoginSecure=$steamId%7C%7C$accessToken; Steam_Language=english; timezoneOffset=0,0",
                "User-Agent" to "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/143.0.0.0 Safari/537.36",
            ),
            maxTries = 4,
        )
        if (answer.status == 401 || "/login/" in answer.url || "g_steamID = false" in answer.body) throw WebSessionExpired()
        if (!answer.ok) throw SteamError("steamcommunity.com: HTTP ${answer.status}")
        return answer
    }

    suspend fun cardGames(steamId: Long, accessToken: String): List<CardGame> = coroutineScope {
        val first = page("badges/?p=1&l=english", steamId, accessToken).body
        val pages = (2..pageCount(first)).chunked(4).flatMap { chunk ->
            chunk.map { p -> async { page("badges/?p=$p&l=english", steamId, accessToken).body } }.awaitAll()
        }
        (listOf(first) + pages).flatMap(::parseBadges).distinctBy { it.appId }
    }

    /** Card drops left in one game. */
    suspend fun cardsLeft(steamId: Long, accessToken: String, appId: Int): CardGame? {
        val html = page("gamecards/$appId/?l=english", steamId, accessToken).body
        val doc = Jsoup.parse(html)
        val drops = doc.selectFirst(".progress_info_bold")?.text() ?: return null
        return CardGame(appId, doc.selectFirst(".badge_title")?.ownText()?.trim().orEmpty(), number(drops), hours(doc))
    }

    companion object {
        private val DIGITS = Regex("\\d+")
        private val HOURS = Regex("([\\d.,]+)\\s*hrs? on record")
        private val GAMECARDS = Regex("/gamecards/(\\d+)")

        /** "3 card drops remaining" / "No card drops remaining" */
        private fun number(text: String) = DIGITS.find(text)?.value?.toInt() ?: 0
        private fun hours(e: Element) =
            HOURS.find(e.select(".badge_title_stats_playtime, .badge_title_stats").text())?.groupValues?.get(1)?.replace(",", "")?.toDoubleOrNull() ?: 0.0

        fun pageCount(html: String) = Jsoup.parse(html).select("a.pagelink").mapNotNull { it.text().toIntOrNull() }.maxOrNull() ?: 1

        fun parseBadges(html: String): List<CardGame> = Jsoup.parse(html).select(".badge_row").mapNotNull { row ->
            val app = GAMECARDS.find(row.selectFirst("a.badge_row_overlay")?.attr("href").orEmpty())?.groupValues?.get(1)?.toInt()
            val drops = row.selectFirst(".progress_info_bold")?.text()?.takeIf { "card drop" in it }?.let(::number) ?: 0
            if (app == null || drops == 0) null
            else CardGame(app, row.selectFirst(".badge_title")?.ownText()?.trim().orEmpty().ifEmpty { "App $app" }, drops, hours(row))
        }
    }
}
