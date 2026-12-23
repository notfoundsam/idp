package idp.ops.security

import idp.sharedkernel.observability.UnexpectedErrorFilter
import jakarta.servlet.FilterChain
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.springframework.core.Ordered
import org.springframework.web.filter.OncePerRequestFilter

/**
 * `ops` answers on its own host only. The session cookie belongs to it, and so does every operator passkey, whose relying party is the
 * host a request came to: through any other name of the same service, such as the address of the load balancer, a passkey would be
 * offered for the wrong party or a session started that the browser never sends back where it should.
 */
class OpsHostFilter(
    private val host: String,
) : OncePerRequestFilter(),
    Ordered {
    /** After the headers and the client address, before Spring Security. */
    override fun getOrder(): Int = UnexpectedErrorFilter.ORDER + 1

    override fun doFilterInternal(
        request: HttpServletRequest,
        response: HttpServletResponse,
        chain: FilterChain,
    ) {
        if (request.serverName.equals(host, ignoreCase = true)) {
            chain.doFilter(request, response)
        } else {
            response.status = HttpServletResponse.SC_NOT_FOUND
        }
    }
}
