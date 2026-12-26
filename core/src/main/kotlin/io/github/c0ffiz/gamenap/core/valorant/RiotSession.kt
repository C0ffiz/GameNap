package io.github.c0ffiz.gamenap.core.valorant

import io.github.c0ffiz.gamenap.core.*
import io.github.c0ffiz.gamenap.core.stores.Pages
import io.github.c0ffiz.gamenap.core.stores.SignedOut
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import okio.ByteString.Companion.decodeBase64
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory
import java.net.URLDecoder

class RiotEndpoints(
    val auth: String = "https://auth.riotgames.com",
    val entitlements: String = "https://entitlements.auth.riotgames.com",
    val geo: String = "https://riot-geo.pas.si.riotgames.com",
    val catalog: String = "https://valorant-api.com/v1",
    val playerData: (shard: String) -> String = { "https://pd.$it.a.pvp.net" },
    /** Riot's other servers, by name. */
    val server: (name: String) -> String = { "https://$it" },
    /** A connection to the chat; the certificate must be of that very server, or anybody could ask for the token. */
    val chat: (server: String, port: Int) -> Socket = { server, port ->
        val plain = Socket()
        try {
            plain.connect(InetSocketAddress(server, port), 15_000)
            (SSLSocketFactory.getDefault() as SSLSocketFactory).createSocket(plain, server, port, true).also { s ->
                (s as SSLSocket).sslParameters = s.sslParameters.apply { endpointIdentificationAlgorithm = "HTTPS" }
                s.startHandshake()
            }
        } catch (e: Exception) {
            plain.close(); throw e
        }
    },
)

/**
 * A Riot account, signed in on Riot's own page. The access token lasts an hour and stays in memory; a new one
 * comes from the cookies that page left in the WebView ("stay signed in"). How it works was learned from
 * ValoStax (MIT, github.com/sapph1rer/ValoStax) and valorant-api-docs (MIT).
 */
internal class RiotSession(private val host: Host, private val pages: Pages?, val urls: RiotEndpoints, private val clientVersion: suspend () -> String) {
    private val turn = Mutex()
    private var access: String? = null
    private var entitlement = ""
    private var until = 0L

    val signedIn get() = host.secrets.get("riot.id") != null
    val puuid get() = host.secrets.get("riot.id").orEmpty()
    val region get() = host.secrets.get("riot.region").orEmpty()
    private val shard get() = if (region in setOf("br", "latam")) "na" else region

    /** The address that ends on `…/opt_in#access_token=…`; [Triple] of name, tag and region once it did. */
    suspend fun start(url: String): Triple<String, String, String>? {
        val answer = fragment(url) ?: return null
        turn.withLock { accept(answer) }
        val me = authorized("GET", "${urls.auth}/userinfo")
        val geo = authorized("PUT", "${urls.geo}/pas/v1/product/valorant", obj("id_token" to answer["id_token"]).toString())
        val region = geo.obj("affinities").str("live") ?: throw IOException("no region for this account")
        host.secrets.set("riot.region", region)
        host.secrets.set("riot.id", me.str("sub") ?: throw IOException("no player id"))
        val account = me.obj("acct")
        return Triple(account.str("game_name").orEmpty(), account.str("tag_line").orEmpty(), region)
    }

    fun forget() {
        access = null; game = null
        host.secrets.set("riot.id", null)
        host.secrets.set("riot.region", null)
    }

    private suspend fun accept(answer: Map<String, String>) {
        access = answer.getValue("access_token")
        until = System.currentTimeMillis() + (answer["expires_in"]?.toLongOrNull() ?: 3600) * 1000
        entitlement = authorized("POST", "${urls.entitlements}/api/token/v1", "{}").str("entitlements_token") ?: throw IOException("no entitlement")
    }

    private suspend fun authorized(method: String, url: String, body: String? = null): JsonElement {
        val answer = host.http.request(method, url, mapOf("Authorization" to "Bearer $access"), body, maxTries = 3)
        if (!answer.ok) throw IOException("Riot sign-in: HTTP ${answer.status}")
        return json.parseToJsonElement(answer.body)
    }

    private suspend fun ready() = turn.withLock {
        if (!signedIn) throw SignedOut("not signed in")
        if (access != null && System.currentTimeMillis() < until - 3 * 60_000) return@withLock
        accept(renewOverHttp() ?: renewInPage())
    }

    /** What a browser does when it comes back to the page, without loading it. */
    private suspend fun renewOverHttp(login: String = LOGIN, home: String = HOME): Map<String, String>? {
        val cookies = pages?.cookies(urls.auth) ?: return null
        val answer = runCatching { host.http.request("GET", login, mapOf("Cookie" to cookies, "User-Agent" to BROWSER), maxTries = 2, followRedirects = false, base = urls.auth) }.getOrNull() ?: return null
        val found = fragment(answer.location.orEmpty(), home) ?: return null
        pages.keepCookies(urls.auth, answer.setCookies) // they are renewed too, or the session would end in a week
        return found
    }

