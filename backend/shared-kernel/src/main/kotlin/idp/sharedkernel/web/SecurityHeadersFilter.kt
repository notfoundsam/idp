package idp.sharedkernel.web

import jakarta.servlet.FilterChain
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.springframework.core.Ordered
import org.springframework.web.filter.OncePerRequestFilter

private const val ONE_YEAR_SECONDS = 31_536_000
private const val API_PREFIX = "/api/"

private const val CLOSED_POLICY = "default-src 'none'; object-src 'none'; base-uri 'none'; frame-ancestors 'none'"

/**
 * Comes first, so a refusal from any later filter carries the headers too. The API serves no markup, so its policy stays closed. A
 * service that serves pages outside the API, as `ops` does, gives their policy in [pagePolicy].
 */
class SecurityHeadersFilter(
    private val pagePolicy: String = CLOSED_POLICY,
) : OncePerRequestFilter(),
    Ordered {
    override fun getOrder(): Int = Ordered.HIGHEST_PRECEDENCE

    override fun doFilterInternal(
        request: HttpServletRequest,
        response: HttpServletResponse,
        chain: FilterChain,
    ) {
        response.setHeader("Strict-Transport-Security", "max-age=$ONE_YEAR_SECONDS; includeSubDomains")
        response.setHeader("X-Content-Type-Options", "nosniff")
        response.setHeader("Referrer-Policy", "no-referrer")
        val api = request.requestURI.startsWith(API_PREFIX)
        response.setHeader("Content-Security-Policy", if (api) CLOSED_POLICY else pagePolicy)
        if (api) response.setHeader("Cache-Control", "no-store")
        chain.doFilter(request, response)
    }
}
