package io.github.c0ffiz.gamenap.core.valorant

import io.github.c0ffiz.gamenap.core.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject
import okio.ByteString.Companion.decodeBase64
import java.io.IOException
import java.io.InputStreamReader
import java.net.Socket
import java.time.Instant

/** An element of the chat's XML. */
internal class Node(val name: String, private val attributes: Map<String, String> = emptyMap()) {
    val nodes = ArrayList<Node>()
    var text = ""
    operator fun get(attribute: String) = attributes[attribute]
    fun find(vararg path: String): Node? = path.fold(this as Node?) { at, name -> at?.nodes?.firstOrNull { it.name == name } }
}

/** Cuts the endless XML of a chat connection, which arrives in any pieces, into whole elements. */
internal class Stanzas {
    private val left = StringBuilder()
    private val open = ArrayDeque<Node>()

    fun feed(piece: String): List<Node> {
        left.append(piece)
        if (left.length > 4_000_000) throw IOException("chat: too much at once")
        val whole = ArrayList<Node>()
        var at = 0
        while (true) {
            val tag = left.indexOf("<", at)
            if (tag < 0) break
            val end = if (left.startsWith("<![CDATA[", tag)) left.indexOf("]]>", tag).let { if (it < 0) -1 else it + 2 } else close(tag)
            if (end < 0) break
            open.lastOrNull()?.let { it.text += plain(left.substring(at, tag)) }
            val inside = left.substring(tag + 1, end)
            at = end + 1
            when {
                inside.startsWith("![CDATA[") -> open.lastOrNull()?.let { it.text += inside.removePrefix("![CDATA[").removeSuffix("]]") }
                inside.startsWith("?") || inside.startsWith("!") || inside.startsWith("stream:stream") -> {} // the envelope of the whole conversation
                inside.startsWith("/") -> { val done = open.removeLastOrNull(); if (done == null) whole += Node("close") else if (open.isEmpty()) whole += done }
                else -> {
                    val alone = inside.endsWith("/")
                    val body = inside.removeSuffix("/")
                    val node = Node(body.takeWhile { !it.isWhitespace() }, ATTRIBUTE.findAll(body).associate { it.groupValues[1] to plain(it.groupValues[2] + it.groupValues[3]) })
                    open.lastOrNull()?.nodes?.add(node)
                    if (!alone) open.addLast(node) else if (open.isEmpty()) whole += node
                }
            }
        }
        left.delete(0, at)
        return whole
    }

    /** The end of a tag: a ">" inside quotes isn't one. */
    private fun close(from: Int): Int {
        var quote = ' '
        for (i in from until left.length) when (val c = left[i]) {
            '"', '\'' -> if (quote == ' ') quote = c else if (quote == c) quote = ' '
            '>' -> if (quote == ' ') return i
        }
        return -1
    }

    companion object {
        private val ATTRIBUTE = Regex("""([\w:.-]+)\s*=\s*(?:"([^"]*)"|'([^']*)')""")
        private val ENTITY = Regex("&(#x?[0-9a-fA-F]{1,6}|[a-z]{2,4});")
        fun plain(text: String) = if ('&' !in text) text else ENTITY.replace(text) { m ->
            when (val e = m.groupValues[1]) {
                "amp" -> "&"; "lt" -> "<"; "gt" -> ">"; "quot" -> "\""; "apos" -> "'"
                else -> (if (e.startsWith("#x")) e.drop(2).toIntOrNull(16) else e.drop(1).toIntOrNull())?.takeIf(Character::isValidCodePoint)?.let { String(Character.toChars(it)) } ?: m.value
            }
        }
        /** Text for the chat: characters XML doesn't have would make the server hang up. */
        fun safe(text: String) = text.filter { it >= ' ' || it == '\n' }.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;").replace("'", "&apos;")
    }
}

