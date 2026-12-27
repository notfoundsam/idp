package idp.app.web

import idp.sharedkernel.tenant.TenantContext
import idp.sharedkernel.throttle.RateDecision
import idp.sharedkernel.throttle.RateLimiter
import idp.sharedkernel.throttle.ThrottleDimension
import idp.sharedkernel.throttle.ThrottleKeys
import idp.sharedkernel.throttle.ThrottleLimit
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.ObjectProvider
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpStatus
import java.time.Duration

private const val SCHEME = "Bearer "
private const val MILLIS_PER_SECOND = 1000L

/** Nobody guesses a signature or 256 random bits. This keeps a flood out of the log of security events. */
private val REFUSED_LIMIT = ThrottleLimit(30, Duration.ofMinutes(1))

private val securityEvents = LoggerFactory.getLogger("idp.security")

/** Another scheme or no header is an empty token, which the check refuses like any other that does not hold. */
fun HttpServletRequest.bearerToken(): String =
    getHeader(HttpHeaders.AUTHORIZATION)
        ?.takeIf { it.startsWith(SCHEME, ignoreCase = true) }
        ?.substring(SCHEME.length)
        ?.trim()
        .orEmpty()

/**
 * What a caller without a browser gets for a token that does not hold: `401` without a reason, and `429` once its address sent many. The
 * reason goes to the log and not to the journal of the tenant, which records who did something, and here nobody proved to be anyone.
 * [kind] names the token in the log and its bucket.
 */
class BearerRefusals(
    private val kind: String,
    private val limiter: ObjectProvider<RateLimiter>,
    private val keys: ObjectProvider<ThrottleKeys>,
) {
    /** Answers the status it set, so the caller may write a body for it. */
    fun refuse(
        response: HttpServletResponse,
        fault: String,
    ): HttpStatus {
        val rejected = rejection()
        val status = if (rejected == null) HttpStatus.UNAUTHORIZED else HttpStatus.TOO_MANY_REQUESTS
        response.status = status.value()
        if (rejected == null) {
            securityEvents.warn("event={}_token.refused fault={} tenant={}", kind, fault, TenantContext.current().tenantId)
            response.setHeader(HttpHeaders.WWW_AUTHENTICATE, "Bearer")
        } else {
            response.setHeader(HttpHeaders.RETRY_AFTER, secondsUp(rejected.retryAfter).toString())
        }
        return status
    }

    /** Without the beans throttling is off, which only `THROTTLE_ENABLED=false` does. */
    private fun rejection(): RateDecision.Rejected? {
        val limiter = limiter.ifAvailable ?: return null
        val keys = keys.ifAvailable ?: return null
        return limiter.acquire(keys.key("$kind.token_refused", ThrottleDimension.IP), REFUSED_LIMIT) as? RateDecision.Rejected
    }

    private fun secondsUp(duration: Duration): Long = maxOf(1, (duration.toMillis() + MILLIS_PER_SECOND - 1) / MILLIS_PER_SECOND)
}
