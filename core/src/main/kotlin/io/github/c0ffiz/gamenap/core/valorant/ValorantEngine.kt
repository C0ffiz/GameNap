package io.github.c0ffiz.gamenap.core.valorant

import io.github.c0ffiz.gamenap.core.*
import io.github.c0ffiz.gamenap.core.stores.Pages
import io.github.c0ffiz.gamenap.core.stores.SignedOut
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import okio.ByteString.Companion.encodeUtf8
import java.io.File
import java.io.IOException
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID
import kotlin.random.Random

/** Something for sale; [was]: price before a discount. */
@Serializable data class Sale(
    val item: String, val cost: Int, val currency: String, val was: Int = 0,
    /** What to order to pay exactly [cost]; empty if that isn't certain. */
    val offer: String = "",
)
@Serializable data class Bundle(val id: String, val cost: Int, val was: Int, val ends: Long, val items: List<Sale>)
@Serializable data class ValorantShop(
    val at: Long, val daily: List<Sale>, val dailyEnds: Long, val accessories: List<Sale>, val accessoriesEnd: Long,
    val night: List<Sale>, val nightEnds: Long, val bundles: List<Bundle>,
)
@Serializable data class Letter(val id: String, val kind: String, val title: String, val text: String, val at: Long, val new: Boolean)
@Serializable data class MissionState(val id: String, val done: Int, val complete: Boolean, val ends: Long)
@Serializable data class PassState(val id: String, val level: Int, val xp: Int, val missions: List<MissionState>, val events: List<EventState> = emptyList())
/**
 * A crosshair being watched until the game starts again. The game reads its settings only when it starts, and writes the copy it has
 * in memory whenever its Settings screen closes (seen in its own log, 2026-12-26): what was sent meanwhile would be lost.
 * [open]: the game was seen open since; [again]: how many times it was put back.
 */
@Serializable data class AimGuard(val aim: JsonObject, val name: String, val at: Int, val was: String, val since: Long, val open: Boolean = false, val again: Int = 0)
@Serializable data class EventState(val id: String, val level: Int, val xp: Int)

@Serializable
data class ValorantState(
    val name: String = "", val tag: String = "", val level: Int = 0, val card: String = "", val title: String = "",
    val wallet: Map<String, Int> = emptyMap(), val shop: ValorantShop? = null, val rank: RankState? = null, val matches: List<Played> = emptyList(),
    /** How far back the match history was read. */
    val depth: Int = 0,
    val pass: PassState? = null, val owned: Set<String> = emptySet(),
    /** Until 2.4.0; now in [Wishes]. */
    val wishlist: Set<String> = emptySet(),
    /** Skins of each day's shop that was read, by ISO date. */
    val days: Map<String, List<String>> = emptyMap(),
    /** Accessories of each week, by the date they left. */
    val weeks: Map<String, List<String>> = emptyMap(),
    /** Riot's own document, the one before our last change (to undo it), what can be worn and the presets of this phone. */
    val loadout: JsonObject? = null, val before: JsonObject? = null, val items: Items? = null, val presets: List<Preset> = emptyList(),
    /** The game's crosshairs before each of the app's changes to them, the newest first, as Riot keeps them. */
    @SerialName("aimHistory") val aimPast: List<String> = emptyList(),
    /** And as the last change left them: once the game has others, undoing would lose what was done there. */
    val aimAfter: String = "", val aimMark: String = "", val guard: AimGuard? = null,
    /** The preset to wear on each map, put on when agent select begins (only while the game is followed). */
    val mapPresets: Map<String, String> = emptyMap(),
    /** Riot's messages to the account that weren't deleted. */
    val mail: List<Letter> = emptyList(),
    val penalties: List<Penalty> = emptyList(), /** Over, newest first. */ val served: List<Penalty> = emptyList(),
    /** End of the shop and of the night market already announced. */
    val toldDaily: Long = 0, val toldNight: Long = 0, val toldAccessories: Long = 0,
)

/**
 * Valorant without the game: shop, rank, matches, battle pass, skins and loadout of the signed-in account.
 * Buys and changes clothes only when the user says so; whatever Riot punishes third-party apps for (locking agents, leaving games, showing hidden names,
 * faking ranks) stays out on purpose.
 */
