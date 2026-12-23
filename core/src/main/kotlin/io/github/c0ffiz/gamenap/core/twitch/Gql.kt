package io.github.c0ffiz.gamenap.core.twitch

import io.github.c0ffiz.gamenap.core.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import java.security.SecureRandom
import kotlin.math.max

class LoginRequired(message: String) : Exception(message)
class GqlError(message: String) : Exception(message)

/**
 * The Twitch Android app identity. Don't change it: its tokens are the only ones that can list
 * drop campaigns (SMARTBOX gets `dropCampaigns: null`, WEB fails the integrity check).
 */
object TwitchClient {
    const val ID = "kd1unb4b3q4t58fwlpcbzcbnm76a8fp"
    const val URL = "https://www.twitch.tv"
    val userAgent = listOf(
        "Dalvik/2.1.0 (Linux; U; Android 16; SM-S911B Build/TP1A.220624.014)",
        "Dalvik/2.1.0 (Linux; U; Android 16; SM-S938B Build/BP2A.250605.031)",
        "Dalvik/2.1.0 (Linux; U; Android 15; SM-G990B Build/AP3A.240905.015.A2)",
        "Dalvik/2.1.0 (Linux; U; Android 15; SM-A566E Build/AP3A.240905.015.A2)",
    ).random() + " tv.twitch.android.app/31.8.0/3108006"
}

/**
 * Persisted queries. The hashes drift when Twitch ships a new site: compare with upstream
 * DevilXD/TwitchDropsMiner `constants.py` when "PersistedQueryNotFound" shows up in the log.
 */
enum class Op(val operation: String, val hash: String, val defaults: JsonObject = obj()) {
    StreamInfo("VideoPlayerStreamInfoOverlayChannel", "198492e0857f6aedead9665c81c5a06d67b25b58034649687124083ff288597d"),
    ClaimDrop("DropsPage_ClaimDropRewards", "a455deea71bdc9015b78eb49f4acfbce8baa7ccbedd28e549bb025bd0f751930"),
    Inventory("Inventory", "8337eb8541b314040b0edde0c09c5c7a2783ba1960aa9edfbf3bac16d0fec404", obj("fetchRewardCampaigns" to false)),
    CurrentDrop("DropCurrentSessionContext", "4d06b702d25d652afb9ef835d2a550031f1cf762b193523a92166f40ea3d142b", obj("channelLogin" to "")),
    Campaigns("ViewerDropsDashboard", "c16bb890cc8ce7647a96ee69cd313d423a378a3dedadf630a1017cde18975feb", obj("fetchRewardCampaigns" to false)),
    CampaignDetails("DropCampaignDetails", "039277bf98f3130929262cc7c6efd9c141ca3749cb6dca442fc8ead9a53f77c1"),
    PlaybackToken(
        "PlaybackAccessToken", "ed230aa1e33e07eebb8928504583da78a5173989fadfb1ac94be06a04f3cdbe9",
        obj("isLive" to true, "isVod" to false, "platform" to "web", "playerType" to "site", "vodID" to ""),
    ),
    GameDirectory(
        "DirectoryPage_Game", "86bcceb4e8b1a51256ff8eed8bd8aae4acacf80d737efe904f84f3aeadf8cafd",
        obj(
            "limit" to 20, "imageWidth" to 50, "includeCostreaming" to false, "sortTypeIsRecency" to false,
            "options" to obj(
                "broadcasterLanguages" to emptyList<String>(), "freeformTags" to null,
                "includeRestricted" to listOf("SUB_ONLY_LIVE"), "recommendationsContext" to obj("platform" to "web"),
                "sort" to "RELEVANCE", "systemFilters" to listOf("DROPS_ENABLED"), "tags" to emptyList<String>(),
                "requestID" to "JIRA-VXP-2397",
            ),
        ),
    ),
    DeleteNotification("OnsiteNotifications_DeleteNotification", "13d463c831f28ffe17dccf55b3148ed8b3edbbd0ebadd56352f1ff0160616816");

    operator fun invoke(vararg vars: Pair<String, Any?>): JsonObject = obj(
        "operationName" to operation,
        "extensions" to obj("persistedQuery" to obj("version" to 1, "sha256Hash" to hash)),
        "variables" to defaults.merge(obj(*vars)),
    )
}

