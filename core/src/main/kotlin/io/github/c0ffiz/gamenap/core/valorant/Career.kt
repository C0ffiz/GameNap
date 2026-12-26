package io.github.c0ffiz.gamenap.core.valorant

import io.github.c0ffiz.gamenap.core.*
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

/** One act of ranked play; [byTier]: wins at each rank, which the act's triangle is made of. */
@Serializable data class Act(val name: String, val start: Long, val tier: Int, val rr: Int, val wins: Int, val games: Int, val byTier: Map<Int, Int>, val place: Int = 0)
@Serializable data class RankState(val tier: Int, val rr: Int, val peak: Int, val peakSeason: String, val wins: Int, val games: Int, /** Rank × 100 + RR after each game, oldest first. */ val points: List<Int> = emptyList(), /** Newest first. */ val acts: List<Act> = emptyList())
@Serializable data class Played(
    val id: String, val queue: String, val map: String, val agent: String, val won: Boolean, val us: Int, val them: Int, val teams: Boolean,
    val kills: Int, val deaths: Int, val assists: Int, val score: Int, val headshots: Int, val start: Long, val rr: Int? = null,
    /** Only what the ranked updates say (map, date, RR): Riot gave no details of this one. */
    val partial: Boolean = false,
    /** What was kept of the match: the ones from before [NOW] are read again while Riot still has them. */
    val format: Int = 1,
    val rounds: Int = 0, val minutes: Int = 0, val damage: Int = 0, val hits: Int = 0, val heads: Int = 0, val firsts: Int = 0, val firstDeaths: Int = 0,
    /** Kills with each weapon, by its id; abilities, the spike and falls have names of their own. */
    val guns: Map<String, Int> = emptyMap(),
    /** Best round. */
    val multi: Int = 0, val party: Int = 1,
) {
    val draw get() = teams && !won && us == them
    companion object { const val NOW = 2 }
}

/** What a match says about its players: pure functions over Riot's match details. */
internal object Career {
    private const val ASCENDANT = 1_655_800_000_000L // 2022-06-21

    fun rank(mmr: JsonElement, updates: List<JsonElement>, data: CatalogData): RankState {
        val last = mmr.obj("LatestCompetitiveUpdate")
        val seasons = mmr.path("QueueSkills", "competitive").obj("SeasonalInfoBySeasonID").orEmpty()
        val acts = seasons.mapNotNull { (id, info) ->
            val season = data.seasons[id]
            // Ascendant came in June 2022 below Immortal: older seasons number the ranks above it three lower
            fun today(tier: Int) = if (tier >= 21 && season != null && season.start in 1..ASCENDANT) tier + 3 else tier
            val byTier = info.obj("WinsByTier").orEmpty().entries.mapNotNull { (tier, n) -> tier.toIntOrNull()?.takeIf { it > 2 }?.let { today(it) to (n.toString().toIntOrNull() ?: 0) } }.toMap()
            Act(season?.name.orEmpty(), season?.start ?: 0, today(info.int("CompetitiveTier") ?: 0), info.int("RankedRating") ?: 0, info.int("NumberOfWins") ?: 0, info.int("NumberOfGames") ?: 0, byTier, info.int("LeaderboardRank") ?: 0)
                .takeIf { it.games > 0 || byTier.isNotEmpty() }
        }.sortedByDescending { it.start }
        val best = acts.maxByOrNull { it.byTier.keys.maxOrNull() ?: 0 }
        val peak = best?.byTier?.keys?.maxOrNull() ?: 0
        val current = seasons[last.str("SeasonID")]
        return RankState(
            tier = last.int("TierAfterUpdate") ?: 0, rr = last.int("RankedRatingAfterUpdate") ?: 0, peak = maxOf(peak, last.int("TierAfterUpdate") ?: 0), peakSeason = if (peak > 0) best!!.name else "",
            wins = current.int("NumberOfWins") ?: 0, games = current.int("NumberOfGames") ?: 0,
            points = updates.asReversed().mapNotNull { u -> u.int("TierAfterUpdate")?.takeIf { it > 2 }?.let { it * 100 + (u.int("RankedRatingAfterUpdate") ?: 0) } }, acts = acts,
        )
    }

    /** Per player: headshots, all hits and damage, which exist only round by round. */
    private fun shots(match: JsonElement): Map<String, IntArray> {
        val all = HashMap<String, IntArray>()
        for (round in match.arr("roundResults")) for (p in round.arr("playerStats")) for (d in p.arr("damage")) {
            val s = all.getOrPut(p.str("subject").orEmpty()) { IntArray(3) }
            s[0] += d.int("headshots") ?: 0
            s[1] += (d.int("headshots") ?: 0) + (d.int("bodyshots") ?: 0) + (d.int("legshots") ?: 0)
            s[2] += d.int("damage") ?: 0
        }
        return all
    }