class ValorantEngine internal constructor(
    private val host: Host, private val scope: CoroutineScope, private val dataDir: File, private val pages: Pages?,
    private val catalog: ValorantCatalog, private val wishes: Wishes, /** A widget shows this account. */ private val shown: () -> Boolean, private val urls: RiotEndpoints = RiotEndpoints(), private val second: Long = 1_000,
    /** Tells when the shop should be read again; null: never. */
    private val nextAt: (Long?) -> Unit = {},
) {
    private val log get() = host.log
    private val store = Store(File(dataDir, "valorant.json"), ValorantState.serializer(), ValorantState())
    private val riot = RiotSession(host, pages, urls, catalog::clientVersion)
    internal val live = Live(host, scope, riot, catalog, wishes, second, onMap = { map -> state.mapPresets[map]?.takeIf { id -> state.presets.any { it.id == id } }?.let { usePreset(it) } }, onOver = { id ->
        part("career") { readCareer() }
        state.matches.firstOrNull { it.id == id && !it.partial }
    })
    internal val friends = Friends(host, scope, riot, catalog, second)
    private val turn = Mutex()
    private val buying = Mutex()
    private val dressing = Mutex()
    private val wake = Channel<Unit>(Channel.CONFLATED)
    private var loop: Job? = null
    private var nextCheck = 0L
    private var problem: String? = null
    private val busy = LinkedHashSet<String>()
    private val readAt = HashMap<String, Long>()
    private val details = LinkedHashMap<String, JsonElement>()
    /** Matches Riot didn't give: not asked for again until the app restarts. */
    private val gone = HashSet<String>()

    init { if (state.wishlist.isNotEmpty()) { wishes.join(state.wishlist); store.update { it.copy(wishlist = emptySet()) } } }

    val signedIn get() = riot.signedIn
    val puuid get() = riot.puuid
    val state get() = store.value
    val loginUrl = urls.auth + RiotSession.LOGIN
    val sites = listOf("https://auth.riotgames.com", "https://authenticate.riotgames.com", "https://account.riotgames.com", "https://playvalorant.com")

    /** False while "Wi-Fi only" forbids the network. */
    var allowed = true
        set(value) { field = value; live.allowed = value; live.update(); friends.allowed = value; friends.update(); if (value) watchAim() else { guarding?.cancel(); guarding = null } }

    private fun change(block: (ValorantState) -> ValorantState) { store.update(block); host.touch("valorant") }

    // ---------------------------------------------------------------- account

    /** For the sign-in screen; true when done. */
    suspend fun signIn(url: String): Boolean {
        val (name, tag) = riot.start(url) ?: return false
        log.info("valorant", "signed in, region ${riot.region}")
        problem = null
        // back after the session ended: past shops and presets are still theirs
        change { if (it.name == name && it.tag == tag) it else ValorantState(name = name, tag = tag) }
        readAt.clear(); nextCheck = 0
        refresh()
        update()
        return true
    }

    fun signOut() {
        guarding?.cancel(); guarding = null; live.stop(); friends.stop(forget = true)
        riot.forget()
        pages?.forget(sites)
        change { ValorantState() }
        readAt.clear(); details.clear(); problem = null
        nextAt(null)
    }

    // ---------------------------------------------------------------- schedule

    private val alerts get() = host.settings.valorant.let { it.daily || it.wishlist || it.night } || shown()

    fun update() {
        if (loop == null) loop = scope.launch {
            while (true) {
                check()
                withTimeoutOrNull((nextCheck - System.currentTimeMillis()).coerceIn(60_000, 6 * HOUR)) { wake.receive() }
            }
        } else wake.trySend(Unit)
    }

    /** Reads the shop when it has changed (every day at midnight UTC) and announces it. */
    suspend fun check() = turn.withLock {
        if (!signedIn || !alerts) { nextCheck = System.currentTimeMillis() + 6 * HOUR; return@withLock nextAt(null) }
        if (allowed && System.currentTimeMillis() >= nextCheck) {
            nextCheck = System.currentTimeMillis() + 30 * MINUTE // if it fails; readShop knows better
            part("shop") { readShop() }
            part("penalties") { readPenalties() }
        }
        nextAt(nextCheck)
    }

    /** The page is open: read whatever is old. */
    fun refresh(force: Boolean = false, gear: Boolean = false) {
        if (!signedIn) return
        fun due(what: String, every: Long) = what !in busy && (force || System.currentTimeMillis() - (readAt[what] ?: 0) > every)
        val shopOver = (state.shop?.dailyEnds ?: 0) < System.currentTimeMillis()
        if (due("shop", if (shopOver) MINUTE else 15 * MINUTE)) scope.launch { part("shop") { readShop() } }
        if (due("profile", 15 * MINUTE)) scope.launch { part("profile") { readProfile() } }
        if (due("career", 3 * MINUTE)) scope.launch { part("career") { readCareer() } }
        if (due("pass", 10 * MINUTE)) scope.launch { part("pass") { readPass() } }
        if (due("skins", HOUR)) scope.launch { part("skins") { readOwned() } }
        if (due("mail", 15 * MINUTE)) scope.launch { part("mail") { readMail() } }
        if (due("penalties", 5 * MINUTE)) scope.launch { part("penalties") { readPenalties() } }
        if ((gear || "gear" in readAt) && due("gear", 5 * MINUTE)) scope.launch { part("gear") { readItems() } }
    }

    suspend fun prepare() { runCatching { catalog.ready() } }

    /** For the widgets: waits for what [refresh] would only start, at most once in half an hour. */
    suspend fun freshen() {
        if (!signedIn || !allowed) return
        val now = System.currentTimeMillis()
        if ((state.shop?.dailyEnds ?: 0) < now) part("shop") { readShop() }
        if (now - (readAt["career"] ?: 0) > 30 * MINUTE) part("career") { readCareer() }
        if (now - (readAt["pass"] ?: 0) > 30 * MINUTE) part("pass") { readPass() }
    }

    /** Null if this answer is missing: the page shows the rest. A session that is over still counts. */
    private suspend fun <T> maybe(block: suspend () -> T): T? = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: SignedOut) {
        throw e
    } catch (e: Exception) {
        log.debug("valorant", "${e.message}")
        null
    }

    private suspend fun part(what: String, block: suspend () -> Unit): Boolean {
        if (!busy.add(what)) return false
        host.touch("valorant")
        try {
            catalog.ready()
            block()
            readAt[what] = System.currentTimeMillis()
            problem = null
            return true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // signed out meanwhile (the account was already in the app): nothing went wrong
            if (e is SignedOut && !signedIn && state.name.isEmpty()) return false
            log.warn("valorant", "$what: ${e.message ?: e.javaClass.simpleName}")
            if (e is SignedOut && problem != "signed_out") host.event(Event(System.currentTimeMillis(), "valorant", "signed_out", "VALORANT"), record = false)
            problem = if (e is SignedOut) "signed_out" else if (e.message == "maintenance") "maintenance" else "error"
            return false
        } finally {
            busy.remove(what)
            host.touch("valorant")
        }
    }

    // ---------------------------------------------------------------- shop

    private suspend fun readShop() {
        val shop = parseShop(riot.call("POST", "/store/v3/storefront/{me}", "{}"), System.currentTimeMillis())
        val wallet = riot.call("GET", "/store/v1/wallet/{me}").obj("Balances").orEmpty().mapValues { (_, n) -> n.toString().toIntOrNull() ?: 0 }
        val data = catalog.data
        // the day a shop belongs to is the one it ends after
        val day = Instant.ofEpochMilli(shop.dailyEnds - 12 * HOUR).atZone(ZoneOffset.UTC).toLocalDate().toString()
        change { s ->
            val days = (s.days + (day to shop.daily.mapNotNull { data.skin(it.item)?.id })).toSortedMap()
            while (days.size > 400) days.remove(days.firstKey())
            // rounded: the end moves some seconds at every look
            val week = Instant.ofEpochMilli(shop.accessoriesEnd + HOUR).atZone(ZoneOffset.UTC).toLocalDate().toString()
            val weeks = (if (shop.accessories.isEmpty()) s.weeks else s.weeks + (week to shop.accessories.map { it.item })).toSortedMap()
            while (weeks.size > 60) weeks.remove(weeks.firstKey())
            s.copy(shop = shop, wallet = wallet, days = days, weeks = weeks)
        }
        if (shop.dailyEnds > shop.at) nextCheck = shop.dailyEnds + Random.nextLong(2 * MINUTE, 12 * MINUTE) // not with everybody else at midnight
        if (alerts) nextAt(nextCheck)
        announce(shop, data)
    }

    private fun announce(shop: ValorantShop, data: CatalogData) {
        val wants = host.settings.valorant
        val now = System.currentTimeMillis()
        fun tell(kind: String, sales: List<Sale>) {
            val items = sales.map { show(it, data) }
            if (items.isEmpty()) return
            val best = items.maxBy { (data.tiers[it.str("tier")]?.rank ?: -1) * 100_000 + (it.int("cost") ?: 0) }
            val price = "${items.first().int("cost")} ${if (sales.first().currency == KC) "KC" else "VP"}"
            host.event(Event(now, "valorant", kind, items.joinToString(", ") { it.str("name").orEmpty() }, if (kind == "wish") price else "", best.str("image").orEmpty()), record = false)
        }
        fun new(ends: Long, told: Long) = kotlin.math.abs(ends - told) > HOUR // Riot sends the seconds left: the end moves a little every time
        if (new(shop.dailyEnds, state.toldDaily)) {
            change { it.copy(toldDaily = shop.dailyEnds) }
            val wished = shop.daily.filter { idOf(it, data) in wishes.ids }
            if (wants.wishlist && wished.isNotEmpty()) tell("wish", wished) else if (wants.daily) tell("shop", shop.daily)
        }
        if (shop.night.isNotEmpty() && new(shop.nightEnds, state.toldNight)) {
            change { it.copy(toldNight = shop.nightEnds) }
            val wished = shop.night.filter { idOf(it, data) in wishes.ids }
            if (wants.wishlist && wished.isNotEmpty()) tell("wish", wished) else if (wants.night) tell("night", shop.night)
        }
        if (new(shop.accessoriesEnd, state.toldAccessories)) {
            change { it.copy(toldAccessories = shop.accessoriesEnd) }
            val wished = shop.accessories.filter { idOf(it, data) in wishes.ids }
            if (wants.wishlist && wished.isNotEmpty()) tell("wish", wished)
        }
    }

    /** Skins are known by the skin, the rest by the item itself. */
    private fun idOf(sale: Sale, data: CatalogData) = data.skin(sale.item)?.id ?: sale.item

    /**
     * Spends the account's currency, only when the user says so: [cost] and [currency] are what the user saw and
     * accepted. The shop is read again right before, and anything different stops the order.
     */
    suspend fun buy(id: String, cost: Int, currency: String): JsonElement = buying.withLock {
        catalog.ready()
        readShop()
        val data = catalog.data
        val shop = state.shop!!
        val same = (shop.daily + shop.night + shop.accessories).filter { (data.skin(it.item)?.id ?: it.item) == id }
        val sale = same.firstOrNull { it.cost == cost && it.currency == currency } ?: throw IllegalStateException(if (same.isEmpty()) "buy_gone" else "buy_price")
        if (sale.offer.isEmpty()) throw IllegalStateException("buy_unsure")
        val name = data.skin(sale.item)?.name ?: data.things[sale.item]?.name.orEmpty()
        val skin = data.skin(sale.item) != null
        if (skin) { readOwned(); if (id in state.owned) throw IllegalStateException("buy_owned") }
        val before = state.wallet[currency] ?: 0
        if (before < cost) throw IllegalStateException("buy_balance")
        log.info("valorant", "ordering $name for $cost")
        val status = try {
            // once: if the answer gets lost, the balance tells what happened, and nothing is ordered twice
            // accessories also want the price; without it Riot takes the order and then fails it (2026-12-25)
            val price = if (sale in shop.accessories) mapOf("PurchasePrice" to mapOf(currency to cost)) else emptyMap()
            val order = riot.call("POST", "/store/v1/order/", toJson(mapOf("XID" to UUID.randomUUID().toString(), "OfferID" to sale.offer) + price).toString(), once = true)
            log.info("valorant", "order: ${plain(order)}")
            var status = order.str("Status").orEmpty()
            val number = order.str("OrderID")
            for (i in 1..20) if (status == "ACCEPTED" && number != null) {
                delay(second)
                val now = maybe { riot.call("GET", "/store/v1/order/$number") } ?: continue
                status = now.str("Status") ?: status
                if (status != "ACCEPTED") log.info("valorant", "order: ${plain(now)}")
            }
            status
        } catch (e: IOException) {
            log.warn("valorant", "order: ${e.message}")
            if (e.message.orEmpty().startsWith("HTTP 4")) "FAILED" else ""
        }
        for (i in 1..3) {
            maybe { readShop() }
            if (skin) maybe { readOwned() }
            if (status == "FAILED" || (state.wallet[currency] ?: 0) != before) break
            delay(2 * second)
        }
        val paid = before - (state.wallet[currency] ?: 0)
        log.info("valorant", "order ${status.ifEmpty { "without an answer" }}, paid $paid")
        if (paid <= 0 && !(skin && id in state.owned)) throw IllegalStateException(if (status == "FAILED") "buy_refused" else "buy_unknown")
        wishes.granted(setOf(id))
        host.event(Event(System.currentTimeMillis(), "valorant", "bought", name, "", data.skin(sale.item)?.image ?: data.things[sale.item]?.image.orEmpty()), notify = false)
        obj("paid" to paid, "left" to (state.wallet[currency] ?: 0))
    }

    /** Riot's answer for the log, without the ids. */
    private fun plain(answer: JsonElement) = answer.toString().replace(Regex("[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}"), "…").take(400)

    /** The account is gone from the app. */
    fun close() { guarding?.cancel(); guarding = null; live.stop(); friends.stop(); loop?.cancel(); loop = null; nextAt(null) }

    fun wish(id: String, on: Boolean) = wishes.set(id, on)

    // ---------------------------------------------------------------- profile, career, pass, skins

    private suspend fun readProfile() {
        val loadout = maybe { riot.call("GET", Arsenal.PATH) }
        val identity = loadout.obj("Identity")
        val level = maybe { riot.call("GET", "/account-xp/v1/players/{me}").obj("Progress").int("Level") }
        change { it.copy(level = level ?: identity.int("AccountLevel") ?: it.level) }
        if (loadout.arr("Guns").isNotEmpty()) wear(loadout as JsonObject)
    }

    private suspend fun readCareer() {
        val mmr = riot.call("GET", "/mmr/v1/players/{me}")
        val updates = maybe { riot.call("GET", "/mmr/v1/players/{me}/competitiveupdates?startIndex=0&endIndex=20&queue=competitive") }.arr("Matches")
        change { it.copy(rank = Career.rank(mmr, updates, catalog.data)) }
        val gained = updates.associate { it.str("MatchID") to it.int("RankedRatingEarned") }
        val history = riot.call("GET", "/match-history/v1/history/{me}?startIndex=0&endIndex=20").arr("History").mapNotNull { it.str("MatchID") }
        val known = state.matches.filter { !it.partial && it.format == Played.NOW }.map { it.id }.toSet() + gone
        // the history may be shorter than the list of ranked games (seen: 1 against 20)
        details((history + updates.mapNotNull { it.str("MatchID") }).distinct().filter { it !in known })
        val rest = updates.mapNotNull(::ranked)
        change { s -> s.copy(matches = (s.matches + rest).distinctBy { it.id }.sortedByDescending { it.start }.take(KEPT)) }
        change { s -> s.copy(matches = s.matches.map { m -> gained[m.id]?.let { m.copy(rr = it) } ?: m }) }
    }

    /** What the ranked updates alone say of a match. */
    private fun ranked(u: JsonElement): Played? = Played(u.str("MatchID") ?: return null, "competitive", u.str("MapID").orEmpty(), "", false, 0, 0, false, 0, 0, 0, 0, 0, u.long("MatchStartTime") ?: return null, u.int("RankedRatingEarned"), partial = true)

    private suspend fun details(ids: List<String>) {
        for (part in ids.chunked(4)) coroutineScope { // shown as they arrive
            val found = part.map { id -> async { maybe { Career.played(riot.call("GET", "/match-details/v1/matches/$id"), riot.puuid) } } }.awaitAll().filterNotNull()
            gone += part - found.map { it.id }.toSet()
            change { s -> s.copy(matches = (found.map { new -> new.copy(rr = s.matches.firstOrNull { it.id == new.id }?.rr) } + s.matches).distinctBy { it.id }.sortedByDescending { it.start }.take(KEPT)) }
        }
    }

    /** Twenty matches further back; how many were new. */
    suspend fun older(): Int {
        catalog.ready()
        val from = maxOf(20, state.depth)
        val ids = maybe { riot.call("GET", "/match-history/v1/history/{me}?startIndex=$from&endIndex=${from + 20}") }.arr("History").mapNotNull { it.str("MatchID") }
        val known = state.matches.filter { !it.partial && it.format == Played.NOW }.map { it.id }.toSet() + gone
        val before = state.matches.size
        details(ids.filter { it !in known })
        change { it.copy(depth = if (ids.isEmpty()) from else from + 20) }
        return state.matches.size - before
    }

    suspend fun guide() = catalog.guide()

    /** The region's best in this act, a hundred at a time, or whose name starts with [query]. */
    suspend fun leaderboard(from: Int, query: String): JsonElement {
        val data = catalog.ready()
        val act = data.act(System.currentTimeMillis()) ?: throw IOException("no act")
        val answer = riot.call("GET", "/mmr/v1/leaderboards/affinity/${riot.region}/queue/competitive/season/$act?startIndex=$from&size=100" + if (query.isBlank()) "" else "&query=${java.net.URLEncoder.encode(query.trim(), "UTF-8")}")
        return obj("act" to data.seasons[act]?.name.orEmpty(), "total" to (answer.int("totalPlayers") ?: 0), "players" to answer.arr("Players").map { p ->
            val hidden = p.bool("IsAnonymized") == true || p.str("gameName").isNullOrEmpty()
            obj("id" to if (hidden) "" else p.str("puuid"), "name" to if (hidden) "" else "${p.str("gameName")}#${p.str("tagLine")}", "place" to p.int("leaderboardRank"), "rr" to p.int("rankedRating"), "wins" to p.int("numberOfWins"),
                "rank" to data.ranks[p.int("competitiveTier") ?: 0]?.icon.orEmpty(), "face" to if (hidden) "" else data.things[p.str("PlayerCardID")]?.image.orEmpty(), "me" to (p.str("puuid") == riot.puuid))
        })
    }

    /** What anybody can see of a player who shows their name: rank, acts and ranked games. Whoever hides it stays hidden. */
    suspend fun profile(id: String): JsonElement {
        require(Regex("[0-9a-zA-Z-]{1,60}").matches(id)) { "not a player" }
        val data = catalog.ready()
        val name = (riot.call("PUT", "/name-service/v2/players", toJson(listOf(id)).toString()) as? List<*>).orEmpty().map { it as JsonElement }.firstOrNull { it.str("Subject") == id }
        if (name.str("GameName").isNullOrEmpty()) throw IllegalStateException("hidden_player")
        val updates = maybe { riot.call("GET", "/mmr/v1/players/$id/competitiveupdates?startIndex=0&endIndex=20&queue=competitive") }.arr("Matches")
        val rank = Career.rank(riot.call("GET", "/mmr/v1/players/$id"), updates, data)
        return obj("id" to id, "name" to name.str("GameName"), "tag" to name.str("TagLine").orEmpty(), "rank" to show(rank, data), "matches" to updates.mapNotNull(::ranked).map { Career.show(it, data) })
    }

    suspend fun stats(queue: String): JsonElement = Career.summary(state.matches, queue, catalog.ready(), System.currentTimeMillis())

    /** Both teams of one match, as it was after the game: Riot leaves out the names of players who hide theirs, and so do we. */
    suspend fun match(id: String): JsonElement {
        val data = catalog.ready()
        val match = details[id] ?: riot.call("GET", "/match-details/v1/matches/$id").also { details[id] = it; if (details.size > 8) details.remove(details.keys.first()) }
        val names = maybe { riot.call("PUT", "/name-service/v2/players", toJson(match.arr("players").map { it.str("subject") }).toString()) as? List<*> }.orEmpty()
            .associate { (it as JsonElement).str("Subject") to it.str("GameName").orEmpty() }
        return Career.match(match, riot.puuid, names, data)
    }

    /** The game's inbox: what came of reports, notices about the account. */
    private suspend fun readMail() {
        val letters = (riot.at("GET", SGP, "/mailbox/v1/{me}/product/valorant") as? List<*>).orEmpty().map { it as JsonElement }.map { m ->
            // the message is JSON inside JSON, and says different things for each kind; names of other people stay out
            val inside = runCatching { json.parseToJsonElement(m.str("message").orEmpty()) }.getOrNull() as? JsonObject
            Letter(m.str("mailId").orEmpty(), m.arr("tags").firstOrNull()?.toString()?.trim('"').orEmpty(), inside.str("category") ?: inside.str("title").orEmpty(), inside.str("body") ?: inside.str("text").orEmpty(), m.long("createdAt") ?: 0, m.str("state") == "NEW")
        }.filter { it.id.isNotEmpty() }.sortedByDescending { it.at }
        change { it.copy(mail = letters) }
    }

    /** Deletes a message from the game too: only when the user asks. */
    suspend fun deleteMail(id: String) {
        require(Regex("[0-9a-zA-Z-]{1,60}").matches(id)) { "not a message" }
        riot.at("DELETE", SGP, "/mailbox/v1/{me}/mail/$id")
        change { s -> s.copy(mail = s.mail.filter { it.id != id }) }
    }

    /** Whether the account may play. A new penalty and the end of one are told at once. */
    private suspend fun readPenalties() {
        val answer = riot.call("GET", Penalties.PATH)
        val now = System.currentTimeMillis()
        val current = Penalties.parse(answer, now)
        val before = state.penalties
        val new = current.filter { p -> before.none { it.id == p.id } }
        val over = before.filter { p -> current.none { it.id == p.id } }
        if (new.isNotEmpty()) log.info("valorant", "penalties: ${new.joinToString { "${it.kind} ${it.why}" }} [${Penalties.shape(answer)}]")
        // Riot's own word on what is over first: an older version may have kept it under another name
        val past = Penalties.all(answer, now).filter { !it.active(now) }
        change { s -> s.copy(penalties = current, served = (past + over + s.served).distinctBy { it.id }.filter { p -> current.none { it.id == p.id } }.sortedByDescending { it.ends }.take(30)) }
        for (p in new) host.event(Event(now, "valorant", "penalty", readable(p.why).ifEmpty { "VALORANT" }, if (p.ends > 0 && !p.permanent(now)) DAY_AND_HOUR.format(Instant.ofEpochMilli(p.ends).atZone(java.time.ZoneId.systemDefault())) else ""))
        for (p in over.filter { it.kind != "warning" }) host.event(Event(now, "valorant", "penalty_over", readable(p.why).ifEmpty { "VALORANT" }, ""))
        current.filter { it.ends > now }.minOfOrNull { it.ends }?.let { nextCheck = minOf(nextCheck, it + MINUTE) }
    }

    private suspend fun readPass() {
        val now = System.currentTimeMillis()
        val pass = catalog.data.passes.firstOrNull { now in it.start until it.end }
        val answer = riot.call("GET", "/contracts/v1/contracts/{me}")
        val mine = answer.arr("Contracts").firstOrNull { it.str("ContractDefinitionID") == pass?.id }
        change { s ->
            s.copy(pass = PassState(pass?.id.orEmpty(), mine.int("ProgressionLevelReached") ?: 0, mine.int("ProgressionTowardsNextLevel") ?: 0, answer.arr("Missions").map { m ->
                MissionState(m.str("ID").orEmpty(), m.obj("Objectives").orEmpty().values.sumOf { it.toString().toIntOrNull() ?: 0 }, m.bool("Complete") == true, time(m.str("ExpirationTime")))
            }, catalog.data.passes.filter { it.event && now in it.start until it.end }.map { e ->
                val mine = answer.arr("Contracts").firstOrNull { it.str("ContractDefinitionID") == e.id }
                EventState(e.id, mine.int("ProgressionLevelReached") ?: 0, mine.int("ProgressionTowardsNextLevel") ?: 0)
            }))
        }
    }

    private suspend fun readOwned() {
        val levels = mine(Arsenal.LEVEL).mapNotNull { it.str("ItemID") }.toSet()
        val owned = levels.mapNotNull { catalog.data.skin(it)?.id }.toSet()
        // bought in the game since the last look; what was already there says nothing (the wish may be for another account)
        if (state.owned.isNotEmpty()) wishes.granted(owned - state.owned)
        change { it.copy(owned = owned, items = it.items?.copy(levels = levels)) }
    }

    private suspend fun mine(type: String) = riot.call("GET", "/store/v1/entitlements/{me}/$type").arr("Entitlements")

    // ---------------------------------------------------------------- loadout

    private fun wear(loadout: JsonObject) = change { it.copy(loadout = loadout, card = loadout.obj("Identity").str("PlayerCardID") ?: it.card, title = loadout.obj("Identity").str("PlayerTitleID") ?: it.title) }

    /** The loadout and everything that can go in it. */
    private suspend fun readItems() = coroutineScope {
        val old = state.items ?: Items()
        // a kind Riot doesn't answer about keeps what was known
        fun ids(type: String, known: Set<String>) = async { maybe { mine(type).mapNotNull { it.str("ItemID") }.toSet() } ?: known }
        val levels = async { mine(Arsenal.LEVEL).mapNotNull { it.str("ItemID") }.toSet() }
        val loadout = async { riot.call("GET", Arsenal.PATH) }
        val buddies = async { maybe { mine(Arsenal.BUDDY).mapNotNull { x -> x.str("InstanceID")?.let { it to x.str("ItemID").orEmpty() } }.toMap() } ?: old.buddies }
        val chromas = ids(Arsenal.CHROMA, old.chromas); val sprays = ids(Arsenal.SPRAY, old.sprays); val flex = ids(Arsenal.FLEX, old.flex)
        val cards = ids(Arsenal.CARD, old.cards); val titles = ids(Arsenal.TITLE, old.titles)
        val items = Items(levels.await(), chromas.await(), buddies.await(), sprays.await(), flex.await(), cards.await(), titles.await())
        change { it.copy(items = items, owned = items.levels.mapNotNull { id -> catalog.data.skin(id)?.id }.toSet()) }
        (loadout.await() as? JsonObject)?.takeIf { it.arr("Guns").isNotEmpty() }?.let(::wear)
    }

    private suspend fun items(): Items { catalog.ready(); if (state.items == null) readItems(); return state.items!! }

    /** Looks nobody buys: every weapon's standard one, and the first color of a skin comes with it. */
    private fun free(data: CatalogData): Set<String> = data.weapons.flatMapTo(HashSet()) { w -> w.standard.levels.map { it.id } } + (data.skins.values + data.weapons.map { it.standard }).mapNotNull { it.chromas.firstOrNull()?.id }

    /** Changes the loadout Riot has at this moment (the game may have changed it too) and checks that it stayed. */
    private suspend fun dress(what: String, edit: (JsonObject) -> JsonObject) = dressing.withLock {
        val now = riot.call("GET", Arsenal.PATH) as? JsonObject
        if (now == null || now.arr("Guns").isEmpty()) throw IOException("no loadout")
        val next = edit(now)
        if (Arsenal.essence(next) == Arsenal.essence(now)) return@withLock wear(now)
        val answer = try {
            riot.call("PUT", Arsenal.PATH, next.toString())
        } catch (e: IOException) {
            log.warn("valorant", "loadout, $what: ${e.message}")
            throw if (e.message.orEmpty().startsWith("HTTP 4")) IllegalStateException("equip_refused") else e
        }
        val after = (answer as? JsonObject)?.takeIf { it.arr("Guns").isNotEmpty() } ?: riot.call("GET", Arsenal.PATH) as JsonObject
        change { it.copy(before = Arsenal.keep(now)) }
        wear(after)
        val stayed = Arsenal.essence(edit(after)) == Arsenal.essence(after)
        log.info("valorant", "loadout: $what${if (stayed) "" else ", but Riot kept something else"}")
        if (!stayed) throw IllegalStateException("equip_refused")
    }

    // ---------------------------------------------------------------- crosshairs of the game

    private val aiming = Mutex()

    /** The player's settings as Riot keeps them, packed. Only with the owner's permission ([ValorantSettings.aim]). */
    private suspend fun gameSettings(): Packed {
        if (!host.settings.valorant.aim) throw IllegalStateException("aim_consent")
        val answer = riot.settings("GET", GameSettings.READ) ?: throw IllegalStateException("aim_login")
        if (!answer.ok) throw IOException("HTTP ${answer.status} from the game's settings")
        val all = json.parseToJsonElement(answer.body)
        return Packed(all.str("data") ?: throw IllegalStateException("aim_none"), all.prim("modified")?.content.orEmpty().take(40))
    }

    /** [modified]: when Riot last got them, in seconds, thousandths or as text; not always there. */
    private class Packed(val data: String, val modified: String) {
        val saved get() = modified.toDoubleOrNull()?.toLong()?.let { if (it in 1..99_999_999_999) it * 1000 else it.coerceAtLeast(0) } ?: runCatching { Instant.parse(modified).toEpochMilli() }.getOrDefault(0)
        val mark get() = data.encodeUtf8().sha256().hex()
    }

    private fun showAims(aims: GameSettings.Kept, from: Packed) = obj(
        // since the app's last change: still ours to the letter, or saved again by the game
        "saved" to from.saved, "last" to (if (state.aimMark.isEmpty()) "" else if (state.aimMark == from.mark) "app" else "game"),
        "room" to (aims.aims.arr("profiles").size < MOST_AIMS), "current" to (aims.aims.int("currentProfile") ?: 0), "undo" to (state.aimPast.isNotEmpty() && sameAims(aims, GameSettings.Kept.of(state.aimAfter))),
        // the game keeps its own copy while open and may write it over ours
        "lost" to (state.aimMark != from.mark && state.aimPast.firstOrNull().let { it != null && it != state.aimAfter && sameAims(aims, GameSettings.Kept.of(it)) }), "list" to aims.shown.arr("profiles").map(GameSettings::read))
    private fun sameAims(a: GameSettings.Kept?, b: GameSettings.Kept?) = a != null && b != null && a.shown.int("currentProfile") == b.shown.int("currentProfile") && a.shown.arr("profiles").map(GameSettings::read) == b.shown.arr("profiles").map(GameSettings::read)

    suspend fun aims(): JsonElement = gameSettings().let { showAims(GameSettings.kept(GameSettings.open(it.data)) ?: throw IllegalStateException("aim_none"), it) }

    /**
     * Puts a crosshair of the editor in the game: in place of the one at [at], which is still called [was], or as a new one (-1).
     * With the game open too: then it is watched until the game closes ([watchAim]).
     */
    suspend fun sendAim(spec: JsonObject, name: String, at: Int, was: String): JsonElement {
        val called = name.trim().take(100).ifEmpty { was.ifEmpty { "GameNap" } }
        val sent = unwatched { changeAims("sent") { now ->
            val aims = now.shown // or the one in use now would go back to what the list says of it
            if (at >= 0 && aims.arr("profiles").getOrNull(at).let { it == null || it.str("profileName").orEmpty() != was }) throw IllegalStateException("aim_moved")
            now.wearing(place(aims, spec, called, at))
        } }
        return watched(sent, AimGuard(spec, called, at, was, System.currentTimeMillis()))
    }

    private fun place(aims: JsonObject, spec: JsonObject, name: String, at: Int): JsonObject {
        val list = aims.arr("profiles")
        val over = (list.getOrNull(if (at < 0) aims.int("currentProfile") ?: 0 else at) ?: list.firstOrNull()) as? JsonObject ?: throw IllegalStateException("aim_none")
        if (at < 0 && list.size >= MOST_AIMS) throw IllegalStateException("aim_full")
        val aim = GameSettings.write(over, spec, name)
        return JsonObject(aims + ("profiles" to JsonArray(if (at < 0) list + aim else list.mapIndexed { i, old -> if (i == at) aim else old })) + ("currentProfile" to JsonPrimitive(if (at < 0) list.size else at)))
    }

    private var guarding: Job? = null
    /** The game is open and hasn't read the crosshair yet: the app has to stay awake. */
    val waiting get() = signedIn && state.guard?.open == true

    /** Until the game closes, or shows it has read the crosshair, puts it back every time the game writes its old copy. */
    private fun watchAim() {
        if (state.guard == null || !signedIn || !allowed || guarding?.isActive == true) return
        guarding = scope.launch {
            var closed = 0
            var turns = 0
            while (true) {
                delay(15 * second)
                val g = state.guard ?: break
                try {
                    val open = live.running()
                    if (open && !g.open) change { s -> s.copy(guard = s.guard?.copy(open = true)) }
                    closed = if (open) 0 else closed + 1
                    if (System.currentTimeMillis() - g.since > 12 * HOUR || g.again >= 60) { log.warn("valorant", "crosshair: gave up watching"); release(); break }
                    // closed all along: there is nobody to write over it, and whoever changes it now means it
                    if (!open && !g.open) { if (closed >= 2) { release(); break } else continue }
                    // while it is open a look a minute will do; what counts is what Riot has once it closes
                    if (open && turns++ % 4 != 0) continue
                    val now = gameSettings()
                    val kept = GameSettings.kept(GameSettings.open(now.data)) ?: break
                    val aims = kept.aims
                    val ours = GameSettings.Kept.of(state.aimAfter)?.aims?.let { a -> a.arr("profiles").getOrNull(a.int("currentProfile") ?: 0) }?.let(GameSettings::read)
                    if (aims.arr("profiles").getOrNull(aims.int("currentProfile") ?: 0)?.let(GameSettings::read) != ours || kept.astray.isNotEmpty()) {
                        val list = aims.arr("profiles")
                        val at = if (g.at < 0) list.indexOfFirst { it.str("profileName") == g.name } else if (list.getOrNull(g.at).str("profileName").orEmpty() == g.was) g.at else list.indexOfFirst { it.str("profileName").orEmpty() == g.was }
                        closed = 0; turns = 0
                        change { s -> s.copy(guard = s.guard?.copy(again = g.again + 1)) }
                        changeAims("the game wrote over it, sent again", { past, before -> listOf(before) + past.drop(1) }) { it.wearing(place(it.shown, g.aim, g.name, at)) }
                    } else if (now.mark != state.aimMark) { // the game's own copy has it: it was read
                        log.info("valorant", "crosshair: the game has it"); release(); break
                    } else if (closed >= 2) {
                        log.info("valorant", "crosshair: the game is closed, it will be there next time")
                        if (g.open) host.event(Event(System.currentTimeMillis(), "valorant", "aim_ready", g.name, "", ""), record = false)
                        release(); break
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: IllegalStateException) {
                    if (e.message == "aim_refused") continue // the game may write between our sending and our look at it: once more
                    // no permission, no sign-in, no room: nothing more to do by itself
                    log.warn("valorant", "crosshair: stopped watching, ${e.message}"); release(); break
                } catch (e: Exception) {
                    log.debug("valorant", "crosshair: ${e.message}") // the network: next time
                }
            }
        }
    }

    private fun release() = change { it.copy(guard = null) }

    /** Lets the game do what it wants with it. */
    fun stopAim() { guarding?.cancel(); guarding = null; release() }

    /** Makes the crosshair at [at], still called [was], the one in use. */
    suspend fun wearAim(at: Int, was: String): JsonElement {
        var aim: JsonObject? = null
        val sent = unwatched { changeAims("in use") { now ->
            val chosen = now.shown.arr("profiles").getOrNull(at)?.takeIf { it.str("profileName").orEmpty() == was } ?: throw IllegalStateException("aim_moved")
            aim = GameSettings.read(chosen)
            now.wearing(JsonObject(now.shown + ("currentProfile" to JsonPrimitive(at))))
        } }
        return watched(sent, AimGuard(aim!!, was, at, was, System.currentTimeMillis()))
    }

    /** The watch over the crosshair before may be about to put it back, over the new one: it waits, and goes on if the new one fails. */
    private suspend fun <T> unwatched(block: suspend () -> T): T {
        guarding?.cancelAndJoin(); guarding = null
        return try { block() } catch (e: Exception) { watchAim(); throw e }
    }

    /** With the game open, what was sent has to be kept until it closes. */
    private suspend fun watched(sent: JsonObject, guard: AimGuard): JsonObject {
        val open = runCatching { live.running() }.onFailure { if (it is CancellationException) throw it }.getOrDefault(false)
        change { it.copy(guard = guard.copy(open = open)) }
        watchAim()
        return JsonObject(sent + ("open" to JsonPrimitive(open)))
    }

    /** The crosshairs as they were before the last change, and then before the one before it. Only while nobody else changed them. */
    suspend fun undoAim(): JsonElement {
        stopAim()
        return changeAims("put back", { past, _ -> past.drop(1) }) { now ->
            if (!sameAims(now, GameSettings.Kept.of(state.aimAfter))) throw IllegalStateException("aim_moved")
            GameSettings.Kept.of(state.aimPast.firstOrNull().orEmpty()) ?: throw IllegalStateException("aim_none")
        }
    }

    /** [past]: what there is to undo after this, from what there was and the crosshairs of now; null: these come first. */
    private suspend fun changeAims(what: String, past: ((List<String>, String) -> List<String>)? = null, edit: (GameSettings.Kept) -> GameSettings.Kept): JsonObject = aiming.withLock {
        val packed = gameSettings()
        val settings = GameSettings.open(packed.data)
        val before = GameSettings.kept(settings) ?: throw IllegalStateException("aim_none")
        val after = edit(before)
        val next = GameSettings.with(settings, after)
        File(dataDir, "game-settings.bak").writeText(packed.data) // everything, as it was: stays on the phone
        val was = state.aimPast to state.aimAfter
        // written down first: if the app dies in the middle, the way back is still there
        change { it.copy(aimPast = past?.invoke(it.aimPast, before.toString()) ?: (listOf(before.toString()) + it.aimPast).take(10), aimAfter = after.toString()) }
        fun never(why: Exception): Nothing { change { it.copy(aimPast = was.first, aimAfter = was.second) }; throw why }
        var cut: IOException? = null
        try {
            val answer = riot.settings("PUT", GameSettings.WRITE, obj("type" to GameSettings.TYPE, "data" to GameSettings.close(next)).toString()) ?: never(IllegalStateException("aim_login"))
            if (!answer.ok) { log.warn("valorant", "crosshair: HTTP ${answer.status}"); never(IllegalStateException("aim_refused")) }
        } catch (e: IOException) {
            cut = e // it may have arrived all the same: what Riot has now tells
        }
        val kept = gameSettings()
        val stayed = sameAims(GameSettings.kept(GameSettings.open(kept.data)), after)
        if (!stayed && cut != null) never(cut)
        change { it.copy(aimMark = kept.mark) }
        if (GameSettings.rest(GameSettings.open(kept.data)) == GameSettings.rest(settings)) log.info("valorant", "crosshair: keys, sensitivity and the rest are as they were") else log.warn("valorant", "crosshair: something else in the settings changed meanwhile")
        log.info("valorant", "crosshair: $what${if (stayed) "" else ", but Riot kept something else"}")
        if (!stayed) throw IllegalStateException("aim_refused")
        showAims(after, kept)
    }

    /** One thing of the loadout: `weapon` with `skin`, `level`, `chroma` and/or `buddy` (empty: none); `slot` with `item`; `card`; `title`. */
    suspend fun equip(wanted: JsonObject) {
        val items = items()
        val data = catalog.data
        val worn = Arsenal.worn(state.loadout)
        val free = free(data)
        fun own(id: String, all: Set<String>) { if (id !in all && id !in worn && id !in free) throw IllegalStateException("equip_missing") }
        val edits = ArrayList<(JsonObject) -> JsonObject>()
        val name = ArrayList<String>()
        wanted.str("weapon")?.let { weapon ->
            val gun = data.weapons.first { it.id == weapon }
            wanted.str("skin")?.let { id ->
                val skin = if (id == gun.standard.id) gun.standard else data.skins.getValue(id)
                val level = skin.levels.first { it.id == wanted.str("level") }.id
                val chroma = skin.chromas.first { it.id == wanted.str("chroma") }.id
                own(level, items.levels); own(chroma, items.chromas)
                edits += { Arsenal.skin(it, weapon, skin.id, level, chroma) }; name += skin.name
            }
            wanted.str("buddy")?.let { level ->
                val copies = items.buddies.filterValues { it == level }.keys.sorted()
                if (level.isNotEmpty() && copies.isEmpty()) throw IllegalStateException("equip_missing")
                edits += { Arsenal.buddy(it, weapon, level, data.things[level]?.of.orEmpty(), copies) }; name += data.things[level]?.name ?: "no buddy"
            }
        }
        wanted.int("slot")?.let { slot ->
            val item = wanted.str("item")!!
            own(item, items.sprays + items.flex)
            edits += { Arsenal.expression(it, slot, if (data.things[item]?.kind == "flex") Arsenal.FLEX else Arsenal.SPRAY, item) }; name += data.things[item]?.name.orEmpty()
        }
        wanted.str("card")?.let { id -> own(id, items.cards); edits += { Arsenal.identity(it, "PlayerCardID", id) }; name += data.things[id]?.name.orEmpty() }
        wanted.str("title")?.let { id -> own(id, items.titles); edits += { Arsenal.identity(it, "PlayerTitleID", id) }; name += data.things[id]?.name.orEmpty() }
        if (edits.isEmpty()) throw IllegalArgumentException("nothing to equip")
        dress(name.joinToString(" + ")) { edits.fold(it) { all, edit -> edit(all) } }
    }

    /** Any owned skin on each weapon, at its best level; buddies, sprays and card stay. With [tiers], only skins of them: other weapons stay too. */
    suspend fun shuffle(tiers: Set<String> = emptySet(), random: Random = Random) {
        val items = items()
        val data = catalog.data
        val picks = data.weapons.mapNotNull { w ->
            val skin = data.skins.values.filter { it.weapon == w.name && it.id in state.owned && (tiers.isEmpty() || it.tier in tiers) }.randomOrNull(random) ?: return@mapNotNull null
            val chroma = skin.chromas.filterIndexed { i, c -> i == 0 || c.id in items.chromas }.randomOrNull(random) ?: return@mapNotNull null
            Triple(w.id, skin, (skin.levels.lastOrNull { it.id in items.levels } ?: return@mapNotNull null).id to chroma.id)
        }
        if (picks.isEmpty()) throw IllegalStateException("equip_none")
        dress("shuffled ${picks.size} weapons") { picks.fold(it) { all, (weapon, skin, look) -> Arsenal.skin(all, weapon, skin.id, look.first, look.second) } }
    }

    private suspend fun restore(what: String, saved: JsonObject) {
        val items = items()
        val free = free(catalog.data) + Arsenal.worn(state.loadout)
        dress(what) { Arsenal.restore(it, saved, items, free) }
    }

    suspend fun undo() {
        restore("undone", state.before ?: throw IllegalStateException("nothing to undo"))
        change { it.copy(before = null) } // one step: the button would undo the undoing
    }

    /** What is worn now, under a name; [id]: over a preset that exists. */
    suspend fun savePreset(id: String?, name: String) {
        val now = Arsenal.keep(riot.call("GET", Arsenal.PATH) as JsonObject)
        if (now.arr("Guns").isEmpty()) throw IOException("no loadout")
        val preset = Preset(id ?: UUID.randomUUID().toString().take(8), name.trim().take(24).ifEmpty { "${state.presets.size + 1}" }, now)
        change { s -> s.copy(presets = if (id == null) (s.presets + preset).takeLast(30) else s.presets.map { if (it.id == id) preset else it }) }
    }

    fun renamePreset(id: String, name: String) = change { s -> s.copy(presets = s.presets.map { if (it.id == id && name.isNotBlank()) it.copy(name = name.trim().take(24)) else it }) }
    fun deletePreset(id: String) = change { s -> s.copy(presets = s.presets.filter { it.id != id }, mapPresets = s.mapPresets.filterValues { it != id }) }
    fun mapPreset(map: String, preset: String) = change { s -> s.copy(mapPresets = if (preset.isEmpty()) s.mapPresets - map else s.mapPresets + (map to preset)) }
    suspend fun usePreset(id: String) = state.presets.first { it.id == id }.let { restore("preset", it.loadout) }

    /** What can go on one place: a weapon's id, or `buddy`, `expression`, `card`, `title`. */
    /** What fits in a [place] of the loadout; with [all], also what the account doesn't have. */
    suspend fun gear(place: String, all: Boolean = false): JsonElement {
        val items = items()
        val data = catalog.data
        val worn = Arsenal.worn(state.loadout)
        fun things(ids: Collection<String>) = ids.mapNotNull { id -> data.things[id]?.let { obj("id" to id, "name" to it.name, "image" to it.image, "kind" to it.kind, "moving" to it.moving, "own" to true) } }
        fun others(vararg kinds: String, mine: Collection<String>) = if (!all) emptyList() else data.things.filter { it.value.kind in kinds && it.key !in mine && it.value.name.isNotEmpty() && (it.value.image.isNotEmpty() || it.value.kind == "title") }.map { (id, x) -> obj("id" to id, "name" to x.name, "image" to x.image, "kind" to x.kind, "moving" to x.moving, "own" to false) }.sortedBy { it.str("name") }
        val on = state.loadout.arr("Guns").mapNotNull { it.str("CharmInstanceID") }.toSet()
        return toJson(when (place) {
            "buddy" -> items.buddies.entries.groupBy({ it.value }, { it.key }).mapNotNull { (id, copies) ->
                data.things[id]?.let { obj("id" to id, "name" to it.name, "image" to it.image, "kind" to it.kind, "copies" to copies.size, "free" to copies.count { c -> c !in on }, "own" to true) }
            } + others("buddy", mine = items.buddies.values.toSet())
            "expression" -> (items.sprays + items.flex + worn.filter { data.things[it]?.kind in setOf("spray", "flex") }).let { things(it) + others("spray", "flex", mine = it) }
            "card", "title" -> ((if (place == "card") items.cards else items.titles) + worn.filter { data.things[it]?.kind == place }).let { things(it) + others(place, mine = it) }
            else -> {
                val weapon = data.weapons.first { it.id == place }
                val free = free(data)
                (listOf(weapon.standard) + data.skins.values.filter { it.weapon == weapon.name && (all || it.id in state.owned) }.sortedWith(compareBy({ it.id !in state.owned }, { -(data.tiers[it.tier]?.rank ?: -1) }))).map { s ->
                    obj(
                        "own" to (s === weapon.standard || s.id in state.owned), "id" to s.id, "name" to s.name, "image" to s.image, "tier" to s.tier,
                        "levels" to s.levels.map { obj("id" to it.id, "kind" to it.kind, "own" to (it.id in items.levels || it.id in free || it.id in worn)) },
                        "chromas" to s.chromas.map { obj("id" to it.id, "name" to it.name, "image" to it.image, "swatch" to it.swatch, "own" to (it.id in items.chromas || it.id in free || it.id in worn)) },
                    )
                }
            }
        })
    }

    private fun show(r: RankState, data: CatalogData): JsonObject {
        fun rank(tier: Int) = data.ranks[tier].let { obj("name" to it?.name.orEmpty(), "icon" to it?.icon.orEmpty(), "color" to it?.color.orEmpty()) }
        return obj("now" to rank(r.tier), "tier" to r.tier, "rr" to r.rr, "peak" to rank(r.peak), "peakSeason" to r.peakSeason, "wins" to r.wins, "games" to r.games, "points" to r.points,
            "acts" to r.acts.map { a -> obj("name" to a.name, "rank" to rank(a.byTier.keys.maxOrNull() ?: a.tier), "end" to rank(a.tier), "rr" to a.rr, "wins" to a.wins, "games" to a.games, "place" to a.place, "colors" to a.byTier.entries.sortedByDescending { it.key }.flatMap { (tier, n) -> List(minOf(n, 49)) { data.ranks[tier]?.color.orEmpty() } }.take(49)) })
    }

    private fun show(p: Penalty, now: Long) = obj("id" to p.id, "kind" to (if (p.kind == "ban" && p.format == 0) "other" else p.kind), "why" to readable(p.why), "ends" to p.ends, "permanent" to p.permanent(now), "games" to p.games, "queues" to p.queues, "blocks" to p.blocks, "since" to p.since)

    private fun showLoadout(loadout: JsonObject, data: CatalogData): JsonObject {
        fun thing(id: String?) = data.things[id].let { obj("id" to id.orEmpty(), "name" to it?.name.orEmpty(), "image" to it?.image.orEmpty(), "kind" to it?.kind.orEmpty()) }
        val guns = loadout.arr("Guns").associateBy { it.str("ID") }
        val now = Arsenal.essence(loadout)
        return obj(
            "guns" to data.weapons.mapNotNull { w ->
                val gun = guns[w.id] ?: return@mapNotNull null
                val id = gun.str("SkinID")
                val skin = data.skins[id] ?: if (id == w.random?.id) w.random!! else w.standard
                val chroma = skin.chromas.firstOrNull { it.id == gun.str("ChromaID") }
                obj(
                    "id" to w.id, "weapon" to w.name, "kind" to w.kind, "skin" to skin.id, "name" to skin.name, "tier" to skin.tier, "image" to (chroma?.image?.ifEmpty { null } ?: skin.image),
                    "level" to gun.str("SkinLevelID").orEmpty(), "chroma" to gun.str("ChromaID").orEmpty(), "buddy" to gun.str("CharmLevelID")?.let { thing(it) },
                )
            },
            "wheel" to loadout.arr("ActiveExpressions").map { thing(it.str("AssetID")) },
            "card" to thing(loadout.obj("Identity").str("PlayerCardID")), "title" to thing(loadout.obj("Identity").str("PlayerTitleID")),
            "presets" to state.presets.map { obj("id" to it.id, "name" to it.name, "on" to (Arsenal.essence(it.loadout) == now)) }, "canUndo" to (state.before != null && Arsenal.essence(state.before) != now),
        )
    }

    // ---------------------------------------------------------------- UI

    /** Every skin of the game, small: the list has over a thousand. */
    suspend fun skins(): JsonElement {
        val data = catalog.ready()
        return toJson(data.skins.values.filter { it.tier.isNotEmpty() || it.id in state.owned }.sortedByDescending { data.tiers[it.tier]?.rank ?: -1 }.map {
            obj("id" to it.id, "name" to it.name, "image" to it.image, "weapon" to it.weapon, "tier" to it.tier, "price" to standardPrice(it, data))
        })
    }

    /** Every shop this phone has seen, newest first: by day, by week (accessories), and each skin with how often it came. */
    suspend fun past(): JsonElement {
        val data = catalog.ready()
        fun skin(id: String) = data.skins[id]?.let { obj("id" to it.id, "name" to it.name, "image" to it.image, "tier" to it.tier) }
        val times = state.days.values.flatten().groupingBy { it }.eachCount()
        return obj(
            "days" to state.days.entries.reversed().map { (day, ids) -> obj("day" to day, "items" to ids.mapNotNull(::skin)) },
            "weeks" to state.weeks.entries.reversed().map { (day, ids) -> obj("day" to day, "items" to ids.mapNotNull { id -> data.things[id]?.let { obj("id" to id, "name" to it.name, "image" to it.image, "tier" to "") } }) },
            "skins" to times.entries.sortedByDescending { it.value }.mapNotNull { (id, n) -> skin(id)?.let { JsonObject(it + obj("times" to n, "last" to state.days.entries.last { d -> id in d.value }.key)) } },
        )
    }

    /** Every `spray`, `card`, `buddy`, `title` or `flex` of the game. */
    suspend fun things(kind: String): JsonElement {
        val items = items()
        return toJson(catalog.data.things.filter { it.value.kind == kind && it.value.name.isNotEmpty() }.map { (id, x) -> obj("id" to id, "name" to x.name, "image" to x.image, "kind" to kind, "owned" to items.has(id)) })
    }

    suspend fun skin(id: String): JsonElement {
        val data = catalog.ready()
        val skin = data.skin(id) ?: throw IllegalArgumentException("unknown skin")
        fun looks(list: List<Look>) = list.map { obj("name" to it.name, "image" to it.image, "video" to it.video, "swatch" to it.swatch, "kind" to it.kind) }
        return obj(
            "id" to skin.id, "name" to skin.name, "image" to skin.image, "weapon" to skin.weapon, "tier" to skin.tier, "price" to standardPrice(skin, data),
            "levels" to looks(skin.levels), "chromas" to looks(skin.chromas), "seen" to state.days.filterValues { skin.id in it }.keys.toList().asReversed(),
        )
    }

    private fun show(sale: Sale, data: CatalogData): JsonObject {
        val skin = data.skin(sale.item)
        val thing = data.things[sale.item]
        return obj(
            "id" to (skin?.id ?: sale.item), "name" to (skin?.name ?: thing?.name ?: "?"), "image" to (skin?.image ?: thing?.image.orEmpty()), "kind" to (if (skin != null) "skin" else thing?.kind ?: "?"),
            "tier" to skin?.tier.orEmpty(), "cost" to sale.cost, "was" to sale.was, "currency" to sale.currency,
            "canBuy" to sale.offer.isNotEmpty(), "owned" to (if (skin != null) skin.id in state.owned else state.items?.has(sale.item) == true), "wished" to (idOf(sale, data) in wishes.ids),
        )
    }

    fun snapshot(): JsonObject {
        val s = state
        val data = catalog.data
        val now = System.currentTimeMillis()
        val pass = data.passes.firstOrNull { it.id == s.pass?.id }
        fun reward(level: PassLevel) = (data.skin(level.item)?.let { it.name to it.image } ?: data.things[level.item]?.let { it.name to it.image }).let { obj("name" to it?.first.orEmpty(), "image" to it?.second.orEmpty()) }
        return obj(
            "loggedIn" to signedIn, "name" to s.name, "tag" to s.tag, "region" to riot.region, "problem" to (problem ?: if (!signedIn && s.name.isNotEmpty()) "signed_out" else null), "busy" to busy.toList(), "level" to s.level,
            "card" to data.things[s.card]?.wide.orEmpty(), "face" to data.things[s.card]?.image.orEmpty(), "title" to data.things[s.title]?.name.orEmpty(),
            "wallet" to obj("vp" to (s.wallet[VP] ?: 0), "rp" to (s.wallet[RP] ?: 0), "kc" to (s.wallet[KC] ?: 0)),
            "icons" to obj("vp" to data.things[VP]?.image, "rp" to data.things[RP]?.image, "kc" to data.things[KC]?.image),
            "tiersOwned" to s.owned.mapNotNull { data.skins[it]?.tier?.ifEmpty { null } }.distinct(),
            "tiers" to data.tiers.mapValues { (_, t) -> obj("name" to t.name, "color" to t.color, "icon" to t.icon, "rank" to t.rank) },
            "shop" to s.shop?.let { shop ->
                obj(
                    "at" to shop.at, "daily" to (if (shop.dailyEnds > now) shop.daily.map { show(it, data) } else emptyList()), "dailyEnds" to shop.dailyEnds,
                    "accessories" to (if (shop.accessoriesEnd > now) shop.accessories.map { show(it, data) } else emptyList()), "accessoriesEnd" to shop.accessoriesEnd,
                    "night" to (if (shop.nightEnds > now) shop.night.map { show(it, data) } else emptyList()), "nightEnds" to shop.nightEnds,
                    "bundles" to shop.bundles.filter { it.ends > now }.map { b ->
                        obj("id" to b.id, "name" to data.bundles[b.id]?.name.orEmpty(), "image" to data.bundles[b.id]?.image.orEmpty(), "cost" to b.cost, "was" to b.was, "ends" to b.ends, "items" to b.items.map { show(it, data) })
                    },
                )
            },
            "rank" to s.rank?.let { show(it, data) },
            "matches" to s.matches.take(20).map { Career.show(it, data) }, "played" to s.matches.size,
            "pass" to s.pass?.takeIf { pass != null || it.missions.isNotEmpty() }?.let { p ->
                obj(
                    "name" to pass?.name.orEmpty(), "ends" to (pass?.end ?: 0), "level" to p.level, "levels" to (pass?.levels?.size ?: 0), "xp" to p.xp, "need" to (pass?.levels?.getOrNull(p.level)?.xp ?: 0),
                    "next" to (pass?.levels?.drop(p.level)?.take(5)?.map(::reward) ?: emptyList()),
                    "pace" to pass?.let { pace(it, p, now) },
                    "events" to p.events.mapNotNull { e -> data.passes.firstOrNull { it.id == e.id && it.end > now }?.let { x -> obj("name" to x.name, "ends" to x.end, "level" to e.level, "levels" to x.levels.size, "xp" to e.xp, "need" to (x.levels.getOrNull(e.level)?.xp ?: 0), "next" to x.levels.drop(e.level).take(3).map(::reward)) } },
                    "missions" to p.missions.mapNotNull { m -> data.missions[m.id]?.let { obj("title" to it.title, "done" to (if (m.complete) it.goal else m.done), "goal" to it.goal, "xp" to it.xp, "weekly" to it.weekly, "complete" to m.complete, "ends" to m.ends) } },
                )
            },
            "owned" to s.owned.toList(), "wishlist" to wishes.ids.toList(), "value" to s.owned.sumOf { data.skins[it]?.let { skin -> standardPrice(skin, data) } ?: 0 },
            // the crosshair being watched while the game is open
            "aimWait" to s.guard?.takeIf { it.open }?.let { obj("name" to it.name, "again" to it.again) },
            "live" to JsonObject(live.snapshot(data) + ("score" to toJson(friends.score()?.toList()))),
            "friends" to friends.snapshot(data),
            "mapPresets" to data.maps.entries.filter { it.value.scale.size == 4 }.sortedBy { it.value.name }.map { (id, m) -> obj("id" to id, "name" to m.name, "image" to m.image, "preset" to s.mapPresets[id].orEmpty()) },
            "mail" to s.mail.map { obj("id" to it.id, "kind" to it.kind.removePrefix("ga-").removeSuffix("-notification").replace('-', '_'), "title" to readable(it.title), "text" to it.text, "at" to it.at, "new" to it.new) },
            "penalties" to s.penalties.filter { it.active(now) }.map { show(it, now) }, "served" to s.served.map { show(it, now) },
            "loadout" to s.loadout?.takeIf { data.weapons.isNotEmpty() }?.let { showLoadout(it, data) },
            "days" to s.days.size,
        )
    }

    suspend fun diagnose(d: Diagnostics) {
        d.check("Valorant catalogue") { catalog.ready().let { "${it.skins.size} skins, ${it.version}" } }
        d.check("Valorant account") { if (!signedIn) throw Skip("not signed in"); riot.call("GET", "/store/v1/wallet/{me}"); "valid, region ${riot.region}" }
        d.check("Valorant shop") { if (!signedIn) throw Skip("not signed in"); parseShop(riot.call("POST", "/store/v3/storefront/{me}", "{}"), System.currentTimeMillis()).let { "${it.daily.size} today, ${it.accessories.size} accessories, ${it.bundles.size} bundles, night market ${if (it.night.isEmpty()) "closed" else "open"}" } }
        d.check("Valorant career") { if (!signedIn) throw Skip("not signed in"); "rank ${riot.call("GET", "/mmr/v1/players/{me}").obj("LatestCompetitiveUpdate").int("TierAfterUpdate") ?: "none"}, ${riot.call("GET", "/match-history/v1/history/{me}?startIndex=0&endIndex=20").arr("History").size} recent matches" }
        d.check("Valorant loadout") { if (!signedIn) throw Skip("not signed in"); riot.call("GET", Arsenal.PATH).let { "${it.arr("Guns").size} weapons, ${it.arr("ActiveExpressions").size} expressions, v${it.int("Version")}" } }
        // what the web sign-in is allowed to do: decides whether the crosshair, the mail, the party and the friends are possible (docs/PLAN.md)
        for ((name, server, path) in listOf(
            Triple("settings", "player-preferences-usw2.pp.sgp.pvp.net", "/playerPref/v3/getPreference/Ares.PlayerSettings"),
            Triple("mail", "{cluster}.pp.sgp.pvp.net", "/mailbox/v1/{me}/product/valorant"), Triple("party", "glz-{region}-1.{shard}.a.pvp.net", "/parties/v1/players/{me}"),
            Triple("chat", "riot-geo.pas.si.riotgames.com", "/pas/v1/service/chat"), Triple("penalties", "pd.{shard}.a.pvp.net", Penalties.PATH),
        )) d.check("Valorant reach: $name") { if (!signedIn) throw Skip("not signed in"); riot.probe(server, path) + (if (name == "penalties") "; ${Penalties.shape(riot.call("GET", path))}" else "") + if (name == "settings") "; with more permissions: ${riot.probe(server, path, MORE)}" else "" }
        d.check("Valorant session") { if (!signedIn) throw Skip("not signed in"); live.session() }
        d.check("Valorant friends") { if (!signedIn) throw Skip("not signed in"); friends.test() }
        if (host.settings.valorant.aim) d.check("Valorant crosshair access") {
            if (!signedIn) throw Skip("not signed in")
            gameSettings().let { p -> "modified ${p.modified.ifEmpty { "?" }}${if (state.aimMark.isEmpty()) "" else if (state.aimMark == p.mark) ", by the app" else ", by the game"}; " + GameSettings.shape(GameSettings.open(p.data)) }
        }
        d.check("Valorant reach: ban") { if (!signedIn) throw Skip("not signed in"); riot.banned(MORE) }
        d.check("Valorant pass") { if (!signedIn) throw Skip("not signed in"); riot.call("GET", "/contracts/v1/contracts/{me}").let { "${it.arr("Contracts").size} contracts, ${it.arr("Missions").size} missions" } }
    }

    companion object {
        const val VP = "85ad13f7-3d1b-5128-9eb2-7cd8ee0b5741"
        const val RP = "e59aa87c-4cbf-517a-5983-6e81511be9b7"
        const val KC = "85ca954a-41f2-ce94-9b45-8ca3dd39a00d"
        private const val SGP = "{cluster}.pp.sgp.pvp.net"
        private const val MORE = "link ban lol_region lol summoner offline_access"
        private val DAY_AND_HOUR = java.time.format.DateTimeFormatter.ofPattern("dd/MM HH:mm")

        /** `QUEUE_DODGE` or `QueueDodge` → "Queue dodge". */
        internal fun readable(name: String) = name.replace(Regex("(?<=[a-z])(?=[A-Z])"), " ").replace('_', ' ').trim().lowercase().replaceFirstChar(Char::uppercase)
        /** The game has no room for more. */
        private const val MOST_AIMS = 15
        private const val MINUTE = 60_000L
        private const val HOUR = 60 * MINUTE
        private const val KEPT = 300

        private fun time(iso: String?) = runCatching { Instant.parse(iso).toEpochMilli() }.getOrDefault(0)

        /** How much a day is missing to finish the pass, and how much a day it has been so far. The epilogue only counts once the pass itself is done. */
        internal fun pace(pass: Pass, state: PassState, now: Long): JsonObject {
            val goal = if (state.level < pass.main) pass.main else pass.levels.size
            val left = (pass.levels.subList(minOf(state.level, goal), goal).sumOf { it.xp } - state.xp).coerceAtLeast(0)
            val earned = pass.levels.take(state.level).sumOf { it.xp } + state.xp
            fun days(from: Long, to: Long) = ((to - from) / (24.0 * HOUR)).coerceAtLeast(1.0)
            val average = earned / days(pass.start, now)
            var reach = earned + average * days(now, pass.end)
            val level = pass.levels.indexOfFirst { reach -= it.xp; reach < 0 }.let { if (it < 0) pass.levels.size else it }
            return obj("goal" to goal, "left" to left, "perDay" to (left / days(now, pass.end)).toInt(), "average" to average.toInt(), "reach" to level, "days" to days(now, pass.end).toInt())
        }

        /** Usual shop price by rarity; the real one is only known while the skin is in a shop. Knives cost twice as much. */
        internal fun standardPrice(skin: Skin, data: CatalogData): Int {
            val gun = when (data.tiers[skin.tier]?.name) { "Select" -> 875; "Deluxe" -> 1275; "Premium" -> 1775; "Exclusive" -> 2175; "Ultra" -> 2475; else -> 0 }
            return if (skin.melee) gun * 2 else gun
        }

        internal fun parseShop(answer: JsonElement, now: Long): ValorantShop {
            fun ends(seconds: Long?) = now + (seconds ?: 0) * 1000
            fun price(cost: JsonObject?) = (cost?.entries?.firstOrNull { it.key == VP } ?: cost?.entries?.firstOrNull()).let { (it?.key ?: VP) to (it?.value?.toString()?.toIntOrNull() ?: 0) }
            fun sale(offer: JsonElement?): Sale? {
                val item = offer.arr("Rewards").firstOrNull().str("ItemID") ?: offer.str("OfferID") ?: return null
                return price(offer.obj("Cost")).let { (currency, cost) -> Sale(item, cost, currency, offer = if (offer.bool("IsDirectPurchase") == false) "" else offer.str("OfferID").orEmpty()) }
            }
            val panel = answer.obj("SkinsPanelLayout")
            val accessory = answer.obj("AccessoryStore")
            val night = answer.obj("BonusStore")
            val featured = answer.obj("FeaturedBundle")
            return ValorantShop(
                at = now, daily = panel.arr("SingleItemStoreOffers").mapNotNull(::sale), dailyEnds = ends(panel.long("SingleItemOffersRemainingDurationInSeconds")),
                accessories = accessory.arr("AccessoryStoreOffers").mapNotNull { sale(it.obj("Offer")) }, accessoriesEnd = ends(accessory.long("AccessoryStoreRemainingDurationInSeconds")),
                night = night.arr("BonusStoreOffers").mapNotNull { o ->
                    // the discount has an order number of its own; the skin's would be charged in full
                    sale(o.obj("Offer"))?.let { it.copy(cost = price(o.obj("DiscountCosts")).second, was = it.cost, offer = o.str("BonusOfferID").orEmpty()) }
                }, nightEnds = ends(night.long("BonusStoreRemainingDurationInSeconds")),
                bundles = (featured.arr("Bundles").ifEmpty { listOfNotNull(featured.obj("Bundle")) }).map { b ->
                    val items = b.arr("Items").map { i -> Sale(i.obj("Item").str("ItemID").orEmpty(), i.int("DiscountedPrice") ?: 0, i.str("CurrencyID") ?: VP, i.int("BasePrice") ?: 0) }
                    Bundle(
                        b.str("DataAssetID").orEmpty(), b.obj("TotalDiscountedCost")?.let { price(it).second } ?: items.sumOf { it.cost }, b.obj("TotalBaseCost")?.let { price(it).second } ?: items.sumOf { it.was },
                        ends(b.long("DurationRemainingInSeconds")), items,
                    )
                },
            )
        }
    }
}
