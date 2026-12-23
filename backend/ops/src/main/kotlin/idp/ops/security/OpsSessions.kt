package idp.ops.security

import idp.audience.operator.web.OperatorSessions
import idp.operators.application.LoggedInOperator
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.security.web.context.DelegatingSecurityContextRepository
import org.springframework.security.web.context.HttpSessionSecurityContextRepository
import org.springframework.security.web.context.RequestAttributeSecurityContextRepository
import org.springframework.security.web.csrf.CookieCsrfTokenRepository
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.temporal.ChronoUnit

private const val CHALLENGE = "idp.ops.challenge"
private val CHALLENGE_LIFETIME: Duration = Duration.ofMinutes(5)
private val ABSOLUTE_LIFETIME: Duration = Duration.ofHours(12)

private class KeptChallenge(
    val challenge: ByteArray,
    val expiresAt: Instant,
)

/**
 * The operator of a session is an [OperatorAuthentication] in the security context of the HTTP session, which Spring Security loads
 * on every request. A login always moves to a new session id, so an id seen before it opens nothing after it, and gets a new CSRF
 * token.
 */
class OpsSessions(
    private val clock: Clock,
) : OperatorSessions {
    val contexts = DelegatingSecurityContextRepository(RequestAttributeSecurityContextRepository(), HttpSessionSecurityContextRepository())

    /** Named as in `app`, and under `__Host-`, so no other host below the domain can plant a token of its own. */
    val csrf: CookieCsrfTokenRepository =
        CookieCsrfTokenRepository.withHttpOnlyFalse().apply {
            setCookieName("__Host-csrf")
            setHeaderName("X-CSRF-Token")
            setCookieCustomizer { it.secure(true).path("/") }
        }

    override fun keepChallenge(
        request: HttpServletRequest,
        challenge: ByteArray,
    ) {
        request.getSession(true).setAttribute(CHALLENGE, KeptChallenge(challenge, clock.instant().plus(CHALLENGE_LIFETIME)))
    }

    override fun takeChallenge(request: HttpServletRequest): ByteArray? {
        val session = request.getSession(false) ?: return null
        val kept = session.getAttribute(CHALLENGE) as? KeptChallenge
        session.removeAttribute(CHALLENGE)
        return kept?.takeIf { clock.instant().isBefore(it.expiresAt) }?.challenge
    }

    /** Another operator's login in the same browser starts over in a new session, so nothing of the first one carries over. */
    override fun start(
        request: HttpServletRequest,
        response: HttpServletResponse,
        operator: LoggedInOperator,
    ) {
        val held = authenticationOf()
        val continued = held?.operatorId == operator.id
        if (continued) {
            request.changeSessionId()
        } else {
            request.getSession(false)?.invalidate()
            request.getSession(true)
        }
        val expiresAt = if (continued) held.expiresAt else operator.authenticatedAt.plus(ABSOLUTE_LIFETIME)
        keep(OperatorAuthentication(operator.id, operator.displayName, operator.authenticatedAt, expiresAt), request, response)
    }

    /**
     * The operator's row takes a session that started after its end of sessions, so this one counts from a microsecond later. One that
     * another request dropped meanwhile stays dropped, since the request cannot tell that end from a logout or another operator's login.
     */
    override fun continueAfter(
        request: HttpServletRequest,
        response: HttpServletResponse,
        endedAt: Instant,
    ) {
        val held = authenticationOf() ?: return
        try {
            request.changeSessionId()
        } catch (_: IllegalStateException) {
            end(request, response)
            return
        }
        val validFrom = endedAt.plus(1, ChronoUnit.MICROS)
        keep(OperatorAuthentication(held.operatorId, held.displayName, held.authenticatedAt, held.expiresAt, validFrom), request, response)
    }

    override fun current(request: HttpServletRequest): LoggedInOperator? =
        authenticationOf()?.let { LoggedInOperator(it.operatorId, it.displayName, it.authenticatedAt) }

    override fun end(
        request: HttpServletRequest,
        response: HttpServletResponse,
    ) {
        SecurityContextHolder.clearContext()
        request.getSession(false)?.invalidate()
        csrf.saveToken(null, request, response)
    }

    private fun keep(
        authentication: OperatorAuthentication,
        request: HttpServletRequest,
        response: HttpServletResponse,
    ) {
        val context = SecurityContextHolder.createEmptyContext().apply { this.authentication = authentication }
        SecurityContextHolder.setContext(context)
        contexts.saveContext(context, request, response)
        csrf.saveToken(csrf.generateToken(request), request, response)
    }

    private fun authenticationOf(): OperatorAuthentication? = SecurityContextHolder.getContext().authentication as? OperatorAuthentication
}
