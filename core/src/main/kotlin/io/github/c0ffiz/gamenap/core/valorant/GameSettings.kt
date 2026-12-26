package io.github.c0ffiz.gamenap.core.valorant

import io.github.c0ffiz.gamenap.core.*
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import okio.ByteString.Companion.decodeBase64
import okio.ByteString.Companion.toByteString
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.zip.Deflater
import java.util.zip.Inflater

/**
 * The document in which Riot keeps everything a player set in the game: keys, sensitivity, crosshairs. Only the text with the
 * crosshairs is ever changed; the rest goes back as it came. Its format was learned from ValorantCC and ValoUtils (MIT).
 */
internal object GameSettings {
    const val SERVER = "player-preferences-usw2.pp.sgp.pvp.net"
    const val READ = "/playerPref/v3/getPreference/Ares.PlayerSettings"
    const val WRITE = "/playerPref/v3/savePreference"
    const val TYPE = "Ares.PlayerSettings"
    private const val AIMS = "EAresStringSettingName::SavedCrosshairProfileData"

    /** The document inside an answer: deflated, without a header, in base64. */
    fun open(data: String): JsonObject {
        val packed = data.decodeBase64()?.toByteArray() ?: throw IOException("settings: not base64")
        val inflater = Inflater(true)
        try {
            inflater.setInput(packed)
            val out = ByteArrayOutputStream()
            val piece = ByteArray(16_384)
            while (!inflater.finished()) {
                val n = inflater.inflate(piece)
                if (n == 0 && (inflater.needsInput() || inflater.needsDictionary())) throw IOException("settings: cut short")
                out.write(piece, 0, n)
                if (out.size() > 8_000_000) throw IOException("settings: too big")
            }
            return json.parseToJsonElement(out.toString("UTF-8")) as? JsonObject ?: throw IOException("settings: not an object")
        } finally {
            inflater.end()
        }
    }

    fun close(settings: JsonObject): String {
        val deflater = Deflater(Deflater.DEFAULT_COMPRESSION, true)
        try {
            deflater.setInput(settings.toString().toByteArray()); deflater.finish()
            val out = ByteArrayOutputStream()
            val piece = ByteArray(16_384)
            while (!deflater.finished()) out.write(piece, 0, deflater.deflate(piece))
            return out.toByteArray().toByteString().base64()
        } finally {
            deflater.end()
        }
    }

    /** The crosshairs of the account, as text inside the document; null: an account so old, or so new, that it has none kept this way. */
    fun aims(settings: JsonObject): JsonObject? = settings.arr("stringSettings").firstOrNull { it.str("settingEnum") == AIMS }.str("value")?.let { runCatching { json.parseToJsonElement(it) as? JsonObject }.getOrNull() }

    /** The same document with other crosshairs; [worn] is the one in use, whose colors old documents also keep on their own. */
    fun withAims(settings: JsonObject, aims: JsonObject, worn: JsonElement?): JsonObject {
        val main = worn.obj("primary"); val ads = worn.obj("aDS"); val dot = worn.obj("sniper")
        val texts = mapOf(
            "CrosshairColor" to main.obj("color"), "CrosshairColorCustom" to main.obj("colorCustom"), "CrosshairOutlineColor" to main.obj("outlineColor"),
            "CrosshairADSColor" to ads.obj("color"), "CrosshairADSColorCustom" to ads.obj("colorCustom"), "CrosshairADSOutlineColor" to ads.obj("outlineColor"),
            "CrosshairSniperCenterDotColor" to dot.obj("centerDotColor"), "CrosshairSniperCenterDotColorCustom" to dot.obj("centerDotColorCustom"),
        ).mapNotNull { (name, c) -> c?.let { "EAresStringSettingName::$name" to "(R=${it.int("r") ?: 0},G=${it.int("g") ?: 0},B=${it.int("b") ?: 0},A=${it.int("a") ?: 255})" } }.toMap() + (AIMS to aims.toString())
        val switches = mapOf("CrosshairUseCustomColor" to main.bool("bUseCustomColor"), "CrosshairADSUseCustomColor" to ads.bool("bUseCustomColor"), "CrosshairSniperUseCustomColor" to dot.bool("bUseCustomCenterDotColor"))
            .mapNotNull { (name, on) -> on?.let { "EAresBoolSettingName::$name" to it } }.toMap()
        // only what is already there: nothing is added
        fun swap(list: String, values: Map<String, Any>) = JsonArray(settings.arr(list).map { e -> values[e.str("settingEnum")]?.let { JsonObject((e as JsonObject) + ("value" to toJson(it))) } ?: e })
        return JsonObject(settings + ("stringSettings" to swap("stringSettings", texts)) + ("boolSettings" to swap("boolSettings", switches)))
    }

