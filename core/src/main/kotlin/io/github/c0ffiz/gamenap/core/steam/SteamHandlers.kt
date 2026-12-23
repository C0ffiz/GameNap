package io.github.c0ffiz.gamenap.core.steam

import com.google.protobuf.ByteString
import `in`.dragonbra.javasteam.base.ClientMsgProtobuf
import `in`.dragonbra.javasteam.base.IPacketMsg
import `in`.dragonbra.javasteam.enums.EMsg
import `in`.dragonbra.javasteam.enums.EResult
import `in`.dragonbra.javasteam.protobufs.steamclient.SteammessagesBase.CMsgAuthTicket
import `in`.dragonbra.javasteam.protobufs.steamclient.SteammessagesClientserver.CMsgClientAuthList
import `in`.dragonbra.javasteam.protobufs.steamclient.SteammessagesClientserver.CMsgClientAuthListAck
import `in`.dragonbra.javasteam.protobufs.steamclient.SteammessagesClientserver.CMsgClientGameConnectTokens
import `in`.dragonbra.javasteam.protobufs.steamclient.SteammessagesClientserver.CMsgClientGamesPlayed
import `in`.dragonbra.javasteam.protobufs.steamclient.SteammessagesClientserverUserstats.CMsgClientGetUserStats
import `in`.dragonbra.javasteam.protobufs.steamclient.SteammessagesClientserverUserstats.CMsgClientGetUserStatsResponse
import `in`.dragonbra.javasteam.protobufs.steamclient.SteammessagesClientserverUserstats.CMsgClientStoreUserStats2
import `in`.dragonbra.javasteam.protobufs.steamclient.SteammessagesClientserverUserstats.CMsgClientStoreUserStatsResponse
import `in`.dragonbra.javasteam.steam.handlers.ClientMsgHandler
import `in`.dragonbra.javasteam.steam.handlers.steamapps.SteamApps
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.CRC32

class SteamError(message: String) : Exception(message)

/** Which games Steam believes are running. The whole hour/card farming is this one message. */
class PlayHandler : ClientMsgHandler() {
    fun play(apps: List<Int>, customName: String = "") {
        val msg = ClientMsgProtobuf<CMsgClientGamesPlayed.Builder>(CMsgClientGamesPlayed::class.java, EMsg.ClientGamesPlayed)
        if (customName.isNotBlank()) {
            // a "non-Steam game" shortcut, its name is shown on the profile
            msg.body.addGamesPlayed(CMsgClientGamesPlayed.GamePlayed.newBuilder().setGameId(shortcutId(customName)).setGameExtraInfo(customName))
        }
        apps.take(MAX_GAMES).forEach { msg.body.addGamesPlayed(CMsgClientGamesPlayed.GamePlayed.newBuilder().setGameId(it.toLong())) }
        client.send(msg)
    }

    override fun handleMsg(packetMsg: IPacketMsg) = Unit

    companion object {
        const val MAX_GAMES = 32
        fun shortcutId(name: String): Long {
            val crc = CRC32().apply { update(name.toByteArray()) }.value or 0x80000000L
            return (crc shl 32) or (2L shl 24)
        }
    }
}

/** Reads and writes achievements straight on the Steam network (what the game's own client does). */
class StatsHandler : ClientMsgHandler() {
    private val waiting = ConcurrentHashMap<Long, CompletableDeferred<IPacketMsg>>()

    private suspend fun call(msg: ClientMsgProtobuf<*>): IPacketMsg {
        val job = client.getNextJobID()
        msg.sourceJobID = job
        val answer = CompletableDeferred<IPacketMsg>()
        waiting[job.value] = answer
        try {
            client.send(msg)
            return withTimeout(20_000) { answer.await() }
        } finally {
            waiting.remove(job.value)
        }
    }

    suspend fun get(appId: Int, steamId: Long): CMsgClientGetUserStatsResponse {
        val msg = ClientMsgProtobuf<CMsgClientGetUserStats.Builder>(CMsgClientGetUserStats::class.java, EMsg.ClientGetUserStats)
        msg.body.setGameId(appId.toLong()).setSchemaLocalVersion(-1).setCrcStats(0).steamIdForUser = steamId
        val answer = ClientMsgProtobuf<CMsgClientGetUserStatsResponse.Builder>(CMsgClientGetUserStatsResponse::class.java, call(msg)).body.build()
        if (answer.eresult != EResult.OK.code()) throw SteamError("${EResult.from(answer.eresult)}")
        return answer
    }

