package io.github.c0ffiz.gamenap.core.stores

import io.github.c0ffiz.gamenap.core.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import java.io.File
import kotlin.random.Random

@Serializable
data class Claim(val state: String, val at: Long, val detail: String = "", val tries: Int = 0)

@Serializable
data class ShopState(
    val offers: List<Offer> = emptyList(),
    val claims: Map<String, Claim> = emptyMap(),
    val library: List<StoreGame> = emptyList(),
    val offersAt: Long = 0,
    val libraryAt: Long = 0,
)

@Serializable
data class StoresState(val shops: Map<String, ShopState> = emptyMap())

/** Browser pages of the device; null [hidden] on a computer, where claiming is left to the user's browser. */
interface Pages {
    /** The same browser as another person: cookies of [seat] (`epic@2`), apart from everybody else's. */
    fun of(seat: String): Pages = this

    /** Whether [of] really keeps accounts apart on this device. */
    val separate: Boolean get() = true

    /** Runs [use] with a page nobody sees. */
    suspend fun hidden(use: suspend (Page) -> Unit)
    fun forget(sites: List<String>)

    /** The browser's cookies for a site, as a request header; null if there are none. */
    fun cookies(site: String): String? = null

    /** Stores what a site's `Set-Cookie` headers said. */
    fun keepCookies(site: String, headers: List<String>) {}

    /** Ask the system to wake the app for [MinerApp.visits] at [time]; null: no more. */
    fun wakeAt(time: Long?)
}

/**
 * Watches every signed-in [Shop]: reads what is free, claims what the account doesn't have and keeps
 * its library. Needs no permanent service: a visit every few hours, or right after the next offer starts.
 */