    private suspend fun renewInPage(): Map<String, String> {
        val pages = pages ?: throw SignedOut("session expired")
        var found: Map<String, String>? = null
        var loginPage = 0
        pages.hidden { page ->
            page.open(urls.auth + LOGIN)
            for (i in 1..150) {
                val url = page.run("location.href")
                found = fragment(url)
                loginPage = if ("//authenticate." in url) loginPage + 1 else 0
                if (found != null || loginPage > 15) break
                delay(200)
            }
        }
        found?.let { return it }
        if (loginPage > 15) { forget(); throw SignedOut("session expired") }
        throw IOException("Riot didn't renew the session")
    }

    class ChatPass(val access: String, val pas: String, val affinity: String)

    /** What the chat server asks for: the account's token and one that says on which server its chat lives. */
    suspend fun chatPass(): ChatPass {
        ready()
        val token = access!!
        val answer = host.http.request("GET", "${urls.geo}/pas/v1/service/chat", mapOf("Authorization" to "Bearer $token", "X-Riot-Entitlements-JWT" to entitlement), maxTries = 3)
        if (!answer.ok) throw IOException("HTTP ${answer.status} from the chat's sign-in")
        val pas = answer.body.trim().trim('"')
        val claims = pas.split('.').getOrNull(1)?.replace('-', '+')?.replace('_', '/')?.decodeBase64()?.utf8()?.let { runCatching { json.parseToJsonElement(it) }.getOrNull() }
        return ChatPass(token, pas, claims.str("affinity") ?: throw IOException("the chat's sign-in says no server"))
    }

    private class GamePass(val access: String, val entitlement: String, val until: Long)
    private var game: GamePass? = null

    /**
     * The game's settings answer only to Riot's own program, so the token for them is asked the way that program asks, with the
     * sign-in the account already has here. Only for an account whose owner allowed it.
     */
    private suspend fun gamePass(): GamePass? {
        game?.takeIf { System.currentTimeMillis() < it.until }?.let { return it }
        ready()
        val found = turn.withLock { renewOverHttp(GAME_LOGIN, GAME_HOME) } ?: return null
        val token = found.getValue("access_token")
        val answer = host.http.request("POST", "${urls.entitlements}/api/token/v1", mapOf("Authorization" to "Bearer $token"), "{}", maxTries = 2)
        val pass = runCatching { json.parseToJsonElement(answer.body).str("entitlements_token") }.getOrNull() ?: throw IOException("HTTP ${answer.status}: no entitlement")
        return GamePass(token, pass, System.currentTimeMillis() + minOf(found["expires_in"]?.toLongOrNull() ?: 3600, 3600) * 1000 - 5 * 60_000).also { game = it }
    }

    /** A request to the game's settings; null: Riot wants the account to sign in again. */
    suspend fun settings(method: String, path: String, body: String? = null): HttpResponse? {
        for (again in listOf(true, false)) {
            val kept = game
            val pass = gamePass() ?: return null
            val headers = mapOf("Authorization" to "Bearer ${pass.access}", "X-Riot-Entitlements-JWT" to pass.entitlement, "X-Riot-ClientPlatform" to PLATFORM, "X-Riot-ClientVersion" to clientVersion())
            val answer = host.http.request(method, urls.server(GameSettings.SERVER) + path, headers, body, maxTries = 3, once = method != "GET")
            if (answer.status !in 400..403) return answer
            game = null
            // a pass from before may have died with another sign-in; a refusal of a new one is Riot's word
            if (!again || pass !== kept) return answer
        }
        return null
    }

    /** One of Riot's player endpoints; [path] may use `{me}`. */
    suspend fun call(method: String, path: String, body: String? = null, once: Boolean = false): JsonElement = ask(method, { urls.playerData(shard) }, path, body, once)

    /** The same on another of Riot's servers; [server] may use `{region}`, `{shard}` and `{cluster}`. */
    suspend fun at(method: String, server: String, path: String, body: String? = null): JsonElement = ask(method, { address(server) }, path, body, once = method != "GET")

    private fun address(server: String) = urls.server(server.replace("{region}", region).replace("{shard}", shard).replace("{cluster}", CLUSTERS[shard] ?: "usw2"))