    private fun percent(part: Int, of: Int) = if (of == 0) 0 else (part * 100.0 / of + .5).toInt()

    /** With what: a weapon's id, or `ability`, `spike`, `fall`, `melee`. */
    private fun means(kill: JsonElement): String {
        val how = kill.obj("finishingDamage")
        val item = how.str("damageItem").orEmpty().lowercase()
        return when (how.str("damageType")) { "Weapon" -> item; "Ability" -> "ability"; "Bomb" -> "spike"; "Fall" -> "fall"; "Melee" -> "melee"; else -> item.takeIf { '-' in it }.orEmpty() }
    }

    private fun kills(match: JsonElement) = match.arr("kills").sortedWith(compareBy({ it.int("round") ?: 0 }, { it.int("roundTime") ?: 0 }))
    /** Falls and the spike count as the victim's own doing. */
    private fun real(kill: JsonElement) = kill.str("killer").orEmpty().isNotEmpty() && kill.str("killer") != kill.str("victim")

    fun played(match: JsonElement, me: String): Played? {
        val info = match.obj("matchInfo")
        val player = match.arr("players").firstOrNull { it.str("subject") == me } ?: return null
        val mine = match.arr("teams").firstOrNull { it.str("teamId") == player.str("teamId") }
        val other = match.arr("teams").firstOrNull { it.str("teamId") != player.str("teamId") }
        val stats = player.obj("stats")
        val hits = shots(match)[me] ?: IntArray(3)
        val rounds = match.arr("roundResults").size.coerceAtLeast(1)
        // deathmatch puts every player in a team of their own
        val teams = match.arr("teams").size == 2
        val all = kills(match)
        val own = all.filter { it.str("killer") == me && real(it) }
        val opening = if (teams) all.filter(::real).groupBy { it.int("round") }.values.map { it.first() } else emptyList()
        return Played(
            info.str("matchId") ?: return null, info.str("queueID").orEmpty(), info.str("mapId").orEmpty(), player.str("characterId").orEmpty().lowercase(), mine.bool("won") == true,
            mine.int("roundsWon") ?: 0, other.int("roundsWon") ?: 0, teams, stats.int("kills") ?: 0, stats.int("deaths") ?: 0, stats.int("assists") ?: 0,
            (stats.int("score") ?: 0) / rounds, percent(hits[0], hits[1]), info.long("gameStartMillis") ?: 0,
            format = Played.NOW, rounds = rounds, minutes = ((info.long("gameLengthMillis") ?: 0) / 60_000).toInt(), damage = hits[2], hits = hits[1], heads = hits[0],
            firsts = opening.count { it.str("killer") == me }, firstDeaths = opening.count { it.str("victim") == me }, guns = own.groupingBy(::means).eachCount(),
            multi = if (teams) own.groupingBy { it.int("round") }.eachCount().values.maxOrNull() ?: 0 else 0,
            party = match.arr("players").count { it.str("partyId") == player.str("partyId") && player.str("partyId") != null }.coerceAtLeast(1),
        )
    }

    // ---------------------------------------------------------------- summary

    /** Matches of one mode (empty: all) added up. */
    fun summary(all: List<Played>, queue: String, data: CatalogData, now: Long): JsonObject {
        val known = all.filter { !it.partial }
        val list = known.filter { queue.isEmpty() || it.queue == queue }
        val teams = list.filter { it.teams && !it.draw }
        fun group(of: List<Played>): Array<Pair<String, Any?>> {
            val rounds = of.sumOf { it.rounds }
            val decided = of.filter { it.teams && !it.draw }
            return arrayOf(
                "games" to of.size, "decided" to decided.size, "won" to decided.count { it.won }, "kd" to of.sumOf { it.kills } / of.sumOf { it.deaths }.coerceAtLeast(1).toDouble(),
                "score" to (if (rounds == 0) 0 else of.sumOf { it.score * it.rounds } / rounds), "damage" to (if (rounds == 0) 0 else of.sumOf { it.damage } / rounds), "headshots" to percent(of.sumOf { it.heads }, of.sumOf { it.hits }),
            )
        }
        fun by(key: (Played) -> String, place: (String) -> Place?) = list.groupBy(key).entries.sortedByDescending { it.value.size }.mapNotNull { (id, of) -> place(id)?.let { obj("name" to it.name, "image" to it.image, *group(of)) } }
        val guns = HashMap<String, Int>().apply { list.forEach { m -> m.guns.forEach { (id, n) -> merge(id, n, Int::plus) } } }
        val streak = teams.takeWhile { it.won == teams.first().won }
        return obj(
            "queues" to known.groupingBy { it.queue }.eachCount().entries.sortedByDescending { it.value }.map { it.key },
            *group(list), "kills" to list.sumOf { it.kills }, "deaths" to list.sumOf { it.deaths }, "assists" to list.sumOf { it.assists },
            "streak" to streak.size, "winning" to (streak.firstOrNull()?.won == true), "firsts" to list.sumOf { it.firsts }, "firstDeaths" to list.sumOf { it.firstDeaths },
            "minutes" to list.sumOf { it.minutes }, "week" to list.filter { now - it.start < 7 * 86_400_000L }.sumOf { it.minutes }, "since" to (list.minOfOrNull { it.start } ?: 0),
            "best" to obj("kills" to (list.maxOfOrNull { it.kills } ?: 0), "round" to (list.maxOfOrNull { it.multi } ?: 0)),
            "agents" to by({ it.agent }) { data.agents[it] }, "maps" to by({ it.map }) { data.maps[it] },
            "weapons" to guns.entries.sortedByDescending { it.value }.map { (id, n) -> weapon(id, data).let { obj("name" to it.name, "image" to it.image, "kind" to (if ('-' in id) "" else id), "kills" to n) } },
            "matches" to all.filter { queue.isEmpty() || it.queue == queue }.map { show(it, data) },
        )
    }

