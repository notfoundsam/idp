package idp.audience.login.application.query

import idp.federation.application.FederationService
import idp.federation.application.ServiceProviderNotFound
import idp.identity.application.IdentityService
import idp.sharedkernel.audit.Actor
import idp.sharedkernel.bus.MessageHandler
import idp.sharedkernel.bus.Query
import idp.sharedkernel.security.SecurityContext
import java.net.URI
import java.util.UUID

/** Not a data class: `toString` must not print the login. */
class RefusedLogin(
    val application: String,
    val applicationUrl: String,
    val login: String,
)

/** Names no user: the page tells whoever is signed in who they are. */
class GetRefusedLogin(
    val spId: UUID,
) : Query<RefusedLogin>

class GetRefusedLoginHandler(
    private val identity: IdentityService,
    private val federation: FederationService,
) : MessageHandler<GetRefusedLogin, RefusedLogin> {
    override val messageType = GetRefusedLogin::class

    override fun handle(message: GetRefusedLogin): RefusedLogin {
        val actor = checkNotNull(SecurityContext.currentOrNull()).actor as Actor.User
        val sp = federation.serviceProvider(message.spId) ?: throw ServiceProviderNotFound(message.spId)
        val acs = sp.acs.firstOrNull { it.isDefault } ?: sp.acs.first()
        return RefusedLogin(sp.name, originOf(acs.url), checkNotNull(identity.loginsOf(actor.id)).shown)
    }

    /** SAML names no home page, and the ACS answers nothing but a Response, so the way back is the host it is on. */
    private fun originOf(url: String): String = URI(url).let { URI(it.scheme, null, it.host, it.port, "/", null, null).toString() }
}
