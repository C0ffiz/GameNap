package io.github.c0ffiz.gamenap.core.valorant

import io.github.c0ffiz.gamenap.core.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import java.io.File
import java.io.IOException
import java.time.Instant

@Serializable data class Tier(val name: String, val color: String, val icon: String, val rank: Int)
@Serializable data class Look(val id: String, val name: String, val image: String, val video: String = "", val swatch: String = "", val kind: String = "")
@Serializable data class Skin(val id: String, val name: String, val image: String, val weapon: String, val melee: Boolean, val tier: String, val levels: List<Look>, val chromas: List<Look>)

/** Anything else an account can own: buddy, spray, card, title, flex, currency. */
@Serializable data class Thing(val name: String, val image: String, val kind: String, val wide: String = "", /** The buddy this level is of. */ val of: String = "", /** A spray that moves. */ val moving: String = "")
/** [standard] is the look everybody has; [random]: the game picks one of the favorites. */
@Serializable data class Weapon(val id: String, val name: String, val kind: String, val standard: Skin, val random: Skin? = null)
@Serializable data class Rank(val name: String, val icon: String, val color: String)
/** [mini]: a map seen from above; [scale]: x and y multipliers and offsets of the game's coordinates on it. */
@Serializable data class Place(val name: String, val image: String, val mini: String = "", val scale: List<Double> = emptyList())
@Serializable data class PassLevel(val xp: Int, val type: String, val item: String)
@Serializable data class Pass(val id: String, val name: String, val start: Long, val end: Long, val levels: List<PassLevel>, /** Levels before the epilogue, which is extra. */ val main: Int = levels.size, /** Of an event, beside the act's. */ val event: Boolean = false)
@Serializable data class Mission(val title: String, val goal: Int, val xp: Int, val weekly: Boolean)
@Serializable data class Season(val name: String, val start: Long, val end: Long)

/** Names, pictures and prices from valorant-api.com, cut down to what is shown (5 MB of answers become about one). */
@Serializable
data class CatalogData(
    val version: String = "", val language: String = "",
    /** Files written by an older app lack things: see [NOW]. */
    val format: Int = 0,
    val tiers: Map<String, Tier> = emptyMap(), val skins: Map<String, Skin> = emptyMap(),
    /** Skin by each of its levels: shops and inventories name the level. */
    val levels: Map<String, String> = emptyMap(),
    val things: Map<String, Thing> = emptyMap(), val bundles: Map<String, Place> = emptyMap(), val maps: Map<String, Place> = emptyMap(),
    val agents: Map<String, Place> = emptyMap(), val ranks: Map<Int, Rank> = emptyMap(), val passes: List<Pass> = emptyList(),
    val missions: Map<String, Mission> = emptyMap(), val seasons: Map<String, Season> = emptyMap(),
    /** In the order of the game's own shop. */
    val weapons: List<Weapon> = emptyList(),
) {
    /** The act being played: episodes and years last longer. */
    fun act(now: Long) = seasons.entries.filter { now in it.value.start until it.value.end }.minByOrNull { it.value.end - it.value.start }?.key
    fun skin(id: String?) = skins[id] ?: skins[levels[id]]

    companion object { const val NOW = 3 }
}

internal class ValorantCatalog(private val host: Host, private val dataDir: File, private val url: String) {
    private val turn = Mutex()
    var data = CatalogData(); private set
    private var version = ""
    private var versionAt = 0L

    private val language get() = if (host.settings.language.startsWith("pt")) "pt-BR" else "en-US"

    private suspend fun fetch(path: String): JsonElement {
        val answer = host.http.request("GET", "$url/$path", maxTries = 4)
        if (!answer.ok) throw IOException("valorant-api.com: HTTP ${answer.status}")
        return io { json.parseToJsonElement(answer.body) }
    }

    /** The game's current version, which Riot wants to hear. */
    suspend fun clientVersion(): String {
        if (version.isEmpty() || System.currentTimeMillis() - versionAt > 6 * 3_600_000L) {
            version = fetch("version").obj("data").str("riotClientVersion") ?: throw IOException("no game version")
            versionAt = System.currentTimeMillis()
        }
        return version
    }

    /** Read from the disk, or again from the site after a game update or a change of language. */
    suspend fun ready(): CatalogData = turn.withLock {
        val file = File(dataDir, "valorant-$language.json")
        val current = runCatching { clientVersion() }.getOrDefault(data.version)
        fun fits(c: CatalogData) = c.language == language && c.skins.isNotEmpty() && c.format == CatalogData.NOW && (c.version == current || current.isEmpty())
        if (fits(data)) return@withLock data
        val saved = io { runCatching { json.decodeFromString(CatalogData.serializer(), file.readText()) }.getOrNull() }
        if (saved != null && fits(saved)) { data = saved; return@withLock saved }
        val fresh = try {
            read(current)
        } catch (e: IOException) {
            // an old catalogue only lacks the newest items
            data = (saved ?: data).takeIf { it.skins.isNotEmpty() } ?: throw e
            return@withLock data
        }
        io { dataDir.mkdirs(); file.writeText(json.encodeToString(CatalogData.serializer(), fresh)) }
        host.log.info("valorant", "catalogue: ${fresh.skins.size} skins, version ${fresh.version}")
        data = fresh
        fresh
    }

