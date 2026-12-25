package io.github.c0ffiz.gamenap.core.valorant

import io.github.c0ffiz.gamenap.core.*
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

/** What the account owns, by the ids the loadout uses. */
@Serializable
data class Items(
    val levels: Set<String> = emptySet(), val chromas: Set<String> = emptySet(),
    /** Every copy of a buddy and which buddy (level) it is: two copies dress two guns. */
    val buddies: Map<String, String> = emptyMap(),
    val sprays: Set<String> = emptySet(), val flex: Set<String> = emptySet(), val cards: Set<String> = emptySet(), val titles: Set<String> = emptySet(),
) {
    fun has(id: String) = id in sprays || id in flex || id in cards || id in titles || id in buddies.values
}

/** A loadout kept on the phone under a name. */
@Serializable data class Preset(val id: String, val name: String, val loadout: JsonObject)

/**
 * Changes to Riot's loadout, on its own JSON: the whole document goes back, so whatever we don't know
 * (new kinds of items, fields of future versions) must come through untouched.
 */
internal object Arsenal {
    const val PATH = "/personalization/v3/players/{me}/playerloadout"
    const val LEVEL = "e7c63390-eda7-46e0-bb7a-a6abdacd2433"
    const val CHROMA = "3ad1b2b2-acdb-4524-852f-954a76ddae0a"
    const val BUDDY = "dd3bf334-87f3-40bd-b043-682a57a8dc3a"
    const val SPRAY = "d5f120f8-ff8c-4aac-92ea-f2b5acbe9475"
    const val FLEX = "03a572de-4234-31ed-d344-ababa488f981"
    const val CARD = "3f296c07-64c3-494c-923b-fe692a4fa1bd"
    const val TITLE = "de7caa6b-adf7-4588-bbd1-143831e786c6"

    private val SKIN = listOf("SkinID", "SkinLevelID", "ChromaID")
    private val CHARM = listOf("CharmInstanceID", "CharmID", "CharmLevelID")

    private fun JsonObject.with(vararg values: Pair<String, Any?>) = JsonObject(this + obj(*values))
    private fun JsonObject.guns(edit: (JsonObject) -> JsonObject) = with("Guns" to arr("Guns").map { edit(it as JsonObject) })

    fun skin(loadout: JsonObject, weapon: String, skin: String, level: String, chroma: String) =
        loadout.guns { if (it.str("ID") == weapon) it.with("SkinID" to skin, "SkinLevelID" to level, "ChromaID" to chroma) else it }

    /** Hangs a buddy, or takes it off if [level] is empty. A copy that is on another gun only moves when there is no free one. */
    fun buddy(loadout: JsonObject, weapon: String, level: String, buddy: String, copies: List<String>): JsonObject {
        if (level.isEmpty()) return loadout.guns { if (it.str("ID") == weapon) JsonObject(it - CHARM.toSet()) else it }
        val guns = loadout.arr("Guns")
        if (guns.any { it.str("ID") == weapon && it.str("CharmLevelID") == level }) return loadout
        val used = guns.mapNotNull { it.str("CharmInstanceID") }.toSet()
        val copy = copies.firstOrNull { it !in used } ?: copies.first()
        return loadout.guns {
            if (it.str("ID") == weapon) it.with("CharmInstanceID" to copy, "CharmID" to buddy, "CharmLevelID" to level)
            else if (it.str("CharmInstanceID") == copy) JsonObject(it - CHARM.toSet()) else it
        }
    }

    fun expression(loadout: JsonObject, slot: Int, type: String, item: String) = loadout.with("ActiveExpressions" to loadout.arr("ActiveExpressions").mapIndexed { i, x ->
        if (i == slot) (x as JsonObject).with("TypeID" to type, "AssetID" to item) else x
    })

    fun identity(loadout: JsonObject, field: String, item: String) = loadout.with("Identity" to (loadout.obj("Identity") ?: JsonObject(emptyMap())).with(field to item))

    /** Only what a preset is about. */
    fun keep(loadout: JsonObject) = obj(
        "Guns" to loadout.arr("Guns"), "ActiveExpressions" to loadout.arr("ActiveExpressions"),
        "Identity" to obj("PlayerCardID" to loadout.obj("Identity").str("PlayerCardID"), "PlayerTitleID" to loadout.obj("Identity").str("PlayerTitleID")),
    )

    /** [now] dressed as in [saved]. What isn't owned any more, and weapons newer than the preset, stay as they are. */
    fun restore(now: JsonObject, saved: JsonObject, owned: Items, free: Set<String>): JsonObject {
        val old = saved.arr("Guns").associateBy { it.str("ID") }
        fun has(id: String?, all: Set<String>) = id != null && (id in all || id in free)
        fun part(from: JsonObject, keys: List<String>) = from.filterKeys { it in keys }
        val dressed = now.guns { gun ->
            val was = old[gun.str("ID")] as? JsonObject ?: return@guns gun
            val skin = if (has(was.str("SkinLevelID"), owned.levels) && has(was.str("ChromaID"), owned.chromas)) JsonObject(gun + part(was, SKIN)) else gun
            val copy = was.str("CharmInstanceID")
            if (copy == null || copy in owned.buddies) JsonObject(skin - CHARM.toSet() + part(was, CHARM)) else skin
        }
        // one copy can't be on two guns: the preset's gun has it
        val taken = old.values.mapNotNull { it.str("CharmInstanceID") }.toSet()
        val guns = dressed.guns { gun -> if (gun.str("CharmInstanceID") in taken && old[gun.str("ID")].str("CharmInstanceID") != gun.str("CharmInstanceID")) JsonObject(gun - CHARM.toSet()) else gun }
        val wheel = saved.arr("ActiveExpressions").foldIndexed(guns) { i, all, x ->
            val type = x.str("TypeID").orEmpty()
            if (has(x.str("AssetID"), if (type == FLEX) owned.flex else owned.sprays)) expression(all, i, type, x.str("AssetID")!!) else all
        }
        val card = saved.obj("Identity").str("PlayerCardID")
        val title = saved.obj("Identity").str("PlayerTitleID")
        return wheel.let { if (has(card, owned.cards)) identity(it, "PlayerCardID", card!!) else it }.let { if (has(title, owned.titles)) identity(it, "PlayerTitleID", title!!) else it }
    }

    /** What a player sees of a loadout, to tell whether two are the same. */
    fun essence(loadout: JsonElement?): List<Any?> = listOf(
        loadout.arr("Guns").associate { gun -> gun.str("ID") to (SKIN + CHARM.first()).map { gun.str(it).orEmpty() } },
        loadout.arr("ActiveExpressions").map { it.str("AssetID") }, loadout.obj("Identity").str("PlayerCardID"), loadout.obj("Identity").str("PlayerTitleID"),
    )

    /** Everything on the player right now: theirs, whatever the inventory says. */
    fun worn(loadout: JsonElement?): Set<String> = (loadout.arr("Guns").flatMap { gun -> SKIN.map { gun.str(it) } } + loadout.arr("ActiveExpressions").map { it.str("AssetID") } +
        loadout.obj("Identity").str("PlayerCardID") + loadout.obj("Identity").str("PlayerTitleID")).filterNotNull().toSet()
}