    /** Everything that isn't a crosshair, to check that it stayed as it was. */
    fun rest(settings: JsonObject) = JsonObject(settings.mapValues { (_, list) -> if (list is JsonArray) JsonArray(list.filter { "::Crosshair" !in it.str("settingEnum").orEmpty() && it.str("settingEnum") != AIMS }) else list })

    /** The keys of the crosshair codes (`ui/crosshair.js`) → the game's fields. */
    private val WHOLE = mapOf("s" to "bUseAdvancedOptions", "p" to "bUsePrimaryCrosshairForADS")
    private val MAIN = mapOf(
        "h" to "bHasOutline", "t" to "outlineThickness", "o" to "outlineOpacity", "d" to "bDisplayCenterDot", "z" to "centerDotSize", "a" to "centerDotOpacity",
        "f" to "bFadeCrosshairWithFiringError", "m" to "bFixMinErrorAcrossWeapons",
    )
    private val LINE = mapOf(
        "b" to "bShowLines", "t" to "lineThickness", "l" to "lineLength", "v" to "lineLengthVertical", "g" to "bAllowVertScaling", "o" to "lineOffset", "a" to "opacity",
        "m" to "bShowMovementError", "s" to "movementErrorScale", "f" to "bShowShootingError", "e" to "firingErrorScale",
    )
    private val DOT = mapOf("d" to "bDisplayCenterDot", "s" to "centerDotSize", "o" to "centerDotOpacity")
    private val COLORS = listOf("FFFFFF", "00FF00", "7FFF00", "DFFF00", "FFFF00", "00FFFF", "FF00FF", "FF0000")
    private const val CUSTOM = 8

    /** The game writes the same number in its own way: 2 or 2.0, 0.8 or 0.80000001192. */
    private fun number(v: JsonPrimitive): JsonPrimitive = v.content.toDoubleOrNull()?.let { Math.round(it * 1000) / 1000.0 }?.let { if (it % 1.0 == 0.0) JsonPrimitive(it.toLong()) else JsonPrimitive(it) } ?: v

    private fun hex(color: JsonElement?) = listOf("r", "g", "b").joinToString("") { "%02X".format((color.int(it) ?: 0).coerceIn(0, 255)) }
    private fun color(hex: String, alpha: Int = 255) = obj("r" to hex.substring(0, 2).toInt(16), "g" to hex.substring(2, 4).toInt(16), "b" to hex.substring(4, 6).toInt(16), "a" to alpha)
    private fun safeHex(e: JsonElement?, key: String) = e.str(key)?.uppercase()?.takeIf { Regex("[0-9A-F]{6}([0-9A-F]{2})?").matches(it) }

    /** A crosshair of the game as the app's editor knows it: every key with its value, and the outlines' colors, which codes don't carry. */
    fun read(aim: JsonElement): JsonObject {
        fun some(from: JsonElement?, fields: Map<String, String>, before: String = "") = fields.mapNotNull { (key, name) -> from.prim(name)?.let { v -> before + key to (from.bool(name)?.let { if (it) JsonPrimitive(1) else JsonPrimitive(0) } ?: number(v)) } }
        fun paint(from: JsonElement?, plain: String, custom: String, on: String, key: String): List<Pair<String, JsonElement>> {
            val preset = if (from.bool(on) == true) -1 else COLORS.indexOf(hex(from.obj(plain)))
            return if (preset >= 0) listOf("c" to JsonPrimitive(preset)) else listOf("c" to JsonPrimitive(CUSTOM), key to JsonPrimitive(hex(from.obj(if (from.bool(on) == true) custom else plain)) + "FF"))
        }
        fun main(from: JsonElement?) = JsonObject((paint(from, "color", "colorCustom", "bUseCustomColor", "u") + some(from, MAIN) + some(from.obj("innerLines"), LINE, "0") + some(from.obj("outerLines"), LINE, "1")).toMap())
        val dot = aim.obj("sniper")
        return obj(
            "name" to aim.str("profileName").orEmpty(), "" to JsonObject(some(aim, WHOLE).toMap()), "P" to main(aim.obj("primary")), "A" to main(aim.obj("aDS")),
            "S" to JsonObject((paint(dot, "centerDotColor", "centerDotColorCustom", "bUseCustomCenterDotColor", "t") + some(dot, DOT)).toMap()),
            "k" to obj("P" to hex(aim.obj("primary").obj("outlineColor")), "A" to hex(aim.obj("aDS").obj("outlineColor"))),
        )
    }