/**
 * Riot's friends: who is online and doing what, messages and requests. There is no web address for this, only the game's
 * chat server (XMPP). Connected only while its screen is open or the user wants to be told in the background; meanwhile
 * friends see the account online. Conversations stay in memory: Riot keeps them. The messages of the protocol were
 * learned from windowsedd/valorant-api (MIT).
 */
internal class Friends(private val host: Host, private val scope: CoroutineScope, private val riot: RiotSession, private val catalog: ValorantCatalog, private val second: Long) {
    /** connecting, on or error; empty: not wanted. */
    var phase = ""; private set
    var open = false
    var visible = true
    var allowed = true
    private val background get() = host.settings.valorant.friends

    private class Friend(val id: String, val jid: String, val name: String, val tag: String, val note: String, val last: Long)
    private class Ask(val id: String, val jid: String, val name: String, val tag: String, val incoming: Boolean)
    /** What somebody is doing, of what the game tells friends. */
    private class Doing(val state: String, val map: String = "", val queue: String = "", val ours: Int = 0, val theirs: Int = 0, val party: Int = 0, val most: Int = 0, val partyId: String = "", val joinable: Boolean = false, val tier: Int = 0, val card: String = "")
    private class Line(val id: String, val mine: Boolean, val text: String, val at: Long)

    private val friends = LinkedHashMap<String, Friend>()
    private val asks = LinkedHashMap<String, Ask>()
    /** By player and by place they are connected from. */
    private val doing = HashMap<String, HashMap<String, Doing>>()
    private val talks = HashMap<String, MutableList<Line>>()
    private val unread = HashMap<String, Int>()
    private var talking = ""

    private var problem = ""
    /** Connected without being seen by friends, who then aren't seen either. */
    private var quiet = false
    /** The fields of a friend, without their values: for the self-test. */
    private var fields = ""
    private var job: Job? = null
    private var socket: Socket? = null
    private val writing = Mutex()
    private val waiting = HashMap<String, CompletableDeferred<Node>>()
    private var count = 0
    private var domain = ""
    /** Everybody's state arrives at once when connecting: that isn't news. */
    private var news = Long.MAX_VALUE

    fun update() {
        val want = riot.signedIn && allowed && (open && visible || background)
        if (!want) { stop(); return }
        if (job?.isActive == true) return
        job = scope.launch {
            var failures = 0
            while (riot.signedIn) {
                val began = System.currentTimeMillis()
                try {
                    phase = "connecting"; host.touch("valorant")
                    connection()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    currentCoroutineContext().ensureActive() // hanging up closes the line under whoever is reading it
                    problem = e.message ?: e.javaClass.simpleName
                    if (failures < 2) host.log.warn("valorant", "friends: ${e.message ?: e.javaClass.simpleName}")
                }
                phase = "error"; host.touch("valorant")
                if (System.currentTimeMillis() - began > 60 * second) failures = 0
                delay(longArrayOf(5, 15, 60, 300)[failures.coerceAtMost(3)] * second); failures++
            }
        }
    }

    /** Leaving the app for a moment shouldn't lose the conversation: that is only forgotten when signing out. */
    fun stop(forget: Boolean = false) {
        job?.cancel(); job = null
        hangUp()
        if (forget) { friends.clear(); asks.clear(); talks.clear(); unread.clear(); talking = "" }
        doing.clear()
        if (phase.isNotEmpty()) { phase = ""; host.touch("valorant") }
    }

    /** For the self-test: connects, unless it already is, and tells how it went. Friends don't see it. */
    suspend fun test(): String {
        val was = open to visible
        if (phase != "on") { stop(); quiet = true }
        open = true; visible = true; update()
        try {
            withTimeoutOrNull(30_000) { while (phase == "connecting" || phase.isEmpty()) delay(100) }
            return if (phase == "on") "connected to $domain, ${friends.size} friends; $fields" else throw IOException(problem.ifEmpty { "no answer" })
        } finally {
            if (quiet) { stop(); quiet = false }
            open = was.first; visible = was.second; update()
        }
    }

    private fun hangUp() {
        val old = socket ?: return
        socket = null
        scope.launch(Dispatchers.IO) { runCatching { old.close() } } // this also wakes the reader up
    }

