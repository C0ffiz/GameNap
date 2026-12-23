package io.github.c0ffiz.gamenap.core.twitch

import io.github.c0ffiz.gamenap.core.*
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import java.time.Duration
import java.time.Instant

/** Twitch reports at most this many "guessed" minutes before we distrust a drop (see [Drop.bump]). */
const val MAX_EXTRA_MINUTES = 15

/** What the drops model needs from the engine; a tiny interface so the rules can be unit-tested. */
interface MinerRules {
    val settings: TwitchSettings
    fun now(): Instant
}

private fun time(element: JsonElement?, key: String): Instant = Instant.parse(element.str(key)!!)
private val DIMENSIONS = Regex("""-\d+x\d+(?=\.(?:jpg|png|gif)$)""", RegexOption.IGNORE_CASE)

class Game(val id: Long, val name: String, slug: String?) {
    val slug: String = slug ?: name.lowercase().replace("'", "").replace(Regex("""[^\p{L}\p{N}_]+"""), "-").trim('-')
    val isSpecialEvents get() = id == 509663L

    override fun equals(other: Any?) = other is Game && other.id == id
    override fun hashCode() = id.hashCode()
    override fun toString() = name

    companion object {
        fun of(data: JsonObject?) = data?.let { Game(it.long("id")!!, it.str("displayName") ?: it.str("name")!!, it.str("slug")) }
    }
}

class Benefit(data: JsonObject) {
    val id = data.str("id")!!
    val name = data.str("name") ?: "?"
    val image = data.str("imageAssetURL") ?: ""
    val isBadgeOrEmote = data.str("distributionType") in setOf("BADGE", "EMOTE")
}

class Drop(val campaign: Campaign, data: JsonObject, claimedBenefits: Map<String, Instant?>) {
    val id = data.str("id")!!
    val name = data.str("name") ?: ""
    val benefits = data.arr("benefitEdges").mapNotNull { it.obj("benefit")?.let(::Benefit) }
    val startsAt = time(data, "startAt")
    val endsAt = time(data, "endAt")
    val requiredMinutes = data.int("requiredMinutesWatched") ?: 0
    private val preconditions = data.arr("preconditionDrops").mapNotNull { it.str("id") }
    val preconditionIds get() = preconditions

    var claimId: String? = null
    var isClaimed = false
        private set
    var realMinutes = 0
        private set
    var extraMinutes = 0
        private set

    init {
        val self = data.obj("self")
        if (self != null) {
            claimId = self.str("dropInstanceID")
            isClaimed = self.bool("isClaimed") ?: false
            realMinutes = self.int("currentMinutesWatched") ?: 0
        } else {
            // not in the inventory: it was claimed if its rewards were awarded during the drop's window
            val awarded = benefits.filter { it.id in claimedBenefits }.map { claimedBenefits[it.id] }
            isClaimed = awarded.isNotEmpty() && awarded.all { it == null || (it >= startsAt && it < endsAt) }
        }
        if (isClaimed) realMinutes = requiredMinutes
    }

    private val rules get() = campaign.rules
    val rewards get() = benefits.joinToString { it.name }.ifEmpty { name }
    val minutes get() = realMinutes + extraMinutes
    val remaining get() = requiredMinutes - minutes
    val progress get() = if (requiredMinutes <= 0 || minutes <= 0) 0.0 else minOf(1.0, minutes.toDouble() / requiredMinutes)
    private val parents get() = preconditions.mapNotNull { campaign.drop(it) }
    val totalRemaining: Int get() = remaining + (parents.maxOfOrNull { it.totalRemaining } ?: 0)

    /** Minutes left in the campaign per minute still needed: lower = more urgent. */
    val availability: Double
        get() {
            val now = rules.now()
            return if (requiredMinutes > 0 && totalRemaining > 0 && now < endsAt)
                Duration.between(now, endsAt).seconds / 60.0 / totalRemaining else Double.POSITIVE_INFINITY
        }

    private fun earnConditions() = parents.all { it.isClaimed } && !isClaimed &&
        (benefits.isNotEmpty() || id in campaign.preconditionChain()) &&
        requiredMinutes > 0 && extraMinutes < MAX_EXTRA_MINUTES

    fun canEarnNow() = rules.now().let { earnConditions() && startsAt <= it && it < endsAt }
    fun canEarnBefore(stamp: Instant) = earnConditions() && endsAt > rules.now() && startsAt < stamp
    fun canEarn(channel: Channel? = null) = canEarnNow() && campaign.matches(channel)
    val canClaim get() = claimId != null && !isClaimed && rules.now() < campaign.endsAt.plus(Duration.ofHours(24))

