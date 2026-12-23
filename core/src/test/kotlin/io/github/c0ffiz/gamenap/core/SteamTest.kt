package io.github.c0ffiz.gamenap.core

import `in`.dragonbra.javasteam.types.KeyValue
import io.github.c0ffiz.gamenap.core.steam.CardGame
import io.github.c0ffiz.gamenap.core.steam.Plan
import io.github.c0ffiz.gamenap.core.steam.PlayHandler
import io.github.c0ffiz.gamenap.core.steam.SteamEngine
import io.github.c0ffiz.gamenap.core.steam.SteamWeb
import org.junit.Assert.*
import org.junit.Test

class SteamTest {
    private fun row(app: Int, name: String, drops: String, hours: String) = """
        <div class="badge_row is_link"><a class="badge_row_overlay" href="https://steamcommunity.com/id/x/gamecards/$app/"></a>
        <div class="badge_title_row"><div class="badge_title_stats"><div class="badge_title_stats_content"><div class="badge_title_stats_playtime">$hours</div>
        <div class="badge_title_stats_drops"><span class="progress_info_bold">$drops</span></div></div></div>
        <div class="badge_title">$name &nbsp;<span class="badge_view_details">View details</span></div></div></div>"""

    @Test fun `badge page lists only games with card drops left`() {
        val html = "<html>" + row(620, "Portal 2", "3 card drops remaining", "1,234.5 hrs on record") + row(730, "Tom &amp; Jerry", "1 card drop remaining", "") +
            row(440, "Team Fortress 2", "No card drops remaining", "5.0 hrs on record") + """<a class="pagelink" href="?p=2">2</a><a class="pagelink" href="?p=7">7</a></html>"""
        val games = SteamWeb.parseBadges(html)
        assertEquals(listOf(620, 730), games.map { it.appId })
        assertEquals("Portal 2", games[0].name)
        assertEquals(3, games[0].cards)
        assertEquals(1234.5, games[0].hours, 0.01)
        assertEquals("Tom & Jerry", games[1].name)
        assertEquals(0.0, games[1].hours, 0.0)
        assertEquals(7, SteamWeb.pageCount(html))
        assertEquals(1, SteamWeb.pageCount("<html></html>"))
    }

    @Test fun `farming plan - warm up together, then one by one, then hours`() {
        val s = SteamSettings(cards = true, hours = true, hoursApps = (1..40).toList(), customName = " Movie ", skipApps = listOf(103))
        fun game(app: Int, hours: Double, cards: Int = 3) = CardGame(app, "G$app", cards, hours)
        fun plan(games: List<CardGame>, current: Int = 0, stalled: Set<Int> = emptySet(), settings: SteamSettings = s) = Plan.choose(settings, games, current, stalled)

        val fresh = plan(listOf(game(101, 0.1), game(102, 1.5), game(103, 9.0)))
        assertEquals("warmup", fresh.kind)
        assertEquals("closest to 2 h first, skipped game left out, 32 at most", listOf(102, 101, 1), fresh.apps.take(3))
        assertEquals(32, fresh.apps.size)
        assertEquals(Plan("cards", listOf(102)), plan(listOf(game(101, 0.1), game(102, 2.0))))
        assertEquals("doesn't jump around", Plan("cards", listOf(101)), plan(listOf(game(101, 2.1), game(102, 5.0)), current = 101))
        assertEquals("a game that stopped dropping waits", Plan("cards", listOf(102)), plan(listOf(game(101, 9.0), game(102, 5.0)), current = 101, stalled = setOf(101)))
        assertEquals(Plan("cards", listOf(101)), plan(listOf(game(101, 0.5), game(102, 0.1)), settings = s.copy(strategy = "solo")))
        val hours = plan(listOf(game(101, 9.0, cards = 0)))
        assertEquals("hours" to "Movie", hours.kind to hours.custom)
        assertEquals("the custom game takes a slot", 31, hours.apps.size)
        assertEquals(Plan("none"), plan(emptyList(), settings = SteamSettings()))
    }

    private fun kv(name: String, value: String? = null, vararg children: KeyValue) = KeyValue(name, value).apply { this.children.addAll(children) }

    @Test fun `achievement schema gives names, state and protection`() {
        fun bit(i: Int, id: String, vararg extra: KeyValue) = kv("$i", null, kv("bit", "$i"), kv("name", id), kv("display", null, kv("name", null, kv("english", "Name $id"), kv("brazilian", "Nome $id")), kv("desc", null, kv("english", "Desc")), kv("icon", "a.jpg"), kv("hidden", "1")), *extra)
        val schema = kv("620", null, kv("stats", null, kv("1", null, kv("type", "4"), kv("bits", null, bit(0, "A"), bit(1, "B"), bit(2, "C", kv("permission", "2")))), kv("7", null, kv("type", "1"), kv("name", "kills"))))
        val found = SteamEngine.parseSchema(schema, "brazilian", mapOf(1 to 0b010), mapOf(1 to listOf(1_700_000_000, 0, 0)))
        assertEquals(listOf("Nome A", "Nome B", "Nome C"), found.map { it.name })
        assertEquals("english is the fallback", "Desc", found[0].description)
        assertEquals("unlocked by date, by bit, locked", listOf(true, true, false), found.map { it.unlocked })
        assertEquals(listOf(false, false, true), found.map { it.protected })
    }

    @Test fun `custom game id is a non-Steam shortcut`() {
        val id = PlayHandler.shortcutId("Watching a movie")
        assertEquals("shortcut type", 2L, id shr 24 and 0xFF)
        assertEquals("top bit of the crc is always set", 1L, id ushr 63)
    }

    @Test fun `qr code is square and starts with a finder pattern`() {
        val (size, path) = SteamEngine.qrPath("https://s.team/q/1/123456").split(" ", limit = 2)
        assertTrue(size.toInt() in 21..41)
        assertTrue(path.startsWith("M0 0h1v1h-1z"))
    }
}
