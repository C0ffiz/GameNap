package io.github.c0ffiz.gamenap.core.dst

import kotlinx.serialization.Serializable
import java.time.LocalDate
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale

/** The weekly total as Klei's website shows it: the only place that also counts gifts earned in the game itself. */
@Serializable
data class KleiTotal(val earned: Int, val limit: Int, val readAt: Long, val lastDaily: Long = 0)

/**
 * accounts.klei.com/account/transactions. The page is built by scripts after a "sign in through
 * Steam", so the phone reads its visible text in a WebView (see KleiPage.kt) and this parses it.
 * The game's API has no such number (`Tick` and `DailyGift` only say "a gift came now").
 */
object KleiAccount {
    const val URL = "https://accounts.klei.com/account/transactions"
    const val LOGIN_URL = "https://accounts.klei.com/login/steam?goto=https%3A%2F%2Faccounts.klei.com%2Faccount%2Ftransactions"

    // "Don't Starve Together drops earned\n8 / 8": the game's name is the same in every language
    private val TOTAL = Regex("Don.t Starve Together\\D{0,60}(\\d{1,2})\\s*/\\s*(\\d{1,2})")
    private val DAILY = Regex("Don.t Starve Together\\s+(?:Daily Gift Item|Presente Diário)\\s+([^\\n]{8,48}?\\d{4})")
    private val DATES = listOf(
        DateTimeFormatter.ofPattern("EEEE, MMMM d, yyyy", Locale.ENGLISH),
        DateTimeFormatter.ofPattern("EEEE, d 'de' MMMM 'de' yyyy", Locale.forLanguageTag("pt-BR")),
    )

    fun parse(text: String, now: Long = System.currentTimeMillis()): KleiTotal? {
        val (earned, limit) = TOTAL.find(text)?.destructured ?: return null
        val daily = DAILY.find(text)?.groupValues?.get(1)?.let { date ->
            DATES.firstNotNullOfOrNull { runCatching { LocalDate.parse(date.trim(), it) }.getOrNull() }
        }
        return KleiTotal(earned.toInt(), limit.toInt(), now, daily?.atTime(12, 0)?.toInstant(ZoneOffset.UTC)?.toEpochMilli() ?: 0)
    }
}