    private suspend fun ask(method: String, server: () -> String, path: String, body: String?, once: Boolean): JsonElement {
        for (again in listOf(true, false)) {
            ready()
            val used = access
            val headers = mapOf(
                "Authorization" to "Bearer $used", "X-Riot-Entitlements-JWT" to entitlement,
                "X-Riot-ClientPlatform" to PLATFORM, "X-Riot-ClientVersion" to clientVersion(),
            )
            val answer = host.http.request(method, server() + path.replace("{me}", puuid), headers, body, maxTries = 3, once = once)
            if (answer.ok) return if (answer.body.isBlank()) JsonNull else json.parseToJsonElement(answer.body)
            val code = runCatching { json.parseToJsonElement(answer.body).str("errorCode") }.getOrNull().orEmpty()
            if (again && (answer.status == 401 || code == "BAD_CLAIMS")) { if (access == used) access = null; continue } // unless somebody renewed it meanwhile
            throw IOException(if (code == "SCHEDULED_DOWNTIME") "maintenance" else "HTTP ${answer.status} $code from ${path.substringBefore('?').split('/').filter { it.isNotEmpty() && it != "{me}" }.take(3).joinToString("/")}")
        }
        throw IOException("not reached")
    }

    /**
     * For the self-test: how a server answers this account, with today's token or with one that asks for [more]
     * permissions (which is then thrown away). Only the status and the size, never what it says.
     */
    suspend fun probe(server: String, path: String, more: String? = null, method: String = "GET"): String {
        ready()
        var token = access
        var pass = entitlement
        if (more != null) {
            token = wider(more) ?: return "no token with more permissions"
            val answer = host.http.request("POST", "${urls.entitlements}/api/token/v1", mapOf("Authorization" to "Bearer $token"), "{}", maxTries = 2)
            pass = runCatching { json.parseToJsonElement(answer.body).str("entitlements_token") }.getOrNull() ?: return "no entitlement with more permissions"
        }
        val headers = mapOf("Authorization" to "Bearer $token", "X-Riot-Entitlements-JWT" to pass, "X-Riot-ClientPlatform" to PLATFORM, "X-Riot-ClientVersion" to clientVersion())
        val answer = host.http.request(method, address(server) + path.replace("{me}", puuid), headers, maxTries = 2)
        return "HTTP ${answer.status}, ${answer.body.length} characters"
    }

    private suspend fun wider(more: String) = turn.withLock { renewOverHttp(LOGIN + "%20" + more.replace(" ", "%20")) }?.get("access_token")

    /** Whether Riot tells who is banned to a token that asks for it: only how many restrictions and of which type. */
    suspend fun banned(more: String): String {
        ready()
        val answer = host.http.request("GET", "${urls.auth}/userinfo", mapOf("Authorization" to "Bearer ${wider(more) ?: return "no token with more permissions"}"), maxTries = 2)
        val ban = runCatching { json.parseToJsonElement(answer.body).obj("ban") }.getOrNull() ?: return "HTTP ${answer.status}, says nothing about bans"
        return ban.arr("restrictions").let { "${it.size} restrictions ${it.mapNotNull { r -> r.str("type") }}" }
    }

    companion object {
        private val CLUSTERS = mapOf("na" to "usw2", "eu" to "euc1", "ap" to "apse1", "kr" to "apne1")
        const val LOGIN = "/authorize?redirect_uri=https%3A%2F%2Fplayvalorant.com%2Fopt_in&client_id=play-valorant-web-prod&response_type=token%20id_token&nonce=1&scope=account%20openid"
        private const val HOME = "https://playvalorant.com/"
        private const val GAME_HOME = "http://localhost/redirect"
        private const val GAME_LOGIN = "/authorize?redirect_uri=http%3A%2F%2Flocalhost%2Fredirect&client_id=riot-client&response_type=token%20id_token&nonce=1&scope=account%20openid%20link%20ban%20lol_region"
        private const val BROWSER = "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/140.0.0.0 Mobile Safari/537.36"

        /** {"platformType":"PC",…}: Riot's store answers only to a platform it knows. */
        private const val PLATFORM = "ew0KCSJwbGF0Zm9ybVR5cGUiOiAiUEMiLA0KCSJwbGF0Zm9ybU9TIjogIldpbmRvd3MiLA0KCSJwbGF0Zm9ybU9TVmVyc2lvbiI6ICIxMC4wLjE5MDQyLjEuMjU2LjY0Yml0IiwNCgkicGxhdGZvcm1DaGlwc2V0IjogIlVua25vd24iDQp9"

        /** The tokens in the address Riot sends the browser back to; only from that address. */
        fun fragment(url: String, home: String = HOME): Map<String, String>? {
            if (!url.startsWith(home)) return null
            val values = url.substringAfter('#', "").split('&').associate { it.substringBefore('=') to URLDecoder.decode(it.substringAfter('=', ""), "UTF-8") }
            return values.takeIf { !it["access_token"].isNullOrEmpty() }
        }
    }
}
