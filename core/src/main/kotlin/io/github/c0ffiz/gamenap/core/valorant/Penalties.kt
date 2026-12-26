package io.github.c0ffiz.gamenap.core.valorant

import io.github.c0ffiz.gamenap.core.*
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import java.time.Instant

/** What Riot holds against the account right now. */
@Serializable
data class Penalty(
    val id: String, /** ban (the whole game), queue (some modes), premier, delay, rr, xp, warning, riot or other: what it does. */ val kind: String,
    /** Riot's name for the reason, as it comes; empty if it doesn't say. */
    val why: String,
    /** When it is over; 0: it doesn't say (it may count [games]). */
    val ends: Long, val games: Int = 0, val automatic: Boolean = false, val since: Long = 0,
    /** The modes it is about; empty: it doesn't say. */
    val queues: List<String> = emptyList(),
    /** 0: kept by a test version that called every restriction of Riot's a suspension. */
    val format: Int = 0,
) {
    /** The account can't play, or not everything; being out of Premier alone keeps nobody from playing. */
    val blocks get() = kind == "ban" || kind == "queue"
    fun permanent(now: Long) = ends > now + 5 * 365 * 86_400_000L
    fun active(now: Long) = ends > now || ends == 0L
}

internal object Penalties {
    const val PATH = "/restrictions/v3/penalties"

    /** The effects Riot may fill in, from the worst: a penalty is the first it has. */
    private val EFFECTS = listOf(
        "GameBanEffect" to "ban", "QueueRestrictionEffect" to "queue", "RiotRestrictionEffect" to "riot", "PremierRestrictionEffect" to "premier",
        "QueueDelayEffect" to "delay", "RankedRatingPenaltyEffect" to "rr", "XPMultiplierEffect" to "xp", "WarningEffect" to "warning",
    )

    /** The ones that count now, the worst first. */
    fun parse(answer: JsonElement, now: Long) = all(answer, now).filter { it.active(now) }.sortedBy { p -> EFFECTS.indexOfFirst { it.second == p.kind }.let { if (it < 0) 99 else it } }

    /** Riot also lists what is already over, for a while. */
    fun all(answer: JsonElement, now: Long): List<Penalty> {
        val reasons = answer.arr("Infractions").associate { it.str("ID") to it.str("Name").orEmpty() }
        return answer.arr("Penalties").map { p ->
            val effect = EFFECTS.firstOrNull { (field, _) -> p.obj(field) != null }
            val queues = effect?.let { queues(p.obj(it.first)) }.orEmpty()
            // a restriction that names its modes isn't about the whole game, whatever Riot calls it
            val kind = when { effect == null -> "other"; effect.second !in setOf("ban", "queue") || queues.isEmpty() -> effect.second; queues == listOf("premier") -> "premier"; else -> "queue" }
            val ends = runCatching { Instant.parse(p.str("Expiry")).toEpochMilli() }.getOrDefault(0).coerceAtLeast(0) // year 1: none
            Penalty(
                p.str("ID").orEmpty(), kind, reasons[p.str("InfractionID")].orEmpty(),
                ends, p.int("GamesRemaining") ?: 0, p.bool("IsAutomatedDetection") == true, p.long("IssuingGameStartUnixMillis") ?: now, queues, format = 1,
            )
        }
    }

    private val QUEUES = setOf("competitive", "unrated", "swiftplay", "spikerush", "deathmatch", "hurm", "ggteam", "onefa", "snowball", "premier", "skirmish2v2", "custom")

    /** Every mode named anywhere inside an effect: how Riot writes it isn't documented. */
    private fun queues(effect: JsonElement?): List<String> = when (effect) {
        is JsonObject -> effect.entries.flatMap { (key, value) -> queues(value) + listOfNotNull(key.lowercase().takeIf { it in QUEUES }) }
        is kotlinx.serialization.json.JsonArray -> effect.flatMap(::queues)
        is kotlinx.serialization.json.JsonPrimitive -> listOfNotNull(effect.content.lowercase().takeIf { it in QUEUES })
        null -> emptyList()
    }.distinct()

    /** The fields of the effects and the modes in them, without other values: nobody has written down what is inside. */
    fun shape(answer: JsonElement): String = answer.arr("Penalties").joinToString("; ") { p ->
        (p as JsonObject).entries.filter { it.key.endsWith("Effect") && it.value is JsonObject }.joinToString { (name, effect) -> "$name(${(effect as JsonObject).keys.joinToString()})${queues(effect).joinToString("") { " $it" }}" }
    }
}
