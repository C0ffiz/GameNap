package io.github.c0ffiz.gamenap.core

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonObject

/**
 * The in-app self-test: read-only checks of every service plus the recent log, as one text the user
 * can paste in a bug report. Never put names, ids or tokens in a detail.
 */
class Diagnostics(private val header: String, private val log: Log) {
    private class Check(val name: String, val ok: Boolean?, val detail: String)
    private val checks = ArrayList<Check>()

    /** Tells the accounts of a service apart, by number: no names in the report. */
    var account = ""

    /** Runs [block]; its answer is the detail, an exception a failure, [Skip] neither. */
    suspend fun check(what: String, block: suspend () -> String) {
        val name = seat(what, account)
        checks += try {
            Check(name, true, withTimeout(40_000) { block() })
        } catch (e: Skip) {
            Check(name, null, e.message!!)
        } catch (e: TimeoutCancellationException) {
            Check(name, false, "no answer in 40 s")
        } catch (e: Exception) {
            if (e is CancellationException) currentCoroutineContext().ensureActive()
            Check(name, false, if (e is CancellationException) "the connection dropped meanwhile" else "${e.javaClass.simpleName}: ${e.message}")
        }
    }

    fun result(): JsonObject {
        val lines = checks.map { "${when (it.ok) { true -> "OK  "; false -> "FAIL"; null -> "-   " }} ${it.name}: ${it.detail}" }
        val recent = log.snapshot().takeLast(80).map { "${it.time} ${it.level} ${it.tag}: ${it.text}" }
        return obj(
            "checks" to checks.map { obj("name" to it.name, "ok" to it.ok, "detail" to it.detail) },
            "report" to (listOf(header, "") + lines + "" + recent).joinToString("\n").replace(STEAM_ID, "<steam id>"),
        )
    }
}

private val STEAM_ID = Regex("7656\\d{13}")

class Skip(why: String) : Exception(why)
