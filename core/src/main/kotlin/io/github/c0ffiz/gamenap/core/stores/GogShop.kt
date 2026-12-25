package io.github.c0ffiz.gamenap.core.stores

import io.github.c0ffiz.gamenap.core.*
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import java.io.File
import java.io.IOException
import java.net.URLEncoder
import java.time.Instant

class GogEndpoints(val auth: String = "https://auth.gog.com", val embed: String = "https://embed.gog.com", val home: String = "https://www.gog.com/en/")

@Serializable
data class GogState(val user: String = "", val email: String = "")

/** GOG.com: a giveaway now and then on the front page, and the library. Public client id of its Galaxy app, as in Heroic and lgogdownloader. */
class GogShop(private val host: Host, dataDir: File, private val urls: GogEndpoints = GogEndpoints()) : Shop {
    private val store = Store(File(dataDir, "gog.json"), GogState.serializer(), GogState())
    private val session = Session(host, "gog", "user_id") { grant ->
        val query = (mapOf("client_id" to CLIENT, "client_secret" to PUBLIC_KEY) + grant + if (grant["grant_type"] == "refresh_token") emptyMap() else mapOf("redirect_uri" to REDIRECT))
        host.http.request("GET", "${urls.auth}/token?" + query.entries.joinToString("&") { "${it.key}=${it.value.enc()}" }, maxTries = 3)
    }

    override val id = "gog"
    override val loggedIn get() = session.signedIn
    override val account get() = session.account
    override val user get() = store.value.user
    override val email get() = store.value.email
    override val sites = listOf("https://www.gog.com", "https://login.gog.com", "https://auth.gog.com", "https://embed.gog.com")
    override val loginUrl = "https://auth.gog.com/auth?client_id=$CLIENT&redirect_uri=${REDIRECT.enc()}&response_type=code&layout=galaxy"

    override fun isAnswer(url: String) = url.startsWith("https://embed.gog.com/on_login_success")

    /** The sign-in ends on an empty page with the code in its address. */
    override suspend fun signIn(url: String, pageText: String): Boolean {
        if (!url.startsWith("https://embed.gog.com/on_login_success") || CODE.find(url) == null) return false
        signInWithCode(url)
        return true
    }

    override suspend fun signInWithCode(text: String) {
        val code = CODE.find(text)?.groupValues?.get(1) ?: text.trim()
        require(Regex("[\\w-]{30,}").matches(code)) { "bad_code" }
        session.start(code)
        runCatching { readUser() }
    }

    override suspend fun readUser() {
        val me = session.get("${urls.embed}/userData.json")
        store.update { GogState(me.str("username") ?: it.user, me.str("email").orEmpty()) }
    }

    override suspend fun signOut() { session.forget(); store.update { GogState() } }

    /** GOG has no way from the API's session to the browser's: this works while its sign-in page remembers the account. */
    override suspend fun webSession(url: String) = loginUrl

    override suspend fun check(): String {
        val me = session.get("${urls.embed}/userData.json")
        check(me.bool("isLoggedIn") != false) { "the session isn't valid" }
        return "valid, country ${me.str("country") ?: "?"}"
    }

    override suspend fun offers(): List<Offer> {
        val page = host.http.request("GET", urls.home, mapOf("User-Agent" to "Mozilla/5.0 (Android) GameNap"), maxTries = 4)
        if (!page.ok) throw IOException("front page: HTTP ${page.status}")
        return parseOffers(page.body, System.currentTimeMillis())
    }

    override fun claimScript(act: Boolean) = SCRIPT.replace("__ACT__", "$act")
    override val describeScript get() = SCRIPT.replace("__ACT__", "\"describe\"")

    /** Newest first, as GOG sorts it. */
    override suspend fun library(): List<StoreGame> {
        val games = ArrayList<StoreGame>()
        var page = 1
        do {
            val answer = session.get("${urls.embed}/account/getFilteredProducts?mediaType=1&sortBy=date_purchased&page=$page")
            answer.arr("products").mapTo(games) { p ->
                val id = p.str("id").orEmpty()
                StoreGame(id, id, p.str("title").orEmpty(), p.str("image")?.ifEmpty { null }?.let { "https:${it.removePrefix("https:")}_392.jpg" }.orEmpty())
            }
        } while (page++ < (answer.int("totalPages") ?: 1) && page < 200)
        return games.distinctBy { it.id }
    }

    companion object {
        private const val CLIENT = "46899977096215655"
        private const val PUBLIC_KEY = "9d85c43b1482497dbbce61f6e4aa173a433796eeae2ca8c5f6129f2dc4de46d9" // printed in every launcher's source: identifies the app, protects nothing
        private const val REDIRECT = "https://embed.gog.com/on_login_success?origin=client"
        private val CODE = Regex("[?&]code=([\\w-]+)")
        private val STATE = Regex("<script id=\"gogcom-store-state\"[^>]*>([\\s\\S]*?)</script>")
        private val SCRIPT by lazy { GogShop::class.java.getResource("/gog-claim.js")!!.readText() }

        private fun String.enc() = URLEncoder.encode(this, "UTF-8")

        /** The front page carries its sections as JSON, by the address each one came from. */
        fun parseOffers(html: String, now: Long): List<Offer> {
            val state = json.parseToJsonElement(checkNotNull(STATE.find(html)) { "GOG's front page changed: no data in it" }.groupValues[1]) as JsonObject
            fun entry(match: (String) -> Boolean): JsonElement? = state.entries.firstOrNull { match(it.key.substringBefore('?')) }?.value.obj("body")
            val page = checkNotNull(entry { Regex("/v1/pages/[^/]+$").containsMatchIn(it) }) { "GOG's front page changed: no sections" }
            val section = page.arr("sections").firstOrNull { it.str("sectionType") == "GIVEAWAY_SECTION" }.str("sectionId") ?: return emptyList()
            val giveaway = entry { it.endsWith("/sections/$section") }.obj("properties")
            val game = giveaway.obj("product") ?: return emptyList()
            val slug = game.str("slug").orEmpty()
            val title = game.str("title")?.trim().orEmpty().ifEmpty { slug.replace('_', ' ').replaceFirstChar(Char::uppercase) }
            val end = time(giveaway.str("endDate")) ?: (now + 24 * 3_600_000L)
            if (title.isEmpty() || end <= now) return emptyList()
            val image = (game.str("coverHorizontal") ?: game.str("image")).orEmpty()
            return listOf(Offer("gog:$slug:$end", title, if (image.startsWith("//")) "https:$image" else image, price(game), "https://www.gog.com/en/#giveaway", 0, end, key = game.str("id").orEmpty()))
        }

        private fun price(game: JsonElement?): String = game.obj("price").let { it.str("base") ?: it.obj("baseMoney").let { m -> m.str("amount")?.let { a -> "${m.str("currency").orEmpty()} $a".trim() } } }.orEmpty()
        private fun time(text: String?): Long? = text?.let { t -> runCatching { Instant.parse(t) }.recoverCatching { java.time.OffsetDateTime.parse(t).toInstant() }.getOrNull()?.toEpochMilli() }
    }
}