    // ---------------------------------------------------------------- connection

    private suspend fun connection() {
        val pass = riot.chatPass()
        val config = runCatching { riot.at("GET", "clientconfig.rpg.riotgames.com", "/api/v1/config/player?app=Riot%20Client") }.onFailure { if (it is CancellationException) throw it }.getOrNull()
        val known = PLACES[pass.affinity] ?: (pass.affinity to pass.affinity)
        val server = config.obj("chat.affinities").str(pass.affinity) ?: "${known.first}.chat.si.riotgames.com"
        // the account's token goes there: nowhere but to Riot
        if (!Regex("[a-z0-9-]+(\\.[a-z0-9-]+)*\\.riotgames\\.com").matches(server)) throw IOException("not Riot's chat")
        domain = (config.obj("chat.affinity_domains").str(pass.affinity) ?: known.second).also { if (!Regex("[a-z0-9-]+").matches(it)) throw IOException("strange chat domain") } + ".pvp.net"
        val line = withContext(Dispatchers.IO) { riot.urls.chat(server, config.int("chat.port") ?: 5223) }
        socket = line
        waiting.clear(); doing.clear(); news = Long.MAX_VALUE
        try {
            coroutineScope {
                launch {
                    val reader = InputStreamReader(line.getInputStream(), Charsets.UTF_8)
                    val stanzas = Stanzas()
                    val piece = CharArray(16_384)
                    while (true) {
                        val n = withContext(Dispatchers.IO) { reader.read(piece) }
                        if (n < 0) throw IOException("chat closed")
                        for (node in stanzas.feed(String(piece, 0, n))) heard(node)
                    }
                }
                val hello = """<?xml version="1.0"?><stream:stream to="$domain" version="1.0" xmlns:stream="http://etherx.jabber.org/streams">"""
                answer("stream:features", hello)
                answer("success", """<auth mechanism="X-Riot-RSO-PAS" xmlns="urn:ietf:params:xml:ns:xmpp-sasl"><rso_token>${pass.access}</rso_token><pas_token>${pass.pas}</pas_token></auth>""")
                answer("stream:features", hello)
                ask("""<bind xmlns="urn:ietf:params:xml:ns:xmpp-bind"><puuid-mode enabled="true"/></bind>""")
                runCatching { ask("""<rxcep xmlns="urn:riotgames:rxep"><last-online-state enabled="true"/></rxcep>""") }.onFailure { if (it is CancellationException) throw it }
                ask("""<session xmlns="urn:ietf:params:xml:ns:xmpp-session"/>""")
                roster(ask("""<query xmlns="$ROSTER" last_state="true"/>""", "get").find("query"), all = true)
                if (!quiet) write("<presence/>")
                phase = "on"; news = System.currentTimeMillis() + 15 * second
                host.log.info("valorant", "friends: ${friends.size}")
                host.touch("valorant")
                while (true) { delay(100 * second); write(" ") }
            }
        } finally {
            for (w in waiting.values) w.completeExceptionally(IOException("chat closed"))
            waiting.clear()
            if (socket === line) hangUp() else runCatching { line.close() }
        }
    }

    private suspend fun write(text: String) {
        val line = socket ?: throw IllegalStateException("friends_offline")
        writing.withLock { withContext(Dispatchers.IO) { line.getOutputStream().run { write(text.toByteArray()); flush() } } }
    }

    private suspend fun answer(key: String, text: String): Node {
        val reply = CompletableDeferred<Node>().also { waiting[key] = it }
        write(text)
        return withTimeoutOrNull(15 * second.coerceAtLeast(200)) { reply.await() } ?: throw IOException("chat: no answer").also { waiting.remove(key) }
    }

    private suspend fun ask(inside: String, type: String = "set"): Node {
        val id = "gn_${++count}"
        val reply = answer(id, """<iq id="$id" type="$type">$inside</iq>""")
        if (reply["type"] == "error") throw IOException("chat: refused ${reply.find("error")?.nodes?.firstOrNull()?.name.orEmpty()}")
        return reply
    }