    fun setMinutes(value: Int): Boolean {
        val new = value.coerceIn(0, requiredMinutes)
        if (new == realMinutes && extraMinutes == 0) return false
        realMinutes = new
        extraMinutes = 0
        return true
    }

    /** Counts a guessed minute; true once the guess limit is reached. */
    fun bump(channel: Channel): Boolean {
        if (!canEarn(channel)) return false
        extraMinutes++
        return extraMinutes >= MAX_EXTRA_MINUTES
    }

    fun markClaimed() {
        isClaimed = true
        realMinutes = requiredMinutes
        extraMinutes = 0
    }
}

class Campaign(val rules: MinerRules, data: JsonObject, claimedBenefits: Map<String, Instant?>) {
    val id = data.str("id")!!
    val name = data.str("name") ?: ""
    val game = Game.of(data.obj("game"))!!
    val linked = data.obj("self").bool("isAccountConnected") ?: false
    val linkUrl = data.str("accountLinkURL") ?: ""
    val image = (data.obj("game").str("boxArtURL") ?: "").replace(DIMENSIONS, "")
    val startsAt = time(data, "startAt")
    val endsAt = time(data, "endAt")
    private val valid = data.str("status") != "EXPIRED"
    val allowedChannels: List<Channel> = data.obj("allow").let { allow ->
        if (allow.bool("isEnabled") == false) emptyList()
        else allow.arr("channels").map { Channel(it.long("id")!!, it.str("name")!!, it.str("displayName"), aclBased = true) }
    }
    private val allowedIds = allowedChannels.mapTo(HashSet()) { it.id }
    val drops: List<Drop> = data.arr("timeBasedDrops").map { Drop(this, it as JsonObject, claimedBenefits) }
    private val byId = drops.associateBy { it.id }

    fun drop(id: String) = byId[id]
    fun preconditionChain(): Set<String> = drops.filter { !it.isClaimed }.flatMapTo(HashSet()) { it.preconditionIds }

    val active get() = rules.now().let { valid && startsAt <= it && it < endsAt }
    val upcoming get() = valid && rules.now() < startsAt
    val expired get() = !valid || endsAt <= rules.now()
    val hasBadgeOrEmote = drops.any { d -> d.benefits.any { it.isBadgeOrEmote } }
    val eligible get() = if (hasBadgeOrEmote) rules.settings.badges else linked || rules.settings.unlinked
    val paused get() = id in rules.settings.pausedCampaigns
    val finished get() = drops.all { it.isClaimed || it.requiredMinutes <= 0 }
    val claimed get() = drops.count { it.isClaimed }
    val availability get() = drops.minOfOrNull { it.availability } ?: Double.POSITIVE_INFINITY
    val progress get() = if (drops.isEmpty()) 0.0 else drops.sumOf { it.progress } / drops.size
    val firstDrop get() = drops.filter { it.canEarn() }.minByOrNull { it.remaining }
    val timeTriggers get() = (listOf(startsAt, endsAt) + drops.flatMap { listOf(it.startsAt, it.endsAt) }).toSet()

    /** True if this campaign is running for us and [channel] (when given) is one of its streams. */
    fun matches(channel: Channel?, ignoreGame: Boolean = false): Boolean =
        eligible && active && (channel == null ||
            (allowedIds.isEmpty() || channel.id in allowedIds) &&
            (ignoreGame || channel.game == game || game.isSpecialEvents))

    fun canEarn(channel: Channel? = null, ignoreGame: Boolean = false) =
        matches(channel, ignoreGame) && drops.any { it.canEarnNow() }

    fun canEarnBefore(stamp: Instant) = eligible && valid && endsAt > rules.now() && startsAt < stamp &&
        drops.any { it.canEarnBefore(stamp) }

    /** Twitch reported [delta] more minutes on one drop: every drop being earned in this campaign advances. */
    fun advance(delta: Int) {
        if (delta != 0) drops.filter { it.canEarn() }.forEach { it.setMinutes(it.realMinutes + delta) }
    }
}

class Stream(val broadcastId: Long, val game: Game?, var viewers: Int, val title: String, var dropsEnabled: Boolean) {
    var url: String? = null
}

class Channel(val id: Long, val login: String, var displayName: String?, val aclBased: Boolean = false) {
    var stream: Stream? = null
    val name get() = displayName ?: login
    val online get() = stream != null
    val game get() = stream?.game
    val viewers get() = stream?.viewers ?: -1

    override fun equals(other: Any?) = other is Channel && other.id == id
    override fun hashCode() = id.hashCode()
}
