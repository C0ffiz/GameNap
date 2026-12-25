package io.github.c0ffiz.gamenap.core.stores

import io.github.c0ffiz.gamenap.core.*
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import okhttp3.Credentials
import java.io.File
import java.io.IOException
import java.net.URLEncoder
import java.time.Instant

class EpicEndpoints(
    val account: String = "https://account-public-service-prod03.ol.epicgames.com/account/api",
    val library: String = "https://library-service.live.use1a.on.epicgames.com/library/api/public",
    val catalog: String = "https://catalog-public-service-prod06.ol.epicgames.com/catalog/api/shared",
    val promotions: String = "https://store-site-backend-static-ipv4.ak.epicgames.com/freeGamesPromotions",
)

@Serializable
data class EpicItem(val title: String, val image: String, val game: Boolean)

@Serializable
data class EpicState(val user: String = "", val email: String = "", val country: String = "US", /** By "namespace:item": names and pictures never change, so they are asked once. */ val items: Map<String, EpicItem> = emptyMap())

/** The Epic Games Store, with the public client id every open source launcher uses (Legendary, Heroic…). */
class EpicShop(private val host: Host, dataDir: File, private val urls: EpicEndpoints = EpicEndpoints()) : Shop {
    private val store = Store(File(dataDir, "epic.json"), EpicState.serializer(), EpicState())
    private val session = Session(host, "epic", "account_id", "bearer") { grant ->
        host.http.request(
            "POST", "${urls.account}/oauth/token", mapOf("Authorization" to Credentials.basic(CLIENT, PUBLIC_KEY)),
            (grant + ("token_type" to "eg1")).entries.joinToString("&") { "${it.key}=${it.value.enc()}" }, "application/x-www-form-urlencoded", maxTries = 3,
        )
    }

    override val id = "epic"
    override val loggedIn get() = session.signedIn
    override val account get() = session.account
    override val user get() = store.value.user
    override val email get() = store.value.email
    override val sites = listOf("https://www.epicgames.com", "https://store.epicgames.com", "https://epicgames.com")
    private val locale get() = host.settings.language.let { if (it == "en") "en-US" else it }

    // ---------------------------------------------------------------- account

    override val loginUrl = "$WEB/id/login?redirectUrl=" + "$REDIRECT?clientId=$CLIENT&responseType=code".enc()

    override val resumeUrl = "$REDIRECT?clientId=$CLIENT&responseType=code"

    /** After a code by e-mail or new terms Epic may end on its home or account page: signed in, this address answers at once. */
    override fun strayed(url: String) =
        if (Regex("https://(www|store)\\.epicgames\\.com/.*").matches(url) && "/id/" !in url.substringBefore('?')) resumeUrl else null

    override fun isAnswer(url: String) = url.startsWith(REDIRECT)

    override suspend fun signIn(url: String, pageText: String): Boolean {
        if (!url.startsWith(REDIRECT)) return false
        val answer = answerIn(pageText) ?: return false
        val code = answer.str("authorizationCode")
        if (code == null) {
            // e.g. new terms to accept: Epic's site asks for them on its own pages
            val step = answer.obj("metadata").str("correctiveAction") ?: answer.str("correctiveAction") ?: answer.str("errorCode") ?: return false
            val ticket = answer.obj("metadata").str("continuation") ?: answer.str("continuation")
            if (ticket != null && step == "PRIVACY_POLICY_ACCEPTANCE") throw NeedsConsent(true, "https://legal.epicgames.com/privacy-policy", ticket)
            if (ticket != null && step == "EULA_ACCEPTANCE") throw NeedsConsent(false, "https://legal.epicgames.com/store/eula", ticket)
            throw IllegalStateException(if (step.startsWith("errors.")) step.substringAfterLast('.') else step)
        }
        signInWithCode(code)
        return true
    }

    /** Accounts that never used the launcher's sign-in are asked once. The app speaks for itself here (client credentials): nobody is signed in yet. */
    override suspend fun agree(step: NeedsConsent) {
        val answer = host.http.request(
            "POST", "${urls.account}/oauth/token", mapOf("Authorization" to Credentials.basic(CLIENT, PUBLIC_KEY)), "grant_type=client_credentials", "application/x-www-form-urlencoded", maxTries = 3,
        )
        val token = runCatching { json.parseToJsonElement(answer.body).str("access_token") }.getOrNull() ?: throw IOException("HTTP ${answer.status}")
        val done = host.http.request(
            "PUT", "${urls.account}/public/corrections/${if (step.privacy) "acceptPrivacyPolicy" else "acceptEula"}", mapOf("Authorization" to "bearer $token"), obj("continuation" to step.ticket).toString(), maxTries = 2,
        )
        if (!done.ok) throw IOException("HTTP ${done.status}")
    }

