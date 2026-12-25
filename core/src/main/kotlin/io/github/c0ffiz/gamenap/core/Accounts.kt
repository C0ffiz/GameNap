package io.github.c0ffiz.gamenap.core

import kotlinx.serialization.Serializable
import java.io.File

/** An account of a service. The first one of each has no [id]: its files and secrets are the ones the app always used. */
@Serializable
data class AccountRef(val service: String, val id: String = "", val nick: String = "")

/** `steam` for the first account, `steam@2` for another: names topics, secrets, shops and browser profiles. */
fun seat(base: String, id: String) = if (id.isEmpty()) base else "$base@$id"
fun seatBase(seat: String) = seat.substringBefore('@')
fun seatId(seat: String) = seat.substringAfter('@', "")

/** The account being added is one the app already has. */
class SameAccount : Exception("same_account")

/**
 * What one account's engine sees as the app: its own sign-in, settings and folder; topics and events carry the
 * account. Engines don't know that there are others.
 */
internal class AccountHost(
    private val app: Host, val service: String, val id: String, val dir: File,
    /** The account's name if the user has more than one of this service, else empty. */
    private val label: () -> String,
    private val changed: () -> Unit,
) : Host by app {
    private val own = if (id.isEmpty()) null else Store(File(dir, "settings.json"), Settings.serializer(), Settings())

    override val settings: Settings
        get() = own?.value?.let { app.settings.copy(twitch = it.twitch, steam = it.steam, dst = it.dst, valorant = it.valorant) } ?: app.settings
    override val secrets: SecretStore = if (id.isEmpty()) app.secrets else object : SecretStore {
        override fun get(name: String) = app.secrets.get("${seat(service, id)}.$name")
        override fun set(name: String, value: String?) = app.secrets.set("${seat(service, id)}.$name", value)
    }

    override val log = app.log.of(id)
    override fun touch(topic: String) = app.touch(seat(topic, id))
    override fun event(event: Event, notify: Boolean, record: Boolean) = app.event(event.copy(account = label(), seat = id), notify, record)
    override fun updateSettings(change: (Settings) -> Settings) {
        if (own == null) return app.updateSettings(change)
        val new = change(settings)
        own.update { it.copy(twitch = new.twitch, steam = new.steam, dst = new.dst, valorant = new.valorant) }
        app.touch("settings")
        changed()
    }
}

/** The accounts of one service, each with an engine of its own; the first always exists, signed in or not. */
internal class Seats<E>(
    val service: String, private val app: Host, private val dataDir: File,
    val signedIn: (E) -> Boolean, private val nameOf: (E) -> String,
    /** Who it is for the service, to notice the same account twice. */
    private val identity: (E) -> String?,
    private val changed: () -> Unit, private val make: (AccountHost) -> E,
) {
    val hosts = LinkedHashMap<String, AccountHost>()
    private val engines = LinkedHashMap<String, E>()
    val all: Map<String, E> get() = engines
    val first get() = engines.getValue("")

    init { (listOf("") + app.settings.accounts.filter { it.service == service && it.id.isNotEmpty() }.map { it.id }).forEach(::open) }

    operator fun get(id: String): E = engines[id] ?: throw IllegalArgumentException("unknown account")
    private fun open(id: String): E {
        val host = AccountHost(app, service, id, if (id.isEmpty()) dataDir else File(dataDir, "accounts/$service-$id"), { if (signedInCount() > 1) name(id) else "" }, changed)
        hosts[id] = host
        return make(host).also { engines[id] = it }
    }

    fun signedInCount() = engines.values.count(signedIn)
    fun nick(id: String) = app.settings.accounts.firstOrNull { it.service == service && it.id == id }?.nick.orEmpty()
    fun name(id: String) = nick(id).ifEmpty { nameOf(get(id)) }
    fun rename(id: String, nick: String) = app.updateSettings { s -> s.copy(accounts = s.accounts.filterNot { it.service == service && it.id == id } + AccountRef(service, id, nick.trim().take(24))) }

    /** A place for one more account: an empty one, or a new one. */
    fun free(busy: (E) -> Boolean = { false }): String {
        // one whose session ended still has its name: it waits for its owner to sign in again
        engines.entries.firstOrNull { !signedIn(it.value) && nameOf(it.value).isEmpty() && !busy(it.value) }?.let { return it.key }
        val id = ((engines.keys.maxOf { it.toIntOrNull() ?: 1 }) + 1).toString()
        app.updateSettings { it.copy(accounts = it.accounts + AccountRef(service, id)) }
        open(id)
        return id
    }

    /** Forgets a signed-out account; the first only loses its nickname. */
    fun remove(id: String) {
        app.updateSettings { s -> s.copy(accounts = s.accounts.filterNot { it.service == service && it.id == id }) }
        if (id.isEmpty()) return
        engines.remove(id)
        hosts.remove(id)?.dir?.deleteRecursively()
    }

    fun twice(id: String): Boolean = identity(get(id)).let { me -> !me.isNullOrEmpty() && engines.any { (other, e) -> other != id && signedIn(e) && identity(e) == me } }
}