    /** [stats] maps a stat id to its new 32-bit value. Returns the ids Steam refused. */
    suspend fun store(appId: Int, steamId: Long, crc: Int, stats: Map<Int, Int>): Set<Int> {
        val msg = ClientMsgProtobuf<CMsgClientStoreUserStats2.Builder>(CMsgClientStoreUserStats2::class.java, EMsg.ClientStoreUserStats2)
        msg.body.setGameId(appId.toLong()).setSettorSteamId(steamId).setSetteeSteamId(steamId).setCrcStats(crc).explicitReset = false
        stats.forEach { (id, value) ->
            msg.body.addStats(CMsgClientStoreUserStats2.Stats.newBuilder().setStatId(id).setStatValue(value))
        }
        val answer = ClientMsgProtobuf<CMsgClientStoreUserStatsResponse.Builder>(CMsgClientStoreUserStatsResponse::class.java, call(msg)).body
        if (answer.eresult != EResult.OK.code()) throw SteamError("${EResult.from(answer.eresult)}")
        return answer.statsFailedValidationList.mapTo(HashSet()) { it.statId }
    }

    override fun handleMsg(packetMsg: IPacketMsg) {
        if (packetMsg.msgType == EMsg.ClientGetUserStatsResponse || packetMsg.msgType == EMsg.ClientStoreUserStatsResponse) {
            waiting[packetMsg.targetJobID]?.complete(packetMsg)
        }
    }
}

/**
 * Auth session tickets: proof for a third-party server (Klei) that this account owns a game, the
 * same thing `ISteamUser::GetAuthSessionTicket` gives to the running game.
 *
 * Adapted from JavaSteam's SteamAuthTicket (MIT). Acks are matched by ticket CRC because Steam
 * stopped echoing the job id on repeated auth lists (SteamKit issue #1567).
 */
class TicketHandler : ClientMsgHandler() {
    private val connectTokens = LinkedBlockingQueue<ByteArray>()
    private val acks = ConcurrentHashMap<Int, CompletableDeferred<Unit>>()
    private val active = LinkedHashMap<Int, CMsgAuthTicket>()
    private val sequence = AtomicInteger()

    class Ticket(val crc: Int, val bytes: ByteArray) {
        val hex get() = bytes.joinToString("") { "%02X".format(it) }
    }

    suspend fun create(appId: Int): Ticket {
        val ownership = withTimeout(20_000) { client.getHandler(SteamApps::class.java)!!.getAppOwnershipTicket(appId).await() }
        if (ownership.result != EResult.OK) throw SteamError("no ownership ticket: ${ownership.result}")
        val token = connectTokens.poll() ?: throw SteamError("no game connect token yet")

        val auth = ByteBuffer.allocate(4 + token.size + 4 + 24).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(token.size).put(token)
            .putInt(24).putInt(1).putInt(2 /* auth session */)
            .put(ByteArray(8).also { SecureRandom().nextBytes(it) }) // public/private IP, optional
            .putInt(System.nanoTime().toInt()).putInt(sequence.incrementAndGet()).array()
        val crc = CRC32().apply { update(auth) }.value.toInt()
        val ack = CompletableDeferred<Unit>().also { acks[crc] = it }
        synchronized(active) {
            active[crc] = CMsgAuthTicket.newBuilder().setGameid(appId.toLong()).setTicket(ByteString.copyFrom(auth)).setTicketCrc(crc).build()
        }
        sendList()
        withTimeoutOrNull(10_000) { ack.await() } // without an ack it is still registered, just slower
        acks.remove(crc)
        return Ticket(crc, ByteBuffer.allocate(auth.size + 4 + ownership.ticket.size).order(ByteOrder.LITTLE_ENDIAN)
            .put(auth).putInt(ownership.ticket.size).put(ownership.ticket).array())
    }

    fun cancel(ticket: Ticket) {
        synchronized(active) { active.remove(ticket.crc) }
        sendList()
    }

    private fun sendList() {
        val msg = ClientMsgProtobuf<CMsgClientAuthList.Builder>(CMsgClientAuthList::class.java, EMsg.ClientAuthList)
        msg.body.tokensLeft = connectTokens.size
        synchronized(active) {
            msg.body.addAllAppIds(active.values.map { it.gameid.toInt() }.distinct())
            msg.body.addAllTickets(active.values)
        }
        msg.sourceJobID = client.getNextJobID()
        client.send(msg)
    }

    override fun handleMsg(packetMsg: IPacketMsg) {
        when (packetMsg.msgType) {
            EMsg.ClientGameConnectTokens -> {
                val body = ClientMsgProtobuf<CMsgClientGameConnectTokens.Builder>(CMsgClientGameConnectTokens::class.java, packetMsg).body
                body.tokensList.forEach { connectTokens.offer(it.toByteArray()) }
                while (connectTokens.size > body.maxTokensToKeep) connectTokens.poll()
            }
            EMsg.ClientAuthListAck ->
                ClientMsgProtobuf<CMsgClientAuthListAck.Builder>(CMsgClientAuthListAck::class.java, packetMsg).body
                    .ticketCrcList.forEach { acks[it]?.complete(Unit) }
            EMsg.ClientLogOff, EMsg.ClientLoggedOff -> {
                connectTokens.clear()
                synchronized(active) { active.clear() }
            }
            else -> Unit
        }
    }
}
