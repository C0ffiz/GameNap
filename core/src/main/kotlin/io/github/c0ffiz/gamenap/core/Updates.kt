package io.github.c0ffiz.gamenap.core

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.security.MessageDigest

/** A newer version published on GitHub. */
@Serializable
data class Release(val version: String, val url: String, val size: Long, val sha256: String, val notes: List<String>, val notesPt: List<String>)

@Serializable
data class UpdateState(val release: Release? = null, val checkedAt: Long = 0, /** The user closed the window for this version, then. */ val closed: String = "", val closedAt: Long = 0)

/**
 * Looks for a newer GitHub release while the app is on screen, and downloads its APK when the user
 * asks. Android checks the signature: only an APK signed with the same key can replace this app.
 */
class Updates(
    private val host: Host,
    private val scope: CoroutineScope,
    dataDir: File,
    private val current: String,
    /** Opens the system's installer; null where there is nothing to install (computer, debug build). */
    private val install: ((File) -> Unit)?,
    private val latestUrl: String,
) {
    private val log get() = host.log
    private val store = Store(File(dataDir, "update.json"), UpdateState.serializer(), UpdateState())
    private val folder = File(dataDir, "update")
    private var job: Job? = null
    private var phase = "idle" // idle | downloading | ready | error
    private var percent = 0
    private var problem = ""

    private val release get() = store.value.release?.takeIf { newer(it.version, current) }
    private fun fileOf(r: Release) = File(folder, "GameNap-${r.version}.apk")

    /** True if there is a newer version. Asks at most every few hours unless [force]d. */
    suspend fun check(force: Boolean = false): Boolean {
        if (install == null) return false
        if (release == null) folder.deleteRecursively() // the last update is installed: its APK is of no use
        val now = System.currentTimeMillis()
        if (!force && now - store.value.checkedAt < CHECK_EVERY) return release != null
        val answer = host.http.request("GET", latestUrl, mapOf("Accept" to "application/vnd.github+json"), maxTries = if (force) 2 else 4)
        if (!answer.ok) throw IOException("GitHub: HTTP ${answer.status}")
        val found = parse(json.parseToJsonElement(answer.body))
        // published a few minutes before its APK is built: look again soon
        store.update { it.copy(release = found ?: it.release, checkedAt = if (found == null) now - CHECK_EVERY + 20 * 60_000 else now) }
        if (job?.isActive != true) phase = "idle"
        release?.let { log.info("app", "version ${it.version} is available") }
        host.touch("update")
        return release != null
    }

    /** Hides the window; the same version shows up again the next day. */
    fun close() {
        store.update { it.copy(closed = it.release?.version.orEmpty(), closedAt = System.currentTimeMillis()) }
        host.touch("update")
    }

    /** The user looks for it by hand: show it even if closed before. */
    fun reopen() { store.update { it.copy(closed = "") }; host.touch("update") }

    fun download() {
        val r = release ?: return
        if (job?.isActive == true) return
        job = scope.launch {
            set("downloading")
            try {
                val file = fileOf(r)
                if (!io { matches(file, r) }) fetch(r, file)
                set("ready")
                install?.invoke(file)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failed(e.message ?: e.javaClass.simpleName)
            }
        }
    }

    /** Also called by the installer; an empty [why]: the user said no, the APK is still there. */
    fun failed(why: String) {
        if (why.isEmpty()) return set("ready")
        log.warn("app", "update: $why")
        set("error", why)
    }

    private fun set(phase: String, problem: String = "") {
        this.phase = phase; this.problem = problem
        if (phase == "downloading") percent = 0
        host.touch("update")
    }

    private suspend fun fetch(r: Release, file: File) = io {
        folder.deleteRecursively()
        folder.mkdirs()
        val part = File(folder, "download")
        host.http.client.newCall(Request.Builder().url(r.url).build()).execute().use { answer ->
            if (!answer.isSuccessful) throw IOException("HTTP ${answer.code}")
            val input = answer.body.byteStream()
            val buffer = ByteArray(64 * 1024)
            var done = 0L
            part.outputStream().use { out ->
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    if (!scope.isActive) throw CancellationException()
                    out.write(buffer, 0, n)
                    done += n
                    val now = if (r.size > 0) (done * 100 / r.size).toInt().coerceAtMost(100) else 0
                    if (now != percent) { percent = now; host.touch("update") }
                }
            }
        }
        if (!matches(part, r)) { part.delete(); throw IOException("the download is damaged, try again") }
        if (!part.renameTo(file)) throw IOException("no space to save the update")
    }

    private fun matches(file: File, r: Release): Boolean {
        if (!file.isFile || file.length() != r.size) return false
        if (r.sha256.isEmpty()) return true
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) { val n = input.read(buffer); if (n < 0) break; digest.update(buffer, 0, n) }
        }
        return digest.digest().joinToString("") { "%02x".format(it) } == r.sha256
    }

    fun snapshot() = store.value.let { s ->
        val r = release
        val closed = r != null && s.closed == r.version && System.currentTimeMillis() - s.closedAt < 24 * 3_600_000L
        obj(
            "supported" to (install != null), "version" to r?.version, "show" to (install != null && r != null && !closed),
            "notes" to (if (host.settings.language.startsWith("pt")) r?.notesPt else r?.notes).orEmpty(), "size" to (r?.size ?: 0),
            "phase" to phase, "percent" to percent, "problem" to problem,
        )
    }

    companion object {
        const val LATEST = "https://api.github.com/repos/C0ffiz/GameNap/releases/latest"
        private const val CHECK_EVERY = 6 * 3_600_000L

        fun newer(a: String, than: String): Boolean {
            fun parts(v: String) = v.substringBefore('-').split('.').map { it.toIntOrNull() ?: 0 }
            val (x, y) = parts(a) to parts(than)
            for (i in 0 until maxOf(x.size, y.size)) (x.getOrElse(i) { 0 } - y.getOrElse(i) { 0 }).let { if (it != 0) return it > 0 }
            return false
        }

        /** Null while the release has no APK. */
        fun parse(answer: JsonElement): Release? {
            val version = answer.str("tag_name")?.removePrefix("v") ?: return null
            val apk = answer.arr("assets").firstOrNull { it.str("name") == "GameNap-$version.apk" } ?: return null
            val url = apk.str("browser_download_url")?.takeIf { it.startsWith("https://") || it.startsWith("http://localhost") } ?: return null
            val (en, pt) = notes(answer.str("body").orEmpty())
            return Release(version, url, apk.long("size") ?: 0, apk.str("digest").orEmpty().removePrefix("sha256:"), en, pt)
        }

        /** The short lists of CHANGELOG.md, English and Portuguese; what comes after the line is about installing. */
        fun notes(body: String): Pair<List<String>, List<String>> {
            fun list(text: String) = text.lines().map { it.trim() }.filter { it.startsWith("- ") || it.startsWith("* ") }
                .map { it.drop(2).replace(Regex("\\*\\*|`|\\[([^]]*)]\\([^)]*\\)")) { m -> m.groupValues[1] }.trim().take(160) }.take(6)
            val text = body.replace("\r", "").substringBefore("\n---")
            val en = list(text.substringBefore("**Português**"))
            return en to list(text.substringAfter("**Português**", "")).ifEmpty { en }
        }
    }
}
