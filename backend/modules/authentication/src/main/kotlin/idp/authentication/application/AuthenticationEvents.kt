package idp.authentication.application

import java.time.Instant

object AuthenticationEvents {
    const val LOGIN_AGGREGATE = "login"

    /** The first refusal by a login budget of the tenant in an hour. `worker` mails its active admins, see [LoginPressureAlert]. */
    const val LOGIN_PRESSURE = "login.pressure"
}

/** [at] is when the budget refused. The enums are its own, because `worker` never sees the throttle. */
data class LoginPressureAlert(
    val budget: Budget,
    val steps: Steps,
    val at: Instant,
) {
    enum class Budget {
        KNOWN,
        UNKNOWN,
        ;

        /** The form in log fields, the same as the throttle's. */
        val wire: String get() = name.lowercase()
    }

    enum class Steps {
        NAVIGATION,
        CREDENTIAL,
        MAIL,
        ;

        /** The form in log fields, the same as the throttle's. */
        val wire: String get() = name.lowercase()
    }
}
