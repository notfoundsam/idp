package idp.outbound.application

/** Why the service, or one account in it, is not as the IdP wants it. A name says all that is kept of an answer. */
enum class ProvisioningProblem(
    /** Whether trying the same again can end otherwise. The rest waits for a change of the user, for the night or for an admin. */
    internal val passes: Boolean = true,
) {
    /** No connection, no such name, or no whole answer in time and within the size limit. */
    UNREACHABLE,
    TLS,

    /** The address lies in a network that no service of a customer is in. */
    NOT_ALLOWED,
    UNAUTHORIZED,
    NOT_FOUND,
    THROTTLED,
    SERVER_ERROR,

    /** The answer is none a SCIM service gives. */
    NOT_SCIM,

    /** The service understood and said no. */
    REFUSED(passes = false),

    /** The service says the account is there and does not find it by its name. */
    CONFLICT(passes = false),

    /** A service of the customer knows an account by the email, and the user has none. The service was not even asked. */
    NO_EMAIL(passes = false),

    /** The service deletes nobody, so the account of an erased user is deactivated alone. */
    NOT_DELETED(passes = false),
}
