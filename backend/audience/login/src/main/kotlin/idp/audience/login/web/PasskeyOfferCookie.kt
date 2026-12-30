package idp.audience.login.web

import java.time.Duration
import java.time.Instant

private const val MOST_OFFERS = 2
private val REPEAT_AFTER = Duration.ofDays(30)

/** The longest life a browser grants a cookie. */
private val LIFETIME = Duration.ofDays(400)
private val VALUE = Regex("""([1-$MOST_OFFERS])\.(\d{1,10})""")
private val ATTRIBUTES = "Max-Age=${LIFETIME.seconds}; Path=/; Secure; HttpOnly; SameSite=Strict"

class PasskeyOffer(
    val due: Boolean,
    val cookie: String,
)

/**
 * Counts how often this browser was offered a passkey after a login, and names nobody. A cookie of the server, because a logout
 * erases the storage of the page and Safari keeps a cookie of a script for a week only.
 */
object PasskeyOfferCookie {
    const val NAME = "__Host-passkey-offers"

    /** A value we never issued counts as no offer at all. The cookie goes out either way, which renews its life. */
    fun next(
        value: String?,
        now: Instant,
    ): PasskeyOffer {
        val (count, last) = parse(value) ?: return PasskeyOffer(due = true, issue(1, now))
        val due = count < MOST_OFFERS && now >= last + REPEAT_AFTER
        return if (due) PasskeyOffer(due = true, issue(count + 1, now)) else PasskeyOffer(due = false, issue(count, last))
    }

    private fun parse(value: String?): Pair<Int, Instant>? =
        value?.let(VALUE::matchEntire)?.destructured?.let { (count, last) -> count.toInt() to Instant.ofEpochSecond(last.toLong()) }

    private fun issue(
        count: Int,
        at: Instant,
    ) = "$NAME=$count.${at.epochSecond}; $ATTRIBUTES"
}
