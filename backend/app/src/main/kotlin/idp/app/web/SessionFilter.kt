package idp.app.web

import idp.authentication.application.AuthenticationService
import idp.authentication.application.SessionCookie
import idp.sharedkernel.security.SecurityContext
import jakarta.servlet.FilterChain
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.springframework.web.filter.OncePerRequestFilter

const val PRODUCT_API = "/api/product/"
const val SCIM_API = "/api/scim/"

private val WITHOUT_SESSION = listOf(PRODUCT_API, SCIM_API)

/** A dead session is no error: the request goes on as anonymous, and the bus decides whether that is enough. */

class SessionFilter(
    private val authentication: AuthenticationService,
) : OncePerRequestFilter() {
    /**
     * A product and a directory prove themselves by tokens of their own, see `ProductAuthenticationFilter` and `ScimAuthenticationFilter`. The path is the one Tomcat matched, so no other
     * spelling of it gets a session.
     */
    override fun shouldNotFilter(request: HttpServletRequest): Boolean = WITHOUT_SESSION.any(request.servletPath::startsWith)

    override fun doFilterInternal(
        request: HttpServletRequest,
        response: HttpServletResponse,
        chain: FilterChain,
    ) {
        val token = request.cookies?.firstOrNull { it.name == SessionCookie.NAME }?.value
        val principal = token?.let(authentication::resolveSession)
        if (principal == null) {
            chain.doFilter(request, response)
        } else {
            SecurityContext.with(principal) { chain.doFilter(request, response) }
        }
    }

    companion object {
        /** Needs the tenant of the request. */
        const val ORDER = TenantFilter.ORDER + 1
    }
}