    private fun weapon(id: String, data: CatalogData): Place = data.weapons.firstOrNull { it.id == id }?.let { Place(it.name, it.standard.image) } ?: Place("", "")

    fun show(m: Played, data: CatalogData) = obj(
        "id" to m.id, "queue" to m.queue, "map" to data.maps[m.map]?.name.orEmpty(), "mapImage" to data.maps[m.map]?.image.orEmpty(), "agent" to data.agents[m.agent]?.name.orEmpty(), "agentImage" to data.agents[m.agent]?.image.orEmpty(),
        "won" to m.won, "draw" to m.draw, "us" to m.us, "them" to m.them, "teams" to m.teams, "kills" to m.kills, "deaths" to m.deaths, "assists" to m.assists, "score" to m.score, "headshots" to m.headshots, "start" to m.start, "rr" to m.rr, "partial" to m.partial, "party" to m.party,
    )

    // ---------------------------------------------------------------- one match

    /** Riot's coordinates to a part (0–1) of the map's picture, whose axes are the other way around. */
    fun spot(place: JsonElement?, map: Place?): List<Double>? {
        val s = map?.scale?.takeIf { it.size == 4 } ?: return null
        val x = place.prim("x")?.content?.toDoubleOrNull() ?: return null
        val y = place.prim("y")?.content?.toDoubleOrNull() ?: return null
        return listOf(y * s[0] + s[2], x * s[1] + s[3]).map { Math.round(it * 1000) / 1000.0 }
    }

