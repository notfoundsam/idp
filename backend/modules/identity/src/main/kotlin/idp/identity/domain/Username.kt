package idp.identity.domain

import idp.sharedkernel.domain.DomainRuleViolation
import java.text.Normalizer

private val SHAPE = Regex("[A-Za-z0-9][A-Za-z0-9._-]{0,63}")

class InvalidUsername :
    DomainRuleViolation("A username has 1 to 64 letters, digits, dots, hyphens and underscores and starts with a letter or digit")

/** Two logins at once could belong to two users, and a caller that only names somebody must not join them. */
class OneLoginExpected : DomainRuleViolation("A product names a user by an email or a username, not by both")

class LoginRequired : DomainRuleViolation("A user signs in with an email, a username or both")

/** Has no `@`, so it is never taken for an address, and only ASCII, so no two of them look alike. */
internal class Username private constructor(
    val value: String,
) {
    /** Logs and exception messages print objects, and a username must not reach them. */
    override fun toString(): String = "${value.first()}***"

    companion object {
        fun of(raw: String): Username {
            val value = Normalizer.normalize(raw, Normalizer.Form.NFKC).trim()
            if (!SHAPE.matches(value)) throw InvalidUsername()
            return Username(value)
        }
    }
}

internal class Logins(
    val email: Email?,
    val username: Username? = null,
) {
    init {
        if (email == null && username == null) throw LoginRequired()
    }
}

/** An email or a username as the database keeps it: the index finds the user, the ciphertext tells the spelling. */
internal class SealedLogin(
    val index: ByteArray,
    val ciphertext: ByteArray,
)
