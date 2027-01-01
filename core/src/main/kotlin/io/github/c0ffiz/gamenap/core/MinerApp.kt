package io.github.c0ffiz.gamenap.core

import io.github.c0ffiz.gamenap.core.dst.DstEngine
import io.github.c0ffiz.gamenap.core.dst.TicketSource
import io.github.c0ffiz.gamenap.core.steam.QueuedUnlock
import io.github.c0ffiz.gamenap.core.steam.SteamEngine
import io.github.c0ffiz.gamenap.core.stores.ClaimEnd
import io.github.c0ffiz.gamenap.core.stores.EpicEndpoints
import io.github.c0ffiz.gamenap.core.stores.EpicShop
import io.github.c0ffiz.gamenap.core.stores.GogEndpoints
import io.github.c0ffiz.gamenap.core.stores.GogShop
import io.github.c0ffiz.gamenap.core.stores.NeedsConsent
import io.github.c0ffiz.gamenap.core.stores.Page
import io.github.c0ffiz.gamenap.core.stores.Pages
import io.github.c0ffiz.gamenap.core.stores.StoresEngine
import io.github.c0ffiz.gamenap.core.twitch.TwitchEndpoints
import io.github.c0ffiz.gamenap.core.twitch.TwitchEngine
import io.github.c0ffiz.gamenap.core.twitch.TwitchLogin
import io.github.c0ffiz.gamenap.core.valorant.RiotEndpoints
import io.github.c0ffiz.gamenap.core.valorant.ValorantEngine
import io.github.c0ffiz.gamenap.core.stores.AccountShop
import io.github.c0ffiz.gamenap.core.stores.Shop
import io.github.c0ffiz.gamenap.core.valorant.ValorantCatalog
import io.github.c0ffiz.gamenap.core.valorant.Wishes
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import okhttp3.OkHttpClient
import java.io.File
import java.util.concurrent.TimeUnit

/** What the phone (or the dev server) provides. */
interface Platform {
    val secrets: SecretStore
    val deviceName: String get() = "GameNap"

    /** System version, model and the like for the self-test report. */
    fun describe(): String = System.getProperty("os.name")
    fun notify(event: Event) {}

    /** Whether Klei's account page can be opened here, its visible text (null: not signed in), and signing out of it; [seat] is the Steam account (`steam@2`). */
    val canReadKlei: Boolean get() = false
    suspend fun kleiPageText(seat: String): String? = null
    fun forgetKlei(seat: String) {}

    /** Browser pages for claiming free games; null on a computer. */
    val pages: Pages? get() = null

    /** Opens the system's installer on a downloaded update of this app; null if it can't be updated that way. */
    val installUpdate: ((File) -> Unit)? get() = null

    /** A VALORANT account (`valorant@2`) has news for what is outside of the app's screens: widgets and shortcuts. Any thread. */
    fun valorantChanged(seat: String) {}

    /** Something is being farmed or stopped being: keep the process alive (foreground service) or let it go. */
    fun activityChanged(active: Boolean) {}
}

/**
 * The whole app minus the screen. The UI (a WebView on the phone, a browser on a computer) talks to
 * it with [call] and receives JSON snapshots of the topics that changed through [listener].
 */