    private fun heard(node: Node) {
        when (node.name) {
            "close" -> throw IOException("chat closed")
            "failure", "stream:error" -> throw IOException("chat: ${node.name} ${node.nodes.firstOrNull()?.name.orEmpty()}")
            "iq" -> if (node["type"] == "set") roster(node.find("query"), all = false) else waiting.remove(node["id"].orEmpty())?.complete(node)
            "presence" -> presence(node)
            "message" -> if (node["type"] == "chat") message(node, live = true)
            else -> waiting.remove(node.name)?.complete(node)
        }
    }

    // ---------------------------------------------------------------- what the server tells

    private fun who(jid: String?) = jid.orEmpty().substringBefore('@').takeIf { ID.matches(it) }.orEmpty()

    private fun roster(query: Node?, all: Boolean) {
        if (query == null || query["xmlns"] != ROSTER) return
        if (all) { friends.clear(); asks.clear(); fields = query.nodes.flatMap { it.nodes }.map { it.name }.distinct().joinToString() }
        for (item in query.nodes.filter { it.name == "item" }) {
            val jid = item["jid"] ?: item["puuid"]?.let { "$it@$domain" } ?: continue
            val id = who(jid).ifEmpty { continue }
            val name = item.find("id")
            friends.remove(id).also { asks.remove(id) }
            when (item["subscription"]) {
                "both" -> friends[id] = Friend(id, jid, name?.get("name").orEmpty(), name?.get("tagline").orEmpty(), item.find("note")?.text.orEmpty(), time(item.find("last_online")?.text))
                "pending_in", "pending_out" -> asks[id] = Ask(id, jid, name?.get("name").orEmpty(), name?.get("tagline").orEmpty(), item["subscription"] == "pending_in").also { if (!all && it.incoming) tell("friend_ask", "${it.name}#${it.tag}", "") }
                else -> { doing.remove(id); talks.remove(id); unread.remove(id) }
            }
        }
        host.touch("valorant")
    }

    private fun presence(node: Node) {
        val from = node["from"].orEmpty()
        val id = who(from).ifEmpty { return }
        val place = from.substringAfter('/', "")
        val before = state(id).state
        // somebody who isn't there may come as a phone that is "absent", with when they left
        time(node.find("last_online")?.text).takeIf { it > 0 }?.let { at -> friends[id]?.let { friends[id] = Friend(it.id, it.jid, it.name, it.tag, it.note, maxOf(at, it.last)) } }
        val places = doing.getOrPut(id) { HashMap() }
        if (node["type"] == "unavailable" || node.find("platform")?.text == "absent") places.remove(place) else places[place] = doing(node)
        val now = state(id)
        if (id != riot.puuid && before in AWAY && now.state !in AWAY && System.currentTimeMillis() > news && id in host.settings.valorant.tell) friends[id]?.let { tell("friend_on", it.name, "") }
        host.touch("valorant")
    }

    private fun doing(node: Node): Doing {
        val show = node.find("show")?.text.orEmpty()
        val game = node.find("games", "valorant") ?: return Doing(if (show == "mobile") "mobile" else if (show == "away") "away" else if (node.find("games")?.nodes.orEmpty().any { it.name != "keystone" }) "other" else "online")
        val p = game.find("p")?.text?.trim()?.decodeBase64()?.utf8()?.let { runCatching { json.parseToJsonElement(it) }.getOrNull() } ?: return Doing("game")
        // newer versions put the same fields in groups
        val match = p.obj("matchPresenceData") ?: p
        val party = p.obj("partyPresenceData") ?: p
        val player = p.obj("playerPresenceData") ?: p
        val size = party.int("partySize") ?: 1
        val most = party.int("maxPartySize") ?: 5
        val loop = match.str("sessionLoopState")
        return Doing(
            when { loop == "INGAME" -> "match"; loop == "PREGAME" -> "select"; party.str("partyState") == "MATCHMAKING" -> "queue"; p.bool("isIdle") == true -> "away"; else -> "menu" },
            match.str("matchMap") ?: party.str("partyOwnerMatchMap").orEmpty(), match.str("queueId") ?: p.str("queueId").orEmpty(), party.int("partyOwnerMatchScoreAllyTeam") ?: 0, party.int("partyOwnerMatchScoreEnemyTeam") ?: 0,
            size, most, party.str("partyId") ?: p.str("partyId").orEmpty(), party.str("partyAccessibility") == "OPEN" && size < most && loop == "MENUS", player.int("competitiveTier") ?: 0, player.str("playerCardId").orEmpty(),
        )
    }