    /** The crosshair [spec] of the editor over one of the game's: what the editor doesn't know stays as [over] has it. */
    fun write(over: JsonObject, spec: JsonElement, name: String): JsonObject {
        fun put(into: JsonElement?, from: JsonElement?, fields: Map<String, String>, before: String = "") = JsonObject((into as? JsonObject).orEmpty() + fields.mapNotNull { (key, field) ->
            val value = from.prim(before + key)?.content?.toDoubleOrNull()?.takeIf { it.isFinite() } ?: return@mapNotNull null
            field to if (field[0] == 'b' && field[1].isUpperCase()) JsonPrimitive(value != 0.0) else JsonPrimitive(value.coerceIn(0.0, if ("pacity" in field) 1.0 else 100.0))
        })
        fun paint(into: JsonObject, from: JsonElement?, plain: String, custom: String, on: String, key: String): JsonObject {
            val preset = COLORS.getOrNull(from.int("c") ?: 0)
            val chosen = color(preset ?: safeHex(from, key)?.take(6) ?: return into)
            return JsonObject(into + (plain to chosen) + (custom to chosen) + (on to JsonPrimitive(preset == null)))
        }
        fun main(section: String, field: String): JsonObject {
            val from = spec.obj(section)
            val old = over.obj(field)
            val base = paint(put(old, from, MAIN), from, "color", "colorCustom", "bUseCustomColor", "u")
            val outline = safeHex(spec.obj("k"), section)?.take(6)
            return JsonObject(base + ("innerLines" to put(old.obj("innerLines"), from, LINE, "0")) + ("outerLines" to put(old.obj("outerLines"), from, LINE, "1")) + if (outline == null) emptyMap() else mapOf("outlineColor" to color(outline)))
        }
        val two = listOf("P", "A").any { safeHex(spec.obj("k"), it)?.take(6) !in setOf(null, "000000") }
        val whole = put(over, spec.obj(""), WHOLE)
        return JsonObject(
            whole + ("primary" to main("P", "primary")) + ("aDS" to main("A", "aDS")) + ("profileName" to JsonPrimitive(name)) +
                ("sniper" to paint(put(over.obj("sniper"), spec.obj("S"), DOT), spec.obj("S"), "centerDotColor", "centerDotColorCustom", "bUseCustomCenterDotColor", "t")) +
                // the outline's color is one of the advanced options
                if (two) mapOf("bUseAdvancedOptions" to JsonPrimitive(true)) else emptyMap(),
        )
    }

    /** Names of fields only, for the self-test: which shape the document has. */
    fun shape(settings: JsonObject): String {
        fun names(e: JsonElement?): String = when (e) {
            is JsonObject -> e.entries.joinToString(",", "{", "}") { (k, v) -> k + if (v is JsonObject) names(v) else "" }
            else -> ""
        }
        val aims = aims(settings) ?: return "${settings.keys}, no crosshair list"
        return "${settings.keys}, ${aims.arr("profiles").size} crosshairs ${names((aims["profiles"] as? JsonArray)?.firstOrNull())}, ${aims.keys}; also ${listOf("stringSettings", "boolSettings", "floatSettings", "intSettings").flatMap { settings.arr(it) }.mapNotNull { it.str("settingEnum")?.substringAfter("::")?.takeIf { n -> "rosshair" in n } }}"
    }
}
