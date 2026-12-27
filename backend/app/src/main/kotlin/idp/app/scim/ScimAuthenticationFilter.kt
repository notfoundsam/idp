package idp.app.scim

import idp.app.web.BearerRefusals
import idp.app.web.CsrfFilter
import idp.app.web.bearerToken
import idp.audience.scim.ScimSecurityConfig
import idp.audience.scim.web.SCIM_JSON
import idp.audience.scim.web.scimError
import idp.identity.application.DirectoryTokenService
import idp.sharedkernel.audit.Actor
import idp.sharedkernel.security.Principal
import idp.sharedkernel.security.SecurityContext
import idp.sharedkernel.tenant.Feature
import idp.sharedkernel.tenant.TenantContext
import jakarta.servlet.FilterChain
import jakarta.servlet.ReadListener
import jakarta.servlet.ServletInputStream
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletRequestWrapper
import jakarta.servlet.http.HttpServletResponse
import org.springframework.http.HttpStatus
import org.springframework.util.unit.DataSize
import org.springframework.web.filter.OncePerRequestFilter
import tools.jackson.databind.json.JsonMapper
import java.io.BufferedReader
import java.io.ByteArrayInputStream

private const val NO_TOKEN = "no_token"
private const val UNKNOWN_TOKEN = "unknown"

private val json = JsonMapper()

/**
 * The only way to `/api/scim/`: a token that an admin of this tenant created. It reads no cookie, and `SessionFilter` leaves these paths
 * out. The plan is asked here, before the bus: a directory goes on after a downgrade, and a refusal by the bus is a line in the journal
 * for each user of each sync. The body is read here too and only for a caller with a token, because a whole group is larger than
 * `RequestSizeFilter` lets in, and may come in chunks without a length.
 */
class ScimAuthenticationFilter(
    private val tokens: DirectoryTokenService,
    private val refusals: BearerRefusals,
    private val maxBody: DataSize,
) : OncePerRequestFilter() {
    override fun doFilterInternal(
        request: HttpServletRequest,
        response: HttpServletResponse,
        chain: FilterChain,
    ) {
        val value = request.bearerToken()
        val token = tokens.authenticate(value)
        if (token == null) {
            val status = refusals.refuse(response, if (value.isEmpty()) NO_TOKEN else UNKNOWN_TOKEN)
            return answer(response, status, "The token does not hold")
        }
        if (TenantContext.current().entitlements?.has(Feature.DIRECTORY_IMPORT) != true) {
            return answer(response, HttpStatus.FORBIDDEN, "The plan of the tenant does not include a directory")
        }
        val limit = maxBody.toBytes().toInt()
        val body = request.inputStream.readNBytes(limit + 1)
        if (body.size > limit) return answer(response, HttpStatus.CONTENT_TOO_LARGE, "The body is over ${maxBody.toKilobytes()} KiB")
        val principal = Principal(Actor.Directory(token), ScimSecurityConfig.DIRECTORY)
        SecurityContext.with(principal) { chain.doFilter(ReadRequest(request, body), response) }
    }

    private fun answer(
        response: HttpServletResponse,
        status: HttpStatus,
        detail: String,
    ) {
        response.status = status.value()
        response.contentType = SCIM_JSON
        response.outputStream.write(json.writeValueAsBytes(scimError(status.value(), detail)))
    }

    companion object {
        /** Needs the tenant of the request. */
        const val ORDER = CsrfFilter.ORDER + 1
    }
}

/** The request with its [body] read already. */
private class ReadRequest(
    request: HttpServletRequest,
    private val body: ByteArray,
) : HttpServletRequestWrapper(request) {
    override fun getInputStream(): ServletInputStream {
        val bytes = ByteArrayInputStream(body)
        return object : ServletInputStream() {
            override fun read(): Int = bytes.read()

            override fun read(
                target: ByteArray,
                offset: Int,
                length: Int,
            ): Int = bytes.read(target, offset, length)

            override fun isFinished(): Boolean = bytes.available() == 0

            override fun isReady(): Boolean = true

            override fun setReadListener(listener: ReadListener) = throw UnsupportedOperationException("The body is read already")
        }
    }

    override fun getReader(): BufferedReader = inputStream.bufferedReader()
}
