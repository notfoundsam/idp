package idp.app.product

import idp.app.web.BearerRefusals
import idp.app.web.CsrfFilter
import idp.app.web.PRODUCT_API
import idp.app.web.bearerToken
import idp.audience.product.ProductSecurityConfig
import idp.catalog.application.ProductAuthentication
import idp.catalog.application.ProductLogin
import idp.sharedkernel.audit.Actor
import idp.sharedkernel.security.Principal
import idp.sharedkernel.security.SecurityContext
import jakarta.servlet.FilterChain
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.springframework.http.MediaType
import org.springframework.web.filter.OncePerRequestFilter

/** The public keys of the IdP, which a product reads before it can trust anything. */
private const val SIGNING_KEYS = "${PRODUCT_API}keys"

/**
 * The only way to the rest of `/api/product/`: a token that a product signed for this tenant. It reads no cookie, and `SessionFilter` leaves these
 * paths out, so a session opens nothing here.
 */
class ProductAuthenticationFilter(
    private val products: ProductAuthentication,
    private val refusals: BearerRefusals,
) : OncePerRequestFilter() {
    override fun shouldNotFilter(request: HttpServletRequest): Boolean = request.servletPath == SIGNING_KEYS

    override fun doFilterInternal(
        request: HttpServletRequest,
        response: HttpServletResponse,
        chain: FilterChain,
    ) {
        when (val login = products.authenticate(request.bearerToken(), "https://${request.serverName.lowercase()}")) {
            is ProductLogin.Refused -> refusals.refuse(response, login.fault)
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

    companion object {
        /** Needs the tenant of the request. */
        const val ORDER = CsrfFilter.ORDER + 1
    }
}