    override suspend fun signInWithCode(text: String) {
        val code = answerIn(text)?.str("authorizationCode") ?: text.trim().trim('"')
        require(CODE.matches(code)) { "bad_code" }
        val name = session.start(code).str("displayName").orEmpty()
        store.update { it.copy(user = name, email = "") }
        runCatching { readUser() }
    }

    override suspend fun readUser() {
        val me = session.get("${urls.account}/public/account/${session.account}")
        store.update { it.copy(user = me.str("displayName") ?: it.user, email = me.str("email").orEmpty(), country = me.str("country") ?: it.country) }
    }

    override suspend fun signOut() {
        session.current?.let { runCatching { host.http.request("DELETE", "${urls.account}/oauth/sessions/kill/$it", mapOf("Authorization" to "bearer $it"), maxTries = 1) } }
        session.forget()
        store.update { it.copy(user = "", email = "") }
    }

    /** The API session makes the browser session: works after a sign-in with a code, or when cookies expired. */
    override suspend fun webSession(url: String): String {
        val code = session.get("${urls.account}/oauth/exchange").str("code") ?: throw IOException("no exchange code")
        return "$WEB/id/exchange?exchangeCode=${code.enc()}&redirectUrl=${url.enc()}"
    }

    override suspend fun check(): String {
        session.get("${urls.account}/oauth/verify")
        return "valid, country ${store.value.country}"
    }

    // ---------------------------------------------------------------- free games

    override suspend fun offers(): List<Offer> {
        val country = store.value.country
        val answer = host.http.request("GET", "${urls.promotions}?locale=$locale&country=$country&allowCountries=$country", maxTries = 4)
        if (!answer.ok) throw IOException("free games: HTTP ${answer.status}")
        return parseOffers(json.parseToJsonElement(answer.body), System.currentTimeMillis())
    }

    override fun claimScript(act: Boolean) = SCRIPT.replace("__ACT__", "$act")
    override val describeScript get() = SCRIPT.replace("__ACT__", "\"describe\"")

    // ---------------------------------------------------------------- library

    override suspend fun library(): List<StoreGame> {
        val records = ArrayList<JsonElement>()
        var cursor: String? = null
        do {
            val page = session.get("${urls.library}/items?includeMetadata=true" + (cursor?.let { "&cursor=${it.enc()}" } ?: ""))
            records.addAll(page.arr("records"))
            cursor = page.obj("responseMetadata").str("nextCursor")?.ifEmpty { null }
        } while (cursor != null && records.size < 20_000)
        // "ue": Unreal Engine marketplace assets
        val games = records.filter { it.str("namespace") != "ue" && it.str("sandboxType") != "PRIVATE" && it.str("catalogItemId") != null }
        readCatalog(games)
        val minutes = runCatching {
            (session.get("${urls.library}/playtime/account/${session.account}/all") as? List<*>).orEmpty()
                .associate { (it as JsonElement).str("artifactId") to (it.long("totalTime") ?: 0) / 60 }
        }.getOrDefault(emptyMap())
        val items = store.value.items
        return games.mapNotNull { r ->
            val item = items[r.itemKey()]?.takeIf { it.game } ?: return@mapNotNull null
            StoreGame(r.itemKey(), r.str("namespace")!!, item.title, item.image, minutes[r.str("appName")] ?: 0, time(r.str("acquisitionDate")))
        }.distinctBy { it.key to it.title }.sortedByDescending { it.added }
    }

    private fun JsonElement.itemKey() = "${str("namespace")}:${str("catalogItemId")}"

    private suspend fun readCatalog(records: List<JsonElement>) {
        val missing = records.filter { it.itemKey() !in store.value.items }.groupBy { it.str("namespace")!! }.entries
        for (part in missing.chunked(8)) coroutineScope { // saved as it goes: a big library takes a while the first time
            val found = part.map { (namespace, group) ->
                async {
                    val ids = group.mapNotNull { it.str("catalogItemId") }.distinct()
                    val answer = runCatching { session.get("${urls.catalog}/namespace/$namespace/bulk/items?${ids.joinToString("&") { "id=$it" }}&country=${store.value.country}&locale=$locale") }.getOrNull()
                    ids.mapNotNull { id -> answer.obj(id)?.let { "$namespace:$id" to item(it) } }
                }
            }.awaitAll().flatten()
            store.update { it.copy(items = it.items + found) }
        }
    }