@OptIn(ExperimentalCoroutinesApi::class)
class MinerApp(
    private val dataDir: File,
    private val platform: Platform,
    val version: String,
    echoLog: Boolean = false,
    twitchEndpoints: TwitchEndpoints = TwitchEndpoints(),
    epicEndpoints: EpicEndpoints = EpicEndpoints(),
    gogEndpoints: GogEndpoints = GogEndpoints(),
    riotEndpoints: RiotEndpoints = RiotEndpoints(),
    /** Length of a second when claiming in a store's page; tests shorten it. */
    claimSecond: Long = 1_000,
    updatesUrl: String = Updates.LATEST,
    client: OkHttpClient = OkHttpClient.Builder().connectTimeout(15, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS).build(),
) : Host {
    /** Every engine runs on this one-at-a-time dispatcher: no locks anywhere. */
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default.limitedParallelism(1) + CoroutineExceptionHandler { _, e ->
        log.warn("app", "Unexpected: ${e.stackTraceToString().take(800)}")
    })
    override val log: Log = Log(File(dataDir, "app.log"), echoLog) { touch("log") }
    override val http = Http(client, log)
    override val secrets get() = platform.secrets
    private val store = Store(File(dataDir, "settings-v2.json"), Settings.serializer(), Settings())
    private val history = Store(File(dataDir, "history.json"), History.serializer(), History())
    override val settings get() = store.value

    /** A Steam account and the DST gifts that depend on it. */
    class SteamSeat(val steam: SteamEngine, val dst: DstEngine, val scope: CoroutineScope)

    private fun <E> seats(service: String, signedIn: (E) -> Boolean, name: (E) -> String, identity: (E) -> String?, make: (AccountHost) -> E) =
        Seats(service, this, dataDir, signedIn, name, identity, { scope.launch { reconcile() } }, make)

    private val twitches = seats("twitch", { it.loggedIn }, { it.userName.orEmpty() }, { it.userName }) { TwitchEngine(it, scope, twitchEndpoints) }
    private val steams = seats("steam", { it.steam.loggedIn }, { it.steam.name }, { it.steam.id }) { h ->
        val own = CoroutineScope(scope.coroutineContext + SupervisorJob(scope.coroutineContext.job))
        val steam = SteamEngine(h, own, h.dir, platform.deviceName)
        SteamSeat(steam, DstEngine(h, own, SteamTickets(steam), h.dir, readKleiPage = { platform.kleiPageText(seat("steam", h.id)) }), own)
    }
    private val epics = seats<Shop>("epic", { it.loggedIn }, { it.user }, { it.account }) { AccountShop(EpicShop(it, it.dir, epicEndpoints), it.id) }
    private val gogs = seats<Shop>("gog", { it.loggedIn }, { it.user }, { it.account }) { AccountShop(GogShop(it, it.dir, gogEndpoints), it.id) }
    private val shops get() = epics.all.values + gogs.all.values
    private val catalog = ValorantCatalog(this, dataDir, riotEndpoints.catalog) // one for everybody: it is big
    private val wishes = Wishes(dataDir) { valorants.all.keys.forEach { touch(seat("valorant", it)) } }
    private val valorants: Seats<ValorantEngine> = seats("valorant", { it.signedIn }, { it.state.name }, { it.puuid }) { h ->
        ValorantEngine(h, scope, h.dir, platform.pages?.of(seat("valorant", h.id)), catalog, wishes, { widgets }, riotEndpoints, claimSecond, nextAt = { wakeAt(seat("valorant", h.id), it) })
    }
    private val services = listOf(twitches, steams, epics, gogs, valorants).associateBy { it.service }
    private fun service(name: String?) = services[name] ?: throw IllegalArgumentException("unknown service")

    /** The first account of each, what the app was before it knew more than one. */
    val twitch get() = twitches.first
    val steam get() = steams.first.steam
    val dst get() = steams.first.dst
    val valorant get() = valorants.first
    val stores = StoresEngine(this, scope, dataDir, shops, platform.pages, claimSecond, nextAt = { wakeAt("stores", it) })

    val updates = Updates(this, scope, dataDir, version, platform.installUpdate, updatesUrl)

    /** Set while the UI is on screen; a new listener first gets everything, it may have missed changes. */
    @Volatile var listener: ((topic: String, data: String) -> Unit)? = null
        set(value) { field = value; if (value != null) topics().forEach(::touch) }
    private val dirty = LinkedHashSet<String>()
    private var flush: Job? = null
    private var active = false
    private var metered = false
    private var started = false
    private var held = false

    /** Something on the phone's home screen shows VALORANT: its shop is read every day even without notices. */
    var widgets = false
        set(value) { if (field != value) { field = value; valorants.all.values.forEach { it.update() } } }

    /** Null when unknown (computer); the UI offers to lift battery restrictions when false. */
    var batteryExempt: Boolean? = null
        set(value) { field = value; touch("app") }

    private class SteamTickets(private val steam: SteamEngine) : TicketSource {
        override val online get() = steam.online
        override val loggedIn get() = steam.loggedIn
        override var needed by steam::neededByOthers
        override suspend fun openElsewhere(app: Int) = steam.openElsewhere(app)
        override suspend fun <T> withTicket(app: Int, showPlaying: Boolean, use: suspend (String) -> T): T = steam.withTicket(app, showPlaying, use)
    }

    /** Resumes what was running when the app was last closed (or killed by Android). */
    fun start() = scope.launch {
        if (started) return@launch
        started = true
        reconcile()
    }

    /** After a reboot with "start with the device" off: wait for the user to open the app. */
    fun pauseUntilOpened() { scope.launch { held = true; reconcile() } }
    fun resume() { scope.launch { if (held) { held = false; reconcile() } } }

    /** Connection type, for "Wi-Fi only". */
    fun networkChanged(metered: Boolean) = scope.launch {
        if (this@MinerApp.metered != metered) { this@MinerApp.metered = metered; reconcile() }
    }

    /** Wi-Fi <-> mobile data: sockets of the old network are dead but may not notice for minutes. */
    fun networkSwitched() = scope.launch {
        log.info("app", "Network changed, reconnecting")
        http.client.connectionPool.evictAll()
        steams.all.values.forEach { it.steam.reconnectNow() }
    }

    fun visibilityChanged(visible: Boolean) = scope.launch {
        steams.all.values.forEach { it.steam.visible = visible }
        valorants.all.values.forEach { it.live.visible = visible; it.live.update(); it.friends.visible = visible; it.friends.update() }
        if (visible) launch { guarded(log, "app", "Looking for updates") { updates.check() } }
        // gifts earned by playing on the PC don't come through us
        if (visible) for ((id, s) in steams.all.toMap()) if (steams.hosts[id]?.settings?.dst?.enabled == true) guarded(log, "dst", "Klei account") { s.dst.refreshKlei(maxAge = 10 * 60_000) }
    }

    /** For the page's "sign in through Steam" step: the community cookie of the signed-in account. */
    suspend fun steamWebCookie(account: String = ""): String? = withContext(scope.coroutineContext.minusKey(Job)) { runCatching { steams[account].steam.webCookie() }.getOrNull() }

    /** Starts and stops engines to match the settings. */
    private fun reconcile() {
        if (!started) return
        val s = settings
        val allowed = !held && !(s.wifiOnly && metered)
        for ((id, twitch) in twitches.all) {
            if (twitches.hosts.getValue(id).settings.twitch.enabled && allowed && twitch.loggedIn) twitch.start() else if (twitch.running) twitch.stop()
        }
        steams.all.values.forEach { it.steam.allowed = allowed }
        syncDst()
        steams.all.values.forEach { it.steam.update() }
        stores.allowed = !(s.wifiOnly && metered) // a short visit now and then: not held back like farming
        stores.update()
        valorants.all.values.forEach { it.allowed = stores.allowed; it.update() }
        checkActive()
        topics().forEach(::touch)
    }

    /** DST needs a Steam account: it starts with the sign-in and stops with the sign-out. */
    private fun syncDst() {
        for ((id, s) in steams.all) {
            val wanted = steams.hosts.getValue(id).settings.dst.enabled && s.steam.loggedIn && s.steam.allowed
            if (wanted) s.dst.start() else if (s.dst.running) s.dst.stop()
        }
    }

    private fun checkActive() {
        val now = isActive()
        if (now != active) { active = now; platform.activityChanged(now) }
    }

    fun isActive() = !held && (
        twitches.all.any { (id, twitch) -> twitch.loggedIn && twitches.hosts.getValue(id).settings.twitch.enabled } ||
            steams.all.any { (id, seat) ->
                val s = steams.hosts.getValue(id).settings
                seat.steam.signingIn || // approving in the Steam app puts us in the background: don't get frozen meanwhile
                    seat.steam.loggedIn && (s.dst.enabled || s.steam.cards || s.steam.hours || seat.steam.hasQueue)
            } || valorants.all.any { (id, v) -> v.waiting || v.signedIn && valorants.hosts.getValue(id).settings.valorant.let { it.live || it.friends } }
        )

    // ---------------------------------------------------------------- Host

    override fun touch(topic: String) {
        synchronized(dirty) {
            dirty += topic
            if (listener != null && flush?.isActive != true) flush = scope.launch {
                delay(500)
                val topics = synchronized(dirty) { flush = null; dirty.toList().also { dirty.clear() } }
                for (t in topics) push(t)
            }
        }
        if (seatBase(topic) == "valorant") { platform.valorantChanged(topic); scope.launch { if (started) checkActive() } }
        if (seatBase(topic) in setOf("steam", "twitch")) scope.launch {
            if (seatBase(topic) == "steam") sameSteam(seatId(topic))
            if (started) { syncDst(); checkActive() } // e.g. the session expired: nothing left to keep alive
            for (s in steams.all.values) {
                val closed = s.dst.status.code == "game_open" && !s.steam.isOpenElsewhere(DstEngine.APP)
                if (s.steam.online && (closed || s.dst.status.code in setOf("waiting_steam", "needs_steam"))) s.dst.poke()
            }
        }
    }

    /** Steam's sign-in ends inside its engine: only here can the same account be noticed twice. */
    private suspend fun sameSteam(id: String) {
        if (id !in steams.all || !steams[id].steam.online || !steams.twice(id)) return
        log.warn("steam", "this account is already in the app: the second sign-in was closed")
        steams[id].steam.logout()
    }

    private fun push(topic: String) { listener?.invoke(topic, snapshot(topic).toString()) }

    override fun event(event: Event, notify: Boolean, record: Boolean) {
        if (record) history.update { it.add(event) }
        log.info(event.service, "${event.kind}: ${event.title}${if (event.detail.isEmpty()) "" else " (${event.detail})"}")
        if (notify && settings.notifications) platform.notify(event)
        touch("history")
    }

    override fun played(seconds: Long) { history.update { it.played(seconds) }; touch("history") }

    override fun updateSettings(change: (Settings) -> Settings) {
        store.update(change)
        touch("settings")
        scope.launch { reconcile() }
    }

    // ---------------------------------------------------------------- stores (sign-in and claim screens, scheduled visits)

    private suspend fun <T> onEngine(block: suspend () -> T): T = withContext(scope.coroutineContext.minusKey(Job)) { block() }

    private val wakes = HashMap<String, Long>()

    /** One alarm for everybody: the earliest visit. */
    private fun wakeAt(who: String, time: Long?) {
        if (time == null) wakes.remove(who) else wakes[who] = time
        platform.pages?.wakeAt(wakes.values.minOrNull())
    }

    /** For the system's wake-up: returns when the visits (and claims) that are due are done. */
    suspend fun visits() = onEngine { stores.check(); valorants.all.values.toList().forEach { it.check() } }

    /** Signed-in VALORANT accounts: seat and name. */
    fun valorantAccounts(): List<Pair<String, String>> = valorants.all.filter { it.value.signedIn }.keys.map { seat("valorant", it) to valorants.name(it) }

    /** What a widget shows of an account: its snapshot, with names and pictures ready even right after the app started. */
    suspend fun valorantGlance(seat: String): JsonElement = onEngine { valorants.all[seatId(seat)]?.let { it.prepare(); it.snapshot() } ?: JsonNull }

    /** Reads what is old in every account; returns when done. */
    suspend fun valorantFreshen() = onEngine { valorants.all.values.toList().forEach { it.freshen() } }

    /** Pages where the user signs in: a shop's (`epic`, `epic@2`), or `valorant`. */
    fun signInPage(site: String): String = if (seatBase(site) == "valorant") valorant.loginUrl else stores.loginUrl(site)
    suspend fun signIn(site: String, url: String, pageText: String): Boolean = onEngine { if (seatBase(site) == "valorant") signInValorant(seatId(site), url) else stores.signIn(site, url, pageText) }
    fun resumePage(site: String): String = shops.firstOrNull { it.id == site }?.resumeUrl ?: signInPage(site)

    /** The page at [url] is an answer for the app, not for the eyes. */
    fun isAnswer(site: String, url: String) = if (seatBase(site) == "valorant") url.startsWith("https://playvalorant.com/opt_in") else shops.firstOrNull { it.id == site }?.isAnswer(url) == true
    suspend fun agree(site: String, step: NeedsConsent) = onEngine { shops.first { it.id == site }.agree(step); log.info(site, "sign-in: the user accepted the ${step.message}") }

    /** Where to continue a sign-in that ended on another page of the shop; null: it is still going on. */
    fun strayed(site: String, url: String): String? = shops.firstOrNull { it.id == site }?.strayed(url)
    private suspend fun signInValorant(id: String, url: String): Boolean {
        if (!valorants[id].signIn(url)) return false
        if (valorants.twice(id)) { valorants[id].signOut(); throw SameAccount() }
        return true
    }
    suspend fun claimOnScreen(page: Page, shop: String, offer: String, onStep: (String) -> Unit): ClaimEnd = onEngine { stores.claimOnScreen(page, shop, offer, onStep) }

    // ---------------------------------------------------------------- UI

    /** Everything the UI is told about; the accounts beyond the first have topics of their own (`steam@2`). */
    fun topics() = TOPICS + twitches.all.keys.filter { it.isNotEmpty() }.flatMap { id -> listOf("twitch", "campaigns", "channels").map { seat(it, id) } } +
        steams.all.keys.filter { it.isNotEmpty() }.flatMap { id -> listOf("steam", "library", "dst").map { seat(it, id) } } +
        valorants.all.keys.filter { it.isNotEmpty() }.map { seat("valorant", it) }

    fun snapshot(topic: String): JsonElement {
        val id = seatId(topic)
        val base = seatBase(topic)
        // a push that was on its way when the account was removed
        if (id.isNotEmpty() && id !in (if (base in setOf("twitch", "campaigns", "channels")) twitches else if (base == "valorant") valorants else steams).all) return JsonNull
        return when (base) {
            "settings" -> JsonObject(json.encodeToJsonElement(Settings.serializer(), settings).jsonObject + ("own" to ownSettings()))
            "twitch" -> twitches[id].snapshot()
            "campaigns" -> twitches[id].campaignsSnapshot()
            "channels" -> twitches[id].channelsSnapshot()
            "steam" -> steams[id].steam.snapshot()
            "library" -> steams[id].steam.librarySnapshot()
            "dst" -> JsonObject(steams[id].dst.snapshot() + ("canReadKlei" to toJson(platform.canReadKlei && (id.isEmpty() || platform.pages?.separate == true))))
            "stores" -> stores.snapshot()
            "storeLibrary" -> stores.librarySnapshot()
            "history" -> json.encodeToJsonElement(History.serializer(), history.value)
            "valorant" -> valorants[id].snapshot()
            "update" -> updates.snapshot()
            "log" -> toJson(log.snapshot().map { listOf(it.time, it.level.toString(), it.tag, it.text) })
            "app" -> obj("version" to version, "metered" to metered, "blockedByNetwork" to (settings.wifiOnly && metered), "battery" to batteryExempt)
            else -> JsonNull
        }
    }

    /** What the accounts beyond the first have set for themselves, by seat. */
    private fun ownSettings() = JsonObject(services.values.flatMap { s ->
        s.hosts.filterKeys { it.isNotEmpty() }.map { (id, host) ->
            val all = json.encodeToJsonElement(Settings.serializer(), host.settings).jsonObject
            seat(s.service, id) to JsonObject(all.filterKeys { it in SECTIONS[s.service].orEmpty() })
        }
    }.toMap())

    /** One line for the ongoing notification. */
    fun summary(): String = buildList {
        fun who(s: Seats<*>, id: String, name: String) = if (s.all.size > 1 && s.name(id).isNotEmpty()) "$name (${s.name(id)})" else name
        for ((id, twitch) in twitches.all) if (twitch.running) add(who(twitches, id, "Twitch") + ": " + (twitch.activeDrops().firstOrNull()?.let { "${it.rewards} ${it.minutes}/${it.requiredMinutes} min" } ?: twitch.watching?.name ?: "…"))
        for ((id, s) in steams.all) {
            s.steam.summary()?.let { add(who(steams, id, "Steam") + ": $it") }
            if (s.dst.running) add(who(steams, id, "DST") + ": ${s.dst.snapshot().int("timed")}/${DstEngine.WEEKLY_GIFTS}")
        }
        for ((id, v) in valorants.all) if (v.waiting || v.signedIn && valorants.hosts.getValue(id).settings.valorant.let { it.live || it.friends }) add(who(valorants, id, "VALORANT"))
    }.joinToString(" · ")

    /** Runs a UI command on the engines' dispatcher and returns its answer; throws with a readable message. */
    suspend fun call(method: String, args: JsonObject): JsonElement = withContext(scope.coroutineContext.minusKey(Job)) {
        // which account of the service it is about; without it, the first
        val id = args.str("account").orEmpty()
        val twitch by lazy { twitches[id] }
        val steam by lazy { steams[id].steam }
        val dst by lazy { steams[id].dst }
        val valorant by lazy { valorants[id] }
        when (method) {
            "state" -> JsonObject(topics().associateWith(::snapshot))
            "settings.set" -> {
                val patch = JsonObject(args - "account" - "own" - "accounts")
                val service = services.values.firstOrNull { s -> SECTIONS[s.service].orEmpty().any { it in patch } }
                val host = service?.hosts?.get(id) ?: this@MinerApp
                val old = host.settings
                host.updateSettings { json.decodeFromJsonElement(Settings.serializer(), json.encodeToJsonElement(Settings.serializer(), it).jsonObject.merge(patch)) }
                val now = host.settings
                if (old.twitch.copy(enabled = false) != now.twitch.copy(enabled = false)) twitch.settingsChanged()
                if (old.steam.persona != now.steam.persona) steam.applyPersona()
                snapshot("settings")
            }
            // the same games, order and filters for every Twitch account; what is on or paused stays each one's
            "settings.spread" -> {
                val from = twitches.hosts.getValue(id).settings.twitch
                for ((other, host) in twitches.hosts) if (other != id) {
                    host.updateSettings { it.copy(twitch = from.copy(enabled = it.twitch.enabled, pausedCampaigns = it.twitch.pausedCampaigns)) }
                    twitches[other].settingsChanged()
                }
                snapshot("settings")
            }
            // only the screen cares: nothing to start or stop, nothing to send back
            "ui.open" -> { store.update { it.copy(open = it.open + (args.str("key")!! to (args.bool("on") == true))) }; JsonNull }
            "account.add" -> {
                val seats = service(args.str("service"))
                val shared = seats.service !in setOf("twitch", "steam") && platform.pages?.separate == false
                if (shared && seats.signedInCount() > 0) throw IllegalStateException("old_webview")
                JsonPrimitive(seats.free { it is SteamSeat && it.steam.signingIn }.also { stores.accountsChanged(shops); topics().forEach(::touch) })
            }
            "account.remove" -> { removeAccount(args.str("service").orEmpty(), id); JsonNull }
            "account.name" -> { service(args.str("service")).rename(id, args.str("name").orEmpty()); touch("stores"); JsonNull }
            "twitch.loginUrl" -> JsonPrimitive(TwitchLogin.url)
            "twitch.token" -> {
                val token = TwitchLogin.extractToken(args.str("url")) ?: args.str("token") ?: throw IllegalArgumentException("no token")
                twitch.login(token)
                if (twitches.twice(id)) { twitch.logout(); throw SameAccount() }
                twitches.hosts.getValue(id).updateSettings { it.copy(twitch = it.twitch.copy(enabled = true)) }
                JsonPrimitive(twitch.userName)
            }
            "twitch.logout" -> { removeAccount("twitch", id); JsonNull }
            "twitch.reload" -> { twitch.reload(); JsonNull }
            "twitch.pause" -> {
                val campaign = args.str("id")!!
                twitches.hosts.getValue(id).updateSettings { s -> s.copy(twitch = s.twitch.copy(pausedCampaigns = (s.twitch.pausedCampaigns - campaign) + if (args.bool("paused") == true) listOf(campaign) else emptyList())) }
                twitch.settingsChanged(); JsonNull
            }
            "steam.qr" -> { steam.loginWithQr(); JsonNull }
            "steam.password" -> { steam.loginWithPassword(args.str("user").orEmpty().trim(), args.str("password").orEmpty()); JsonNull }
            "steam.code" -> { steam.submitGuardCode(args.str("code").orEmpty()); JsonNull }
            "steam.useCode" -> { steam.useCodeInstead(); JsonNull }
            "steam.cancel" -> { steam.cancelLogin(); JsonNull }
            "steam.logout" -> { removeAccount("steam", id); JsonNull }
            "steam.rescan" -> { steam.rescan(); JsonNull }
            "steam.achievements" -> steam.achievements(args.int("app")!!, args.str("language") ?: "english")
            "steam.setAchievements" -> JsonPrimitive(steam.setAchievements(args.int("app")!!, args.obj("changes")!!.mapValues { it.value.jsonPrimitive.boolean }))
            "steam.queue" -> {
                steam.enqueue(args.arr("items").map { json.decodeFromJsonElement(QueuedUnlock.serializer(), it) })
                reconcile(); JsonNull
            }
            "steam.clearQueue" -> { steam.clearQueue(args.int("app")); reconcile(); JsonNull }
            "dst.kleiPage" -> JsonPrimitive(dst.kleiPage(args.str("text").orEmpty()))
            "dst.poke" -> { dst.poke(); JsonNull }
            "update.check" -> { val found = updates.check(force = true); updates.reopen(); JsonPrimitive(found) }
            "update.download" -> { updates.download(); JsonNull }
            "update.close" -> { updates.close(); JsonNull }
            "valorant.refresh" -> { valorant.refresh(force = args.bool("force") == true, gear = args.bool("gear") == true); JsonNull }
            "valorant.token" -> JsonPrimitive(signInValorant(id, args.str("url").orEmpty()))
            "valorant.logout" -> { removeAccount("valorant", id); JsonNull }
            "valorant.buy" -> valorant.buy(args.str("item")!!, args.int("cost")!!, args.str("currency")!!)
            "valorant.wish" -> { valorant.wish(args.str("id")!!, args.bool("on") == true); JsonNull }
            "valorant.gear" -> valorant.gear(args.str("place")!!, args.bool("all") == true)
            "valorant.equip" -> { valorant.equip(args); JsonNull }
            "valorant.shuffle" -> { valorant.shuffle(args.arr("tiers").map { it.toString().trim('"') }.toSet()); JsonNull }
            "valorant.undo" -> { valorant.undo(); JsonNull }
            "valorant.savePreset" -> { valorant.savePreset(args.str("id"), args.str("name").orEmpty()); JsonNull }
            "valorant.renamePreset" -> { valorant.renamePreset(args.str("id")!!, args.str("name").orEmpty()); JsonNull }
            "valorant.usePreset" -> { valorant.usePreset(args.str("id")!!); JsonNull }
            "valorant.deletePreset" -> { valorant.deletePreset(args.str("id")!!); JsonNull }
            "valorant.deleteMail" -> { valorant.deleteMail(args.str("id")!!); JsonNull }
            "valorant.live" -> { valorant.live.open = args.bool("on") == true; valorant.live.update(); JsonNull }
            "valorant.friends" -> { valorant.friends.open = args.bool("on") == true; valorant.friends.update(); JsonNull }
            "valorant.friend" -> { valorant.friends.act(args.str("what")!!, args.str("id").orEmpty(), args.str("text").orEmpty()); JsonNull }
            "valorant.bell" -> { valorant.friends.bell(args.str("id")!!, args.bool("on") == true); JsonNull }
            "valorant.party" -> { valorant.live.act(args.str("what")!!, args.str("value").orEmpty()); JsonNull }
            "valorant.mapPreset" -> { valorant.mapPreset(args.str("map")!!, args.str("preset").orEmpty()); JsonNull }
            "valorant.aims" -> valorant.aims()
            "valorant.sendAim" -> valorant.sendAim(args.obj("aim")!!, args.str("name").orEmpty(), args.int("at") ?: -1, args.str("was").orEmpty())
            "valorant.wearAim" -> valorant.wearAim(args.int("at") ?: -1, args.str("was").orEmpty())
            "valorant.undoAim" -> valorant.undoAim()
            "valorant.stopAim" -> { valorant.stopAim(); JsonNull }
            "valorant.guide" -> valorant.guide()
            "valorant.leaderboard" -> valorant.leaderboard(args.int("from") ?: 0, args.str("query").orEmpty())
            "valorant.profile" -> valorant.profile(args.str("id")!!)
            "valorant.past" -> valorant.past()
            "valorant.stats" -> valorant.stats(args.str("queue").orEmpty())
            "valorant.older" -> JsonPrimitive(valorant.older())
            "valorant.skins" -> valorant.skins()
            "valorant.things" -> valorant.things(args.str("kind")!!)
            "valorant.skin" -> valorant.skin(args.str("id")!!)
            "valorant.match" -> valorant.match(args.str("id")!!)
            "stores.loginUrl" -> JsonPrimitive(signInPage(args.str("shop")!!))
            "stores.code" -> { stores.signInWithCode(args.str("shop")!!, args.str("code").orEmpty()); JsonNull }
            "stores.logout" -> { args.str("shop")!!.let { removeAccount(seatBase(it), seatId(it)) }; JsonNull }
            "stores.refresh" -> { scope.launch { stores.check(force = true) }; JsonNull }
            "diagnose" -> {
                val d = Diagnostics("GameNap $version | ${platform.describe()} | battery exempt: ${batteryExempt ?: "?"} | metered: $metered", log)
                for ((n, e) in twitches.all.filter { it.key.isEmpty() || it.value.loggedIn }) { d.account = n; e.diagnose(d) }
                for ((n, e) in steams.all.filter { it.key.isEmpty() || it.value.steam.loggedIn }) {
                    d.account = n
                    e.steam.diagnose(d)
                    e.dst.diagnose(d, e.steam.ownsDst)
                    d.check("Klei account total") {
                        if (e.dst.state.klei == null) throw Skip("not connected")
                        val text = platform.kleiPageText(seat("steam", n)) ?: throw Skip("signed out of the Klei page")
                        check(e.dst.kleiPage(text)) { "page read, total not found; numbers on it: ${Regex("\\d+ ?/ ?\\d+").findAll(text).take(4).joinToString { it.value }}" }
                        e.dst.state.klei!!.let { "${it.earned}/${it.limit}" }
                    }
                }
                stores.diagnose(d)
                for ((n, e) in valorants.all.filter { it.key.isEmpty() || it.value.signedIn }) { d.account = n; e.diagnose(d) }
                d.result()
            }
            "history.clear" -> { history.update { it.copy(events = emptyList()) }; touch("history"); JsonNull }
            "log.verbose" -> { log.verbose = args.bool("on") == true; JsonNull }
            "log.clear" -> { log.clear(); JsonNull }
            else -> throw IllegalArgumentException("unknown method $method")
        }
    }

    /** Signs out; an account beyond the first disappears with everything it had. */
    private suspend fun removeAccount(service: String, id: String) {
        val name = seat(service, id)
        when (service) {
            "twitch" -> { twitches[id].logout(); twitches.hosts.getValue(id).updateSettings { it.copy(twitch = it.twitch.copy(enabled = false)) } }
            "steam" -> steams[id].let {
                it.steam.logout(); it.dst.stop(); it.dst.forgetKlei(); platform.forgetKlei(name)
                if (id.isNotEmpty()) scope.launch { delay(10_000); it.steam.close(); it.scope.cancel() } // the goodbye to Steam goes first
            }
            "valorant" -> valorants[id].let { it.signOut(); if (id.isNotEmpty()) it.close() }
            else -> stores.signOut(name)
        }
        if (id.isNotEmpty()) platform.pages?.of(name)?.forget(emptyList()) // the whole browser was this account's
        service(service).remove(id)
        stores.accountsChanged(shops)
        reconcile()
    }

    companion object {
        /** The parts of [Settings] each service's accounts have for themselves. */
        private val SECTIONS = mapOf("twitch" to setOf("twitch"), "steam" to setOf("steam", "dst"), "valorant" to setOf("valorant"))
        val TOPICS = listOf("app", "settings", "twitch", "campaigns", "channels", "steam", "library", "dst", "stores", "storeLibrary", "valorant", "update", "history", "log")
    }
}