    private suspend fun read(version: String): CatalogData {
        val l = language
        // one at a time: the weapons alone are 4 MB of text
        suspend fun list(path: String) = fetch("$path${if ('?' in path) "&" else "?"}language=$l").arr("data")
        val tiers = list("contenttiers").associate { t ->
            t.str("uuid")!! to Tier(t.str("devName").orEmpty(), "#" + t.str("highlightColor").orEmpty().take(6), t.str("displayIcon").orEmpty(), t.int("rank") ?: 0)
        }
        val skins = LinkedHashMap<String, Skin>()
        val levels = HashMap<String, String>()
        val weapons = ArrayList<Weapon>()
        for (w in list("weapons").sortedWith(compareBy({ KINDS.indexOf(kind(it)) }, { it.obj("shopData").int("cost") ?: 0 }))) {
            var standard: Skin? = null
            var random: Skin? = null
            for (s in w.arr("skins")) {
                val id = s.str("uuid")!!
                for (level in s.arr("levels")) levels[level.str("uuid")!!] = id
                val chromas = s.arr("chromas").map { Look(it.str("uuid")!!, it.str("displayName").orEmpty(), it.str("fullRender") ?: it.str("displayIcon").orEmpty(), it.str("streamedVideo").orEmpty(), it.str("swatch").orEmpty()) }
                val skin = Skin(
                    id, s.str("displayName").orEmpty(), chromas.firstOrNull()?.image?.ifEmpty { null } ?: s.str("displayIcon") ?: s.arr("levels").firstOrNull().str("displayIcon").orEmpty(),
                    w.str("displayName").orEmpty(), w.str("category").orEmpty().endsWith("Melee"), s.str("contentTierUuid").orEmpty(),
                    s.arr("levels").map { Look(it.str("uuid")!!, it.str("displayName").orEmpty(), "", it.str("streamedVideo").orEmpty(), kind = it.str("levelItem").orEmpty().substringAfterLast(':')) }, chromas,
                )
                // the standard look and "random favorite" are not things to want
                when {
                    id == w.str("defaultSkinUuid") -> standard = skin
                    s.str("contentTierUuid") == null && "/Random/" in s.str("assetPath").orEmpty() -> random = skin
                    else -> skins[id] = skin
                }
            }
            standard?.let { weapons += Weapon(w.str("uuid")!!, w.str("displayName").orEmpty(), kind(w), it, random) }
        }
        val things = HashMap<String, Thing>()
        for (b in list("buddies")) for (x in b.arr("levels")) things[x.str("uuid")!!] = Thing(b.str("displayName").orEmpty(), x.str("displayIcon") ?: b.str("displayIcon").orEmpty(), "buddy", of = b.str("uuid")!!)
        for (x in list("sprays")) things[x.str("uuid")!!] = Thing(x.str("displayName").orEmpty(), x.str("fullTransparentIcon") ?: x.str("displayIcon").orEmpty(), "spray", moving = x.str("animationGif").orEmpty())
        for (x in list("playercards")) things[x.str("uuid")!!] = Thing(x.str("displayName").orEmpty(), x.str("smallArt") ?: x.str("displayIcon").orEmpty(), "card", x.str("wideArt").orEmpty())
        for (x in list("playertitles")) things[x.str("uuid")!!] = Thing(x.str("titleText") ?: x.str("displayName").orEmpty(), "", "title")
        for (x in list("flex")) things[x.str("uuid")!!] = Thing(x.str("displayName").orEmpty(), x.str("displayIcon").orEmpty(), "flex")
        for (x in list("currencies")) things[x.str("uuid")!!] = Thing(x.str("displayName").orEmpty(), x.str("displayIcon").orEmpty(), "currency")
        val seasons = list("seasons").associate { s ->
            s.str("uuid")!! to Season(s.str("title") ?: s.str("displayName").orEmpty(), time(s.str("startTime")), time(s.str("endTime")))
        }
        val events = list("events").associate { it.str("uuid")!! to Season("", time(it.str("startTime")), time(it.str("endTime"))) }
        return CatalogData(
            version, l, CatalogData.NOW, tiers, skins, levels, things,
            bundles = list("bundles").associate { it.str("uuid")!! to Place(it.str("displayName").orEmpty(), it.str("displayIcon") ?: it.str("displayIcon2").orEmpty()) },
            maps = list("maps").associate { it.str("mapUrl")!! to Place(
                it.str("displayName").orEmpty(), it.str("listViewIcon") ?: it.str("splash").orEmpty(), it.str("displayIcon").orEmpty(),
                listOf("xMultiplier", "yMultiplier", "xScalarToAdd", "yScalarToAdd").mapNotNull { k -> it.prim(k)?.content?.toDoubleOrNull() }.takeIf { s -> s.size == 4 && s[0] != 0.0 }.orEmpty(),
            ) },
            agents = list("agents?isPlayableCharacter=true").associate { it.str("uuid")!!.lowercase() to Place(it.str("displayName").orEmpty(), it.str("displayIcon").orEmpty()) },
            ranks = list("competitivetiers").lastOrNull().arr("tiers").associate { (it.int("tier") ?: 0) to Rank(it.str("tierName").orEmpty(), it.str("largeIcon") ?: it.str("smallIcon").orEmpty(), "#" + it.str("color").orEmpty().take(6)) },
            passes = list("contracts").filter { it.obj("content").str("relationType") in setOf("Season", "Event") }.mapNotNull { c ->
                val of = c.obj("content").str("relationUuid")
                val season = seasons[of] ?: events[of] ?: return@mapNotNull null
                val chapters = c.obj("content").arr("chapters")
                Pass(c.str("uuid")!!, c.str("displayName").orEmpty(), season.start, season.end, chapters.flatMap { it.arr("levels") }.map { x ->
                    PassLevel(x.int("xp") ?: 0, x.obj("reward").str("type").orEmpty(), x.obj("reward").str("uuid").orEmpty())
                }, main = chapters.filter { it.bool("isEpilogue") != true }.sumOf { it.arr("levels").size }, event = of in events)
            },
            missions = list("missions").associate { it.str("uuid")!! to Mission(it.str("title").orEmpty(), it.int("progressToComplete") ?: 1, it.int("xpGrant") ?: 0, it.str("type").orEmpty().endsWith("Weekly")) },
            seasons = seasons, weapons = weapons,
        )
    }

