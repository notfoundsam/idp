package idp.ops.security

import idp.operators.application.OperatorsService
import idp.sharedkernel.security.SecurityContext
import jakarta.servlet.FilterChain
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.slf4j.LoggerFactory
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.web.filter.OncePerRequestFilter
import java.time.Clock

private val securityEvents = LoggerFactory.getLogger("idp.security")

/** The calls that start a login or an enrolment, and the logout, which need no session. */
private val WITHOUT_SESSION = setOf("POST /api/session/options", "POST /api/enrolment/options", "DELETE /api/session")

/**
 * Hands the operator of a live session to the bus. Every request asks the operator's row, so a session ends at once when its operator
 * is removed, re-enrolled or loses a passkey, and at its absolute end. Such a session is dropped with 401, and the client logs in again.
 * A page outside the API, the start of a login or an enrolment and the logout go on without it instead, so the browser gets the
 * login or the options at the first try, and a logout answers as it does without a session.
 */
class OperatorPrincipalFilter(
    private val operators: OperatorsService,
    private val clock: Clock,
) : OncePerRequestFilter() {
    override fun doFilterInternal(
        request: HttpServletRequest,
        response: HttpServletResponse,
        chain: FilterChain,
    ) {
        val authentication = SecurityContextHolder.getContext().authentication as? OperatorAuthentication
        when {
            authentication == null -> chain.doFilter(request, response)
            live(authentication) -> SecurityContext.with(authentication.principal) { chain.doFilter(request, response) }
            else -> {
                securityEvents.info("event=ops.session_ended operator={}", authentication.operatorId)
                SecurityContextHolder.clearContext()
                request.getSession(false)?.invalidate()
                if (request.requestURI.startsWith("/api/") && !needsNoSession(request)) {
                    response.status = HttpServletResponse.SC_UNAUTHORIZED
                } else {
                    chain.doFilter(request, response)
                }
            }
        }
    }

    private fun needsNoSession(request: HttpServletRequest): Boolean = "${request.method} ${request.requestURI}" in WITHOUT_SESSION

    private fun live(authentication: OperatorAuthentication): Boolean =
        clock.instant().isBefore(authentication.expiresAt) &&
            operators.sessionValid(authentication.operatorId, authentication.validFrom)
}
