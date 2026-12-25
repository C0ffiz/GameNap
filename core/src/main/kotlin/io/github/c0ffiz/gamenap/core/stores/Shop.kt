package io.github.c0ffiz.gamenap.core.stores

import io.github.c0ffiz.gamenap.core.seat
import kotlinx.serialization.Serializable

/** A game a shop is giving away now or soon. */
@Serializable
data class Offer(
    val id: String,
    val title: String,
    val image: String,
    /** What it normally costs, as the shop writes it; empty if unknown. */
    val price: String,
    val url: String,
    val start: Long,
    val end: Long,
    /** What the library calls this game ([StoreGame.key]), to tell what is already owned; empty if it can't tell. */
    val key: String = "",
)

@Serializable
data class StoreGame(val id: String, val key: String, val title: String, val image: String, val minutes: Long = 0, val added: Long = 0)

/** A browser page of this device, with the shops' own cookies. */
interface Page {
    suspend fun open(url: String)

    /** Runs [script] in the page and returns its answer; empty while the page isn't ready. */
    suspend fun run(script: String): String
}

class SignedOut(why: String) : Exception(why)

/** The shop wants its owner to agree to something before the sign-in goes on. Only the user may answer ([Shop.agree]). */
class NeedsConsent(val privacy: Boolean, /** The text to agree to. */ val document: String, val ticket: String) : Exception(if (privacy) "privacy policy" else "license agreement")

/**
 * A shop that gives games away. To add one: implement this, list it in MinerApp and give it a name and
 * colour in ui/app.js (SHOPS). Schedule, claiming, notifications, screens and sign-in page are shared.
 */
interface Shop {
    /** `epic`; with more accounts also `epic@2`… */
    val id: String

    /** Who is signed in, for the shop; null signed out. */
    val account: String?
    val loggedIn: Boolean
    val user: String

    /** The account's address, to tell accounts apart on the screen; never in the log or the report. Empty until known. */
    val email: String

    /** Asks the shop again who is signed in. */
    suspend fun readUser()

    /** The shop's sign-in page; [signIn] is called as it changes. */
    val loginUrl: String

    /** Looks at the sign-in page; true once the account is signed in here. */
    suspend fun signIn(url: String, pageText: String): Boolean

    /** Where a browser that is already signed in gets our answer at once; null: only through [loginUrl]. */
    val resumeUrl: String? get() = null

    /** A page that only carries the shop's answer to us: nothing for a person to read. */
    fun isAnswer(url: String): Boolean = false

    /** The user read (or could read) what [step] asks and accepted it. */
    suspend fun agree(step: NeedsConsent) {}

    /** Where to go on if the sign-in ended on some other page of the shop, signed in but not back to us; null if [url] is part of it. */
    fun strayed(url: String): String? = null

    /** Without a page of our own (computer): what the browser showed at the end of the sign-in. */
    suspend fun signInWithCode(text: String)
    suspend fun signOut()

    /** Sites whose cookies are the browser session, forgotten on sign-out. */
    val sites: List<String>

    /** Free now and announced; works signed out too. */
    suspend fun offers(): List<Offer>
    suspend fun library(): List<StoreGame>

    /** Address that signs a browser page in and continues to [url]. Single use and secret: never log it. */
    suspend fun webSession(url: String): String

    /**
     * Script that says what an offer's page shows and, with [act], presses the next button of a FREE order.
     * Answers: `wait`, `press:X` (pressed X), `see:X` (would press X), `hold:X` (not free, may still load),
     * `done`, `owned`, `gone` (the giveaway is over), `signed_out`, `unavailable`, `user:X` (only the user can go on: captcha, terms…).
     */
    fun claimScript(act: Boolean): String

    /** Script that tells what buttons the page shows, for the log when a claim didn't go as expected. No personal data. */
    val describeScript: String

    suspend fun check(): String
}

/** One more account of a shop: the same shop under its own name. */
internal class AccountShop(shop: Shop, account: String) : Shop by shop {
    override val id = seat(shop.id, account)
}
