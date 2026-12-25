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
import io.github.c0ffiz.gamenap.core.stores.Page
import io.github.c0ffiz.gamenap.core.stores.Pages
import io.github.c0ffiz.gamenap.core.stores.StoresEngine
import io.github.c0ffiz.gamenap.core.twitch.TwitchEndpoints
import io.github.c0ffiz.gamenap.core.twitch.TwitchEngine
import io.github.c0ffiz.gamenap.core.twitch.TwitchLogin
import io.github.c0ffiz.gamenap.core.valorant.RiotEndpoints
import io.github.c0ffiz.gamenap.core.valorant.ValorantEngine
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

    /** Whether Klei's account page can be opened here, its visible text (null: not signed in), and signing out of it. */
    val canReadKlei: Boolean get() = false
    suspend fun kleiPageText(): String? = null
    fun forgetKlei() {}

    /** Browser pages for claiming free games; null on a computer. */
    val pages: Pages? get() = null

    /** Opens the system's installer on a downloaded update of this app; null if it can't be updated that way. */
    val installUpdate: ((File) -> Unit)? get() = null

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

    val twitch = TwitchEngine(this, scope, twitchEndpoints)
    val steam = SteamEngine(this, scope, dataDir, platform.deviceName)
    val dst = DstEngine(this, scope, SteamTickets(), dataDir, platform::kleiPageText)
    val stores = StoresEngine(this, scope, dataDir, listOf(EpicShop(this, dataDir, epicEndpoints), GogShop(this, dataDir, gogEndpoints)), platform.pages, claimSecond, nextAt = { wakeAt("stores", it) })
    val valorant = ValorantEngine(this, scope, dataDir, platform.pages, riotEndpoints, nextAt = { wakeAt("valorant", it) })

    val updates = Updates(this, scope, dataDir, version, platform.installUpdate, updatesUrl)

    /** Set while the UI is on screen; a new listener first gets everything, it may have missed changes. */
    @Volatile var listener: ((topic: String, data: String) -> Unit)? = null
        set(value) { field = value; if (value != null) TOPICS.forEach(::touch) }
    private val dirty = LinkedHashSet<String>()
    private var flush: Job? = null
    private var active = false
    private var metered = false
    private var started = false
    private var held = false

    /** Null when unknown (computer); the UI offers to lift battery restrictions when false. */
    var batteryExempt: Boolean? = null
        set(value) { field = value; touch("app") }

    private inner class SteamTickets : TicketSource {
        override val online get() = steam.online
        override val loggedIn get() = steam.loggedIn
        override var needed by steam::neededByOthers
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
        steam.reconnectNow()
    }

    fun visibilityChanged(visible: Boolean) = scope.launch {
        steam.visible = visible
        if (visible) launch { guarded(log, "app", "Looking for updates") { updates.check() } }
        // gifts earned by playing on the PC don't come through us
        if (visible && settings.dst.enabled) guarded(log, "dst", "Klei account") { dst.refreshKlei(maxAge = 10 * 60_000) }
    }

    /** For the page's "sign in through Steam" step: the community cookie of the signed-in account. */
    suspend fun steamWebCookie(): String? = withContext(scope.coroutineContext.minusKey(Job)) { runCatching { steam.webCookie() }.getOrNull() }

    /** Starts and stops engines to match the settings. */
    private fun reconcile() {
        if (!started) return
        val s = settings
        val allowed = !held && !(s.wifiOnly && metered)
        steam.allowed = allowed
        if (s.twitch.enabled && allowed && twitch.loggedIn) twitch.start() else if (twitch.running) twitch.stop()
        syncDst()
        steam.update()
        stores.allowed = !(s.wifiOnly && metered) // a short visit now and then: not held back like farming
        stores.update()
        valorant.allowed = stores.allowed
        valorant.update()
        checkActive()
        TOPICS.forEach(::touch)
    }

    /** DST needs a Steam account: it starts with the sign-in and stops with the sign-out. */
    private fun syncDst() {
        val wanted = settings.dst.enabled && steam.loggedIn && steam.allowed
        if (wanted) dst.start() else if (dst.running) dst.stop()
    }

    private fun checkActive() {
        val now = isActive()
        if (now != active) { active = now; platform.activityChanged(now) }
    }

    fun isActive() = !held && settings.let { s ->
        s.twitch.enabled && twitch.loggedIn ||
            steam.signingIn || // approving in the Steam app puts us in the background: don't get frozen meanwhile
            steam.loggedIn && (s.dst.enabled || s.steam.cards || s.steam.hours || steam.hasQueue)
    }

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
        if (topic == "steam" || topic == "twitch") scope.launch {
            if (started) { syncDst(); checkActive() } // e.g. the session expired: nothing left to keep alive
            if (steam.online && dst.status.code in setOf("waiting_steam", "needs_steam")) dst.poke()
        }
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
    suspend fun visits() = onEngine { stores.check(); valorant.check() }

    /** Pages where the user signs in: a shop's, or "valorant". */
    fun signInPage(site: String): String = if (site == "valorant") valorant.loginUrl else stores.loginUrl(site)
    suspend fun signIn(site: String, url: String, pageText: String): Boolean = onEngine { if (site == "valorant") valorant.signIn(url) else stores.signIn(site, url, pageText) }
    suspend fun claimOnScreen(page: Page, shop: String, offer: String, onStep: (String) -> Unit): ClaimEnd = onEngine { stores.claimOnScreen(page, shop, offer, onStep) }

    // ---------------------------------------------------------------- UI

    fun snapshot(topic: String): JsonElement = when (topic) {
        "settings" -> json.encodeToJsonElement(Settings.serializer(), settings)
        "twitch" -> twitch.snapshot()
        "campaigns" -> twitch.campaignsSnapshot()
        "channels" -> twitch.channelsSnapshot()
        "steam" -> steam.snapshot()
        "library" -> steam.librarySnapshot()
        "dst" -> JsonObject(dst.snapshot() + ("canReadKlei" to toJson(platform.canReadKlei)))
        "stores" -> stores.snapshot()
        "storeLibrary" -> stores.librarySnapshot()
        "history" -> json.encodeToJsonElement(History.serializer(), history.value)
        "valorant" -> valorant.snapshot()
        "update" -> updates.snapshot()
        "log" -> toJson(log.snapshot().map { listOf(it.time, it.level.toString(), it.tag, it.text) })
        "app" -> obj("version" to version, "metered" to metered, "blockedByNetwork" to (settings.wifiOnly && metered), "battery" to batteryExempt)
        else -> JsonNull
    }

    /** One line for the ongoing notification. */
    fun summary(): String = buildList {
        if (twitch.running) add(twitch.activeDrops().firstOrNull()?.let { "Twitch: ${it.rewards} ${it.minutes}/${it.requiredMinutes} min" } ?: "Twitch: ${twitch.watching?.name ?: "…"}")
        steam.summary()?.let { add("Steam: $it") }
        if (dst.running) add("DST: ${dst.snapshot().int("timed")}/${DstEngine.WEEKLY_GIFTS}")
    }.joinToString(" · ")

    /** Runs a UI command on the engines' dispatcher and returns its answer; throws with a readable message. */
    suspend fun call(method: String, args: JsonObject): JsonElement = withContext(scope.coroutineContext.minusKey(Job)) {
        when (method) {
            "state" -> { val all = JsonObject(TOPICS.associateWith(::snapshot)); all }
            "settings.set" -> {
                val old = settings
                updateSettings { json.decodeFromJsonElement(Settings.serializer(), json.encodeToJsonElement(Settings.serializer(), it).jsonObject.merge(args)) }
                if (old.twitch.copy(enabled = false) != settings.twitch.copy(enabled = false)) twitch.settingsChanged()
                if (old.steam.persona != settings.steam.persona) steam.applyPersona()
                snapshot("settings")
            }
            "twitch.loginUrl" -> JsonPrimitive(TwitchLogin.url)
            "twitch.token" -> {
                val token = TwitchLogin.extractToken(args.str("url")) ?: args.str("token") ?: throw IllegalArgumentException("no token")
                twitch.login(token)
                updateSettings { it.copy(twitch = it.twitch.copy(enabled = true)) }
                JsonPrimitive(twitch.userName)
            }
            "twitch.logout" -> { twitch.logout(); updateSettings { it.copy(twitch = it.twitch.copy(enabled = false)) }; JsonNull }
            "twitch.reload" -> { twitch.reload(); JsonNull }
            "twitch.pause" -> {
                val id = args.str("id")!!
                updateSettings { s -> s.copy(twitch = s.twitch.copy(pausedCampaigns = (s.twitch.pausedCampaigns - id) + if (args.bool("paused") == true) listOf(id) else emptyList())) }
                twitch.settingsChanged(); JsonNull
            }
            "steam.qr" -> { steam.loginWithQr(); JsonNull }
            "steam.password" -> { steam.loginWithPassword(args.str("account").orEmpty().trim(), args.str("password").orEmpty()); JsonNull }
            "steam.code" -> { steam.submitGuardCode(args.str("code").orEmpty()); JsonNull }
            "steam.useCode" -> { steam.useCodeInstead(); JsonNull }
            "steam.cancel" -> { steam.cancelLogin(); JsonNull }
            "steam.logout" -> { steam.logout(); dst.forgetKlei(); platform.forgetKlei(); JsonNull }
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
            "valorant.refresh" -> { valorant.refresh(force = args.bool("force") == true); JsonNull }
            "valorant.token" -> JsonPrimitive(valorant.signIn(args.str("url").orEmpty()))
            "valorant.logout" -> { valorant.signOut(); JsonNull }
            "valorant.wish" -> { valorant.wish(args.str("id")!!, args.bool("on") == true); JsonNull }
            "valorant.skins" -> valorant.skins()
            "valorant.skin" -> valorant.skin(args.str("id")!!)
            "valorant.match" -> valorant.match(args.str("id")!!)
            "stores.loginUrl" -> JsonPrimitive(signInPage(args.str("shop")!!))
            "stores.code" -> { stores.signInWithCode(args.str("shop")!!, args.str("code").orEmpty()); JsonNull }
            "stores.logout" -> { stores.signOut(args.str("shop")!!); JsonNull }
            "stores.refresh" -> { scope.launch { stores.check(force = true) }; JsonNull }
            "diagnose" -> {
                val d = Diagnostics("GameNap $version | ${platform.describe()} | battery exempt: ${batteryExempt ?: "?"} | metered: $metered", log)
                twitch.diagnose(d)
                steam.diagnose(d)
                dst.diagnose(d, steam.ownsDst)
                d.check("Klei account total") {
                    if (dst.state.klei == null) throw Skip("not connected")
                    val text = platform.kleiPageText() ?: throw Skip("signed out of the Klei page")
                    check(dst.kleiPage(text)) { "page read, total not found; numbers on it: ${Regex("\\d+ ?/ ?\\d+").findAll(text).take(4).joinToString { it.value }}" }
                    dst.state.klei!!.let { "${it.earned}/${it.limit}" }
                }
                stores.diagnose(d)
                valorant.diagnose(d)
                d.result()
            }
            "history.clear" -> { history.update { it.copy(events = emptyList()) }; touch("history"); JsonNull }
            "log.verbose" -> { log.verbose = args.bool("on") == true; JsonNull }
            "log.clear" -> { log.clear(); JsonNull }
            else -> throw IllegalArgumentException("unknown method $method")
        }
    }

    companion object {
        val TOPICS = listOf("app", "settings", "twitch", "campaigns", "channels", "steam", "library", "dst", "stores", "storeLibrary", "valorant", "update", "history", "log")
    }
}
