package io.github.c0ffiz.gamenap.core

import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import java.io.File
import java.time.LocalDate

/** One JSON file holding one immutable value; written through a temp file so a crash can't truncate it. */
class Store<T>(private val file: File, private val serializer: KSerializer<T>, default: T) {
    @Volatile var value: T = file.runCatching { json.decodeFromString(serializer, readText()) }.getOrDefault(default)
        private set

    @Synchronized
    fun update(change: (T) -> T): T {
        val new = change(value)
        if (new != value) {
            value = new
            file.parentFile?.mkdirs()
            val tmp = File(file.path + ".tmp")
            tmp.writeText(json.encodeToString(serializer, new))
            if (!tmp.renameTo(file)) { file.delete(); tmp.renameTo(file) }
        }
        return new
    }
}

/** Login tokens. Android encrypts them with the Keystore; the dev server uses a plain file. */
interface SecretStore {
    fun get(name: String): String?
    fun set(name: String, value: String?)
}

class FileSecretStore(private val dir: File) : SecretStore {
    override fun get(name: String) = File(dir, "$name.secret").takeIf { it.exists() }?.readText()?.ifEmpty { null }
    override fun set(name: String, value: String?) {
        val f = File(dir, "$name.secret")
        if (value == null) f.delete() else { dir.mkdirs(); f.writeText(value) }
    }
}

@Serializable
enum class PriorityMode { PRIORITY_ONLY, ENDING_SOONEST, LOW_AVAILABILITY }

@Serializable
data class TwitchSettings(
    val enabled: Boolean = false,
    val priority: List<String> = emptyList(),
    val exclude: List<String> = emptyList(),
    val priorityMode: PriorityMode = PriorityMode.PRIORITY_ONLY,
    val unlinked: Boolean = false,
    val badges: Boolean = false,
    val pausedCampaigns: List<String> = emptyList(),
)

@Serializable
data class SteamSettings(
    val cards: Boolean = false,
    val hours: Boolean = false,
    /** smart: batch games under 2 h until they can drop, then one by one; solo: always one by one. */
    val strategy: String = "smart",
    val hoursApps: List<Int> = emptyList(),
    val customName: String = "",
    /** invisible | online | offline (don't touch the friends status) */
    val persona: String = "invisible",
    val skipApps: List<Int> = emptyList(),
    val sleepUntil: Long = 0,
    /** Minutes between two achievements of the unlock queue (random in this range). */
    val queueMin: Int = 3,
    val queueMax: Int = 12,
)

@Serializable
data class DstSettings(val enabled: Boolean = false, val autoOpen: Boolean = true)

/** What to be told about: the shop of the day, a wished skin in it, the night market. [live]: follow the game with the app closed. */
@Serializable
data class ValorantSettings(val daily: Boolean = true, val wishlist: Boolean = true, val night: Boolean = true, val live: Boolean = false,
    /** Stay connected to the friends' chat with the app closed; [tell]: whose arrival is told. */
    val friends: Boolean = false, val tell: List<String> = emptyList(),
    /** The owner allowed reading and changing the crosshairs kept in the game's own settings. */
    val aim: Boolean = false,
)

@Serializable
data class StoreSettings(val autoClaim: Boolean = true)

@Serializable
data class Crosshair(val name: String, val code: String, /** Outline colors, `RRGGBB`: the game has them, its codes don't. */ val outline: String = "", val ads: String = "")

@Serializable
data class Settings(
    /** en | pt-BR */
    val language: String = "en",
    val theme: String = "dark",
    val notifications: Boolean = true,
    val wifiOnly: Boolean = false,
    val startOnBoot: Boolean = false,
    val twitch: TwitchSettings = TwitchSettings(),
    val steam: SteamSettings = SteamSettings(),
    val dst: DstSettings = DstSettings(),
    val valorant: ValorantSettings = ValorantSettings(),
    /** By shop account (`epic`, `epic@2`); a missing one has the defaults. */
    val stores: Map<String, StoreSettings> = emptyMap(),
    /** Accounts beyond the first of each service (whose own settings are in their folder), and nicknames. */
    val accounts: List<AccountRef> = emptyList(),
    /** Crosshairs made in the app, as the codes the game imports. */
    val crosshairs: List<Crosshair> = emptyList(),
    /** The one being made, or it would be lost whenever Android closes the app. */
    val crosshairDraft: Crosshair? = null,
    /** What the user left open or closed on the screens. */
    val open: Map<String, Boolean> = emptyMap(),
)

@Serializable
data class Event(
    val time: Long, val service: String, val kind: String, val title: String, val detail: String = "", val image: String = "",
    /** Whose it is: the name (only if there is more than one account) and the id of [AccountRef]. */
    val account: String = "", val seat: String = "",
)

@Serializable
data class History(
    val events: List<Event> = emptyList(),
    val drops: Int = 0,
    val cards: Int = 0,
    val gifts: Int = 0,
    val achievements: Int = 0,
    val games: Int = 0,
    /** Seconds of Steam play time per ISO day (last 30 days) and in total. */
    val secondsByDay: Map<String, Long> = emptyMap(),
    val seconds: Long = 0,
) {
    fun add(e: Event) = copy(
        events = (listOf(e) + events).take(200),
        drops = drops + if (e.kind == "drop") 1 else 0,
        cards = cards + if (e.kind == "card") 1 else 0,
        gifts = gifts + if (e.kind == "gift") 1 else 0,
        achievements = achievements + if (e.kind == "achievement") 1 else 0,
        games = games + if (e.kind == "game") 1 else 0,
    )

    fun played(seconds: Long): History {
        val day = LocalDate.now().toString()
        val days = (secondsByDay + (day to (secondsByDay[day] ?: 0) + seconds)).toSortedMap()
        while (days.size > 30) days.remove(days.firstKey())
        return copy(secondsByDay = days, seconds = this.seconds + seconds)
    }
}
