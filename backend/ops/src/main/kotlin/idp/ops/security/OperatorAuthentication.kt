package idp.ops.security

import idp.audience.operator.OperatorSecurityConfig
import idp.sharedkernel.audit.Actor
import idp.sharedkernel.security.Principal
import org.springframework.security.authentication.AbstractAuthenticationToken
import java.time.Instant
import java.util.UUID

/**
 * A session of `ops` lives in the HTTP session. [authenticatedAt] is the last passkey login in it, which a step-up refreshes, and
 * [expiresAt] the absolute end set by the first one, which nothing moves. [validFrom] is what the operator's row is asked about on
 * every request: the login, or the moment after the operator ended every session from this one and kept it.
 */
class OperatorAuthentication(
    val operatorId: UUID,
    val displayName: String,
    val authenticatedAt: Instant,
    val expiresAt: Instant,
    val validFrom: Instant = authenticatedAt,
) : AbstractAuthenticationToken(emptyList()) {
    init {
        isAuthenticated = true
    }

    val principal: Principal =
        Principal(Actor.Operator(operatorId.toString()), OperatorSecurityConfig.OPERATOR, authenticatedAt, validFrom = validFrom)

    override fun getCredentials(): Any? = null

    override fun getPrincipal(): Any = principal

    override fun getName(): String = operatorId.toString()
}
