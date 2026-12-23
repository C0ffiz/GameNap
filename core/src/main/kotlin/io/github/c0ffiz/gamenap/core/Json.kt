package io.github.c0ffiz.gamenap.core

import kotlinx.serialization.json.*

/** Tolerant accessors: Twitch/Klei answers are loosely typed, a missing or null key is just null. */
val json = Json { ignoreUnknownKeys = true; encodeDefaults = true; isLenient = true; coerceInputValues = true }

fun JsonElement?.obj(key: String): JsonObject? = (this as? JsonObject)?.get(key) as? JsonObject
fun JsonElement?.arr(key: String): JsonArray = (this as? JsonObject)?.get(key) as? JsonArray ?: JsonArray(emptyList())
fun JsonElement?.prim(key: String): JsonPrimitive? =
    ((this as? JsonObject)?.get(key) as? JsonPrimitive)?.takeIf { it !is JsonNull }
fun JsonElement?.str(key: String): String? = prim(key)?.content
fun JsonElement?.int(key: String): Int? = prim(key)?.intOrNull ?: prim(key)?.doubleOrNull?.toInt()
fun JsonElement?.long(key: String): Long? = prim(key)?.longOrNull
fun JsonElement?.bool(key: String): Boolean? = prim(key)?.booleanOrNull
fun JsonElement?.path(vararg keys: String): JsonObject? = keys.fold(this as? JsonObject) { o, k -> o.obj(k) }

fun toJson(value: Any?): JsonElement = when (value) {
    null -> JsonNull
    is JsonElement -> value
    is String -> JsonPrimitive(value)
    is Number -> JsonPrimitive(value)
    is Boolean -> JsonPrimitive(value)
    is Map<*, *> -> JsonObject(value.entries.associate { it.key.toString() to toJson(it.value) })
    is Iterable<*> -> JsonArray(value.map(::toJson))
    is Enum<*> -> JsonPrimitive(value.name)
    else -> JsonPrimitive(value.toString())
}

fun obj(vararg pairs: Pair<String, Any?>): JsonObject = JsonObject(pairs.associate { it.first to toJson(it.second) })

/** Recursive merge: objects are merged, everything else is replaced by [patch]. */
fun JsonObject.merge(patch: JsonObject): JsonObject {
    val out = toMutableMap()
    for ((k, v) in patch) {
        val old = out[k]
        out[k] = if (old is JsonObject && v is JsonObject) old.merge(v) else v
    }
    return JsonObject(out)
}