class Gql(private val http: Http, private val log: Log, private val baseUrl: String, private val token: () -> String?) {
    val sessionId = hex(16)
    var deviceId = hex(32)
    private val gate = Mutex()
    private val recent = ArrayDeque<Long>()

    fun headers(): Map<String, String> = mapOf(
        "Accept" to "*/*", "Accept-Language" to "en-US", "Cache-Control" to "no-cache", "Pragma" to "no-cache",
        "Client-Id" to TwitchClient.ID, "User-Agent" to TwitchClient.userAgent,
        "Client-Session-Id" to sessionId, "X-Device-Id" to deviceId,
        "Origin" to TwitchClient.URL, "Referer" to TwitchClient.URL,
        "Authorization" to "OAuth ${token().orEmpty()}",
    )

    /** At most 5 requests per second, like the desktop miner. */
    private suspend fun throttle() = gate.withLock {
        if (recent.size >= 5) {
            val wait = recent.removeFirst() + 1000 - System.currentTimeMillis()
            if (wait > 0) delay(wait)
        }
        recent.addLast(System.currentTimeMillis())
    }

    suspend fun one(op: JsonObject): JsonObject = send(op) as JsonObject
    suspend fun many(ops: List<JsonObject>): List<JsonObject> =
        if (ops.isEmpty()) emptyList() else (send(JsonArray(ops)) as JsonArray).map { it as JsonObject }

    private suspend fun send(payload: JsonElement): JsonElement {
        val backoff = Backoff(60.0)
        var singleRetry = true
        repeat(8) {
            throttle()
            val answer = http.request("POST", "$baseUrl/gql", headers(), payload.toString())
            if (answer.status == 401) throw LoginRequired("Twitch rejected the session")
            val parsed = runCatching { json.parseToJsonElement(answer.body) }.getOrNull()
                ?.takeIf { it is JsonObject || it is JsonArray }
            var retry = parsed == null
            var minWait = 0L
            var result = parsed
            val items = (parsed as? JsonArray) ?: listOfNotNull(parsed)
            val fixed = items.map { item ->
                val errors = item.arr("errors")
                if (errors.isEmpty()) return@map item
                val messages = errors.map { it.str("message").orEmpty() }
                when {
                    singleRetry && messages.any { it == "service error" || it == "PersistedQueryNotFound" } -> {
                        log.warn("twitch", "${item.obj("extensions").str("operationName")}: ${messages.first()}, retrying once")
                        singleRetry = false; retry = true; minWait = 5000; item
                    }
                    messages.any { it in TRANSIENT } -> { retry = true; item }
                    // partial answer: null out the failed key and use the rest
                    messages.all { it == "server error" } && item.obj("data") != null ->
                        errors.fold(item as JsonObject) { acc, e -> acc.nullAt(e.arr("path").map { p -> p.toString().trim('"') }) }
                    else -> throw GqlError(messages.joinToString())
                }
            }
            if (!retry) {
                result = if (parsed is JsonArray) JsonArray(fixed) else fixed.first()
                return result
            }
            delay(max(minWait, backoff.nextMillis()))
        }
        throw GqlError("no valid answer after 8 tries")
    }

    private fun JsonObject.nullAt(path: List<String>): JsonObject {
        fun walk(e: JsonElement?, keys: List<String>): JsonElement = when {
            keys.isEmpty() -> JsonNull
            e is JsonObject && keys[0] in e -> JsonObject(e + (keys[0] to walk(e[keys[0]], keys.drop(1))))
            e is JsonArray && keys[0].toIntOrNull() in e.indices ->
                JsonArray(e.mapIndexed { i, v -> if (i == keys[0].toInt()) walk(v, keys.drop(1)) else v })
            else -> e ?: JsonNull
        }
        return JsonObject(this + ("data" to walk(this["data"], path)))
    }

    companion object {
        private val TRANSIENT = setOf("service timeout", "request cancelled", "service unavailable", "context deadline exceeded")
        private val random = SecureRandom()
        fun hex(n: Int) = (1..n).map { "0123456789abcdef"[random.nextInt(16)] }.joinToString("")
    }
}
