package idp.app.web

import idp.sharedkernel.tenant.TenantContext
import idp.sharedkernel.throttle.RateDecision
import idp.sharedkernel.throttle.RateLimiter
import idp.sharedkernel.throttle.ThrottleBudget
import idp.sharedkernel.throttle.ThrottleDimension
import idp.sharedkernel.throttle.ThrottleKeys
import idp.sharedkernel.throttle.ThrottleLimit
import idp.sharedkernel.throttle.ThrottleRule
import jakarta.servlet.FilterChain
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.ObjectProvider
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpStatus
import org.springframework.web.filter.OncePerRequestFilter
import java.time.Duration

private const val METADATA_PATH = "/saml/metadata"
private val SAME_SITE_LEGS = listOf("/saml/sso/", "/saml/resume/")
private const val SSO_SCOPE = "saml.sso"
private const val METADATA_SCOPE = "saml.metadata"
private const val MILLIS_PER_SECOND = 1000L

private val MINUTE: Duration = Duration.ofMinutes(1)

private val securityEvents = LoggerFactory.getLogger("idp.security")

/**
 * A login through an SP takes a few requests here, and a person may come back a few times in a minute. Like starting a flow. These
 * guard the entry `/saml/sso`, which stays per address: an SP posts to it cross-site, and such a request carries no `Strict` cookie,
 * so no device is known there. The tenant rule has no budget for the same reason.
 */
val SSO_RULES =
    listOf(
        ThrottleRule(ThrottleLimit(30, MINUTE), ThrottleDimension.IP),
        ThrottleRule(ThrottleLimit(6_000, MINUTE), ThrottleDimension.TENANT),
    )

/**
 * `/saml/sso/{id}` and `/saml/resume/{id}` are navigations of this origin and carry the device cookie, so a known device counts by
 * itself there, and an office behind one address is not limited by it. They share the buckets of the entry.
 */
val SAME_SITE_RULES =
    SSO_RULES.map { if (it.dimension == ThrottleDimension.IP) it.copy(dimension = ThrottleDimension.DEVICE_OR_IP) else it }

/** SPs fetch metadata on a schedule, and it costs a read. No tenant bucket, so nobody can keep the SPs of a tenant from it. */
val METADATA_RULES = listOf(ThrottleRule(ThrottleLimit(120, MINUTE), ThrottleDimension.IP))

/**
 * SAML does not pass the bus, so its limits stand here, on the same port. Without the beans throttling is off, which only
 * `THROTTLE_ENABLED=false` does. A refusal goes to the log of security events like one of the bus.
 */
class SamlThrottleFilter(
    private val limiter: ObjectProvider<RateLimiter>,
    private val keys: ObjectProvider<ThrottleKeys>,
    private val ssoRules: List<ThrottleRule> = SSO_RULES,
    private val metadataRules: List<ThrottleRule> = METADATA_RULES,
    private val sameSiteRules: List<ThrottleRule> = SAME_SITE_RULES,
) : OncePerRequestFilter() {
    override fun doFilterInternal(
        request: HttpServletRequest,
        response: HttpServletResponse,
        chain: FilterChain,
    ) {
        val limiter = limiter.ifAvailable
        val keys = keys.ifAvailable
        if (limiter == null || keys == null) return chain.doFilter(request, response)
        val path = request.requestURI
        val metadata = path == METADATA_PATH
        val scope = if (metadata) METADATA_SCOPE else SSO_SCOPE
        val rules =
            when {
                metadata -> metadataRules
                SAME_SITE_LEGS.any(path::startsWith) -> sameSiteRules
                else -> ssoRules
            }
        rules.forEach { rule ->
            val decision = limiter.acquire(keys.key(scope, rule.dimension), rule.limit)
            if (decision is RateDecision.Rejected) {
                securityEvents.warn(
                    "event=throttle.rejected message={} dimension={} budget={} tenant={}",
                    scope,
                    rule.dimension,
                    ThrottleBudget.NONE,
                    TenantContext.current().tenantId,
                )
                response.status = HttpStatus.TOO_MANY_REQUESTS.value()
                response.setHeader(HttpHeaders.RETRY_AFTER, secondsUp(decision.retryAfter).toString())
                return
            }
        }
        chain.doFilter(request, response)
    }

    private fun secondsUp(duration: Duration): Long = (duration.toMillis() + MILLIS_PER_SECOND - 1) / MILLIS_PER_SECOND

    companion object {
        /** Needs the tenant and the device of the request. */
        const val ORDER = DeviceFilter.ORDER + 1
    }
}