    fun match(match: JsonElement, me: String, names: Map<String?, String>, data: CatalogData): JsonObject {
        val info = match.obj("matchInfo")
        val map = data.maps[info.str("mapId")]
        val rounds = match.arr("roundResults").size.coerceAtLeast(1)
        val shots = shots(match)
        val mine = match.arr("players").firstOrNull { it.str("subject") == me }.str("teamId")
        val twoTeams = match.arr("teams").size == 2
        val groups = if (twoTeams) match.arr("players").groupBy { it.str("teamId") } else mapOf(mine to match.arr("players").toList())
        val parties = match.arr("players").groupBy { it.str("partyId") }.filter { it.key != null && it.value.size > 1 }.keys.toList()
        val order = groups.entries.sortedByDescending { it.key == mine }
        val seats = order.flatMap { it.value }.map { it.str("subject") }
        val kills = kills(match)
        // "id" leads to the profile: only of who shows the name
        fun people(id: String?, players: List<JsonElement>) = players.map { p ->
            val who = p.str("subject").orEmpty()
            val s = p.obj("stats")
            val hits = shots[who] ?: IntArray(3)
            val agent = data.agents[p.str("characterId").orEmpty().lowercase()]
            obj(
                "i" to seats.indexOf(who), "id" to who.takeIf { !names[who].isNullOrEmpty() && who != me }.orEmpty(), "name" to names[who].orEmpty(), "me" to (who == me), "mine" to (id == mine), "agent" to agent?.name.orEmpty(), "agentImage" to agent?.image.orEmpty(), "rank" to data.ranks[p.int("competitiveTier") ?: 0]?.icon.orEmpty(),
                "party" to parties.indexOf(p.str("partyId")) + 1, "kills" to (s.int("kills") ?: 0), "deaths" to (s.int("deaths") ?: 0), "assists" to (s.int("assists") ?: 0), "score" to (s.int("score") ?: 0) / rounds, "damage" to hits[2] / rounds, "headshots" to percent(hits[0], hits[1]),
            )
        }.sortedByDescending { it.int("score") }
        return obj(
            "id" to info.str("matchId"), "map" to map?.name.orEmpty(), "mapImage" to map?.image.orEmpty(), "mini" to map?.takeIf { it.scale.size == 4 }?.mini.orEmpty(), "queue" to info.str("queueID").orEmpty(),
            "start" to (info.long("gameStartMillis") ?: 0), "minutes" to (info.long("gameLengthMillis") ?: 0) / 60_000,
            "rounds" to if (twoTeams) match.arr("roundResults").map { it.str("winningTeam") == mine } else emptyList<Boolean>(),
            "teams" to order.map { (id, players) ->
                val team = match.arr("teams").firstOrNull { it.str("teamId") == id }
                obj("mine" to (id == mine), "won" to (team.bool("won") == true), "rounds" to (team.int("roundsWon") ?: 0), "players" to people(id, players))
            },
            "duels" to seats.filter { it != me && (match.arr("players").firstOrNull { p -> p.str("subject") == it }.str("teamId") != mine || !twoTeams) }.map { rival ->
                obj("i" to seats.indexOf(rival), "kills" to kills.count { it.str("killer") == me && it.str("victim") == rival }, "deaths" to kills.count { it.str("killer") == rival && it.str("victim") == me })
            }.sortedByDescending { (it.int("kills") ?: 0) + (it.int("deaths") ?: 0) },
            "play" to if (!twoTeams) emptyList<JsonObject>() else match.arr("roundResults").mapIndexed { n, round -> round(round, n, kills.filter { it.int("round") == n }, me, mine, seats, match, map, data) },
        )
    }

    private fun round(round: JsonElement, n: Int, kills: List<JsonElement>, me: String, mine: String?, seats: List<String?>, match: JsonElement, map: Place?, data: CatalogData): JsonObject {
        val side = match.arr("players").associate { it.str("subject") to (it.str("teamId") == mine) }
        val money = round.arr("playerStats").associate { it.str("subject") to it.obj("economy") }
        val own = money[me]
        fun where(list: List<JsonElement>) = list.mapNotNull { p -> spot(p.obj("location"), map)?.let { listOf(seats.indexOf(p.str("subject"))) + it } }
        val events = kills.map { k ->
            obj(
                "t" to (k.int("roundTime") ?: 0) / 1000, "killer" to seats.indexOf(k.str("killer")), "victim" to seats.indexOf(k.str("victim")), "with" to weapon(means(k), data).let { obj("name" to it.name, "image" to it.image, "kind" to means(k).takeIf { x -> '-' !in x }.orEmpty()) },
                "at" to spot(k.obj("victimLocation"), map), "people" to where(k.arr("playerLocations")),
            )
        } + listOfNotNull(
            round.str("bombPlanter")?.takeIf { it.isNotEmpty() }?.let { obj("t" to (round.int("plantRoundTime") ?: 0) / 1000, "planter" to seats.indexOf(it), "at" to spot(round.obj("plantLocation"), map), "people" to where(round.arr("plantPlayerLocations"))) },
            round.str("bombDefuser")?.takeIf { it.isNotEmpty() }?.let { obj("t" to (round.int("defuseRoundTime") ?: 0) / 1000, "defuser" to seats.indexOf(it), "at" to spot(round.obj("defuseLocation"), map), "people" to where(round.arr("defusePlayerLocations"))) },
        )
        return obj(
            "n" to n + 1, "won" to (round.str("winningTeam") == mine), "how" to round.str("roundResultCode").orEmpty().lowercase(), "site" to round.str("plantSite").orEmpty(), "special" to round.str("roundCeremony").orEmpty().removePrefix("Ceremony").lowercase(),
            "value" to listOf(true, false).map { ours -> money.entries.filter { side[it.key] == ours }.sumOf { it.value.int("loadoutValue") ?: 0 } },
            "mine" to obj("value" to (own.int("loadoutValue") ?: 0), "spent" to (own.int("spent") ?: 0), "left" to (own.int("remaining") ?: 0), "weapon" to weapon(own.str("weapon").orEmpty().lowercase(), data).name, "kills" to kills.count { it.str("killer") == me && real(it) }, "died" to kills.any { it.str("victim") == me },
                "damage" to round.arr("playerStats").firstOrNull { it.str("subject") == me }.arr("damage").sumOf { it.int("damage") ?: 0 }),
            "events" to events.sortedBy { it.int("t") },
        )
    }
}
