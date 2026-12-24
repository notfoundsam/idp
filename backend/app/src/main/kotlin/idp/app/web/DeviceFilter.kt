package idp.app.web

import idp.authentication.application.AuthenticationService
import idp.authentication.application.DeviceCookie
import idp.sharedkernel.web.DeviceContext
import jakarta.servlet.FilterChain
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.springframework.web.filter.OncePerRequestFilter

/** A value we never issued is no error: the browser counts as an unknown device, as one without the cookie does. */
class DeviceFilter(
    private val authentication: AuthenticationService,
) : OncePerRequestFilter() {
    override fun doFilterInternal(
        request: HttpServletRequest,
        response: HttpServletResponse,
        chain: FilterChain,
    ) {
        val token = request.cookies?.firstOrNull { it.name == DeviceCookie.NAME }?.value
        val hash = token?.let(DeviceCookie::hash)
        val device =
            if (hash == null) {
                DeviceContext.UNKNOWN
            } else {
                DeviceContext(token, hash) { authentication.devices(it).map { row -> row.userId }.toSet() }
            }
        DeviceContext.with(device) { chain.doFilter(request, response) }
    }

    companion object {
        /** Needs the tenant of the request, and nothing of the session. */
        const val ORDER = SessionFilter.ORDER + 1
    }
}