class StoresEngine(
    private val host: Host,
    private val scope: CoroutineScope,
    dataDir: File,
    shops: List<Shop>,
    private val pages: Pages?,
    private val second: Long = 1_000,
    /** Tells when the next visit is due; null: none. */
    private val nextAt: (Long?) -> Unit = {},
) {
    private val log get() = host.log
    var shops = shops; private set
    private val store = Store(File(dataDir, "stores.json"), StoresState.serializer(), StoresState())
    private val turn = Mutex()
    private val wake = Channel<Unit>(Channel.CONFLATED)
    private var loop: Job? = null
    private var claimJob: Job? = null
    private val nextVisit = HashMap<String, Long>()
    private val problems = HashMap<String, String>()
    private var busy: String? = null // shop being read
    private var claiming: String? = null // offer being claimed

    /** False while "Wi-Fi only" forbids the network. */
    var allowed = true

    private fun shop(id: String?) = shops.first { it.id == id }
    fun state(id: String) = store.value.shops[id] ?: ShopState()
    private fun change(id: String, block: (ShopState) -> ShopState) {
        store.update { it.copy(shops = it.shops + (id to block(it.shops[id] ?: ShopState()))) }
        host.touch("stores")
    }
    fun accountsChanged(now: List<Shop>) {
        for (gone in shops.map { it.id } - now.map { it.id }.toSet()) {
            nextVisit.remove(gone); problems.remove(gone)
            store.update { it.copy(shops = it.shops - gone) }
        }
        shops = now
        host.touch("stores"); host.touch("storeLibrary")
    }

    /** The first account of a shop is shown signed out too, with what is free; the others are nothing without a sign-in. */
    private fun shown() = shops.filter { it.loggedIn || seatId(it.id).isEmpty() || it.user.isNotEmpty() }
    /** The same thing may happen in several accounts: say whose it is. */
    private fun tell(shop: Shop, event: Event, notify: Boolean = true, record: Boolean = true) {
        val name = if (shops.count { it.loggedIn && seatBase(it.id) == seatBase(shop.id) } > 1) nameOf(shop) else ""
        host.event(event.copy(service = seatBase(shop.id), account = name, seat = seatId(shop.id)), notify, record)
    }
    fun nameOf(shop: Shop) = host.settings.accounts.firstOrNull { seat(it.service, it.id) == shop.id }?.nick.orEmpty().ifEmpty { shop.user }

    private fun auto(id: String) = host.settings.stores[id]?.autoClaim ?: true
    private fun ours(shop: Shop, offer: Offer) = offer.key.isNotEmpty() && state(shop.id).library.any { it.key == offer.key }

    /** Starts, or looks again after a change of settings, account or network. */
    fun update() {
        if (loop == null) loop = scope.launch {
            while (true) {
                check()
                val next = nextVisit.values.minOrNull() ?: Long.MAX_VALUE
                withTimeoutOrNull((next - System.currentTimeMillis()).coerceIn(60_000, VISIT_EVERY)) { wake.receive() }
            }
        } else wake.trySend(Unit)
    }

    /** Visits the shops that are due; with [force], all of them, signed in or not. */
    suspend fun check(force: Boolean = false) {
        turn.withLock {
            for (shop in shown()) {
                if (!allowed && !force) continue
                if (!shop.loggedIn && !force) { nextVisit.remove(shop.id); continue }
                if (force || System.currentTimeMillis() >= (nextVisit[shop.id] ?: 0)) visit(shop, force)
            }
        }
        nextAt(nextVisit.values.minOrNull())
    }

    private suspend fun visit(shop: Shop, force: Boolean) {
        busy = shop.id
        problems.remove(shop.id)
        host.touch("stores")
        try {
            val offers = shop.offers()
            val now = System.currentTimeMillis()
            // claims of offers that are gone are only history
            change(shop.id) { s -> s.copy(offers = offers, offersAt = now, claims = s.claims.filterKeys { id -> offers.any { it.id == id } || now - s.claims[id]!!.at < 30 * DAY }) }
            if (shop.loggedIn) {
                if (shop.email.isEmpty()) guarded(log, shop.id, "Account") { shop.readUser() }
                if (force || now - state(shop.id).libraryAt > 12 * HOUR) readLibrary(shop)
                claimAll(shop)
            }
            // offers change on the hour: come back shortly after, not with everybody else
            val nextStart = offers.filter { it.start > now }.minOfOrNull { it.start + Random.nextLong(3 * MINUTE, 20 * MINUTE) } ?: Long.MAX_VALUE
            nextVisit[shop.id] = minOf(now + VISIT_EVERY, nextStart)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log.warn(shop.id, "${e.message ?: e.javaClass.simpleName}")
            problems[shop.id] = if (e is SignedOut) "signed_out" else "error"
            if (e is SignedOut) tell(shop, Event(System.currentTimeMillis(), shop.id, "signed_out", ""), record = false)
            nextVisit[shop.id] = System.currentTimeMillis() + 30 * MINUTE
        } finally {
            busy = null
            host.touch("stores")
        }
    }

    private suspend fun readLibrary(shop: Shop) {
        val games = shop.library()
        if (games.size != state(shop.id).library.size) log.info(shop.id, "${games.size} games in the library")
        change(shop.id) { it.copy(library = games, libraryAt = System.currentTimeMillis()) }
        host.touch("storeLibrary")
    }

    private suspend fun claimAll(shop: Shop) {
        val now = System.currentTimeMillis()
        val open = state(shop.id).offers.filter { it.start <= now && now < it.end && !ours(shop, it) }
        for (offer in open) {
            val before = state(shop.id).claims[offer.id]
            if (!auto(shop.id) || pages == null) {
                if (before == null) {
                    change(shop.id) { it.copy(claims = it.claims + (offer.id to Claim("seen", now))) }
                    tell(shop, Event(now, shop.id, "new_game", offer.title, offer.price, offer.image), record = false)
                }
                continue
            }
            if (!worthTrying(before, now)) continue
            val job = scope.launch { guarded(log, shop.id, offer.title) { pages.of(shop.id).hidden { claim(it, shop, offer, interactive = false) {} } } }
            claimJob = job
            job.join()
            delay(5 * second)
        }
        if (open.any { state(shop.id).claims[it.id]?.let { c -> c.at >= now && c.state in OURS } == true }) guarded(log, shop.id, "Library") { readLibrary(shop) }
    }

    private fun worthTrying(before: Claim?, now: Long): Boolean = when (before?.state) {
        null, "seen", ClaimEnd.SIGNED_OUT.code -> true
        ClaimEnd.CLAIMED.code, ClaimEnd.OWNED.code -> false
        ClaimEnd.FAILED.code -> now - before.at > 5 * HOUR
        else -> now - before.at > 20 * HOUR && before.tries < 5
    }

    private suspend fun claim(page: Page, shop: Shop, offer: Offer, interactive: Boolean, onStep: (String) -> Unit): ClaimResult {
        claiming = offer.id
        host.touch("stores")
        try {
            val result = Claimer(shop, page, second).claim(offer, interactive, onStep)
            val before = state(shop.id).claims[offer.id]
            val now = System.currentTimeMillis()
            log.info(shop.id, "${offer.title}: ${result.end.code} ${result.detail} [${result.steps.joinToString(" > ")}]")
            if (result.page.isNotEmpty()) log.info(shop.id, "page: ${result.page}")
            change(shop.id) { it.copy(claims = it.claims + (offer.id to Claim(result.end.code, now, result.detail, (before?.tries ?: 0) + 1))) }
            if (result.end == ClaimEnd.CLAIMED) tell(shop, Event(now, shop.id, "game", offer.title, offer.price, offer.image), notify = !interactive)
            // said once per offer: it is still in the list
            else if (!interactive && result.end in setOf(ClaimEnd.NEEDS_USER, ClaimEnd.SIGNED_OUT) && before?.state != result.end.code) {
                tell(shop, Event(now, shop.id, "finish", offer.title, offer.price, offer.image), record = false)
            }
            return result
        } finally {
            claiming = null
            host.touch("stores")
        }
    }

    /** The user opened the offer's page: same steps, but waiting for them at captchas and terms. */
    suspend fun claimOnScreen(page: Page, shopId: String, offerId: String, onStep: (String) -> Unit): ClaimEnd {
        claimJob?.cancelAndJoin()
        val shop = shop(shopId)
        val offer = state(shopId).offers.first { it.id == offerId }
        val end = claim(page, shop, offer, interactive = true, onStep).end
        if (end.code in OURS) scope.launch { guarded(log, shop.id, "Library") { readLibrary(shop) } }
        return end
    }

    /** For the sign-in screen; true when done. */
    suspend fun signIn(shopId: String, url: String, pageText: String): Boolean = shop(shopId).signIn(url, pageText).also { if (it) signedIn(shopId) }
    suspend fun signInWithCode(shopId: String, text: String) { shop(shopId).signInWithCode(text); signedIn(shopId) }

    private suspend fun signedIn(id: String) {
        val me = shop(id)
        if (shops.any { it.id != id && seatBase(it.id) == seatBase(id) && it.loggedIn && it.account == me.account }) { signOut(id); throw SameAccount() }
        log.info(id, "signed in")
        problems.remove(id)
        nextVisit.remove(id)
        change(id) { it.copy(libraryAt = 0) }
        update()
    }

    suspend fun signOut(shopId: String) {
        claimJob?.cancelAndJoin()
        val shop = shop(shopId)
        shop.signOut()
        pages?.of(shop.id)?.forget(shop.sites)
        nextVisit.remove(shopId)
        problems.remove(shopId)
        change(shopId) { ShopState(offers = it.offers, offersAt = it.offersAt) }
        host.touch("storeLibrary")
        nextAt(nextVisit.values.minOrNull())
    }

    fun loginUrl(shopId: String) = shop(shopId).loginUrl

    /** Reads the account and what a claim would see; claims nothing. */
    suspend fun diagnose(d: Diagnostics) {
        for (shop in shown()) {
            val name = seatBase(shop.id).replaceFirstChar(Char::uppercase)
            d.account = seatId(shop.id)
            d.check("$name account") { if (!shop.loggedIn) throw Skip("not signed in"); shop.check() }
            d.check("$name free games") {
                val offers = shop.offers()
                val now = System.currentTimeMillis()
                val open = offers.filter { it.start <= now && now < it.end }
                "${open.size} now, ${offers.size - open.size} soon" + open.joinToString("") { "; ${it.title}: ${if (ours(shop, it)) "owned" else state(shop.id).claims[it.id]?.let { c -> "${c.state} ${c.detail}".trim() } ?: "not claimed"}" }
            }
            d.check("$name library") { if (!shop.loggedIn) throw Skip("not signed in"); "${state(shop.id).library.size} games" }
            d.check("$name claim page") {
                if (!shop.loggedIn || pages == null) throw Skip("not signed in")
                val offer = shop.offers().firstOrNull { it.start <= System.currentTimeMillis() } ?: throw Skip("nothing free now")
                var seen = ""
                pages.of(shop.id).hidden { page ->
                    page.open(offer.url)
                    withTimeoutOrNull(30 * second) {
                        while (true) {
                            delay(second)
                            seen = page.run(shop.claimScript(false))
                            if (seen.isNotEmpty() && seen !in setOf("wait", "signed_out", "user:security")) break // these may still change
                        }
                    }
                    seen = "${seen.ifEmpty { "nothing" }} (${page.run(shop.describeScript).take(300)})"
                }
                check(listOf("see:", "owned", "hold:").any(seen::startsWith)) { seen }
                seen
            }
        }
    }

    fun snapshot() = obj(
        "canClaim" to (pages != null),
        "shops" to shown().map { shop ->
            val s = state(shop.id)
            val now = System.currentTimeMillis()
            obj(
                "id" to shop.id, "loggedIn" to shop.loggedIn, "user" to shop.user, "name" to nameOf(shop), "email" to shop.email, "auto" to auto(shop.id), "busy" to (busy == shop.id),
                "problem" to (problems[shop.id] ?: if (!shop.loggedIn && shop.user.isNotEmpty()) "signed_out" else null), "checkedAt" to s.offersAt, "nextCheck" to (nextVisit[shop.id] ?: 0), "games" to s.library.size,
                "offers" to s.offers.filter { it.end > now }.map { o ->
                    val claim = s.claims[o.id]
                    val state = when {
                        o.start > now -> "upcoming"
                        claiming == o.id -> "claiming"
                        ours(shop, o) -> if (claim?.state == ClaimEnd.CLAIMED.code) "claimed" else "owned"
                        claim == null || claim.state == "seen" -> "free"
                        else -> claim.state
                    }
                    obj("id" to o.id, "title" to o.title, "image" to o.image, "price" to o.price, "url" to o.url, "start" to o.start, "end" to o.end, "state" to state, "detail" to claim?.detail.orEmpty())
                },
            )
        },
    )

    fun librarySnapshot() = toJson(shown().flatMap { shop ->
        state(shop.id).library.map { obj("shop" to shop.id, "id" to it.id, "title" to it.title, "image" to it.image, "minutes" to it.minutes, "added" to it.added) }
    })

    private companion object {
        const val MINUTE = 60_000L
        const val HOUR = 60 * MINUTE
        const val DAY = 24 * HOUR
        const val VISIT_EVERY = 6 * HOUR
        /** The game is in the account: the library has to show it. */
        val OURS = setOf(ClaimEnd.CLAIMED.code, ClaimEnd.OWNED.code)
    }
}
