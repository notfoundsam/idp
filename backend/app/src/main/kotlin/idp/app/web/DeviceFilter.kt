package idp.app.web

import idp.authentication.application.DeviceCookie
import idp.sharedkernel.web.DeviceContext
import jakarta.servlet.FilterChain
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.springframework.web.filter.OncePerRequestFilter

/** A value we never issued is no error: the browser counts as an unknown device, as one without the cookie does. */
class DeviceFilter(
    private val lookups: DeviceLookups,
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
                DeviceContext(token, hash, lookups::trustedUsers)
            }
        DeviceContext.with(device) { chain.doFilter(request, response) }
    }

    companion object {
        /** Needs the tenant of the request. It reads nothing of the session, and follows it only to keep one chain. */
        const val ORDER = SessionFilter.ORDER + 1
    }
}
