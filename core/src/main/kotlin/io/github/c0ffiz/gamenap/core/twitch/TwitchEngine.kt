package io.github.c0ffiz.gamenap.core.twitch

import io.github.c0ffiz.gamenap.core.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import java.io.IOException
import java.time.Duration
import java.time.Instant
import kotlinx.coroutines.channels.Channel as Signal

class TwitchEndpoints(
    val gql: String = "https://gql.twitch.tv",
    val id: String = "https://id.twitch.tv",
    val web: String = "https://www.twitch.tv",
    val usher: String = "https://usher.ttvnw.net",
    val pubsub: String = "wss://pubsub-edge.twitch.tv/v1",
)

/**
 * Mines Twitch drops: a port of DevilXD/TwitchDropsMiner's state machine (MIT).
 *
 * Runs entirely on [scope]'s single-threaded dispatcher, so there are no locks. Work is split in
 * stages; asking for an earlier stage ([request]) while a later one runs is never lost.
 */
class TwitchEngine(
    private val host: Host,
    private val scope: CoroutineScope,
    private val endpoints: TwitchEndpoints = TwitchEndpoints(),
    private val watchInterval: Long = 20_000,
) : MinerRules {
    private enum class Stage { INVENTORY, GAMES, CLEANUP, CHANNELS, SWITCH }

    override val settings get() = host.settings.twitch
    override fun now(): Instant = Instant.now()

    private val log get() = host.log
    private val gql = Gql(host.http, host.log, endpoints.gql) { token }
    private var job: Job? = null
    private var pubsub: PubSub? = null
    private var maintenance: Job? = null
    private var mining: CoroutineScope = scope

    private var pending: Stage? = null
    private val stageSignal = Signal<Unit>(Signal.CONFLATED)
    private val watchSignal = Signal<Unit>(Signal.CONFLATED)
    private val watchingFlow = MutableStateFlow<Channel?>(null)

    val watching: Channel? get() = watchingFlow.value
    val running get() = job?.isActive == true
    var campaigns: List<Campaign> = emptyList(); private set
    val channels = LinkedHashMap<Long, Channel>()
    private var wanted: List<Game> = emptyList()
    private var fullCleanup = false
    private var lastChannelsFetch = 0L
    private var lastProgress = 0L
    private var lastRefresh = 0L
    private var userId = 0L
    var status = Status("stopped"); private set
    private var watchOk = 0
    private var watchFailed = 0
    private var lastWatchError = ""

    private val token get() = host.secrets.get("twitch.token")
    val userName get() = host.secrets.get("twitch.user")
    val loggedIn get() = token != null

    // ---------------------------------------------------------------- control

    fun start() {
        if (running) return
        job = scope.launch { supervise() }
        host.touch("twitch")
    }

    fun stop() {
        job?.cancel()
        job = null
        reset()
        setStatus("stopped")
    }

    suspend fun login(newToken: String) {
        host.secrets.set("twitch.token", newToken)
        try {
            validate()
        } catch (e: LoginRequired) {
            logout()
            throw e
        }
        host.touch("twitch")
    }

    fun logout() {
        stop()
        host.secrets.set("twitch.token", null)
        host.secrets.set("twitch.user", null)
        campaigns = emptyList()
        host.touch("twitch"); host.touch("campaigns")
    }

    /** Settings that change what should be mined (priority, exclusions, pauses). */
    fun settingsChanged() {
        if (running && campaigns.isNotEmpty()) request(Stage.GAMES)
        host.touch("twitch"); host.touch("campaigns")
    }

    fun reload() { if (running) request(Stage.INVENTORY) else start() }

    private fun request(stage: Stage) {
        pending = minOf(pending ?: stage, stage)
        stageSignal.trySend(Unit)
    }

    private fun setStatus(code: String, arg: String = "") {
        if (status.code != code || status.arg != arg) {
            status = Status(code, arg)
            if (code !in setOf("cleaning", "switching")) log.info("twitch", "$code $arg".trim())
        }
        host.touch("twitch")
    }

    private fun reset() {
        maintenance?.cancel()
        pubsub = null
        pending = null
        watchingFlow.value = null
        channels.clear()
        host.touch("twitch"); host.touch("channels")
    }

    private suspend fun supervise() {
        var wait = 30L
        while (true) {
            val started = System.currentTimeMillis()
            try {
                mine()
            } catch (e: CancellationException) {
                throw e
            } catch (e: LoginRequired) {
                log.warn("twitch", "Login required: ${e.message}")
                reset()
                host.secrets.set("twitch.token", null)
                return setStatus("login", e.message.orEmpty())
            } catch (e: Exception) {
                log.warn("twitch", "Mining interrupted (${e.javaClass.simpleName}: ${e.message}), restarting")
                reset()
            }
            if (System.currentTimeMillis() - started > 60_000) wait = 30
            setStatus("retrying", "$wait")
            delay(wait * 1000)
            wait = minOf(wait * 2, 300)
        }
    }

    // ------------------------------------------------------------ stages

    /** Any failure in a child (watch loop, sockets) cancels everything and [supervise] starts over. */
    private suspend fun mine() = coroutineScope {
        mining = this
        setStatus("login_check")
        validate()
        pubsub = PubSub(this, host.http.client, endpoints.pubsub, log, { token }, { topic, message ->
            launch { guarded(log, "twitch", "PubSub message") { onPubSub(topic, message) } }
        })
        launch { watchLoop() }
        pending = Stage.INVENTORY
        var stage: Stage? = null
        while (true) {
            stage = pending ?: stage
            pending = null
            stage = when (stage) {
                Stage.INVENTORY -> { fetchInventory(); Stage.GAMES }
                Stage.GAMES -> { chooseGames(); Stage.CLEANUP }
                Stage.CLEANUP -> { cleanChannels(); if (wanted.isEmpty()) idle("idle") else Stage.CHANNELS }
                Stage.CHANNELS -> { gatherChannels(); Stage.SWITCH }
                Stage.SWITCH -> switchChannel()
                null -> {
                    // nothing to do: wait for an event, but look for new streams now and then when stuck
                    val stuck = watching == null && wanted.isNotEmpty()
                    if (withTimeoutOrNull(if (stuck) 600_000L else Long.MAX_VALUE) { stageSignal.receive() } == null) Stage.CHANNELS else null
                }
            }
        }
        @Suppress("UNREACHABLE_CODE") Unit
    }

    private fun idle(code: String): Stage? {
        watch(null)
        setStatus(code)
        return null
    }

    private suspend fun validate() {
        val token = token ?: throw LoginRequired("no Twitch account")
        val answer = host.http.request("GET", "${endpoints.id}/oauth2/validate", mapOf("Authorization" to "OAuth $token"))
        val data = runCatching { json.parseToJsonElement(answer.body) }.getOrNull()
        val id = data.str("user_id")?.toLongOrNull()
        if (!answer.ok || id == null) throw LoginRequired("session expired (HTTP ${answer.status})")
        if (data.str("client_id").let { it != null && it != TwitchClient.ID }) throw LoginRequired("token from another app")
        userId = id
        host.secrets.set("twitch.user", data.str("login"))
        // Twitch hands out the device id through this cookie
        runCatching { host.http.request("GET", endpoints.web, maxTries = 2) }.getOrNull()?.setCookies
            ?.firstNotNullOfOrNull { Regex("^unique_id=([^;]+)").find(it)?.groupValues?.get(1) }
            ?.let { gql.deviceId = it }
    }

    private suspend fun fetchInventory() = coroutineScope {
        setStatus("inventory")
        val inventory = gql.one(Op.Inventory()).path("data", "currentUser", "inventory")
        val awarded = inventory.arr("gameEventDrops").associate { b ->
            // year 1 is Twitch's "unknown date"
            b.str("id")!! to b.str("lastAwardedAt")?.let(Instant::parse)?.takeIf { it.epochSecond > 0 }
        }
        val data = LinkedHashMap<String, JsonObject>()
        for (c in inventory.arr("dropCampaignsInProgress")) data[c.str("id")!!] = c as JsonObject

        val available = gql.one(Op.Campaigns()).path("data", "currentUser").arr("dropCampaigns")
            .filter { it.str("status") in setOf("ACTIVE", "UPCOMING") }.map { it as JsonObject }
        setStatus("campaigns", "${available.size}")
        val details = available.chunked(20).map { chunk ->
            async {
                gql.many(chunk.map { Op.CampaignDetails("channelLogin" to "$userId", "dropID" to it.str("id")) })
                    .mapNotNull { it.path("data", "user", "dropCampaign") }
            }
        }.awaitAll().flatten().associateBy { it.str("id") }
        for (c in available) {
            val id = c.str("id")!!
            val merged = (details[id] ?: continue).merge(c)
            data[id] = data[id]?.let { merged.merge(it) } ?: merged
        }

        campaigns = withContext(Dispatchers.Default) {
            data.values.filter { it.obj("game") != null }
                .mapNotNull { c ->
                    runCatching { Campaign(this@TwitchEngine, c, awarded) }
                        .onFailure { log.warn("twitch", "Skipping campaign ${c.str("name")}: ${it.message}") }.getOrNull()
                }
                .sortedWith(compareBy({ !it.eligible }, { if (it.upcoming) it.startsAt else it.endsAt }))
        }
        lastRefresh = System.currentTimeMillis()
        log.info("twitch", "${campaigns.size} campaigns, ${campaigns.count { it.canEarn() }} earnable")
        host.touch("campaigns")

        val hour = now().plus(Duration.ofHours(1))
        val triggers = campaigns.filter { it.canEarnBefore(hour) }.flatMap { it.timeTriggers }
            .filter { it > now() && it < hour }.toSortedSet()
        maintenance?.cancel()
        maintenance = mining.launch {
            for (t in triggers) {
                delay(Duration.between(now(), t).toMillis().coerceAtLeast(0))
                request(Stage.CLEANUP) // a campaign started or ended
            }
            delay(Duration.between(now(), hour).toMillis().coerceAtLeast(0))
            request(Stage.INVENTORY)
        }
    }

    private suspend fun chooseGames() {
        for (drop in campaigns.filter { !it.upcoming }.flatMap { it.drops }) if (drop.canClaim) claim(drop)
        val s = settings
        val hour = now().plus(Duration.ofHours(1))
        fun rank(c: Campaign) = s.priority.indexOf(c.game.name).let { if (it < 0) Int.MAX_VALUE else it }
        val ordered = when (s.priorityMode) {
            PriorityMode.PRIORITY_ONLY -> campaigns.sortedBy(::rank)
            PriorityMode.ENDING_SOONEST -> campaigns.sortedBy { it.endsAt }
            PriorityMode.LOW_AVAILABILITY -> campaigns.sortedBy { it.availability }
        }
        wanted = ordered.filter {
            it.game.name !in s.exclude && (s.priority.isEmpty() || it.game.name in s.priority) &&
                !it.paused && it.canEarnBefore(hour)
        }.map { it.game }.distinct()
        fullCleanup = true
        watchSignal.trySend(Unit)
        host.touch("twitch"); host.touch("campaigns")
    }

    private fun cleanChannels() {
        setStatus("cleaning")
        if (wanted.isEmpty() || fullCleanup) channels.clear()
        else channels.values.removeAll { !it.aclBased && (!it.online || it.game !in wanted) }
        fullCleanup = false
        subscribe()
    }

    private suspend fun gatherChannels() = coroutineScope {
        setStatus("channels")
        val found = LinkedHashSet(channels.values)
        val hour = now().plus(Duration.ofHours(1))
        val mine = campaigns.filter { it.game in wanted && it.canEarnBefore(hour) && !it.paused }
        val acl = mine.flatMap { it.allowedChannels }.filter { it !in found }.distinct()
        val checks = acl.chunked(20).map { chunk ->
            async {
                gql.many(chunk.map { Op.StreamInfo("channel" to it.login) })
                    .mapNotNull { it.path("data", "user") }.associateBy { it.long("id") }
                    .let { users -> chunk.forEach { c -> c.stream = users[c.id]?.let(::streamOf) } }
            }
        }
        val directories = mine.filter { it.allowedChannels.isEmpty() }.map { it.game }.distinct().map { game ->
            async { liveStreams(game) }
        }
        checks.awaitAll()
        found += acl
        directories.awaitAll().forEach { found += it }
        val top = found.sortedWith(compareBy({ priority(it) }, { !it.aclBased }, { -it.viewers })).take(MAX_CHANNELS)
        channels.clear()
        top.associateByTo(channels) { it.id }
        lastChannelsFetch = System.currentTimeMillis()
        subscribe()
        watching?.let { old -> channels[old.id]?.takeIf(::canWatch).let { if (it !== old) watchingFlow.value = it } }
        host.touch("channels")
    }

    private fun switchChannel(): Stage? {
        setStatus("switching")
        val current = watching?.takeIf(::canWatch)
        val best = channels.values.filter(::canWatch).minWithOrNull(compareBy({ priority(it) }, { !it.aclBased }, { -it.viewers }))
        val better = best != null && (current == null || priority(best) < priority(current) ||
            priority(best) == priority(current) && best.aclBased && !current.aclBased)
        return when {
            better -> { watch(best); null }
            current != null -> { setStatus("watching", current.name); null }
            System.currentTimeMillis() - lastChannelsFetch > 120_000 -> Stage.CHANNELS
            else -> idle("no_channels")
        }
    }

    private fun priority(channel: Channel) = wanted.indexOf(channel.game).let { if (it < 0) Int.MAX_VALUE else it }

    private fun canWatch(channel: Channel): Boolean {
        val stream = channel.stream ?: return false
        return campaigns.any {
            !it.paused && it.canEarn(channel) &&
                (stream.game != null && stream.dropsEnabled && stream.game in wanted || it.game.isSpecialEvents)
        }
    }

    private fun watch(channel: Channel?) {
        watchingFlow.value = channel
        if (channel != null) setStatus("watching", channel.name)
        host.touch("channels"); host.touch("twitch")
    }

    /** Every drop that progresses while watching: one stream counts for all campaigns it is eligible for. */
    fun activeDrops(): List<Drop> {
        val channel = watching ?: return emptyList()
        return campaigns.filter { !it.paused && it.canEarn(channel) }.mapNotNull { it.firstDrop }.sortedBy { it.remaining }
    }

    // ------------------------------------------------------------ streams

    private fun streamOf(user: JsonObject): Stream? {
        val stream = user.obj("stream") ?: return null
        val info = user.obj("broadcastSettings")
        return Stream(stream.long("id") ?: 0, Game.of(info.obj("game")), stream.int("viewersCount") ?: 0, info.str("title").orEmpty(), true)
    }

    private suspend fun liveStreams(game: Game): List<Channel> =
        gql.one(Op.GameDirectory("slug" to game.slug)).path("data", "game", "streams").arr("edges").mapNotNull { edge ->
            val node = edge.obj("node")
            val owner = node.obj("broadcaster") ?: return@mapNotNull null
            Channel(owner.long("id")!!, owner.str("login")!!, owner.str("displayName")).apply {
                stream = Stream(node.long("id") ?: 0, Game.of(node.obj("game")), node.int("viewersCount") ?: 0, node.str("title").orEmpty(), true)
            }
        }

    private val refreshing = HashMap<Long, Job>()

    /** Re-reads a channel after a while: Twitch announces a stream before its data is ready. */
    private fun refreshLater(channel: Channel) {
        if (refreshing[channel.id]?.isActive == true) return
        refreshing[channel.id] = mining.launch {
            delay(120_000)
            guarded(log, "twitch", "Checking ${channel.name}") {
                val user = gql.one(Op.StreamInfo("channel" to channel.login)).path("data", "user")
                setStream(channel, user?.let(::streamOf))
            }
        }
    }

    private fun setStream(channel: Channel, stream: Stream?) {
        val before = channel.stream
        channel.stream = stream
        if (before == null && stream != null && watching == null) request(Stage.SWITCH)
        if (watching == channel && !canWatch(channel)) request(Stage.SWITCH)
        host.touch("channels")
    }

    // ------------------------------------------------------------ PubSub

    private fun subscribe() {
        val topics = listOf("user-drop-events.$userId", "onsite-notifications.$userId") +
            channels.keys.flatMap { listOf("video-playback-by-id.$it", "broadcast-settings-update.$it") }
        pubsub?.setTopics(topics)
    }

    private suspend fun onPubSub(topic: String, message: JsonObject) = coroutineScope {
        val target = topic.substringAfterLast('.').toLong()
        val type = message.str("type")
        when (topic.substringBeforeLast('.')) {
            "video-playback-by-id" -> channels[target]?.let { channel ->
                when (type) {
                    "viewcount" -> if (channel.online) { channel.stream?.viewers = message.int("viewers") ?: 0; host.touch("channels") }
                    else refreshLater(channel)
                    "stream-down" -> { refreshing.remove(target)?.cancel(); setStream(channel, null) }
                    "stream-up" -> refreshLater(channel)
                    else -> Unit
                }
            }
            "broadcast-settings-update" -> channels[target]?.let(::refreshLater)
            "user-drop-events" -> onDropEvent(type, message.obj("data"))
            "onsite-notifications" -> message.path("data", "notification")?.let { n ->
                if (type == "create-notification" && n.str("type") in setOf(
                        "user_drop_reward_reminder_notification", "quests_viewer_reward_campaign_earned_emote")
                ) {
                    request(Stage.INVENTORY)
                    gql.one(Op.DeleteNotification("input" to obj("id" to n.str("id"))))
                }
            }
        }
        Unit
    }

    private suspend fun onDropEvent(type: String?, data: JsonObject?) {
        val drop = campaigns.firstNotNullOfOrNull { it.drop(data.str("drop_id") ?: return) }
        val channel = watching
        when (type) {
            "drop-progress" -> if (drop != null && drop.canEarn(channel)) progress(drop, data.int("current_progress_min") ?: return)
            "drop-claim" -> {
                if (drop == null) return request(Stage.INVENTORY)
                drop.claimId = data.str("drop_instance_id")
                claim(drop)
                // Twitch needs a moment to move on to the next drop of the campaign
                delay(4000)
                if (channel != null) repeat(8) {
                    if (currentDrop(channel).str("dropID") != drop.id) return@repeat
                    delay(2000)
                }
                if (drop.campaign.canEarn(channel)) watchSignal.trySend(Unit) else request(Stage.INVENTORY)
            }
        }
    }

    private fun progress(drop: Drop, minutes: Int) {
        lastProgress = System.currentTimeMillis()
        val delta = minutes - drop.realMinutes
        if (delta != 0) drop.campaign.advance(delta)
        if (drop.setMinutes(minutes) || delta != 0) {
            log.info("twitch", "[drop] ${drop.campaign.game.name} | ${drop.rewards}: ${drop.minutes}/${drop.requiredMinutes}")
            host.touch("twitch"); host.touch("campaigns")
        }
    }

    suspend fun claim(drop: Drop): Boolean {
        val id = drop.claimId ?: "$userId#${drop.campaign.id}#${drop.id}"
        val status = try {
            gql.one(Op.ClaimDrop("input" to obj("dropInstanceID" to id))).path("data", "claimDropRewards").str("status")
        } catch (e: GqlError) {
            e.message
        }
        if (status !in setOf("ELIGIBLE_FOR_ALL", "DROP_INSTANCE_ALREADY_CLAIMED")) {
            log.warn("twitch", "Claim of ${drop.rewards} failed: $status")
            return false
        }
        drop.markClaimed()
        host.event(Event(System.currentTimeMillis(), "twitch", "drop", drop.rewards, drop.campaign.game.name, drop.benefits.firstOrNull()?.image.orEmpty()))
        host.touch("twitch"); host.touch("campaigns")
        return true
    }

    // ------------------------------------------------------------ watching

    private suspend fun currentDrop(channel: Channel) =
        gql.one(Op.CurrentDrop("channelID" to "${channel.id}")).path("data", "currentUser", "dropCurrentSession")

    private suspend fun watchLoop() {
        while (true) {
            val channel = watchingFlow.filterNotNull().first()
            val started = System.currentTimeMillis()
            try {
                if (sendWatch(channel)) watchOk++ else { watchFailed++; lastWatchError = "refused" }
            } catch (e: IOException) {
                watchFailed++
                lastWatchError = "${e.javaClass.simpleName}: ${e.message}"
                log.debug("twitch", "Watch request failed for ${channel.name}: ${e.message}")
            }
            // give PubSub a moment to report the progress of this request
            delay((watchInterval * 3 / 4 - (System.currentTimeMillis() - started)).coerceAtLeast(0))
            if (watching != channel) continue
            if (System.currentTimeMillis() - lastProgress >= 60_000) recoverProgress(channel)
            if (System.currentTimeMillis() - lastRefresh >= 300_000) guarded(log, "twitch", "Progress refresh") { refreshProgress() }
            withTimeoutOrNull((watchInterval - (System.currentTimeMillis() - started)).coerceAtLeast(1)) { watchSignal.receive() }
        }
    }

    /** PubSub went quiet: ask GQL which drop is progressing, or as a last resort count the minute ourselves. */
    private suspend fun recoverProgress(channel: Channel) {
        lastProgress = System.currentTimeMillis()
        val session = try {
            currentDrop(channel)
        } catch (e: LoginRequired) {
            throw e
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            null
        }
        val drop = session?.let { s -> campaigns.firstNotNullOfOrNull { it.drop(s.str("dropID").orEmpty()) } }
        if (drop != null && drop.canEarn(channel)) return progress(drop, session.int("currentMinutesWatched") ?: 0)
        val campaign = activeDrops().firstOrNull()?.campaign ?: return
        if (campaign.drops.map { it.bump(channel) }.any { it }) {
            log.warn("twitch", "No progress reported for ${campaign.name}, looking for another channel")
            request(Stage.SWITCH)
        }
        host.touch("twitch")
    }

    /** PubSub only reports one drop; the inventory has the real minutes of all of them. */
    private suspend fun refreshProgress() {
        lastRefresh = System.currentTimeMillis()
        val inventory = gql.one(Op.Inventory()).path("data", "currentUser", "inventory")
        var changed = false
        for (c in inventory.arr("dropCampaignsInProgress")) for (d in c.arr("timeBasedDrops")) {
            val drop = campaigns.firstNotNullOfOrNull { it.drop(d.str("id").orEmpty()) } ?: continue
            val self = d.obj("self") ?: continue
            if (drop.isClaimed) continue
            self.str("dropInstanceID")?.let { drop.claimId = it }
            changed = drop.setMinutes(self.int("currentMinutesWatched") ?: continue) || changed
        }
        if (changed) { host.touch("twitch"); host.touch("campaigns") }
        if (campaigns.any { c -> c.drops.any { it.canClaim } }) request(Stage.GAMES)
    }

    /**
     * What a player does, minus the video: read the live playlist and send a HEAD request for each
     * segment. Few tries only, a dead CDN must not block the loop.
     */
    private suspend fun sendWatch(channel: Channel): Boolean {
        val stream = channel.stream ?: return false
        val playlist = stream.url ?: playlistUrl(channel)?.also { stream.url = it } ?: return false
        val answer = host.http.request("GET", playlist, playerHeaders, maxTries = 2)
        if (answer.status >= 400) {
            stream.url = null // expired, or the stream went offline
            return false
        }
        val segments = answer.body.lines().filter { it.startsWith("http") }
        return segments.isNotEmpty() && segments.all { host.http.request("HEAD", it, playerHeaders, maxTries = 2).ok }
    }

    private suspend fun playlistUrl(channel: Channel): String? {
        val access = gql.one(Op.PlaybackToken("login" to channel.login)).path("data", "streamPlaybackAccessToken") ?: return null
        val url = okhttp3.HttpUrl.Builder().scheme("https").host("usher.ttvnw.net")
            .addPathSegments("api/channel/hls/${channel.login}.m3u8")
            .addQueryParameter("sig", access.str("signature")).addQueryParameter("token", access.str("value")).build()
        val answer = host.http.request("GET", url.toString().replace("https://usher.ttvnw.net", endpoints.usher), playerHeaders, maxTries = 3)
        // the lowest quality comes last; an error comes as JSON
        return answer.body.trim().lines().lastOrNull()?.takeIf { answer.ok && it.startsWith("http") }
            ?: run { log.debug("twitch", "No playlist for ${channel.name} (HTTP ${answer.status})"); setStream(channel, null); null }
    }

    private val playerHeaders = mapOf("User-Agent" to TwitchClient.userAgent, "Accept" to "*/*")

    suspend fun diagnose(d: Diagnostics) {
        d.check("Twitch account") { if (!loggedIn) throw Skip("signed out"); validate(); "valid" }
        d.check("Twitch campaigns") { if (!running) throw Skip("off"); check(campaigns.isNotEmpty()) { "none loaded (${status.code})" }; "${campaigns.size}, ${campaigns.count { it.canEarn() }} earnable, ${channels.size} channels" }
        d.check("Twitch watching") {
            if (watching == null) throw Skip(status.code)
            check(watchOk > 0) { "0 of ${watchFailed + watchOk} requests accepted, $lastWatchError" }
            "$watchOk ok, $watchFailed failed; ${activeDrops().joinToString { "${it.realMinutes}+${it.extraMinutes}/${it.requiredMinutes} min" }}"
        }
    }

    // ------------------------------------------------------------ snapshots for the UI

    fun snapshot() = obj(
        "running" to running, "loggedIn" to loggedIn, "user" to userName, "status" to status.toJson(),
        "channel" to watching?.let(::channelJson),
        "drops" to activeDrops().map { dropJson(it) + mapOf(
            "campaignId" to toJson(it.campaign.id), "campaign" to toJson(it.campaign.name), "game" to toJson(it.campaign.game.name),
            "gameImage" to toJson(it.campaign.boxArt), "endsAt" to toJson(it.endsAt.toEpochMilli()),
        ) }.map(::JsonObject),
        "queue" to wanted.map { it.name },
        "campaigns" to campaigns.size, "earnable" to campaigns.count { it.canEarn() },
    )

    fun campaignsSnapshot() = JsonArray(campaigns.map { c ->
        obj(
            "id" to c.id, "name" to c.name, "game" to c.game.name, "image" to c.boxArt, "linked" to c.linked, "linkUrl" to c.linkUrl,
            "startsAt" to c.startsAt.toEpochMilli(), "endsAt" to c.endsAt.toEpochMilli(),
            "state" to when { c.finished -> "done"; c.active -> "active"; c.upcoming -> "upcoming"; else -> "expired" },
            "eligible" to c.eligible, "badge" to c.hasBadgeOrEmote, "paused" to c.paused, "earning" to (watching?.let { c.canEarn(it) && !c.paused } ?: false),
            "progress" to c.progress, "claimed" to c.claimed, "channels" to c.allowedChannels.take(8).map { it.name }, "channelCount" to c.allowedChannels.size,
            "drops" to c.drops.map(::dropJson),
        )
    })

    fun channelsSnapshot() = JsonArray(channels.values.sortedBy { !it.online }.take(100).map(::channelJson))

    private val Campaign.boxArt get() = image.replace(Regex("""\.(jpg|png)$"""), "-144x192.$1")

    private fun dropJson(d: Drop) = obj(
        "id" to d.id, "name" to d.name, "rewards" to d.benefits.map { obj("name" to it.name, "image" to it.image) },
        "minutes" to d.minutes, "required" to d.requiredMinutes, "progress" to d.progress, "claimed" to d.isClaimed,
    )

    private fun channelJson(c: Channel) = obj(
        "id" to c.id, "name" to c.name, "login" to c.login, "game" to c.game?.name, "viewers" to c.stream?.viewers,
        "title" to c.stream?.title, "online" to c.online, "acl" to c.aclBased, "watching" to (c == watching),
    )

    private companion object {
        const val MAX_CHANNELS = (8 * 50 - 2) / 2
    }
}