    /** Of everywhere they are connected from, what tells the most. */
    private fun state(id: String) = doing[id].orEmpty().values.maxByOrNull { STATES.indexOf(it.state) } ?: Doing("off")

    /** Rounds won in the match the account is playing, which only the chat tells. */
    fun score(): Pair<Int, Int>? = state(riot.puuid).takeIf { it.state == "match" && it.ours + it.theirs > 0 }?.let { it.ours to it.theirs }

    private fun message(node: Node, live: Boolean) {
        val mine = who(node["from"]) == riot.puuid
        val id = who(if (mine) node["to"] else node["from"]).ifEmpty { return }
        val text = node.find("body")?.text.orEmpty().ifEmpty { return }
        val talk = talks.getOrPut(id) { ArrayList() }
        val key = node["id"] ?: "${node["stamp"]}$text"
        if (talk.any { it.id == key && it.mine == mine }) return
        talk += Line(key, mine, text.take(2000), time(node["stamp"]).takeIf { it > 0 } ?: System.currentTimeMillis())
        if (!live || mine) return
        if (!(talking == id && open && visible)) {
            unread[id] = (unread[id] ?: 0) + 1
            tell("friend_message", friends[id]?.name ?: "VALORANT", text.take(200))
        }
        host.touch("valorant")
    }

    private fun tell(kind: String, title: String, text: String) {
        if (!(open && visible)) host.event(Event(System.currentTimeMillis(), "valorant", kind, title, text, ""), record = false)
    }

    /** `2026-11-27 16:50:44.360`, in UTC. */
    private fun time(text: String?) = runCatching { Instant.parse(text!!.trim().replace(' ', 'T').removeSuffix("Z") + "Z").toEpochMilli() }.getOrDefault(0)

    // ---------------------------------------------------------------- what the user does

    suspend fun act(what: String, id: String, text: String) {
        if (what == "talk") { // opens a conversation, or closes it (no id)
            talking = id.takeIf { it in friends }.orEmpty()
            unread.remove(talking); host.touch("valorant")
            if (talking.isEmpty() || phase != "on") return
            val old = ask("""<query xmlns="$ARCHIVE"><with>${Stanzas.safe(friends.getValue(talking).jid)}</with></query>""", "get")
            old.find("query")?.nodes.orEmpty().filter { it.name == "message" }.forEach { message(it, live = false) }
            talks[id]?.sortBy { it.at }
            host.touch("valorant"); return
        }
        if (phase != "on") throw IllegalStateException("friends_offline")
        val jid = friends[id]?.jid ?: asks[id]?.jid
        try {
            when (what) {
                "send" -> {
                    val body = text.trim().take(1000).ifEmpty { return }
                    val key = "${System.currentTimeMillis()}:${++count}"
                    write("""<message id="$key" to="${Stanzas.safe(jid ?: return)}" type="chat"><body>${Stanzas.safe(body)}</body></message>""")
                    talks.getOrPut(id) { ArrayList() } += Line(key, true, body, System.currentTimeMillis())
                }
                "add" -> {
                    val name = text.split('#').map { it.trim() }
                    require(name.size == 2 && name.all { it.isNotEmpty() }) { "live_name" }
                    ask("""<query xmlns="$ROSTER"><item subscription="pending_out"><id name="${Stanzas.safe(name[0])}" tagline="${Stanzas.safe(name[1])}"/></item></query>""")
                }
                "accept" -> { require(asks[id]?.incoming == true) { "not a request" }; ask("""<query xmlns="$ROSTER"><item subscription="pending_out" puuid="${Stanzas.safe(id)}"/></query>""") }
                "remove" -> { ask("""<query xmlns="$ROSTER"><item subscription="remove" jid="${Stanzas.safe(jid ?: return)}"/></query>"""); friends.remove(id); asks.remove(id) }
                "join" -> state(id).takeIf { it.joinable && ID.matches(it.partyId) }?.let { riot.at("POST", Live.GLZ, "/parties/v1/players/{me}/joinparty/${it.partyId}", "{}") } ?: throw IllegalStateException("live_refused")
                else -> throw IllegalArgumentException("unknown action")
            }
        } catch (e: IOException) {
            host.log.warn("valorant", "friends, $what: ${e.message}")
            throw IllegalStateException(if (what == "join") "live_refused" else "friends_refused")
        }
        host.touch("valorant")
    }

