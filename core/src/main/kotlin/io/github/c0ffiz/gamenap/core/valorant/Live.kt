package io.github.c0ffiz.gamenap.core.valorant

import io.github.c0ffiz.gamenap.core.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import java.io.IOException
import java.net.URLEncoder
import java.time.Instant

/**
 * The game while it is open on the computer: the party and its queue, agent select and the match. It asks Riot's servers
 * now and then, only while its screen is open or the user wants to be told in the background. It changes the party when
 * the user says so; it never picks agents or leaves matches, and who hides the name has none here either.
 */
internal class Live(
    private val host: Host, private val scope: CoroutineScope, private val riot: RiotSession, private val catalog: ValorantCatalog, private val wishes: Wishes, private val second: Long,
    /** Agent select began on this map. */ private val onMap: suspend (String) -> Unit,
    /** This match ended: what is known of it by now. */ private val onOver: suspend (String) -> Played?,
) {
    /** off (the game is closed), menu, queue, select or match; empty: not looking. */
    var phase = ""; private set
    private var party: JsonObject? = null
    private var lobby: Lobby? = null
    private var problem = false
    private var job: Job? = null
    private var ranks: Job? = null
    private val wake = Channel<Unit>(Channel.CONFLATED)

    /** Its screen is open in the app, and the app is on the phone's screen. */
    var open = false
    var visible = true
    var allowed = true
    val background get() = host.settings.valorant.live

    private class Player(val id: String, val ally: Boolean, val agent: String, val locked: Boolean, val name: String, val level: Int, val card: String, val captain: Boolean)
    private class Lobby(val id: String, val started: Boolean, val map: String, val queue: String, val server: String, val attacks: Boolean?, val ends: Long, val enemies: Int, val enemiesLocked: Int, val players: List<Player>)

    /** What doesn't change during a match, by player. */
    private val names = HashMap<String, String>()
    private val tiers = HashMap<String, RankState>()
    private val skins = HashMap<String, List<String>>()
    private var about = ""

    fun update() {
        val want = riot.signedIn && allowed && (open && visible || background)
        if (!want) { stop(); return }
        if (job?.isActive == true) { wake.trySend(Unit); return }
        job = scope.launch {
            while (riot.signedIn) {
                try {
                    catalog.ready(); tick(); problem = false
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    if (!problem) host.log.warn("valorant", "live: ${e.message}")
                    problem = true
                }
                host.touch("valorant")
                val calm = when (phase) { "off" -> 15 to 60; "menu" -> 5 to 20; "queue" -> 4 to 8; "select" -> 3 to 10; else -> 15 to 30 }
                withTimeoutOrNull((if (open && visible) calm.first else calm.second) * second) { wake.receive() }
            }
        }
    }

    fun stop() {
        job?.cancel(); job = null
        ranks?.cancel(); ranks = null
        if (phase.isNotEmpty()) { phase = ""; party = null; lobby = null; host.touch("valorant") }
    }

    // ---------------------------------------------------------------- looking

    /** Null if there is no such thing now: that is how Riot says "not in a match" or "the game is closed". */
    private suspend fun found(path: String): JsonElement? = try {
        riot.at("GET", GLZ, path)
    } catch (e: IOException) {
        if (e.message.orEmpty().startsWith("HTTP 404")) null else throw e
    }

    /** Whether the game seems open with this account. Its session isn't proof: Riot goes on telling of it with the game closed. A party is. */
    suspend fun running() = found("/parties/v1/players/{me}").str("CurrentPartyID") != null

    /** For the self-test: what Riot says of a session, open or not. */
    suspend fun session() = found("/session/v1/sessions/{me}")?.let { "session ${it.str("cxnState")} ${it.str("loopState")}" }.let { "${it ?: "no session"}, ${if (running()) "in a party" else "no party"}" }

    private suspend fun tick() {
        val before = phase
        val was = lobby
        val now = when (found("/session/v1/sessions/{me}").str("loopState")) { "INGAME" -> "match"; "PREGAME" -> "select"; "MENUS" -> "menu"; else -> "" }
        val match = if (now == "match" || now.isEmpty()) found("/core-game/v1/players/{me}").str("MatchID") else null
        val select = if (match == null && now != "menu") found("/pregame/v1/players/{me}").str("MatchID") else null
        val group = if ((match != null || select != null) && party != null) null else found("/parties/v1/players/{me}").str("CurrentPartyID")
        if (group != null) party = found("/parties/v1/parties/$group") as? JsonObject else if (match == null && select == null) party = null
        when {
            match != null -> { if (was?.id != match || !was.started) lobby = found("/core-game/v1/matches/$match")?.let { playing(match, it) } ?: was; phase = "match" }
            select != null -> { lobby = found("/pregame/v1/matches/$select")?.let { selecting(select, it) } ?: was; phase = "select" }
            party != null -> { phase = if (party.str("State") == "MATCHMAKING") "queue" else "menu"; lobby = null }
            else -> { phase = "off"; lobby = null }
        }
        if (party != null) nameParty()
        lobby?.let { learn(it) }
        if (phase != before) host.log.info("valorant", "live: $phase")
        if (phase == "select" && before != "select" && before.isNotEmpty()) {
            val map = catalog.data.maps[lobby?.map]
            host.event(Event(System.currentTimeMillis(), "valorant", "match_found", map?.name?.ifEmpty { null } ?: "VALORANT", "", map?.image.orEmpty()), record = false)
            lobby?.map?.let { map -> scope.launch { guarded(host.log, "valorant", "Preset of the map") { onMap(map) } } }
        }
        if (before == "match" && phase != "match" && was != null) scope.launch {
            delay(12 * second) // Riot needs a moment to write the match down
            var found: Played? = null
            guarded(host.log, "valorant", "Match over") { found = onOver(was.id) }
            val played = found ?: return@launch
            val map = catalog.data.maps[played.map]
            host.event(Event(System.currentTimeMillis(), "valorant", if (played.won) "match_won" else "match_over", "${map?.name.orEmpty()} ${played.us}–${played.them}", listOfNotNull("${played.kills}/${played.deaths}/${played.assists}", played.rr?.let { "${if (it > 0) "+" else ""}$it RR" }).joinToString(" · "), map?.image.orEmpty()), record = false)
        }
    }

    private val mates get() = party.arr("Members").mapNotNull { it.str("Subject") }.toSet() + riot.puuid

    private fun player(p: JsonElement, ally: Boolean): Player {
        val who = p.obj("PlayerIdentity")
        val id = p.str("Subject").orEmpty()
        val hidden = who.bool("Incognito") == true && id !in mates
        return Player(id, ally, p.str("CharacterID").orEmpty().lowercase(), p.str("CharacterSelectionState") == "locked", if (hidden) "" else id, if (who.bool("HideAccountLevel") == true && id !in mates) 0 else who.int("AccountLevel") ?: 0, if (hidden) "" else who.str("PlayerCardID").orEmpty(), p.bool("IsCaptain") == true)
    }

    private fun selecting(id: String, m: JsonElement): Lobby {
        val team = m.obj("AllyTeam")
        return Lobby(
            id, false, m.str("MapID").orEmpty(), m.str("QueueID").orEmpty(), server(m.str("GamePodID")), side(team.str("TeamID"), m.str("Mode")), System.currentTimeMillis() + (m.long("PhaseTimeRemainingNS") ?: 0) / 1_000_000,
            m.int("EnemyTeamSize") ?: 0, m.int("EnemyTeamLockCount") ?: 0, team.arr("Players").map { player(it, true) },
        )
    }

    private fun playing(id: String, m: JsonElement): Lobby {
        val mine = m.arr("Players").firstOrNull { it.str("Subject") == riot.puuid }.str("TeamID")
        val players = m.arr("Players").filter { it.bool("IsCoach") != true }.map { player(it, it.str("TeamID") == mine) }
        return Lobby(id, true, m.str("MapID").orEmpty(), m.obj("MatchmakingData").str("QueueID").orEmpty(), server(m.str("GamePodID")), side(mine, m.str("ModeID")), 0, players.count { !it.ally }, 0, players)
    }

    /** Red attacks first, where there is a spike. */
    private fun side(team: String?, mode: String?): Boolean? = if (mode.orEmpty().contains("Bomb", true) && team in setOf("Red", "Blue")) team == "Red" else null
    /** `aresriot.aws-rclusterprod-sae1-1.br-gp-saopaulo-1` → "São Paulo". */
    private fun server(pod: String?) = pod.orEmpty().substringAfterLast("-gp-", "").substringBefore('-').let { CITIES[it] ?: it.replaceFirstChar(Char::uppercase) }

    /** Names at once, then rank by rank: ten questions, not all in the same second. */
    private suspend fun learn(lobby: Lobby) {
        if (about != lobby.id && !lobby.started) { tiers.clear(); skins.clear(); names.clear() }
        about = lobby.id
        val unknown = lobby.players.map { it.name }.filter { it.isNotEmpty() && it !in names }
        if (unknown.isNotEmpty()) for (n in (riot.call("PUT", "/name-service/v2/players", toJson(unknown).toString()) as? List<*>).orEmpty().map { it as JsonElement }) names[n.str("Subject").orEmpty()] = n.str("GameName").orEmpty()
        if (lobby.started && skins.isEmpty()) for (l in found("/core-game/v1/matches/${lobby.id}/loadouts").arr("Loadouts").map { it.obj("Loadout") ?: it }) {
            skins[l.str("Subject").orEmpty()] = l.obj("Items").orEmpty().values.mapNotNull { it.obj("Sockets").obj(SKIN).obj("Item").str("ID") }
        }
        if (ranks?.isActive != true && lobby.players.any { it.id !in tiers }) ranks = scope.launch {
            for (p in lobby.players) if (p.id !in tiers) {
                tiers[p.id] = runCatching { Career.rank(riot.call("GET", "/mmr/v1/players/${p.id}"), emptyList(), catalog.data) }.onFailure { if (it is CancellationException) throw it }.getOrNull() ?: RankState(0, 0, 0, "", 0, 0)
                host.touch("valorant")
                delay(second / 3)
            }
        }
    }

    // ---------------------------------------------------------------- the party: only when the user says so

    /** Things the user does to the party; [what] with its [value]. */
    suspend fun act(what: String, value: String) {
        val id = party.str("ID") ?: found("/parties/v1/players/{me}").str("CurrentPartyID")
        fun enc(text: String) = URLEncoder.encode(text.trim(), "UTF-8").replace("+", "%20")
        if (what != "join" && id == null) throw IllegalStateException("live_closed")
        val on = value == "true"
        try {
            when (what) {
                "queue" -> riot.at("POST", GLZ, "/parties/v1/parties/$id/queue", obj("queueId" to value).toString())
                "search" -> riot.at("POST", GLZ, "/parties/v1/parties/$id/matchmaking/${if (on) "join" else "leave"}", "{}")
                "ready" -> riot.at("POST", GLZ, "/parties/v1/parties/$id/members/{me}/setReady", obj("ready" to on).toString())
                "open" -> riot.at("POST", GLZ, "/parties/v1/parties/$id/accessibility", obj("accessibility" to if (on) "OPEN" else "CLOSED").toString())
                "code" -> riot.at(if (on) "POST" else "DELETE", GLZ, "/parties/v1/parties/$id/invitecode", if (on) "{}" else null)
                "join" -> riot.at("POST", GLZ, "/parties/v1/players/joinbycode/${value.trim().uppercase().also { require(Regex("[0-9A-Z]{4,12}").matches(it)) { "live_code" } }}", "{}")
                "invite" -> value.split('#').let { n -> require(n.size == 2 && n.all { it.isNotBlank() }) { "live_name" }; riot.at("POST", GLZ, "/parties/v1/parties/$id/invites/name/${enc(n[0])}/tag/${enc(n[1])}", "{}") }
                "leave" -> riot.at("DELETE", GLZ, "/parties/v1/players/{me}")
                else -> throw IllegalArgumentException("unknown action")
            }
        } catch (e: IOException) {
            host.log.warn("valorant", "party, $what: ${e.message}")
            throw if (e.message.orEmpty().startsWith("HTTP 4")) IllegalStateException("live_refused") else e
        }
        wake.trySend(Unit)
    }

    // ---------------------------------------------------------------- screen

    fun snapshot(data: CatalogData): JsonObject {
        val p = party
        fun rank(r: RankState?) = data.ranks[r?.tier ?: 0]
        return obj(
            "phase" to phase, "background" to background, "problem" to problem,
            "party" to p?.takeIf { phase.isNotEmpty() && phase != "off" }?.let {
                val me = p.arr("Members").firstOrNull { it.str("Subject") == riot.puuid }
                obj(
                    "queue" to p.obj("MatchmakingData").str("QueueID").orEmpty(), "queues" to p.arr("EligibleQueues").map { it.toString().trim('"') }, "since" to (if (phase == "queue") time(p.str("QueueEntryTime")) else 0),
                    "open" to (p.str("Accessibility") == "OPEN"), "code" to p.str("InviteCode").orEmpty(), "owner" to (me.bool("IsOwner") == true), "ready" to (me.bool("IsReady") == true), "waits" to (p.int("RestrictedSeconds") ?: 0),
                    "members" to p.arr("Members").map { m -> obj("name" to names[m.str("Subject")].orEmpty(), "me" to (m.str("Subject") == riot.puuid), "owner" to (m.bool("IsOwner") == true), "ready" to (m.bool("IsReady") == true), "face" to data.things[m.obj("PlayerIdentity").str("PlayerCardID")]?.image.orEmpty(), "rank" to data.ranks[m.int("CompetitiveTier") ?: 0]?.icon.orEmpty()) },
                )
            },
            "lobby" to lobby?.let { l ->
                val groups = mates
                obj(
                    "map" to data.maps[l.map]?.name.orEmpty(), "mapImage" to data.maps[l.map]?.image.orEmpty(), "queue" to l.queue, "server" to l.server, "attacks" to l.attacks, "ends" to l.ends, "enemies" to l.enemies, "enemiesLocked" to l.enemiesLocked,
                    "players" to l.players.map { x ->
                        val r = tiers[x.id]
                        val worn = skins[x.id].orEmpty().mapNotNull { data.skins[it] }
                        obj(
                            "key" to l.players.indexOf(x), "id" to (if (x.id == riot.puuid) "" else x.name), "me" to (x.id == riot.puuid), "mate" to (x.id in groups && x.id != riot.puuid), "ally" to x.ally, "name" to names[x.name].orEmpty(), "level" to x.level, "locked" to x.locked,
                            "agent" to data.agents[x.agent]?.name.orEmpty(), "agentImage" to data.agents[x.agent]?.image.orEmpty(), "rank" to rank(r)?.name.orEmpty(), "rankIcon" to (if (r == null) "" else rank(r)?.icon.orEmpty()), "rr" to (r?.rr ?: 0), "peak" to (r?.peak?.let { data.ranks[it]?.name }.orEmpty()), "wins" to (r?.wins ?: 0), "games" to (r?.games ?: 0),
                            "wished" to worn.filter { it.id in wishes.ids }.map { it.name }, "skins" to worn.map { obj("name" to it.name, "image" to it.image, "tier" to it.tier) },
                        )
                    },
                )
            },
        )
    }

    /** Names of the party come with the lobby's or on their own while in the menus. */
    private suspend fun nameParty() {
        val unknown = mates.filter { it !in names }
        if (unknown.isNotEmpty()) for (n in (riot.call("PUT", "/name-service/v2/players", toJson(unknown).toString()) as? List<*>).orEmpty().map { it as JsonElement }) names[n.str("Subject").orEmpty()] = n.str("GameName").orEmpty()
    }

    private fun time(iso: String?) = runCatching { Instant.parse(iso).toEpochMilli() }.getOrDefault(0).coerceAtLeast(0)

    companion object {
        const val GLZ = "glz-{region}-1.{shard}.a.pvp.net"
        private val CITIES = mapOf("saopaulo" to "São Paulo", "mexicocity" to "Mexico City", "hongkong" to "Hong Kong", "norcal" to "N. California", "norva" to "N. Virginia")
        /** Where a loadout keeps the skin of a weapon. */
        const val SKIN = "bcef87d6-209b-46c6-8b19-fbe40bd95abc"
    }
}
