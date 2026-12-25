package io.github.c0ffiz.gamenap.core.valorant

import io.github.c0ffiz.gamenap.core.*
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import java.time.Instant

/** What Riot holds against the account right now. */
@Serializable
data class Penalty(
    val id: String, /** ban, queue, delay, rr, premier, xp, warning or other: what it does. */ val kind: String,
    /** Riot's name for the reason, as it comes; empty if it doesn't say. */
    val why: String,
    /** When it is over; 0: it doesn't say (it may count [games]). */
    val ends: Long, val games: Int = 0, val automatic: Boolean = false, val since: Long = 0,
) {
    /** The account can't play, or not everything. */
    val blocks get() = kind == "ban" || kind == "queue"
    fun permanent(now: Long) = ends > now + 5 * 365 * 86_400_000L
    fun active(now: Long) = ends > now || ends == 0L
}

internal object Penalties {
    const val PATH = "/restrictions/v3/penalties"

    /** The effects Riot may fill in, from the worst: a penalty is the first it has. */
    private val EFFECTS = listOf(
        "GameBanEffect" to "ban", "RiotRestrictionEffect" to "ban", "QueueRestrictionEffect" to "queue", "PremierRestrictionEffect" to "premier",
        "QueueDelayEffect" to "delay", "RankedRatingPenaltyEffect" to "rr", "XPMultiplierEffect" to "xp", "WarningEffect" to "warning",
    )

    fun parse(answer: JsonElement, now: Long): List<Penalty> {
        val reasons = answer.arr("Infractions").associate { it.str("ID") to it.str("Name").orEmpty() }
        return answer.arr("Penalties").map { p ->
            val ends = runCatching { Instant.parse(p.str("Expiry")).toEpochMilli() }.getOrDefault(0).coerceAtLeast(0) // year 1: none
            Penalty(
                p.str("ID").orEmpty(), EFFECTS.firstOrNull { (field, _) -> p.obj(field) != null }?.second ?: "other", reasons[p.str("InfractionID")].orEmpty(),
                ends, p.int("GamesRemaining") ?: 0, p.bool("IsAutomatedDetection") == true, p.long("IssuingGameStartUnixMillis") ?: now,
            )
        }.filter { it.active(now) }.sortedBy { p -> EFFECTS.indexOfFirst { it.second == p.kind }.let { if (it < 0) 99 else it } }
    }

    /** The fields of the effects, without their values: nobody has written down what is inside them. */
    fun shape(answer: JsonElement): String = answer.arr("Penalties").joinToString("; ") { p ->
        (p as JsonObject).entries.filter { it.key.endsWith("Effect") && it.value is JsonObject }.joinToString { (name, effect) -> "$name(${(effect as JsonObject).keys.joinToString()})" }
    }
}
