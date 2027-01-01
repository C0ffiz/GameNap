package io.github.c0ffiz.gamenap.core.steam

import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import `in`.dragonbra.javasteam.enums.EPersonaState
import `in`.dragonbra.javasteam.enums.EResult
import `in`.dragonbra.javasteam.networking.steam3.IConnectionFactory
import `in`.dragonbra.javasteam.networking.steam3.ProtocolTypes
import `in`.dragonbra.javasteam.protobufs.steamclient.SteammessagesAuthSteamclient.EAuthSessionGuardType
import `in`.dragonbra.javasteam.protobufs.steamclient.SteammessagesPlayerSteamclient.CPlayer_GetOwnedGames_Request
import `in`.dragonbra.javasteam.rpc.service.Player
import `in`.dragonbra.javasteam.steam.authentication.AuthPollResult
import `in`.dragonbra.javasteam.steam.authentication.AuthSessionDetails
import `in`.dragonbra.javasteam.steam.authentication.AuthenticationException
import `in`.dragonbra.javasteam.steam.authentication.AuthSession
import `in`.dragonbra.javasteam.steam.authentication.CredentialsAuthSession
import `in`.dragonbra.javasteam.steam.authentication.QrAuthSession
import `in`.dragonbra.javasteam.steam.discovery.ServerRecord
import `in`.dragonbra.javasteam.steam.handlers.steamfriends.SteamFriends
import `in`.dragonbra.javasteam.steam.handlers.steamfriends.callback.PersonaStateCallback
import `in`.dragonbra.javasteam.steam.handlers.steamnotifications.callback.ItemAnnouncementsCallback
import `in`.dragonbra.javasteam.steam.handlers.steamunifiedmessages.SteamUnifiedMessages
import `in`.dragonbra.javasteam.steam.handlers.steamuser.LogOnDetails
import `in`.dragonbra.javasteam.steam.handlers.steamuser.SteamUser
import `in`.dragonbra.javasteam.steam.handlers.steamuser.callback.AccountInfoCallback
import `in`.dragonbra.javasteam.steam.handlers.steamuser.callback.LoggedOffCallback
import `in`.dragonbra.javasteam.steam.handlers.steamuser.callback.LoggedOnCallback
import `in`.dragonbra.javasteam.steam.handlers.steamuser.callback.PlayingSessionStateCallback
import `in`.dragonbra.javasteam.steam.steamclient.SteamClient
import `in`.dragonbra.javasteam.steam.steamclient.callbackmgr.CallbackManager
import `in`.dragonbra.javasteam.steam.steamclient.configuration.SteamConfiguration
import `in`.dragonbra.javasteam.types.KeyValue
import `in`.dragonbra.javasteam.types.SteamID
import io.github.c0ffiz.gamenap.core.*
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.future.await
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import okio.ByteString.Companion.decodeBase64
import java.io.ByteArrayInputStream
import java.io.File
import kotlin.concurrent.thread
import kotlin.random.Random

@Serializable
data class QueuedUnlock(val app: Int, val game: String, val id: String, val name: String, val icon: String)

data class OwnedGame(val appId: Int, val name: String, val minutes: Int, val recentMinutes: Int, val lastPlayed: Long)

/** What Steam should see running: kind is none, cards (one game), warmup (many) or hours. */
data class Plan(val kind: String, val apps: List<Int> = emptyList(), val custom: String = "") {
    companion object {
        /** Restricted accounts get no card drops before this much play time. */
        const val HOURS_TO_DROP = 2.0

        fun choose(s: SteamSettings, cards: List<CardGame>, current: Int, stalled: Set<Int>): Plan {
            val games = if (s.cards) cards.filter { it.cards > 0 && it.appId !in s.skipApps } else emptyList()
            val hours = if (s.hours) s.hoursApps else emptyList()
            if (games.isNotEmpty()) {
                val ready = games.filter { it.hours >= HOURS_TO_DROP }
                // nothing can drop yet: run many at once until they reach the 2 hours
                if (s.strategy == "smart" && ready.isEmpty())
                    return Plan("warmup", (games.sortedByDescending { it.hours }.map { it.appId } + hours).distinct().take(PlayHandler.MAX_GAMES))
                // cards only drop reliably with a single game running; stay on it until it is done
                val candidates = ready.ifEmpty { games }
                val next = candidates.firstOrNull { it.appId == current && it.appId !in stalled }
                    ?: candidates.minWith(compareBy({ it.appId in stalled }, { -it.hours }))
                return Plan("cards", listOf(next.appId))
            }
            val custom = if (s.hours) s.customName.trim() else ""
            return if (hours.isEmpty() && custom.isEmpty()) Plan("none")
            else Plan("hours", hours.distinct().take(PlayHandler.MAX_GAMES - if (custom.isEmpty()) 0 else 1), custom)
        }
    }
}

/**
 * One Steam account on the Steam network (no Steam client needed): card and hour farming,
 * achievements and the auth tickets used by the DST module. Runs on [scope]'s single thread.
 */