    companion object {
        private const val WEB = "https://www.epicgames.com"
        private const val REDIRECT = "$WEB/id/api/redirect"
        private const val CLIENT = "34a02cf8f4414e29b15921876da36f9a"
        private const val PUBLIC_KEY = "daafbccc737745039dffe53d94fc76cf" // printed in every launcher's source: identifies the app, protects nothing
        private val SLUG = Regex("[\\w-]+")
        private val CODE = Regex("[0-9a-zA-Z]{20,64}")
        private val SCRIPT by lazy { EpicShop::class.java.getResource("/epic-claim.js")!!.readText() }

        private fun String.enc() = URLEncoder.encode(this, "UTF-8")
        private fun time(iso: String?): Long = runCatching { Instant.parse(iso).toEpochMilli() }.getOrDefault(0)

        /** The sign-in ends on a page that shows this JSON; browsers may add text around it. */
        private fun answerIn(text: String): JsonObject? =
            runCatching { json.parseToJsonElement(text.substring(text.indexOf('{'), text.lastIndexOf('}') + 1)) as JsonObject }.getOrNull()

        /** [types] in order of preference; Epic's image server scales on request (14 KB instead of 700). */
        private fun image(element: JsonElement, vararg types: String): String {
            val images = element.arr("keyImages")
            val url = types.firstNotNullOfOrNull { type -> images.firstOrNull { it.str("type") == type }.str("url")?.ifEmpty { null } }
                ?: images.firstNotNullOfOrNull { it.str("url")?.takeIf { u -> u.startsWith("https://cdn") } } ?: return ""
            val safe = url.replace(" ", "%20")
            return if ('?' in safe || !safe.startsWith("https://cdn1.epicgames.com/")) safe else "$safe?resize=1&w=640&quality=medium"
        }

        private fun item(data: JsonObject): EpicItem {
            val kinds = data.arr("categories").mapNotNull { it.str("path")?.substringBefore('/') }
            return EpicItem(
                data.str("title").orEmpty().trim(), image(data, "DieselGameBox", "OfferImageWide", "Thumbnail", "DieselGameBoxTall"),
                game = data.obj("mainGameItem") == null && "addons" !in kinds && (kinds.isEmpty() || kinds.any { it in setOf("games", "applications", "software") }),
            )
        }

        fun parseOffers(answer: JsonElement, now: Long): List<Offer> {
            val elements = answer.path("data", "Catalog", "searchStore").arr("elements")
            check(elements.isNotEmpty()) { "Epic's list of free games is empty" }
            return elements.mapNotNull { e ->
                val promotions = e.obj("promotions")
                fun free(list: String) = promotions.arr(list).flatMap { it.arr("promotionalOffers") }
                    .filter { it.obj("discountSetting").int("discountPercentage") == 0 }
                    .map { time(it.str("startDate")) to time(it.str("endDate")) }.filter { (_, end) -> end > now }
                val (start, end) = (free("promotionalOffers") + free("upcomingPromotionalOffers")).minByOrNull { it.first } ?: return@mapNotNull null
                val bundle = e.arr("categories").any { it.str("path") == "bundles" } || e.str("offerType") == "BUNDLE"
                val pages = e.obj("catalogNs").arr("mappings") + e.arr("offerMappings")
                val home = pages.firstOrNull { it.str("pageType") == "productHome" }
                // announced surprise games have the text "[]" for a slug
                val slug = listOf(home.str("pageSlug"), pages.firstOrNull().str("pageSlug"), e.str("productSlug"), e.str("urlSlug"))
                    .map { it.orEmpty().trim('/').substringBefore('/') }.firstOrNull { SLUG.matches(it) }.orEmpty()
                val price = e.path("price", "totalPrice", "fmtPrice").str("originalPrice").orEmpty()
                Offer(
                    id = "${e.str("namespace")}:${e.str("id")}", title = e.str("title").orEmpty().trim(),
                    image = image(e, "OfferImageWide", "featuredMedia", "DieselStoreFrontWide", "Thumbnail"), price = if (price == "0") "" else price,
                    url = "https://store.epicgames.com/en-US/" + (if (slug.isEmpty()) "free-games" else "${if (bundle) "bundles" else "p"}/$slug") + "?lang=en-US",
                    start = start, end = end,
                    // without a home page of its own the namespace is one that Epic's holiday giveaways share: owning
                    // last year's gift would look like owning this one
                    key = if (home == null || bundle || e.str("offerType") in setOf("DLC", "ADD_ON")) "" else e.str("namespace").orEmpty(),
                )
            }.distinctBy { it.id }.sortedWith(compareBy({ it.start > now }, { it.start }, { it.title }))
        }
    }
}