    /** Whether to say when this friend comes online. */
    fun bell(id: String, on: Boolean) = host.updateSettings { s -> s.copy(valorant = s.valorant.copy(tell = if (on) (s.valorant.tell + id).distinct() else s.valorant.tell - id, friends = s.valorant.friends || on)) }

    fun snapshot(data: CatalogData): JsonObject {
        val told = host.settings.valorant.tell
        val list = friends.values.map { it to state(it.id) }.sortedWith(compareBy({ (_, d) -> -STATES.indexOf(d.state) }, { (f, _) -> -f.last }, { (f, _) -> f.name.lowercase() }))
        return obj(
            "phase" to phase, "background" to background, "unread" to unread.values.sum(),
            "asks" to asks.values.map { obj("id" to it.id, "name" to it.name, "tag" to it.tag, "incoming" to it.incoming) },
            "list" to list.map { (f, d) ->
                obj(
                    "id" to f.id, "name" to f.name, "tag" to f.tag, "note" to f.note, "state" to d.state, "last" to (if (d.state == "off") f.last else 0), "map" to data.maps[d.map]?.name.orEmpty(), "queue" to d.queue, "ours" to d.ours, "theirs" to d.theirs,
                    "party" to d.party, "most" to d.most, "joinable" to d.joinable, "rank" to data.ranks[d.tier]?.takeIf { d.tier > 2 }?.icon.orEmpty(), "face" to data.things[d.card]?.image.orEmpty(), "unread" to (unread[f.id] ?: 0), "tell" to (f.id in told),
                )
            },
            "talk" to talking.takeIf { it.isNotEmpty() }?.let { id -> obj("id" to id, "lines" to talks[id].orEmpty().toList().takeLast(100).map { obj("id" to it.id, "mine" to it.mine, "text" to it.text, "at" to it.at) }) },
        )
    }

    companion object {
        private const val ROSTER = "jabber:iq:riotgames:roster"
        private const val ARCHIVE = "jabber:iq:riotgames:archive"
        private val ID = Regex("[0-9a-zA-Z-]{1,60}")
        /** From the least to the most to say. */
        private val STATES = listOf("off", "mobile", "away", "online", "other", "game", "menu", "queue", "select", "match")
        /** States in which nobody is at the computer. */
        private val AWAY = setOf("off", "mobile")
        /** Where the token says an account's chat is → server and domain, for when Riot's own list doesn't answer. */
        private val PLACES = mapOf("br1" to ("br" to "br1"), "us-br1" to ("br" to "br1"), "na1" to ("na2" to "na1"), "euw1" to ("euw1" to "eu1"), "eun1" to ("eun1" to "eu2"), "eu" to ("ru1" to "ru1"), "asia" to ("jp1" to "jp1"), "us" to ("la1" to "la1"), "us-la2" to ("la2" to "la2"))
    }
}
