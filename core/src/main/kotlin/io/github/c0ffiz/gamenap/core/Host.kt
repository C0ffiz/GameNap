package io.github.c0ffiz.gamenap.core

/** What a service engine (Twitch, Steam, DST) gets from the app around it. */
interface Host {
    val settings: Settings
    val secrets: SecretStore
    val http: Http
    val log: Log

    /** Marks a UI topic as changed; the UI gets a fresh snapshot at most twice per second. */
    fun touch(topic: String)

    /** Adds something that happened (drop claimed, card received…) to the history unless [record] is false; may notify the user. */
    fun event(event: Event, notify: Boolean = true, record: Boolean = true)

    fun played(seconds: Long)
    fun updateSettings(change: (Settings) -> Settings)
}

/** Status for the UI: a code it can translate plus a free argument. */
data class Status(val code: String, val arg: String = "") {
    fun toJson() = obj("code" to code, "arg" to arg)
}