    private var guide: JsonElement? = null
    private var guideOf = ""

    /** Agents, maps, weapons and ranks to read about; kept in memory until the game or the language changes. */
    suspend fun guide(): JsonElement {
        val now = ready().let { "${it.version} ${it.language}" }
        guide?.takeIf { guideOf == now }?.let { return it }
        suspend fun list(path: String) = fetch("$path${if ('?' in path) "&" else "?"}language=$language").arr("data")
        fun plain(text: String?) = text.orEmpty().replace(Regex("<[^>]*>"), "").replace(Regex("\\s+"), " ").trim()
        fun stats(w: JsonElement?) = w.arr("damageRanges").map { listOf(it.int("rangeStartMeters") ?: 0, it.int("rangeEndMeters") ?: 0, Math.round(it.prim("headDamage")?.content?.toDoubleOrNull() ?: 0.0).toInt(), it.int("bodyDamage") ?: 0, it.int("legDamage") ?: 0) }
        val fresh = obj(
            "agent" to list("agents?isPlayableCharacter=true").map { a ->
                obj("id" to a.str("uuid"), "name" to a.str("displayName"), "image" to a.str("displayIcon"), "text" to plain(a.str("description")), "note" to a.obj("role").str("displayName").orEmpty(),
                    "parts" to a.arr("abilities").filter { it.str("displayIcon") != null }.map { obj("name" to it.str("displayName").orEmpty().trim(), "image" to it.str("displayIcon"), "text" to plain(it.str("description"))) })
            }.sortedBy { it.str("name") },
            "map" to list("maps").filter { it.str("tacticalDescription") != null && it.str("displayIcon") != null }.map { m ->
                val scale = data.maps[m.str("mapUrl")]
                obj("id" to m.str("uuid"), "name" to m.str("displayName"), "image" to m.str("listViewIcon"), "note" to m.str("tacticalDescription"), "mini" to m.str("displayIcon"),
                    "places" to m.arr("callouts").mapNotNull { c -> Career.spot(c.obj("location"), scale)?.let { listOf("${c.str("superRegionName").orEmpty()} ${c.str("regionName").orEmpty()}".trim()) + it } })
            }.sortedBy { it.str("name") },
            "gun" to list("weapons").sortedWith(compareBy({ KINDS.indexOf(kind(it)) }, { it.obj("shopData").int("cost") ?: 0 })).map { w ->
                val s = w.obj("weaponStats")
                obj("id" to w.str("uuid"), "name" to w.str("displayName"), "image" to w.str("displayIcon"), "kind" to kind(w), "cost" to (w.obj("shopData").int("cost") ?: 0), "rate" to s.prim("fireRate")?.content?.toDoubleOrNull(), "magazine" to s.int("magazineSize"), "reload" to s.prim("reloadTimeSeconds")?.content?.toDoubleOrNull(),
                    "wall" to s.str("wallPenetration").orEmpty().substringAfterLast(':').lowercase(), "damage" to stats(s))
            },
            "rank" to data.ranks.entries.filter { it.key == 0 || it.key > 2 }.sortedBy { it.key }.map { (n, r) -> obj("id" to "$n", "name" to r.name, "image" to r.icon) },
        )
        guide = fresh; guideOf = now
        return fresh
    }

    private fun kind(weapon: JsonElement) = weapon.str("category").orEmpty().substringAfterLast(':')

    private fun time(iso: String?) = runCatching { Instant.parse(iso).toEpochMilli() }.getOrDefault(0)

    private companion object { val KINDS = listOf("Sidearm", "SMG", "Shotgun", "Rifle", "Sniper", "Heavy", "Melee") }
}
