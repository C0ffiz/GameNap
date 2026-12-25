package io.github.c0ffiz.gamenap.core.stores

import io.github.c0ffiz.gamenap.core.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import java.io.IOException

/**
 * A shop account's OAuth tokens. The refresh token is kept encrypted, the access token only in memory.
 * [request] sends a grant to the shop's token address; [accountField] names the account id in its answer.
 */
internal class Session(
    private val host: Host, private val shop: String, private val accountField: String, private val scheme: String = "Bearer",
    private val request: suspend (grant: Map<String, String>) -> HttpResponse,
) {
    private val turn = Mutex() // a refresh cancels the previous refresh token: never two at once
    private var access: String? = null
    private var accessUntil = 0L

    val signedIn get() = host.secrets.get("$shop.token") != null
    val account get() = host.secrets.get("$shop.id")
    val current get() = access

    fun forget() {
        access = null
        host.secrets.set("$shop.token", null)
        host.secrets.set("$shop.id", null)
    }

    suspend fun start(code: String): JsonObject = grant(mapOf("grant_type" to "authorization_code", "code" to code))

    private suspend fun grant(form: Map<String, String>): JsonObject {
        val answer = request(form)
        val data = runCatching { json.parseToJsonElement(answer.body) as JsonObject }.getOrNull()
        val refresh = data.str("refresh_token")
        if (!answer.ok || refresh == null) {
            val problem = (data.str("errorCode") ?: data.str("error")).orEmpty().substringAfterLast('.')
            // the answer is about the token, not about the network or a busy server
            if (form["grant_type"] == "refresh_token" && answer.status in 400..403 && problem.isNotEmpty()) { forget(); throw SignedOut("session expired: $problem") }
            throw IOException("sign-in: ${problem.ifEmpty { "HTTP ${answer.status}" }}")
        }
        host.secrets.set("$shop.token", refresh)
        host.secrets.set("$shop.id", data.str(accountField))
        access = data.str("access_token")
        accessUntil = System.currentTimeMillis() + (data.long("expires_in") ?: 3600) * 1000
        return data!!
    }

    private suspend fun access(): String = turn.withLock {
        if (access == null || System.currentTimeMillis() > accessUntil - 5 * 60_000) {
            grant(mapOf("grant_type" to "refresh_token", "refresh_token" to (host.secrets.get("$shop.token") ?: throw SignedOut("not signed in"))))
        }
        access!!
    }

    suspend fun get(url: String): JsonElement {
        for (again in listOf(true, false)) {
            val answer = host.http.request("GET", url, mapOf("Authorization" to "$scheme ${access()}"), maxTries = 4)
            // GOG sends an invalid session to its sign-in page instead of answering 401
            val refused = answer.status == 401 || answer.ok && answer.body.trimStart().startsWith("<")
            if (refused && again) { access = null; continue }
            if (refused) throw IOException("the shop doesn't accept the session")
            if (!answer.ok) throw IOException("HTTP ${answer.status} from ${url.substringAfter("//").substringBefore('/')}")
            return json.parseToJsonElement(answer.body)
        }
        throw IOException("not reached")
    }
}
