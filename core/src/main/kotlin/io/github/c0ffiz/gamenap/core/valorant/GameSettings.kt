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

    /**
     * The crosshairs of a document: the list, and apart from it the one in use, field by field ([loose]), without those with their usual
     * value. The screen of the game follows the loose fields, and the list may stay behind them (seen on a real account: 3 in the list, 7 on screen).
     */
    class Kept(val aims: JsonObject, val loose: JsonObject) {
        override fun toString() = obj("aims" to aims, "loose" to loose).toString()

        private val worn get() = aims.arr("profiles").getOrNull(aims.int("currentProfile") ?: 0)

        /** The list as the player sees it: the one in use as it is on the screen. */
        val shown: JsonObject by lazy {
            val here = LISTS.flatMap { loose.arr(it) }.associate { it.str("settingEnum").orEmpty().substringAfter("::") to it.prim("value") }
            val aim = worn as? JsonObject
            if (aim == null || here["CrosshairProfileName"]?.content != aim.str("profileName").orEmpty()) return@lazy aims // of another one, or of none
            val apart = here["CrosshairUsePrimaryCrosshairForADS"]?.content?.lowercase() == "false"
            val seen = FIELDS.filter { apart || it.path[0] != "aDS" }.fold(aim) { all, f ->
                val value = here[f.name] ?: f.usual?.takeIf { !f.quiet } ?: return@fold all
                if (same(value) == same(f.of(all))) all else put(all, f.path, if (value.isString && value.content.startsWith("(")) painted(value.content) ?: return@fold all else value)
            }
            JsonObject(aims + ("profiles" to JsonArray(aims.arr("profiles").mapIndexed { i, old -> if (i == (aims.int("currentProfile") ?: 0)) seen else old })))
        }

        /** With [list] instead, and its crosshair in use on the screen too. */
        fun wearing(list: JsonObject): Kept {
            val next = Kept(list, loose).worn
            val known = FIELDS.map { "${ENUMS.getValue(it.list)}::${it.name}" }.toSet()
            return Kept(list, JsonObject(LISTS.associateWith { l ->
                JsonArray(loose.arr(l).filter { it.str("settingEnum") !in known } + FIELDS.filter { it.list == l && it.said(next) }.map { obj("settingEnum" to "${ENUMS.getValue(l)}::${it.name}", "value" to it.of(next)) })
            }))
        }

        /** Loose fields of the main crosshair that don't say what the list does: the game shows something else than what was kept. */
        val astray: List<String> get() {
            val here = LISTS.flatMap { loose.arr(it) }.associate { it.str("settingEnum").orEmpty().substringAfter("::") to it.prim("value") }
            return if (here.isEmpty()) emptyList() else FIELDS.filter { it.path[0] == "primary" || it.path[0] == "profileName" }.filter { f -> f.said(worn).let { said -> if (said) here[f.name]?.let(::same) != same(f.of(worn)) else f.name in here && !f.quiet && same(here.getValue(f.name)!!) != same(f.of(worn)) } }.map { "${it.name}=${here[it.name]?.content ?: "-"} not ${it.of(worn).content}" }
        }

        companion object {
            /** What was written down by this app; older versions kept only the list. */
            fun of(text: String): Kept? = (runCatching { json.parseToJsonElement(text) }.getOrNull() as? JsonObject)?.let { o -> o.obj("aims")?.let { Kept(it, o.obj("loose") ?: JsonObject(emptyMap())) } ?: Kept(o, JsonObject(emptyMap())).let { it.wearing(it.aims) } }
        }
    }

    private val LISTS = listOf("stringSettings", "boolSettings", "floatSettings", "intSettings")
    private val ENUMS = mapOf("stringSettings" to "EAresStringSettingName", "boolSettings" to "EAresBoolSettingName", "floatSettings" to "EAresFloatSettingName", "intSettings" to "EAresIntSettingName")
    private fun ofAim(e: JsonElement) = "rosshair" in e.str("settingEnum").orEmpty() && e.str("settingEnum") != AIMS

    /** Null: an account that has no list. */
    fun kept(settings: JsonObject): Kept? = aims(settings)?.let { Kept(it, JsonObject(LISTS.associateWith { l -> JsonArray(settings.arr(l).filter(::ofAim)) })) }

    /** The same document with other crosshairs. */
    fun with(settings: JsonObject, kept: Kept) = JsonObject(settings + LISTS.filter { it in settings }.associateWith { l ->
        JsonArray(settings.arr(l).filterNot(::ofAim).map { if (it.str("settingEnum") == AIMS) JsonObject((it as JsonObject) + ("value" to JsonPrimitive(kept.aims.toString()))) else it } + kept.loose.arr(l))
    })

    /**
     * A loose field: in which [list] and under which [name], where it is in a crosshair, and its [usual] value, which the game leaves out
     * (null: always said). The names were read in the game's own files on 2026-12-26; the few that weren't there follow the same pattern.
     */
    private class Field(val list: String, val name: String, val path: List<String>, val usual: JsonPrimitive?, /** Counts only while this switch is on. */ val with: List<String>? = null) {
        private fun at(aim: JsonElement?, path: List<String>) = path.dropLast(1).fold(aim) { here, key -> here.obj(key) }
        fun of(aim: JsonElement?): JsonPrimitive = at(aim, path).let { it.obj(path.last())?.let(::unreal) ?: it.prim(path.last()) } ?: usual ?: JsonPrimitive("")
        val quiet get() = with != null
        fun said(aim: JsonElement?) = (with == null || at(aim, with).bool(with.last()) == true) && (usual == null || same(of(aim)) != same(usual))
    }

    private fun same(v: JsonPrimitive): Any = if (v.isString) v.content else v.content.toDoubleOrNull()?.let { number(v).content } ?: v.content

    private val FIELDS: List<Field> = buildList {
        val text = "stringSettings"; val switch = "boolSettings"; val number = "floatSettings"
        fun put(list: String, name: String, path: String, usual: Any?, with: String? = null) = add(Field(list, name, path.split('.'), usual?.let { toJson(it) as JsonPrimitive }, with?.split('.')))
        val white = "(R=255,G=255,B=255,A=255)"
        put(text, "CrosshairProfileName", "profileName", null)
        put(switch, "CrosshairUseAdvancedOptions", "bUseAdvancedOptions", false); put(switch, "CrosshairUsePrimaryCrosshairForADS", "bUsePrimaryCrosshairForADS", true); put(switch, "CrosshairUseCustomCrosshairOnAllPrimary", "bUseCustomCrosshairOnAllPrimary", false)
        put(switch, "FadeCrosshairWithFiringError", "primary.bFadeCrosshairWithFiringError", true); put(switch, "CrosshairFixMinErrorAcrossWeapons", "primary.bFixMinErrorAcrossWeapons", false)
        put(text, "CrosshairSniperCenterDotColor", "sniper.centerDotColor", "(R=255,G=0,B=0,A=255)"); put(text, "CrosshairSniperCenterDotColorCustom", "sniper.centerDotColorCustom", null, "sniper.bUseCustomCenterDotColor")
        put(switch, "CrosshairSniperUseCustomColor", "sniper.bUseCustomCenterDotColor", false); put(switch, "CrosshairSniperDisplayCenterDot", "sniper.bDisplayCenterDot", true)
        put(number, "CrosshairSniperCenterDotSize", "sniper.centerDotSize", 1); put(number, "CrosshairSniperCenterDotOpacity", "sniper.centerDotOpacity", 0.75)
        for ((at, tag) in listOf("primary" to "Crosshair", "aDS" to "CrosshairADS")) {
            put(text, "${tag}Color", "$at.color", white); put(text, "${tag}ColorCustom", "$at.colorCustom", null, "$at.bUseCustomColor"); put(text, "${tag}OutlineColor", "$at.outlineColor", "(R=0,G=0,B=0,A=255)")
            put(switch, "${tag}UseCustomColor", "$at.bUseCustomColor", false); put(switch, "${tag}HasOutline", "$at.bHasOutline", true); put(switch, "${tag}DisplayCenterDot", "$at.bDisplayCenterDot", false)
            put(number, "${tag}OutlineThickness", "$at.outlineThickness", 1); put(number, "${tag}OutlineOpacity", "$at.outlineOpacity", 0.5); put(number, "${tag}CenterDotSize", "$at.centerDotSize", 2); put(number, "${tag}CenterDotOpacity", "$at.centerDotOpacity", 1)
            for ((lines, inner) in listOf("InnerLines" to true, "OuterLines" to false)) {
                val from = "$at.${lines.replaceFirstChar(Char::lowercase)}"
                put(switch, "$tag${lines}ShowLines", "$from.bShowLines", true); put(switch, "$tag${lines}AllowVertScaling", "$from.bAllowVertScaling", false)
                put(switch, "$tag${lines}ShowMovementError", "$from.bShowMovementError", !inner); put(switch, "$tag${lines}ShowShootingError", "$from.bShowShootingError", true)
                put(number, "$tag${lines}LineThickness", "$from.lineThickness", 2); put(number, "$tag${lines}LineLength", "$from.lineLength", if (inner) 6 else 2); put(number, "$tag${lines}LineLengthVertical", "$from.lineLengthVertical", if (inner) 6 else 2)
                put(number, "$tag${lines}LineOffset", "$from.lineOffset", if (inner) 3 else 10); put(number, "$tag${lines}Opacity", "$from.opacity", if (inner) 0.8 else 0.35)
                put(number, "$tag${lines}MovementErrorScale", "$from.movementErrorScale", 1); put(number, "$tag${lines}FiringErrorScale", "$from.firingErrorScale", 1)
            }
        }
    }

    private fun put(aim: JsonObject, path: List<String>, value: JsonElement): JsonObject =
        JsonObject(aim + (path[0] to if (path.size == 1) value else put(aim.obj(path[0]) ?: JsonObject(emptyMap()), path.drop(1), value)))
    private fun painted(unreal: String): JsonObject? = Regex("([RGBA])=(\\d{1,3})").findAll(unreal).associate { it.groupValues[1] to it.groupValues[2].toInt() }.takeIf { it.size == 4 }?.let { obj("r" to it["R"], "g" to it["G"], "b" to it["B"], "a" to it["A"]) }

    /** `(R=0,G=255,B=255,A=255)`, the way the engine of the game writes a color. */
    private fun unreal(c: JsonElement) = JsonPrimitive("(R=${c.int("r") ?: 0},G=${c.int("g") ?: 0},B=${c.int("b") ?: 0},A=${c.int("a") ?: 255})")

    /** Everything that isn't a crosshair, to check that it stayed as it was. */
    fun rest(settings: JsonObject) = JsonObject(settings.mapValues { (_, list) -> if (list is JsonArray) JsonArray(list.filterNot { ofAim(it) || it.str("settingEnum") == AIMS }) else list })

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
            // where one of the game's eight colors goes, any other becomes white
            val usual = if (preset != null) chosen else into.obj(plain)?.takeIf { hex(it) in COLORS } ?: color("FFFFFF")
            return JsonObject(into + (plain to usual) + (custom to chosen) + (on to JsonPrimitive(preset == null)))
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
        val loose = kept(settings)?.let { k -> "; in use: ${LISTS.flatMap { k.loose.arr(it) }.filter { "ProfileName" !in it.str("settingEnum").orEmpty() }.joinToString { "${it.str("settingEnum")?.substringAfter("::")}=${it.str("value")}" }}; ${k.astray.filter { "ProfileName" !in it }.ifEmpty { listOf("as in the list") }}" }.orEmpty()
        fun names(e: JsonElement?): String = when (e) {
            is JsonObject -> e.entries.joinToString(",", "{", "}") { (k, v) -> k + if (v is JsonObject) names(v) else "" }
            else -> ""
        }
        val aims = aims(settings) ?: return "${settings.keys}, no crosshair list"
        return "${settings.keys}, ${aims.arr("profiles").size} crosshairs ${names((aims["profiles"] as? JsonArray)?.firstOrNull())}, ${aims.keys}$loose"
    }
}
