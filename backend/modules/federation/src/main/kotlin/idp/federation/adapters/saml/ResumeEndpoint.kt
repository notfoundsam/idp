package idp.federation.adapters.saml

import idp.authentication.application.AuthenticationService
import idp.authentication.application.FlowCookie
import idp.authentication.application.SessionCookie
import idp.federation.application.FederationService
import idp.federation.application.ServiceProviderView
import idp.federation.application.SignIn
import idp.sharedkernel.web.ClientIp
import jakarta.servlet.http.HttpServletResponse
import org.springframework.web.bind.annotation.CookieValue
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.RestController
import java.time.Clock
import java.util.UUID

/**
 * Where a login through an SP ends. The browser comes back by an opaque URL, so everything is checked again here: the session, the
 * browser the request was bound to, the demands of the SP against this session, and the assignment. The request is spent before the
 * assignment is asked, so a Response never goes out twice for it. The address is checked again as well: that of a product may have been
 * corrected while the browser was away, and the old one must get no assertion.
 */
@RestController
class ResumeEndpoint(
    private val federation: FederationService,
    private val authentication: AuthenticationService,
    private val clock: Clock = Clock.systemUTC(),
) {
    private val replies = SamlReplies(federation, clock)

    @GetMapping("$RESUME_PATH/{id}")
    fun resume(
        @PathVariable id: UUID,
        @CookieValue(SessionCookie.NAME, required = false) token: String?,
        @CookieValue(FlowCookie.NAME, required = false) browser: String?,
        response: HttpServletResponse,
    ) {
        val session = token?.let(authentication::session) ?: return replies.write(response, replies.failed(LoginFailure.NO_SESSION))
        val pending =
            browser?.let { federation.consumeRequest(id, it) }
                ?: return replies.write(response, replies.failed(LoginFailure.NO_REQUEST, session.userId))

        fun fail(failure: LoginFailure) = replies.write(response, replies.failed(failure, session.userId, pending.spId))
        val request = replies.stored(pending)
        val demands = checkNotNull(Demands.of(request))
        val sp = federation.serviceProvider(pending.spId)
        if (sp == null || !sp.takesAt(pending.acsUrl)) return fail(LoginFailure.SP_CHANGED)
        if (!demands.metBy(session, pending.acceptedAt)) return fail(LoginFailure.DEMANDS_NOT_MET)
        val replyTo = ReplyTo(sp, pending.acsUrl, checkNotNull(request.id), pending.relayState)
        val reference = LoginReference.next()
        val subject =
            when (val signIn = federation.signIn(sp.id, session.userId, ClientIp.currentOrNull()?.address, reference)) {
                is SignIn.Granted -> signIn.subject
                is SignIn.Denied -> {
                    val page =
                        if (demands.passive) {
                            replies.error(replyTo, SamlError.REQUEST_DENIED)
                        } else {
                            SamlPages.denied(sp.id, reference, clock.instant(), signIn.needsEmail)
                        }
                    return replies.write(response, page)
                }
            }
        val issuer = federation.entityId() ?: return fail(LoginFailure.NO_IDENTITY)
        val contextClass = AuthnContextClasses.of(Assurance.of(session.factors), request.requestedAuthnContext)
        val login = Login(issuer, replyTo, subject, session.authenticatedAt, session.expiresAt, contextClass)
        val samlResponse = ResponseBuilder.write(login, federation.signingCredential(), clock.instant())
        replies.write(response, SamlPages.post(replyTo.acsUrl, samlResponse, replyTo.relayState))
    }

    private fun ServiceProviderView.takesAt(acsUrl: String) = acs.any { it.url == acsUrl }
}
