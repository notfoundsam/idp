package idp.federation.adapters.saml

import idp.federation.application.FederationService
import idp.federation.application.PendingRequest
import idp.sharedkernel.tenant.TenantContext
import idp.sharedkernel.web.ClientIp
import jakarta.servlet.http.HttpServletResponse
import org.opensaml.saml.saml2.core.AuthnRequest
import org.slf4j.LoggerFactory
import org.springframework.http.HttpHeaders
import org.springframework.http.MediaType
import java.time.Clock
import java.util.UUID

private val securityEvents = LoggerFactory.getLogger("idp.security")
private val HTML = MediaType("text", "html", Charsets.UTF_8).toString()

/** Why a login ended on the page for a failed one. The user reads none of it, the log of security events and the journal do. */
internal enum class LoginFailure {
    /** Unknown, expired, spent, or begun in another browser. */
    NO_REQUEST,
    NO_SESSION,

    /** The SP is gone, stopped, or moved its ACS while the browser was away. */
    SP_CHANGED,

    /** The session proves less than the SP asked for. */
    DEMANDS_NOT_MET,
    NO_IDENTITY,
}

/** What the SSO and resume endpoints share: how a page leaves, and how an error reaches a checked ACS. */
internal class SamlReplies(
    private val federation: FederationService,
    private val clock: Clock,
) {
    fun error(
        replyTo: ReplyTo,
        error: SamlError,
    ): SamlPage {
        val issuer = federation.entityId() ?: return failed(LoginFailure.NO_IDENTITY)
        val credential = federation.signingCredential()
        val response = StatusResponse.write(issuer, replyTo, error, credential, replyTo.sp.settings.signatureAlgorithm, clock.instant())
        return SamlPages.post(replyTo.acsUrl, response, replyTo.relayState)
    }

    /** The reference on the page leads to the line with the reason, and for a [userId] with a session to a record of the journal. */
    fun failed(
        failure: LoginFailure,
        userId: UUID? = null,
        spId: UUID? = null,
    ): SamlPage {
        val reference = LoginReference.next()
        val tenant = TenantContext.current().tenantId
        securityEvents.info("event=saml.login_failed reason={} reference={} tenant={}", failure, reference, tenant)
        if (userId != null) {
            federation.recordFailedLogin(userId, spId, failure.name.lowercase(), ClientIp.currentOrNull()?.address, reference)
        }
        return SamlPages.failed(reference)
    }

    /** Checked when it was taken, so only the fields are read. */
    fun stored(pending: PendingRequest): AuthnRequest = OpenSaml.unmarshall(OpenSaml.parse(pending.xml).documentElement) as AuthnRequest

    /** Sets the policy itself, so a page with a form replaces the closed default instead of adding a second policy to it. */
    fun write(
        response: HttpServletResponse,
        page: SamlPage,
    ) {
        response.status = page.status
        response.contentType = HTML
        response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store")
        page.location?.let { response.setHeader(HttpHeaders.LOCATION, it) }
        page.csp?.let { response.setHeader("Content-Security-Policy", it) }
        response.writer.write(page.html)
    }
}
