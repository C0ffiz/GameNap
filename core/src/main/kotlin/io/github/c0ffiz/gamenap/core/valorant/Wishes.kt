package io.github.c0ffiz.gamenap.core.valorant

import io.github.c0ffiz.gamenap.core.Store
import kotlinx.serialization.Serializable
import java.io.File

@Serializable data class WishList(val ids: Set<String> = emptySet())

/** What the user wants, whichever account's shop it shows up in: skins, and anything of the accessory shop. */
class Wishes(dataDir: File, private val changed: () -> Unit) {
    private val store = Store(File(dataDir, "valorant-wishes.json"), WishList.serializer(), WishList())
    val ids get() = store.value.ids

    fun set(id: String, on: Boolean) = replace(if (on) ids + id else ids - id)
    /** Lists from when each account had its own; read while the app starts, before anybody looks. */
    fun join(more: Set<String>) = store.update { WishList(it.ids + more) }
    /** It is theirs now. */
    fun granted(got: Set<String>) = replace(ids - got)

    private fun replace(new: Set<String>) {
        if (new == ids) return
        store.update { WishList(new) }
        changed()
    }
}