class SteamEngine(
    private val host: Host,
    private val scope: CoroutineScope,
    dataDir: File,
    private val deviceName: String = "GameNap",
) {
    private val log get() = host.log
    private val settings get() = host.settings.steam
    private val web = SteamWeb(host.http)

    private val play = PlayHandler()
    private val stats = StatsHandler()
    private val tickets = TicketHandler()
    private val client: SteamClient by lazy {
        val http = host.http.client
        SteamClient(SteamConfiguration.create {
            it.withProtocolTypes(ProtocolTypes.WEB_SOCKET)
            it.withConnectionFactory(IConnectionFactory { _, _ ->
                val id = opening
                created = id
                OkHttpWebSocketConnection(
                    http, { log.warn("steam", "connection lost: $it") },
                    onOpened = { scope.launch { link.opened(id) } }, onClosed = { scope.launch { link.closed(id) } },
                )
            })
            it.withHttpClient(http)
        }).apply { addHandler(play); addHandler(stats); addHandler(tickets) }
    }
    @Volatile private var opening = 0
    @Volatile private var created = 0
    private val link = LinkKeeper(scope, ::openConnection, { client.disconnect() }, ::onConnecting, ::onUp, ::onDown, hurry = { signingIn })
    private val user get() = client.getHandler(SteamUser::class.java)!!
    private val friends get() = client.getHandler(SteamFriends::class.java)!!

    // session
    var status = Status("signed_out"); private set
    val online get() = status.code == "online"
    val loggedIn get() = host.secrets.get("steam.token") != null
    private var onlineSince = 0L
    private var pump: Thread? = null
    @Volatile private var closed = false
    private var refusals = 0
    private var refusedSince = 0L
    private var attempt: SignIn? = null
    private var login: Job? = null
    private var qrUrl: String? = null
    private var guard: JsonObject? = null
    private var steamId = 0L
    private var persona = ""
    private var avatar = ""
    private var accessToken: String? = null

    /** The app is on screen: stay connected so the Steam tab is live even with nothing to farm. */
    var visible = false
        set(value) { field = value; update(); if (value && needed) link.now() } // someone is looking: skip a long wait

    /** Set by the DST module while it needs tickets. */
    var neededByOthers = false
        set(value) { if (field != value) { field = value; update() } }

    /** False while "Wi-Fi only" forbids the network. */
    var allowed = true

    // farming
    private var farm: Job? = null
    private val signal = Channel<Unit>(Channel.CONFLATED)
    var library: List<OwnedGame> = emptyList(); private set
    private var cardGames: List<CardGame>? = null
    private var cardError: String? = null
    private var currentCard = 0
    private var currentCardSince = 0L
    private val stalled = HashSet<Int>()
    private var nextCardCheck = 0L
    private var nextCardScan = 0L
    private var playing = Plan("none")
    private var playingSince = 0L
    private var blockedBy = 0
    private var confirmedApp = 0 // what Steam itself says this account is playing
    private var sessionCards = 0
    private var sessionSeconds = 0L
    private val queue = Store(File(dataDir, "steam-queue.json"), ListSerializer(QueuedUnlock.serializer()), emptyList())
    private var nextUnlock = 0L

    // ---------------------------------------------------------------- connection

    private fun setStatus(code: String, arg: String = "") {
        if (status.code != code || status.arg != arg) {
            status = Status(code, arg)
            log.info("steam", "$code $arg".trim())
        }
        host.touch("steam")
    }

    val signingIn get() = attempt != null
    val id get() = host.secrets.get("steam.id")
    val name get() = persona.ifEmpty { host.secrets.get("steam.account").orEmpty() }
    val hasQueue get() = queue.value.isNotEmpty()
    private val needed get() = signingIn ||
        loggedIn && allowed && (visible || neededByOthers || settings.cards || settings.hours || hasQueue)

    /** Connects, disconnects or re-plans after any change of settings, visibility or queue. */
    fun update() {
        if (!allowed) link.stop() else link.want(needed)
        signal.trySend(Unit)
        host.touch("steam")
    }

    fun reconnectNow() = link.restart()

    private suspend fun openConnection(id: Int, failures: Int) {
        if (pump == null) startCallbacks()
        val server = if (failures > 0) webPortServer() else null
        opening = id
        runCatching { client.connect(server) }.onFailure { log.warn("steam", "connect: ${it.message}") }
        if (created != id) scope.launch { link.closed(id) } // JavaSteam found no server to try
    }

    private fun startCallbacks() {
        val callbacks = CallbackManager(client)
        callbacks.subscribe(LoggedOnCallback::class.java) { scope.launch { onLoggedOn(it) } }
        callbacks.subscribe(LoggedOffCallback::class.java) { log.info("steam", "logged off: ${it.result}") }
        callbacks.subscribe(AccountInfoCallback::class.java) { scope.launch { persona = it.personaName; host.touch("steam") } }
        callbacks.subscribe(PersonaStateCallback::class.java) { if (it.friendId.convertToUInt64() == steamId) scope.launch { onPersona(it) } }
        callbacks.subscribe(PlayingSessionStateCallback::class.java) { scope.launch { onPlayingElsewhere(it) } }
        callbacks.subscribe(ItemAnnouncementsCallback::class.java) {
            if (it.count > 0) scope.launch { nextCardCheck = minOf(nextCardCheck, System.currentTimeMillis() + 5_000); signal.trySend(Unit) }
        }
        pump = thread(name = "steam-callbacks", isDaemon = true) {
            while (!closed) runCatching { callbacks.runWaitCallbacks(5_000) }.onFailure { log.warn("steam", "callback: ${it.message}") }
        }
    }

    private fun onConnecting() { if (attempt?.session == null) setStatus("connecting") }

    /**
     * Steam's nearest servers often listen on ports 27015-27050, which some networks block (offices,
     * schools, cloud sandboxes). After a failed attempt, use one on the ordinary HTTPS port.
     */
    private suspend fun webPortServer(): ServerRecord? = runCatching {
        val answer = host.http.request("GET", "https://api.steampowered.com/ISteamDirectory/GetCMListForConnect/v1/?cellid=0&cmtype=websockets&maxcount=100", maxTries = 2)
        json.parseToJsonElement(answer.body).obj("response").arr("serverlist").mapNotNull { it.str("endpoint") }
            .filter { it.endsWith(":443") }.randomOrNull()?.let(ServerRecord::createWebSocketServer)
    }.getOrNull()

    private fun onUp() {
        attempt?.let { login = scope.launch { signIn(it) }; return }
        val token = host.secrets.get("steam.token") ?: return link.stop()
        logOn(host.secrets.get("steam.account").orEmpty(), token)
    }

    private fun logOn(account: String, token: String) {
        setStatus("logging_in")
        val loginId = host.secrets.get("steam.loginId")?.toIntOrNull()
            ?: Random.nextInt(1_000, Int.MAX_VALUE).also { host.secrets.set("steam.loginId", "$it") } // lets the PC client stay logged in
        user.logOn(LogOnDetails(username = account, accessToken = token, shouldRememberPassword = true, loginID = loginId, machineName = deviceName))
    }

    private fun onDown(retryIn: Long?) {
        farm?.cancel()
        farm = null
        playing = Plan("none")
        accessToken = null
        blockedBy = 0
        login?.cancel() // the attempt itself stays and resumes on the next connection
        if (retryIn != null) {
            if (attempt?.session == null) setStatus("reconnecting", "${retryIn / 1000}") // else keep showing the QR / code form
        } else if (status.code != "error") setStatus(if (loggedIn) "offline" else "signed_out")
    }

    private fun onLoggedOn(callback: LoggedOnCallback) {
        // a refusal often arrives just after the connection is closed: it still counts
        if (!loggedIn || callback.result == EResult.OK && !link.up) return
        when (callback.result) {
            EResult.OK -> Unit
            EResult.Expired, EResult.Revoked -> return sessionLost(callback.result)
            EResult.InvalidPassword, EResult.InvalidSignature, EResult.AccessDenied, EResult.AccountLogonDenied, EResult.AccountLoginDeniedNeedTwoFactor -> {
                // Steam also answers this to a good session now and then: only believe it when it insists for a while
                if (refusals++ == 0) refusedSince = System.currentTimeMillis()
                if (refusals >= 4 && System.currentTimeMillis() - refusedSince > 120_000) return sessionLost(callback.result)
                log.warn("steam", "Steam refused the saved sign-in (${callback.result}), trying again")
                return link.restart(seconds = 30)
            }
            else -> return log.warn("steam", "log on refused: ${callback.result} / ${callback.extendedResult}") // Steam disconnects us; we retry
        }
        refusals = 0
        steamId = callback.clientSteamID!!.convertToUInt64()
        host.secrets.set("steam.id", "$steamId")
        onlineSince = System.currentTimeMillis()
        setStatus("online")
        applyPersona()
        friends.requestFriendInfo(SteamID(steamId))
        farm = scope.launch {
            launch { guarded(log, "steam", "Library") { loadLibrary() } }
            farmLoop()
        }
    }

    private fun sessionLost(why: EResult?) {
        refusals = 0
        host.secrets.set("steam.token", null)
        fail("session_expired", "$why")
    }

    fun applyPersona() {
        if (online) friends.setPersonaState(when (settings.persona) {
            "invisible" -> EPersonaState.Invisible
            "online" -> EPersonaState.Online
            else -> EPersonaState.Offline
        })
    }

    private fun onPersona(state: PersonaStateCallback) {
        if (state.playerName.isNotEmpty()) persona = state.playerName
        val hash = state.avatarHash.joinToString("") { "%02x".format(it) }
        if (hash.trim('0').isNotEmpty()) avatar = "https://avatars.steamstatic.com/${hash}_medium.jpg"
        host.touch("steam")
    }

    private fun onPlayingElsewhere(state: PlayingSessionStateCallback) {
        confirmedApp = state.playingAppID
        val app = if (state.isPlayingBlocked) state.playingAppID.takeIf { it != 0 } ?: -1 else 0
        if (app == blockedBy) return
        blockedBy = app
        log.info("steam", if (app != 0) "You are playing on another device, farming paused" else "The other device stopped playing, resuming")
        playing = Plan("none") // Steam closed our games too: send them again when free
        signal.trySend(Unit)
        host.touch("steam")
    }

    // ---------------------------------------------------------------- login

    /** A sign-in in progress. It outlives the connection: Steam drops clients that take long to log on. */
    private class SignIn(val begin: suspend () -> AuthSession) {
        var session: AuthSession? = null
        var problems = 0
        val since = System.currentTimeMillis()
    }

    private fun fail(code: String, detail: String) {
        attempt = null; qrUrl = null; guard = null
        setStatus("error", code)
        log.warn("steam", "$code: $detail")
        link.stop()
    }

    private fun startSignIn(begin: suspend () -> AuthSession) {
        cancelLogin()
        attempt = SignIn(begin)
        if (link.up) { link.want(true); onUp() } else link.now()
    }

    fun cancelLogin() {
        login?.cancel(); login = null
        attempt = null; qrUrl = null; guard = null
        if (!loggedIn && status.code != "signed_out") { setStatus("signed_out"); link.stop() }
        host.touch("steam")
    }

    private fun details() = AuthSessionDetails().apply {
        deviceFriendlyName = deviceName
        persistentSession = true
    }

    /** QR login. On the phone itself, the same link opens the Steam app's approval screen. */
    fun loginWithQr() = startSignIn {
        setStatus("qr_wait")
        client.authentication.beginAuthSessionViaQR(details()).await()
    }

    fun loginWithPassword(account: String, password: String) = startSignIn {
        setStatus("password_wait")
        client.authentication.beginAuthSessionViaCredentials(details().apply {
            username = account
            this.password = password
            guardData = host.secrets.get("steam.guard")
        }).await()
    }

    /**
     * Waits for the approval / code. Not JavaSteam's own `pollingWaitForResult`: in 1.8.0 it asks every
     * 5 ms instead of every 5 s, until Steam closes the connection.
     */
    private suspend fun signIn(a: SignIn) {
        try {
            while (true) {
                val session = a.session ?: a.begin().also { a.session = it; if (it is CredentialsAuthSession) askGuard(it) }
                if (session is QrAuthSession && qrUrl != session.challengeUrl) { qrUrl = session.challengeUrl; setStatus("qr") }
                val result = try {
                    session.pollAuthSessionStatus().await()
                } catch (e: AuthenticationException) {
                    val expired = e.result == EResult.Expired || e.result == EResult.FileNotFound
                    if (!expired || session !is QrAuthSession || System.currentTimeMillis() - a.since > 15 * 60_000) throw e
                    a.session = null // a QR nobody scanned: show a new one
                    continue
                }
                if (result != null) return signedIn(result)
                delay((session.pollingInterval * 1000).toLong().coerceIn(1_000, 10_000))
            }
        } catch (e: AuthenticationException) {
            fail(when (e.result) {
                EResult.InvalidPassword -> "wrong_password"
                EResult.Expired, EResult.FileNotFound -> "login_expired"
                else -> "login_refused"
            }, "${e.result} ${e.message}")
        } catch (e: Exception) { // includes jobs JavaSteam cancels when the connection drops
            currentCoroutineContext().ensureActive()
            if (++a.problems > 5) return fail("login_refused", "${e.message}")
            log.debug("steam", "sign-in interrupted (${e.javaClass.simpleName}), reconnecting")
            link.restart()
        }
    }

    private fun askGuard(session: CredentialsAuthSession, typeCode: Boolean = false) {
        val types = session.allowedConfirmations.associateBy { it.confirmationType }
        val confirm = types[EAuthSessionGuardType.k_EAuthSessionGuardType_DeviceConfirmation]
        val device = types[EAuthSessionGuardType.k_EAuthSessionGuardType_DeviceCode]
        val email = types[EAuthSessionGuardType.k_EAuthSessionGuardType_EmailCode]
        guard = when {
            confirm != null && !(typeCode && device != null) -> obj("type" to "confirm", "canType" to (device != null))
            device != null -> obj("type" to "device")
            email != null -> obj("type" to "email", "email" to email.associatedMessage)
            else -> return // no Steam Guard: the next poll brings the tokens
        }
        setStatus("guard", guard.str("type")!!)
    }

    /** "I'd rather type the code" on the approve-in-the-app step. */
    fun useCodeInstead() { (attempt?.session as? CredentialsAuthSession)?.let { askGuard(it, typeCode = true) } }

    fun submitGuardCode(code: String) {
        val session = attempt?.session as? CredentialsAuthSession ?: return
        val asked = guard ?: return
        val type = if (asked.str("type") == "email") EAuthSessionGuardType.k_EAuthSessionGuardType_EmailCode else EAuthSessionGuardType.k_EAuthSessionGuardType_DeviceCode
        guard = null
        setStatus("password_wait")
        scope.launch {
            try {
                session.sendSteamGuardCode(code.trim().uppercase(), type).await() // the polling loop takes it from here
            } catch (e: Exception) {
                currentCoroutineContext().ensureActive()
                log.warn("steam", "Steam Guard code refused: ${e.message}")
                if (attempt?.session === session) { guard = JsonObject(asked + ("wrong" to toJson(true))); setStatus("guard", asked.str("type")!!) }
            }
        }
    }

    private fun signedIn(result: AuthPollResult) {
        attempt = null; qrUrl = null; guard = null
        host.secrets.set("steam.account", result.accountName)
        host.secrets.set("steam.token", result.refreshToken)
        result.newGuardData?.takeIf { it.isNotEmpty() }?.let { host.secrets.set("steam.guard", it) }
        logOn(result.accountName, result.refreshToken)
    }

    /** The account is gone from the app: ends the callback thread. */
    fun close() { closed = true }

    fun logout() {
        cancelLogin()
        listOf("steam.token", "steam.account", "steam.id", "steam.guard").forEach { host.secrets.set(it, null) }
        library = emptyList(); cardGames = null; persona = ""; avatar = ""; steamId = 0
        queue.update { emptyList() }
        host.updateSettings { it.copy(steam = it.steam.copy(cards = false, hours = false), dst = it.dst.copy(enabled = false)) }
        if (link.up) runCatching { user.logOff() }
        link.stop()
        setStatus("signed_out")
        host.touch("library")
    }

    private suspend fun webToken(renew: Boolean = false): String {
        accessToken?.takeIf { !renew }?.let { return it }
        val refresh = host.secrets.get("steam.token") ?: throw SteamError("signed out")
        // a renewal cancels the old token, so if its answer gets lost we are signed out: only near the end
        val renewal = tokenExpiry(refresh) - System.currentTimeMillis() < 30 * 86_400_000L
        val result = client.authentication.generateAccessTokenForApp(SteamID(steamId), refresh, renewal).await()
        if (result.refreshToken.isNotEmpty()) host.secrets.set("steam.token", result.refreshToken)
        return result.accessToken.also { accessToken = it }
    }

    suspend fun webCookie(): String? = if (online) "$steamId%7C%7C${webToken()}" else null

    private suspend fun <T> withWeb(block: suspend (String) -> T): T = try {
        block(webToken())
    } catch (e: WebSessionExpired) {
        block(webToken(renew = true))
    }

    // ---------------------------------------------------------------- farming

    private suspend fun loadLibrary() {
        val request = CPlayer_GetOwnedGames_Request.newBuilder()
            .setSteamid(steamId).setIncludeAppinfo(true).setIncludePlayedFreeGames(true).build()
        val service = client.getHandler(SteamUnifiedMessages::class.java)!!.createService(Player::class.java)
        val answer = withTimeout(30_000) { service.getOwnedGames(request).await() }
        if (answer.result != EResult.OK) throw SteamError("${answer.result}")
        library = answer.body.gamesList.map { OwnedGame(it.appid, it.name, it.playtimeForever, it.playtime2Weeks, it.rtimeLastPlayed.toLong()) }
            .sortedByDescending { it.lastPlayed }
        log.info("steam", "${library.size} games in the library")
        host.touch("library"); host.touch("steam")
    }

    fun rescan() { nextCardScan = 0; stalled.clear(); cardError = null; signal.trySend(Unit) }

    fun gameName(app: Int) = library.firstOrNull { it.appId == app }?.name ?: cardGames?.firstOrNull { it.appId == app }?.name ?: "App $app"

    /**
     * Every minute (or as soon as something changes): count the time, check the cards, unlock what is
     * due, then tell Steam what is being "played" if that changed.
     */
    private suspend fun farmLoop() = coroutineScope {
        var last = System.currentTimeMillis()
        var lastAnswer = last
        while (true) {
            val now = System.currentTimeMillis()
            count((now - last) / 1000)
            last = now
            if (now - lastAnswer > 10 * 60_000) { // a dead socket can look alive for a long time: ask something
                lastAnswer = now
                launch {
                    try { loadLibrary() } catch (e: Exception) {
                        currentCoroutineContext().ensureActive()
                        log.warn("steam", "No answer from Steam (${e.message}), reconnecting")
                        link.restart()
                    }
                }
            }
            if (settings.sleepUntil in 1..now) {
                log.info("steam", "Sleep timer: farming stopped")
                host.updateSettings { it.copy(steam = it.steam.copy(cards = false, hours = false, sleepUntil = 0)) }
            }
            if (blockedBy == 0) {
                if (settings.cards) guarded(log, "steam", "Cards") { checkCards(now) }
                if (queue.value.isNotEmpty() && now >= nextUnlock) unlockNext()
            }
            val plan = plan()
            if (plan != playing) {
                play.play(plan.apps, plan.custom)
                playing = plan
                playingSince = now
                nextCardCheck = now + checkEvery(plan.kind)
                if (plan.kind != "none") log.info("steam", "${plan.kind}: ${(listOf(plan.custom).filter { it.isNotEmpty() } + plan.apps.map(::gameName)).take(4).joinToString()}${if (plan.apps.size > 4) " +${plan.apps.size - 4}" else ""}")
            }
            host.touch("steam")
            val unlockIn = if (queue.value.isEmpty() || blockedBy != 0) 60_000L else nextUnlock - System.currentTimeMillis()
            withTimeoutOrNull(unlockIn.coerceIn(1_000, 60_000)) { signal.receive() }
        }
        @Suppress("UNREACHABLE_CODE") Unit
    }

    private fun count(seconds: Long) {
        if (seconds <= 0 || playing.apps.isEmpty() && playing.custom.isEmpty()) return
        sessionSeconds += seconds
        host.played(seconds)
        cardGames = cardGames?.map { if (it.appId in playing.apps) it.copy(hours = it.hours + seconds / 3600.0) else it }
    }

    private fun plan(): Plan {
        if (blockedBy != 0) return Plan("none")
        val plan = Plan.choose(settings, cardGames.orEmpty(), currentCard, stalled)
        val card = if (plan.kind == "cards") plan.apps.single() else 0
        if (card != currentCard) { currentCard = card; currentCardSince = System.currentTimeMillis() }
        return plan
    }

    private suspend fun checkCards(now: Long) {
        val games = cardGames
        val warmedUp = playing.kind == "warmup" && games.orEmpty().any { it.appId in playing.apps && it.hours >= Plan.HOURS_TO_DROP }
        if (games == null || now >= nextCardScan || warmedUp || playing.kind == "warmup" && now >= nextCardCheck) {
            val found = try {
                withWeb { web.cardGames(steamId, it) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                cardError = e.message ?: e.javaClass.simpleName
                nextCardScan = now + 600_000
                nextCardCheck = now + CHECK_EVERY
                throw e
            }
            games?.forEach { old -> if (old.appId in playing.apps) dropped(old, old.cards - (found.firstOrNull { it.appId == old.appId }?.cards ?: 0)) }
            // the page rounds the hours: never go back below what we counted ourselves
            cardGames = found.map { new -> new.copy(hours = maxOf(new.hours, games?.firstOrNull { it.appId == new.appId }?.hours ?: 0.0)) }
            cardError = null
            nextCardScan = now + 6 * 3_600_000
            nextCardCheck = now + checkEvery(playing.kind)
            log.info("steam", "${found.sumOf { it.cards }} card drops left in ${found.size} games")
        } else if (currentCard != 0 && now >= nextCardCheck) {
            nextCardCheck = now + CHECK_EVERY
            val old = games.first { it.appId == currentCard }
            val new = withWeb { web.cardsLeft(steamId, it, currentCard) } ?: return
            if (new.cards < old.cards) {
                dropped(old, old.cards - new.cards)
                currentCardSince = now
            } else if (now - currentCardSince > 5 * 3_600_000) {
                stalled += currentCard // no card in 5 hours: give the others a turn
            }
            cardGames = cardGames?.map { if (it.appId == old.appId) it.copy(cards = new.cards, hours = maxOf(it.hours, new.hours)) else it }?.filter { it.cards > 0 }
        }
    }

    private fun dropped(game: CardGame, count: Int) = repeat(count.coerceIn(0, 20)) {
        sessionCards++
        host.event(Event(System.currentTimeMillis(), "steam", "card", game.name, image = header(game.appId)), notify = it == 0)
    }

    // ---------------------------------------------------------------- achievements

    data class Achievement(val stat: Int, val bit: Int, val id: String, val name: String, val description: String, val icon: String, val iconGray: String, val hidden: Boolean, val protected: Boolean, val unlockedAt: Long, val unlocked: Boolean)

    private class AppStats(val crc: Int, val values: Map<Int, Int>, val achievements: List<Achievement>)

    private suspend fun appStats(app: Int, language: String): AppStats {
        if (!online) throw SteamError("offline")
        val answer = stats.get(app, steamId)
        val values = answer.statsList.associate { it.statId to it.statValue }
        val times = answer.achievementBlocksList.associate { it.achievementId to it.unlockTimeList }
        val schema = KeyValue().apply { tryReadAsBinary(ByteArrayInputStream(answer.schema.toByteArray())) }
        return AppStats(answer.crcStats, values, parseSchema(schema, language, values, times))
    }

    suspend fun achievements(app: Int, language: String): JsonObject {
        val found = appStats(app, language).achievements
        val rarity = runCatching { globalRarity(app) }.getOrDefault(emptyMap())
        return obj(
            "app" to app, "name" to gameName(app),
            "achievements" to found.sortedWith(compareBy({ !it.unlocked }, { -(rarity[it.id] ?: 0.0) })).map {
                obj(
                    "id" to it.id, "name" to it.name, "description" to it.description, "icon" to icon(app, if (it.unlocked) it.icon else it.iconGray.ifEmpty { it.icon }),
                    "hidden" to it.hidden, "protected" to it.protected, "unlocked" to it.unlocked, "time" to it.unlockedAt * 1000, "rarity" to rarity[it.id],
                )
            },
        )
    }

    private suspend fun globalRarity(app: Int): Map<String, Double> {
        val answer = host.http.request("GET", "https://api.steampowered.com/ISteamUserStats/GetGlobalAchievementPercentagesForApp/v2/?gameid=$app", maxTries = 2)
        return json.parseToJsonElement(answer.body).obj("achievementpercentages").arr("achievements")
            .associate { it.str("name").orEmpty() to (it.str("percent")?.toDoubleOrNull() ?: 0.0) }
    }

    /** Unlocks or locks achievements now. Returns how many Steam accepted. */
    suspend fun setAchievements(app: Int, changes: Map<String, Boolean>): Int {
        val current = appStats(app, "english")
        val allowed = current.achievements.filter { it.id in changes && !it.protected && it.unlocked != changes[it.id] }
        if (allowed.isEmpty()) return 0
        val new = HashMap<Int, Int>()
        for (a in allowed) {
            val mask = new[a.stat] ?: current.values[a.stat] ?: 0
            new[a.stat] = if (changes[a.id] == true) mask or (1 shl a.bit) else mask and (1 shl a.bit).inv()
        }
        val before = playing
        play.play((listOf(app) + before.apps).distinct(), before.custom) // Steam only accepts stats of a running game
        delay(500)
        val refused = try {
            stats.store(app, steamId, current.crc, new)
        } finally {
            play.play(before.apps, before.custom)
        }
        val done = allowed.filter { it.stat !in refused }
        log.info("steam", "${gameName(app)}: ${done.size}/${allowed.size} achievements changed")
        done.filter { changes[it.id] == true }.forEach {
            host.event(Event(System.currentTimeMillis(), "steam", "achievement", it.name, gameName(app), icon(app, it.icon)), notify = false)
        }
        return done.size
    }

    fun enqueue(items: List<QueuedUnlock>) {
        queue.update { old -> (old + items).distinctBy { it.app to it.id } }
        if (nextUnlock < System.currentTimeMillis()) scheduleUnlock()
        update()
    }

    fun clearQueue(app: Int? = null) { queue.update { q -> if (app == null) emptyList() else q.filter { it.app != app } }; update() }

    private fun scheduleUnlock() {
        val from = settings.queueMin.coerceAtLeast(1)
        nextUnlock = System.currentTimeMillis() + Random.nextLong(from * 60_000L, maxOf(settings.queueMax, from) * 60_000L + 1)
    }

    private suspend fun unlockNext() {
        val item = queue.value.first()
        scheduleUnlock()
        try {
            setAchievements(item.app, mapOf(item.id to true))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log.warn("steam", "Unlock of ${item.name} failed: ${e.message}")
        }
        queue.update { q -> q.filterNot { it.app == item.app && it.id == item.id } }
    }

    // ---------------------------------------------------------------- tickets (DST)

    /** True while [app] is open on another device (or Steam doesn't say which game is). */
    fun isOpenElsewhere(app: Int) = blockedBy == app || blockedBy == -1

    /** The same, but just after signing in waits for Steam's message about it. */
    suspend fun openElsewhere(app: Int): Boolean {
        val wait = onlineSince + 5_000 - System.currentTimeMillis()
        if (!isOpenElsewhere(app) && wait > 0) delay(wait)
        return isOpenElsewhere(app)
    }

    suspend fun <T> withTicket(app: Int, showPlaying: Boolean, use: suspend (String) -> T): T {
        val before = playing
        if (showPlaying) { play.play((listOf(app) + before.apps).distinct(), before.custom); delay(1_000) }
        val ticket = tickets.create(app)
        return try {
            use(ticket.hex)
        } finally {
            tickets.cancel(ticket)
            if (showPlaying) play.play(before.apps, before.custom)
        }
    }

    suspend fun diagnose(d: Diagnostics) {
        if (!loggedIn) return d.check("Steam account") { throw Skip("signed out") }
        d.check("Steam connection") { while (!online) delay(500); "online for ${(System.currentTimeMillis() - link.upSince) / 60_000} min, ${link.connections} connections since the app started" }
        d.check("Steam library") { loadLibrary(); "${library.size} games" }
        d.check("Steam cards") { withWeb { web.cardGames(steamId, it) }.let { g -> "${g.sumOf { it.cards }} drops left in ${g.size} games, ${g.count { it.hours >= Plan.HOURS_TO_DROP }} past 2 h" } }
        d.check("Steam achievements") {
            // reading needs a game that has some: try the most played ones
            for (game in library.sortedByDescending { it.minutes }.take(8)) {
                val found = runCatching { appStats(game.appId, "english").achievements }.getOrDefault(emptyList())
                if (found.isNotEmpty()) return@check "${found.count { it.unlocked }}/${found.size} read in ${game.name}"
            }
            throw Skip("no game with achievements among the most played")
        }
        d.check("Steam farming") {
            if (blockedBy != 0) throw Skip("playing on another device")
            if (playing.kind == "none") throw Skip("nothing on")
            val minutes = (System.currentTimeMillis() - playingSince) / 60_000
            check(confirmedApp != 0 || playing.apps.isEmpty()) { "${playing.kind}, but Steam doesn't show a game running" }
            "${playing.kind}, ${playing.apps.size} games for $minutes min, confirmed by Steam; session: ${sessionSeconds / 60} min, $sessionCards cards"
        }
    }

    val ownsDst get() = library.any { it.appId == 322330 }

    // ---------------------------------------------------------------- snapshots

    fun summary(): String? = when (playing.kind) {
        "none" -> if (blockedBy != 0) "⏸" else if (signingIn) "login…" else null
        "cards" -> "${gameName(playing.apps.first())} (${cardGames.orEmpty().sumOf { it.cards }} 🃏)"
        else -> "${playing.apps.size + if (playing.custom.isEmpty()) 0 else 1} 🎮"
    }

    fun snapshot(): JsonObject {
        val s = settings
        return obj(
            "status" to status.toJson(), "loggedIn" to loggedIn, "online" to online,
            "user" to obj("name" to persona.ifEmpty { host.secrets.get("steam.account").orEmpty() }, "avatar" to avatar, "id" to "$steamId"),
            "qr" to qrUrl?.let { obj("url" to it, "path" to qrPath(it)) }, "guard" to guard,
            "playing" to obj(
                "kind" to playing.kind, "since" to playingSince, "custom" to playing.custom,
                "apps" to playing.apps.map { obj("id" to it, "name" to gameName(it), "image" to header(it)) },
            ),
            "blockedBy" to blockedBy.takeIf { it != 0 }?.let { if (it > 0) gameName(it) else "?" },
            "session" to obj("seconds" to sessionSeconds, "cards" to sessionCards),
            "cards" to obj(
                "scanned" to (cardGames != null), "error" to cardError, "total" to cardGames.orEmpty().sumOf { it.cards },
                "nextCheck" to nextCardCheck,
                "games" to cardGames.orEmpty().sortedWith(compareBy({ it.appId in s.skipApps }, { it.appId !in playing.apps }, { -it.cards })).map {
                    obj("id" to it.appId, "name" to it.name, "image" to header(it.appId), "cards" to it.cards, "hours" to it.hours, "active" to (it.appId in playing.apps), "skip" to (it.appId in s.skipApps))
                },
            ),
            "hours" to s.hoursApps.map { obj("id" to it, "name" to gameName(it), "image" to header(it)) },
            "queue" to queue.value.map { obj("app" to it.app, "game" to it.game, "id" to it.id, "name" to it.name, "icon" to it.icon) },
            "nextUnlock" to if (queue.value.isEmpty()) 0 else nextUnlock,
        )
    }

    fun librarySnapshot() = JsonArray(library.map {
        obj("id" to it.appId, "name" to it.name, "minutes" to it.minutes, "recent" to it.recentMinutes, "image" to header(it.appId))
    })

    companion object {
        private const val CHECK_EVERY = 5 * 60_000L

        /** While warming up, a check reads every badge page: do it less often. */
        private fun checkEvery(kind: String) = if (kind == "warmup") 3 * CHECK_EVERY else CHECK_EVERY

        /** When a Steam token (a JWT) expires, in epoch ms; far away if it can't be read. */
        fun tokenExpiry(token: String): Long = runCatching {
            json.parseToJsonElement(token.split('.')[1].decodeBase64()!!.utf8()).long("exp")!! * 1000
        }.getOrDefault(Long.MAX_VALUE / 2)

        fun header(app: Int) = "https://shared.cloudflare.steamstatic.com/store_item_assets/steam/apps/$app/header.jpg"
        private fun icon(app: Int, file: String) = if (file.isEmpty()) "" else "https://cdn.cloudflare.steamstatic.com/steamcommunity/public/images/apps/$app/$file"

        /** The QR code as an SVG path of 1x1 squares, prefixed by its size ("29 M0 0h1v1h-1z…"). */
        fun qrPath(text: String): String {
            val m = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, 0, 0, mapOf(EncodeHintType.MARGIN to 0))
            return buildString {
                append(m.width).append(' ')
                for (y in 0 until m.height) for (x in 0 until m.width) if (m[x, y]) append("M$x ${y}h1v1h-1z")
            }
        }

        fun parseSchema(schema: KeyValue, language: String, values: Map<Int, Int>, times: Map<Int, List<Int>>): List<Achievement> {
            fun text(kv: KeyValue) = kv[language].value ?: kv["english"].value ?: kv.value.orEmpty()
            return schema["stats"].children.flatMap { stat ->
                val statId = stat.name?.toIntOrNull() ?: return@flatMap emptyList()
                stat["bits"].children.mapNotNull { bit ->
                    val index = bit["bit"].asInteger(bit.name?.toIntOrNull() ?: 0)
                    val id = bit["name"].value
                    if (id.isNullOrEmpty() || index !in 0..31) return@mapNotNull null
                    val display = bit["display"]
                    val time = times[statId]?.getOrNull(index) ?: 0
                    Achievement(
                        statId, index, id, text(display["name"]).ifEmpty { id }, text(display["desc"]), display["icon"].value.orEmpty(),
                        display["icon_gray"].value.orEmpty(), display["hidden"].value == "1",
                        // bit 2 = only the game's own servers may set it
                        protected = bit["permission"].asInteger(stat["permission"].asInteger()) and 2 != 0,
                        unlockedAt = time.toLong(), unlocked = time != 0 || (values[statId] ?: 0) shr index and 1 == 1,
                    )
                }
            }
        }
    }
}
