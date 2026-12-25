package io.github.c0ffiz.gamenap.core.steam

import io.github.c0ffiz.gamenap.core.Backoff
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Keeps one connection up while it is wanted, and is the only place that decides to connect.
 *
 * Every attempt has a number; news about an older one is ignored. Version 2.0.0 lacked this: the
 * late "disconnected" of the previous connection scheduled a reconnect that killed the new one,
 * every 2 seconds, until Steam rejected the session.
 *
 * All calls and callbacks happen on [scope]'s single thread; [open] and [close] run on IO, in order.
 */
class LinkKeeper(
    private val scope: CoroutineScope,
    /** Starts connecting; must lead to [opened] or [closed] with the same id. */
    private val open: suspend (id: Int, failures: Int) -> Unit,
    private val close: () -> Unit,
    private val onConnecting: () -> Unit,
    private val onUp: () -> Unit,
    /** Milliseconds until the next attempt, or null when it stays down. */
    private val onDown: (retryIn: Long?) -> Unit,
    /** Someone is watching a sign-in screen: keep the waits short. */
    private val hurry: () -> Boolean = { false },
    /** Length of a second; tests shorten it. */
    private val second: Long = 1_000,
) {
    private enum class State { DOWN, WAITING, CONNECTING, UP }

    private var state = State.DOWN
    private var wanted = false
    @Volatile private var id = 0
    private var failures = 0
    private var timer: Job? = null
    private var linger: Job? = null
    private val backoff = Backoff(120.0)
    /**
     * Opening and closing, one after the other in the order they were asked for. Two coroutines and a
     * lock were not enough: the close of the old connection could run after the new one was opened.
     */
    private val steps = Channel<suspend () -> Unit>(Channel.UNLIMITED)

    init { scope.launch(Dispatchers.IO) { for (step in steps) step() } }

    val up get() = state == State.UP
    var connections = 0; private set
    var upSince = 0L; private set

    /** Wanted: connect if down. Not wanted: close after a minute, so leaving and reopening the app costs nothing. */
    fun want(on: Boolean) {
        wanted = on
        linger?.cancel()
        if (on) { if (state == State.DOWN) connect(); return }
        when (state) {
            State.WAITING -> { timer?.cancel(); state = State.DOWN; onDown(null) }
            State.UP, State.CONNECTING -> linger = scope.launch { delay(60 * second); if (!wanted) shut() }
            State.DOWN -> Unit
        }
    }

    /** Close now and stay down (signed out, or the network isn't allowed). */
    fun stop() {
        want(false)
        linger?.cancel()
        shut()
    }

    /** Drop this connection and make a new one after at least [seconds]. */
    fun restart(seconds: Int = 1) {
        when (state) {
            State.UP, State.CONNECTING -> shut(seconds)
            State.WAITING, State.DOWN -> Unit
        }
    }

    /** Don't wait for the timer: the user asked. */
    fun now() {
        wanted = true
        linger?.cancel()
        backoff.reset()
        if (state == State.WAITING || state == State.DOWN) connect()
    }

    fun opened(which: Int) {
        if (which != id || state != State.CONNECTING) return
        state = State.UP
        failures = 0
        connections++
        upSince = System.currentTimeMillis()
        onUp()
    }

    fun closed(which: Int) { if (which == id) down(0) }

    private fun connect() {
        timer?.cancel()
        state = State.CONNECTING
        val mine = ++id
        val failed = failures
        onConnecting()
        steps.trySend { if (mine == id) open(mine, failed) }
        timer = scope.launch { delay(45 * second); if (mine == id && state == State.CONNECTING) shut() } // nothing answered at all
    }

    private fun shut(seconds: Int = 0) {
        if (state != State.UP && state != State.CONNECTING) return
        steps.trySend { close() }
        down(seconds)
    }

    private fun down(minSeconds: Int) {
        if (state != State.UP && state != State.CONNECTING) return
        if (state == State.CONNECTING) failures++
        // only a connection that lasted earns quick retries again
        else if (System.currentTimeMillis() - upSince >= 60 * second) backoff.reset()
        timer?.cancel()
        if (!wanted) { state = State.DOWN; linger?.cancel(); return onDown(null) }
        state = State.WAITING
        val next = (backoff.nextMillis() * second / 1_000).coerceAtLeast(maxOf(2, minSeconds) * second)
        val wait = if (hurry()) next.coerceAtMost(5 * second) else next
        timer = scope.launch { delay(wait); connect() }
        onDown(wait)
    }
}
