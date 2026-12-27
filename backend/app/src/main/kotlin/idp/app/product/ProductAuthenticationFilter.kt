package idp.app.product

import idp.app.web.CsrfFilter
import idp.audience.product.ProductSecurityConfig
import idp.catalog.application.ProductAuthentication
import idp.catalog.application.ProductLogin
import idp.sharedkernel.audit.Actor
import idp.sharedkernel.security.Principal
import idp.sharedkernel.security.SecurityContext
import idp.sharedkernel.tenant.TenantContext
import idp.sharedkernel.throttle.RateDecision
import idp.sharedkernel.throttle.RateLimiter
import idp.sharedkernel.throttle.ThrottleDimension
import idp.sharedkernel.throttle.ThrottleKeys
import idp.sharedkernel.throttle.ThrottleLimit
import jakarta.servlet.FilterChain
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.ObjectProvider
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.web.filter.OncePerRequestFilter
import java.time.Duration

private const val SCHEME = "Bearer "
private const val REFUSED_SCOPE = "product.token_refused"
private const val MILLIS_PER_SECOND = 1000L

/** Nobody guesses a signature. This keeps a flood out of the log of security events. */
private val REFUSED_LIMIT = ThrottleLimit(30, Duration.ofMinutes(1))

private val securityEvents = LoggerFactory.getLogger("idp.security")

/**
 * The only way to `/api/product/`: a token that a product signed for this tenant. It reads no cookie, and `SessionFilter` leaves these
 * paths out, so a session opens nothing here. A refused token names no reason to the caller. It goes to the log and not to the journal
 * of the tenant, which records who did something, and here nobody proved to be anyone.
 */
class ProductAuthenticationFilter(
    private val products: ProductAuthentication,
    private val limiter: ObjectProvider<RateLimiter>,
    private val keys: ObjectProvider<ThrottleKeys>,
) : OncePerRequestFilter() {
    override fun doFilterInternal(
        request: HttpServletRequest,
        response: HttpServletResponse,
        chain: FilterChain,
    ) {
        when (val login = products.authenticate(tokenOf(request), "https://${request.serverName.lowercase()}")) {
            is ProductLogin.Refused -> refuse(response, login.fault)
            is ProductLogin.Accepted ->
                if (login.suspended) {
                    response.status = HttpServletResponse.SC_FORBIDDEN
                    response.contentType = MediaType.APPLICATION_JSON_VALUE
                    response.writer.write("""{"error":"product_not_enabled"}""")
                } else {
                    val principal = Principal(Actor.Product(login.productId), ProductSecurityConfig.PRODUCT)
                    SecurityContext.with(principal) { chain.doFilter(request, response) }
                }
        }
    }

    /** Another scheme or no header is an empty token, which the check refuses like any other that does not hold. */
    private fun tokenOf(request: HttpServletRequest): String =
        request
            .getHeader(HttpHeaders.AUTHORIZATION)
            ?.takeIf { it.startsWith(SCHEME, ignoreCase = true) }
            ?.substring(SCHEME.length)
            ?.trim()
            .orEmpty()

    private fun refuse(
        response: HttpServletResponse,
        fault: String,
    ) {
        val rejected = rejection()
        if (rejected != null) {
            response.status = HttpStatus.TOO_MANY_REQUESTS.value()
            response.setHeader(HttpHeaders.RETRY_AFTER, secondsUp(rejected.retryAfter).toString())
            return
        }
        securityEvents.warn("event=product_token.refused fault={} tenant={}", fault, TenantContext.current().tenantId)
        response.status = HttpServletResponse.SC_UNAUTHORIZED
        response.setHeader(HttpHeaders.WWW_AUTHENTICATE, "Bearer")
    }

    /** Without the beans throttling is off, which only `THROTTLE_ENABLED=false` does. */
    private fun rejection(): RateDecision.Rejected? {
        val limiter = limiter.ifAvailable ?: return null
        val keys = keys.ifAvailable ?: return null
        return limiter.acquire(keys.key(REFUSED_SCOPE, ThrottleDimension.IP), REFUSED_LIMIT) as? RateDecision.Rejected
    }

    private fun secondsUp(duration: Duration): Long = maxOf(1, (duration.toMillis() + MILLIS_PER_SECOND - 1) / MILLIS_PER_SECOND)

    companion object {
        /** Needs the tenant of the request. */
        const val ORDER = CsrfFilter.ORDER + 1
    }
}
