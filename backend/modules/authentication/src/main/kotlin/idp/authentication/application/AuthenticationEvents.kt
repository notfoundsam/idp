package idp.authentication.application

import java.time.Instant

object AuthenticationEvents {
    const val LOGIN_AGGREGATE = "login"

    /** The first refusal by a login budget of the tenant in an hour. `worker` mails its active admins, see [LoginPressureAlert]. */
    const val LOGIN_PRESSURE = "login.pressure"
}

/** [budget] is `known` or `unknown`, [steps] is `navigation`, `credential` or `mail`. [at] is when the budget refused. */
data class LoginPressureAlert(
    val budget: String,
    val steps: String,
    val at: Instant,
)
