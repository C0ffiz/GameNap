package io.github.c0ffiz.gamenap.core.dst

import io.github.c0ffiz.gamenap.core.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import java.io.File

/** What the DST module needs from Steam; an interface so tests don't need a Steam account. */
interface TicketSource {
    val online: Boolean
    val loggedIn: Boolean
    var needed: Boolean

    /** Whether this account has [app] open on another device. Just after connecting, waits for Steam to say so. */
    suspend fun openElsewhere(app: Int): Boolean

    /** Hex auth ticket for the game; [showPlaying] first tells Steam the game is running. */
    suspend fun <T> withTicket(app: Int, showPlaying: Boolean, use: suspend (hex: String) -> T): T
}

@Serializable
data class DstGift(val time: Long, val source: String, val item: String)

@Serializable
data class DstState(val ticks: Int = 0, val lastTick: Long = 0, val items: Int = 0, val gifts: List<DstGift> = emptyList(), val lastDaily: Long = 0, val klei: KleiTotal? = null)

/**
 * Don't Starve Together's weekly gifts without running the game: Klei's item server credits play
 * time from a heartbeat every 6 minutes ("Tick"). Protocol documented by oddstab/dst-gift-bot (MIT).
 *
 * 8 timed gifts a week (reset: Thursday 21:40 UTC) plus one a day.
 *
 * Klei keeps one session per account: a sign-in here ends the one of the game open on the PC, which then
 * can't go to the caves or back (black screen). So nothing talks to Klei while the game is open there.
 */
