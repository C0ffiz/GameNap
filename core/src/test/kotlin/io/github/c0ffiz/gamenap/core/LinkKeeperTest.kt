package io.github.c0ffiz.gamenap.core

import io.github.c0ffiz.gamenap.core.steam.LinkKeeper
import io.github.c0ffiz.gamenap.core.steam.SteamEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList

/** A "second" lasts 5 ms here. */
class LinkKeeperTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default.limitedParallelism(1))
    private val attempts = CopyOnWriteArrayList<Int>()
    private val downs = CopyOnWriteArrayList<Long?>()
    @Volatile private var ups = 0
    @Volatile private var closes = 0
    @Volatile private var answer = true
    @Volatile private var live = 0

    private val link: LinkKeeper = LinkKeeper(
        scope, second = 5,
        open = { id, _ ->
            // like JavaSteam: connecting first drops what was there, and says so late
            val old = live
            live = id
            if (old != 0) scope.launch { delay(8); link().closed(old) }
            if (answer) scope.launch { link().opened(id) }
        },
        close = { closes++; val old = live; live = 0; if (old != 0) scope.launch { delay(8); link().closed(old) } },
        onConnecting = {}, onUp = { ups++ }, onDown = { downs += it },
    )
    private fun link() = link
    private fun on(block: LinkKeeper.() -> Unit) = runBlocking { withContext(scope.coroutineContext.minusKey(kotlinx.coroutines.Job)) { link.block() } }

    @After fun close() = scope.cancel()

    @Test fun `late news about the old connection doesn't touch the new one`() {
        on { want(true) }
        waitFor("up") { link.up }
        // leave the app with nothing to farm, come back at once: 2.0.0 reconnected every 2 s from here on
        on { stop(); want(true) }
        waitFor("up again") { ups == 2 }
        Thread.sleep(300) // a minute of these seconds
        assertTrue(link.up)
        assertEquals("one connection each time, then quiet", 2, link.connections)
        assertEquals(listOf<Long?>(null), downs)
    }

    @Test fun `a connection is never closed by an order given before it was opened`() {
        repeat(150) { round ->
            on { want(true) }
            waitFor("up") { link.up }
            on { stop(); want(true) }
            waitFor("up again") { link.up }
            Thread.sleep(2)
            on { stop() }
            assertEquals("round $round", 2 * (round + 1), link.connections)
        }
        assertTrue("nothing dropped by itself", downs.all { it == null })
    }

    @Test fun `reopening the app within a minute keeps the connection`() {
        on { want(true) }
        waitFor("up") { link.up }
        repeat(5) { on { want(false) }; Thread.sleep(10); on { want(true) } }
        Thread.sleep(350)
        assertEquals(1, link.connections)
        on { want(false) }
        waitFor("closed after the minute") { !link.up && closes == 1 }
        assertEquals(listOf<Long?>(null), downs)
    }

    @Test fun `a connection that keeps dropping is retried less and less`() {
        on { want(true) }
        repeat(6) { round ->
            waitFor("round $round") { ups == round + 1 }
            on { closed(live) }
        }
        val waits = downs.filterNotNull()
        assertEquals(6, waits.size)
        assertTrue("$waits", waits.first() in 9..11 && waits.last() > 100 && waits.zipWithNext().all { (a, b) -> b >= a })
    }

    @Test fun `stopping is immediate and final, silence is retried`() {
        on { want(true) }
        waitFor("up") { link.up }
        on { stop() }
        assertFalse(link.up)
        Thread.sleep(200)
        assertEquals(1, link.connections)

        answer = false // the server never answers
        on { want(true) }
        waitFor("gives up on that attempt") { downs.any { it != null } }
        answer = true
        waitFor("next one works") { link.up }
    }

    @Test fun `reads when a Steam token expires`() {
        val payload = java.util.Base64.getUrlEncoder().withoutPadding().encodeToString("""{"sub":"1","exp":1800000000}""".toByteArray())
        assertEquals(1_800_000_000_000L, SteamEngine.tokenExpiry("e30.$payload.sig"))
        assertTrue(SteamEngine.tokenExpiry("garbage") > System.currentTimeMillis() + 365 * 86_400_000L)
    }
}
