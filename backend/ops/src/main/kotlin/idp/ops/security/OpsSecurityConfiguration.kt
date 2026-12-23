package idp.ops.security

import idp.operators.application.OperatorsService
import idp.operators.application.OpsHost
import idp.sharedkernel.observability.UnexpectedErrorFilter
import idp.sharedkernel.web.RequestSizeFilter
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.springframework.beans.factory.annotation.Value
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication
import org.springframework.boot.web.servlet.FilterRegistrationBean
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.security.config.annotation.web.builders.HttpSecurity
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.security.web.SecurityFilterChain
import org.springframework.security.web.access.intercept.AuthorizationFilter
import java.time.Clock

private const val MAX_REQUEST_BYTES = 64L * 1024
private val SAFE_METHODS = setOf("GET", "HEAD", "OPTIONS", "TRACE")

/**
 * Spring Security keeps the session and checks CSRF, nothing more: the controllers log in through [OpsSessions], and authorization
 * stays with the bus.
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnWebApplication
class OpsSecurityConfiguration {
    @Bean
    fun opsHostFilter(
        @Value("\${idp.tenants.base-domain}") baseDomain: String,
    ) = OpsHostFilter(OpsHost.of(baseDomain))

    /** A passkey response is a few KiB and the API takes small JSON, so anything larger stops before Tomcat reads it. */
    @Bean
    fun requestSizeFilter() = FilterRegistrationBean(RequestSizeFilter(MAX_REQUEST_BYTES)).apply { order = UnexpectedErrorFilter.ORDER + 2 }

    @Bean
    fun operatorSessions(clock: Clock) = OpsSessions(clock)

    @Bean
    fun opsFilterChain(
        http: HttpSecurity,
        sessions: OpsSessions,
        operators: OperatorsService,
        clock: Clock,
    ): SecurityFilterChain {
        http
            .authorizeHttpRequests { it.anyRequest().permitAll() }
            .securityContext { it.securityContextRepository(sessions.contexts) }
            .csrf { it.spa().csrfTokenRepository(sessions.csrf).requireCsrfProtectionMatcher(::needsCsrfToken) }
            .exceptionHandling {
                it.authenticationEntryPoint { _, response, _ -> response.status = HttpServletResponse.SC_UNAUTHORIZED }
                it.accessDeniedHandler { _, response, _ -> response.status = HttpServletResponse.SC_FORBIDDEN }
            }.addFilterAfter(OperatorPrincipalFilter(operators, clock), AuthorizationFilter::class.java)
        return http.build()
    }

    /**
     * As in `app`, only a live session has something to lose to a forged request. A login cannot be forced on a browser either: it
     * answers a challenge kept in that browser's session, whose cookie is `SameSite=Strict`.
     */
    private fun needsCsrfToken(request: HttpServletRequest): Boolean =
        request.method !in SAFE_METHODS && SecurityContextHolder.getContext().authentication is OperatorAuthentication
}