class DstEngine(
    private val host: Host,
    private val scope: CoroutineScope,
    private val steam: TicketSource,
    dataDir: File,
    /** Text of Klei's account page, or null if it can't be read (not connected, or no WebView here). */
    private val readKleiPage: suspend () -> String? = { null },
    private val loginUrl: String = "https://login.kleientertainment.com/login/LoginViaSteam",
    private val itemsUrl: String = "https://items.kleientertainment.com/clientitems/DST/",
    private val buildsUrl: String = "https://s3.amazonaws.com/dstbuilds/builds.json",
    private val tickEvery: Long = 360_000,
) {
    private class Refused(val code: String) : Exception(code)

    private val log get() = host.log
    private val store = Store(File(dataDir, "dst.json"), DstState.serializer(), DstState())
    private var job: Job? = null
    private val wake = Channel<Unit>(Channel.CONFLATED)
    private var token: String? = null
    private var tokenTime = 0L
    private var build: String? = null
    private var showPlaying = false
    private var gameWasOpen = false
    private var nextTick = 0L
    private var nextDaily = 0L
    private var nextInventory = 0L
    private var nextKlei = 0L
    var status = Status("stopped"); private set

    val running get() = job?.isActive == true
    val state get() = store.value

    fun start() {
        if (running) return
        nextDaily = 0; nextInventory = 0
        job = scope.launch {
            var failures = 0
            while (true) {
                val wait = try {
                    step().also { failures = 0 }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    failures++
                    log.warn("dst", "${e.message ?: e.javaClass.simpleName}")
                    val notOwned = e.message.orEmpty().startsWith("no ownership ticket")
                    set(if (notOwned) "not_owned" else "retrying", e.message.orEmpty())
                    if (notOwned) 6 * 3_600_000L else minOf(60_000L shl minOf(failures, 4), tickEvery)
                }
                withTimeoutOrNull(wait) { wake.receive() }
            }
        }
        host.touch("dst")
    }

    fun stop() {
        job?.cancel(); job = null
        steam.needed = false
        token = null
        set("stopped")
    }

    /** Try again right now (also called when Steam comes online). */
    fun poke() { wake.trySend(Unit) }

    private fun set(code: String, arg: String = "") {
        if (status.code != code) log.info("dst", "$code $arg".trim())
        status = Status(code, arg)
        host.touch("dst")
    }

    fun weekStart(now: Long = System.currentTimeMillis()) = now - Math.floorMod(now - WEEK_ANCHOR, WEEK)
    private fun received(source: String, since: Long = weekStart()) = state.gifts.count { it.time >= since && it.source == source }

    /** Klei's own total when we have this week's, plus what came after reading it; else only our gifts. */
    private val official get() = state.klei?.takeIf { it.readAt >= weekStart() }
    private val limit get() = official?.limit ?: WEEKLY_GIFTS
    private fun earned() = minOf(limit, official?.let { it.earned + received("timed", it.readAt) } ?: received("timed"))

    /** Page text from the "connect" screen or a background read; false if the total isn't in it. */
    fun kleiPage(text: String): Boolean {
        val total = KleiAccount.parse(text) ?: return false
        if (total.earned != official?.earned) log.info("dst", "Klei account: ${total.earned}/${total.limit} this week")
        store.update { it.copy(klei = total) }
        nextKlei = System.currentTimeMillis() + KLEI_EVERY
        host.touch("dst")
        poke()
        return true
    }

    /** Reads the page again now if the last total is older than [maxAge]. */
    suspend fun refreshKlei(maxAge: Long = 0): Boolean {
        val last = state.klei ?: return false // never connected: nothing to refresh
        if (System.currentTimeMillis() - last.readAt < maxAge) return true
        nextKlei = System.currentTimeMillis() + KLEI_EVERY
        return kleiPage(readKleiPage() ?: return false)
    }

    fun forgetKlei() { store.update { it.copy(klei = null) }; host.touch("dst") }

    /** One round; returns how long to wait before the next. */
    private suspend fun step(): Long {
        val now = System.currentTimeMillis()
        if (steam.loggedIn && steam.online) {
            if (steam.openElsewhere(APP)) return paused(now)
            if (gameWasOpen) { gameWasOpen = false; nextKlei = 0 } // the total now has the gifts earned in the game
        }
        if (now >= nextKlei) guarded(log, "dst", "Klei account") { refreshKlei(maxAge = 60_000) }
        val weekDone = earned() >= limit
        val dailyDue = now - state.lastDaily > 20 * 3_600_000L && now >= nextDaily
        if (weekDone && !dailyDue) {
            steam.needed = false // nothing to earn: let Steam disconnect
            set("week_done")
            return (minOf(weekStart() + WEEK, maxOf(state.lastDaily + 20 * 3_600_000L, nextDaily)) - now + 1_000).coerceAtLeast(60_000)
        }
        if (!steam.loggedIn) { set("needs_steam"); return 600_000 }
        steam.needed = true
        if (!steam.online) { set("waiting_steam"); return 30_000 }
        if (steam.openElsewhere(APP)) return paused(now) // opened while the page was being read
        if (now < nextTick && !dailyDue) return nextTick - now
        if (token == null || now - tokenTime > 600_000) login()

        if (dailyDue) {
            nextDaily = now + 3_600_000
            if (gift(call("DailyGift", "ClientToken"), "daily")) store.update { it.copy(lastDaily = now) }
        }
        if (!weekDone && now >= nextTick) {
            val answer = try {
                call("Tick", "Token")
            } catch (e: Refused) {
                if (e.code != "E_UNOPENED_ITEMS" || !host.settings.dst.autoOpen) throw e
                inventory() // an unopened box blocks every later gift
                call("Tick", "Token")
            }
            nextTick = now + tickEvery
            store.update { it.copy(ticks = it.ticks + 1, lastTick = now) }
            if (gift(answer, "timed")) { nextInventory = 0; nextKlei = 0 }
        }
        if (now >= nextInventory) {
            nextInventory = now + 36 * 60_000
            guarded(log, "dst", "Inventory") { inventory() }
        }
        set("running")
        return (nextTick - System.currentTimeMillis()).coerceIn(1_000, tickEvery)
    }

    /** The game on the PC earns the same gifts, so nothing is lost. [poke] comes as soon as it closes. */
    private fun paused(now: Long): Long {
        token = null // the game's sign-in ended ours
        gameWasOpen = true
        if (earned() >= limit) { // only the daily gift is missing: look again later, without holding the connection
            nextDaily = now + 3_600_000
            steam.needed = false
        }
        set("game_open")
        return PAUSE
    }

    private suspend fun login() {
        set("logging_in")
        val agent = "DontStarveTogether/${build ?: latestBuild().also { build = it }}"
        suspend fun attempt() = steam.withTicket(APP, showPlaying) { ticket ->
            post(loginUrl, obj("SteamTicket" to ticket, "appid" to "$APP", "Game" to "DontStarveTogether"), agent)
        }
        val answer = try {
            attempt()
        } catch (e: Refused) {
            if (e.code != "E_INVALID_TICKET" || showPlaying) { build = null; throw e }
            showPlaying = true // some ticket checks want the game to look like it is running
            attempt()
        }
        token = answer.str("Token")?.ifEmpty { null } ?: throw Refused("no token")
        tokenTime = System.currentTimeMillis()
        log.info("dst", "Logged in to Klei (build $build)")
    }

    /** The game build goes in the User-Agent; Klei publishes the current one for server hosts. */
    private suspend fun latestBuild(): String {
        val answer = host.http.request("GET", buildsUrl, maxTries = 3)
        return (json.parseToJsonElement(answer.body).arr("release").lastOrNull()?.toString()?.trim('"')) ?: throw Refused("no DST build list")
    }

    /** Tick calls the field "Token", everything else "ClientToken". */
    private suspend fun call(endpoint: String, tokenField: String, vararg extra: Pair<String, Any?>): JsonObject {
        suspend fun once() = post(itemsUrl + endpoint, obj(tokenField to token, *extra), "DontStarveTogether/$build")
        return try {
            once()
        } catch (e: Refused) {
            if (e.code != "E_INVALID_TOKEN") throw e
            login()
            once()
        }
    }

    private suspend fun post(url: String, body: JsonObject, agent: String): JsonObject {
        val answer = host.http.request("POST", url, mapOf("User-Agent" to agent, "Accept" to "application/json"), body.toString(), maxTries = 4)
        val data = runCatching { json.parseToJsonElement(answer.body) as JsonObject }.getOrNull() ?: throw Refused("HTTP ${answer.status}")
        if (data.bool("Error") == true) throw Refused(data.str("ErrorCode") ?: "HTTP ${answer.status}")
        return data
    }

    private fun gift(answer: JsonObject, source: String): Boolean {
        if (answer.bool("GiftReceived") != true) return false
        val item = pretty(answer.str("ItemType").orEmpty())
        store.update { it.copy(gifts = (listOf(DstGift(System.currentTimeMillis(), source, item)) + it.gifts).take(100)) }
        host.event(Event(System.currentTimeMillis(), "dst", "gift", item, "Don't Starve Together"))
        return true
    }

    private suspend fun inventory() {
        val items = call("GetAllItems", "ClientToken", "InventoryStateToken" to "", "CheckTwitchEntitlements" to true).arr("Items")
        store.update { it.copy(items = items.size) }
        if (host.settings.dst.autoOpen) for (box in items.filter { (it.int("Context") ?: 1) != 1 }) {
            call("SetItemOpened", "ClientToken", "ItemID" to (box as JsonObject)["ItemID"])
            log.info("dst", "Opened ${pretty(box.str("ItemType").orEmpty())}")
        }
    }

    /** Signs in to Klei and reads the inventory; claims and opens nothing. */
    suspend fun diagnose(d: Diagnostics, owned: Boolean) = d.check("DST gifts") {
        if (!steam.loggedIn) throw Skip("needs Steam")
        if (!owned) throw Skip("game not in the library")
        if (steam.online && steam.openElsewhere(APP)) throw Skip("the game is open on another device")
        val before = status
        try {
            if (token == null) login()
            val items = call("GetAllItems", "ClientToken", "InventoryStateToken" to "", "CheckTwitchEntitlements" to true).arr("Items").size
            "signed in to Klei (build $build${if (showPlaying) ", game shown as running" else ""}), $items items, ${state.ticks} signals sent, ${earned()}/$limit this week"
        } finally {
            if (status.code == "logging_in") status = before
            host.touch("dst")
        }
    }

    fun snapshot() = obj(
        "running" to running, "status" to status.toJson(), "timed" to earned(), "limit" to limit,
        "official" to (official != null), "lastDaily" to maxOf(state.lastDaily, state.klei?.lastDaily ?: 0),
        "resetAt" to weekStart() + WEEK, "ticks" to state.ticks, "minutes" to state.ticks * 6, "lastTick" to state.lastTick, "nextTick" to nextTick,
        "items" to state.items, "gifts" to state.gifts.take(20).map { obj("time" to it.time, "source" to it.source, "item" to it.item) },
    )

    companion object {
        const val APP = 322330
        const val WEEKLY_GIFTS = 8
        private const val PAUSE = 600_000L
        private const val KLEI_EVERY = 3 * 3_600_000L
        const val WEEK = 7 * 86_400_000L
        const val WEEK_ANCHOR = 1_767_303_600_000L // a Thursday 21:40 UTC

        /** BODY_BUTTONS_BLUE_SKY -> Buttons Blue Sky */
        fun pretty(prefab: String) = prefab.lowercase().split('_').filter { it.isNotEmpty() }
            .joinToString(" ") { it.replaceFirstChar(Char::uppercase) }.ifEmpty { "?" }
    }
}
