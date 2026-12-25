package io.github.c0ffiz.gamenap.core

import java.io.File
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

/** In-memory log for the Logs screen, mirrored to a small rotating file. */
open class Log(private val file: File?, private val echo: Boolean = false, private val onChange: () -> Unit = {}) {
    data class Line(val time: String, val level: Char, val tag: String, val text: String)

    private val lines = ArrayDeque<Line>()
    var verbose = false

    /** What happened before the app was closed (or updated) is often what a report is about. */
    init {
        val today = LocalDateTime.now().format(STAMP).take(10)
        file?.runCatching { readLines().takeLast(150) }?.getOrNull()?.forEach { old ->
            SAVED.matchEntire(old)?.destructured?.let { (day, time, level, tag, text) -> lines.addLast(Line(if (day == today) time else "${day.drop(5)} ${time.take(5)}", level[0], tag, text)) }
        }
    }

    /** The same log for one account: its lines say `valorant@2`. */
    fun of(account: String): Log = if (account.isEmpty()) this else object : Log(null) {
        override fun add(level: Char, tag: String, text: String) = this@Log.add(level, if ('@' in tag) tag else seat(tag, account), text)
        override fun snapshot() = this@Log.snapshot()
    }

    @Synchronized
    open fun add(level: Char, tag: String, text: String) {
        if (level == 'D' && !verbose) return
        val now = LocalDateTime.now()
        val line = Line(now.format(TIME), level, tag, text)
        lines.addLast(line)
        while (lines.size > 400) lines.removeFirst()
        val out = "${now.format(STAMP)} $level/$tag $text"
        if (echo) println(out)
        file?.runCatching {
            if (length() > 512_000) copyTo(File("$path.1"), overwrite = true).also { writeText("") }
            appendText(out + "\n")
        }
        onChange()
    }

    fun debug(tag: String, text: String) = add('D', tag, text)
    fun info(tag: String, text: String) = add('I', tag, text)
    fun warn(tag: String, text: String) = add('W', tag, text)

    @Synchronized
    open fun snapshot(): List<Line> = lines.toList()

    @Synchronized
    fun clear() { lines.clear(); onChange() }

    private companion object {
        val TIME: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm:ss")
        val STAMP: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")
        val SAVED = Regex("""(\d{4}-\d\d-\d\d) (\d\d:\d\d:\d\d) (\w)/(\S+) (.*)""")
    }
}
