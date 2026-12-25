package io.github.c0ffiz.gamenap.core.stores

import kotlinx.coroutines.delay

/** How a claim ended; [code] is also what the UI translates. */
enum class ClaimEnd(val code: String) {
    CLAIMED("claimed"), OWNED("owned"), NEEDS_USER("needs_user"), SIGNED_OUT("signed_out"), UNAVAILABLE("unavailable"), NOT_FREE("not_free"), FAILED("failed")
}

class ClaimResult(val end: ClaimEnd, val detail: String, val steps: List<String>, val page: String = "")

/**
 * Claims one offer on its page. The shop's script looks and presses once a second; this decides how long to wait, when
 * to renew the session or reload, and when it's the user's turn. It never works around a captcha or a check.
 */
class Claimer(private val shop: Shop, private val page: Page, /** Length of a second; tests shorten it. */ private val second: Long = 1_000) {
    private val steps = ArrayList<String>()

    /** [interactive]: the page is on screen, so wait for the user instead of giving up. */
    suspend fun claim(offer: Offer, interactive: Boolean, onStep: (String) -> Unit = {}): ClaimResult {
        var act = true
        var pressed = false
        var renewed = false
        var reloaded = false
        var signedOut = 0
        var checking = 0
        var last = ""
        var left = PAGE_SECONDS
        page.open(offer.url)
        while (true) {
            delay(second)
            left--
            val step = page.run(shop.claimScript(act)).ifEmpty { "wait" }
            if (step != last) { last = step; onStep(step); if (step != "wait") steps += step }
            signedOut = if (step == "signed_out") signedOut + 1 else 0
            checking = if (step == "user:security") checking + 1 else 0
            when {
                checking in 1..CHECK_SECONDS -> Unit // the browser check usually lets a normal browser through by itself
                step == "done" -> return end(ClaimEnd.CLAIMED)
                step == "owned" -> return end(if (pressed) ClaimEnd.CLAIMED else ClaimEnd.OWNED)
                step == "gone" -> return end(ClaimEnd.FAILED, "over")
                step == "unavailable" -> return end(ClaimEnd.UNAVAILABLE)
                step.startsWith("press:") -> { pressed = true; left = maxOf(left, ORDER_SECONDS) }
                step.startsWith("user:") -> {
                    if (!interactive) return end(ClaimEnd.NEEDS_USER, step.substringAfter(':'))
                    left = maxOf(left, ORDER_SECONDS) // after the user is done, the order still needs time
                }
                signedOut == 3 && !renewed -> { // a page that is still loading may look signed out for a moment
                    renewed = true
                    left = PAGE_SECONDS
                    page.open(shop.webSession(offer.url))
                }
                signedOut > 0 && interactive -> left = maxOf(left, ORDER_SECONDS) // signing in on this page
                signedOut >= 10 -> return end(ClaimEnd.SIGNED_OUT)
            }
            // looking after an order: the button is still there, so it didn't go through (what is owned shows a little late)
            if (!act && step.startsWith("see:") && left < PAGE_SECONDS - 15) {
                if (!interactive) return end(ClaimEnd.NEEDS_USER, "unconfirmed")
                act = true; left = USER_SECONDS
            }
            if (left > 0) continue
            when {
                step.startsWith("hold:") -> return end(ClaimEnd.NOT_FREE, step.substringAfter(':'))
                // ordered but no answer: the page says whether the game is ours; don't order twice
                !reloaded -> { reloaded = true; act = !pressed; left = PAGE_SECONDS; page.open(offer.url) }
                interactive -> { act = true; left = USER_SECONDS } // it's on screen: the user can finish or close it
                pressed -> return end(ClaimEnd.NEEDS_USER, "unconfirmed")
                else -> return end(ClaimEnd.FAILED, "no button")
            }
        }
    }

    private suspend fun end(end: ClaimEnd, detail: String = "") = ClaimResult(
        end, detail, steps.takeLast(12), if (end in setOf(ClaimEnd.CLAIMED, ClaimEnd.OWNED)) "" else page.run(shop.describeScript).take(600),
    )

    private companion object {
        const val PAGE_SECONDS = 45
        const val ORDER_SECONDS = 60
        const val CHECK_SECONDS = 25
        const val USER_SECONDS = 600
    }
}
