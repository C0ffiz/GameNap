package io.github.c0ffiz.tdm

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File

/** Brings the login and preferences of the 1.x (Python) app, which kept them in settings.json. */
object Migration {
    fun run(dataDir: File, secrets: SecretStore) {
        val old = File(dataDir, "settings.json")
        val new = File(dataDir, "settings-v2.json")
        if (!old.exists() || new.exists()) return
        val data = runCatching { json.parseToJsonElement(old.readText()) as JsonObject }.getOrNull() ?: return
        // Python sets were stored as {"__type": "set", "data": [...]}
        fun list(key: String): List<String> {
            val value: JsonElement? = data[key]
            return ((value as? JsonArray) ?: value.arr("data")).map { it.jsonPrimitive.content }
        }
        val token = data.str("oauth_token").orEmpty().removePrefix("oauth:")
        if (token.isNotEmpty()) {
            secrets.set("twitch.token", token)
            secrets.set("twitch.user", data.str("username"))
        }
        Store(new, Settings.serializer(), Settings()).update {
            it.copy(
                notifications = data.bool("notifications_enabled") ?: true,
                wifiOnly = data.bool("mobile_data_allowed") == false,
                twitch = TwitchSettings(
                    enabled = token.isNotEmpty(),
                    priority = list("priority"), exclude = list("exclude"), pausedCampaigns = list("paused_campaigns"),
                    unlinked = data.bool("unlinked_campaigns") ?: false, badges = data.bool("enable_badges_emotes") ?: false,
                    priorityMode = PriorityMode.entries.getOrElse(data.obj("priority_mode").int("data") ?: 0) { PriorityMode.PRIORITY_ONLY },
                ),
            )
        }
        old.delete() // it held the token in plain text
    }
}
