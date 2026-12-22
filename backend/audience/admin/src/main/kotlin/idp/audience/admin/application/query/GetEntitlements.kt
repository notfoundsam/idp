package idp.audience.admin.application.query

import idp.identity.application.IdentityService
import idp.sharedkernel.bus.MessageHandler
import idp.sharedkernel.bus.Query
import idp.sharedkernel.tenant.Feature
import idp.sharedkernel.tenant.Limit
import idp.sharedkernel.tenant.Plan
import idp.sharedkernel.tenant.TenantContext
import java.net.URI
import java.net.URISyntaxException

class GetEntitlements : Query<EntitlementsResponse>

/** Every limit is listed, null when unlimited, and [usage] says how much of each is taken. */
data class EntitlementsResponse(
    val plan: Plan,
    val features: List<Feature>,
    val limits: Map<Limit, Long?>,
    val usage: Map<Limit, Long>,
    val salesContact: String?,
)

/** The console puts the link into an href, so a scheme that runs script or leaves TLS stops the start instead. */
fun salesContactOf(configured: String): String? {
    if (configured.isBlank()) return null
    val link =
        try {
            URI(configured)
        } catch (_: URISyntaxException) {
            null
        }
    val valid =
        when (link?.scheme) {
            "https" -> !link.host.isNullOrEmpty()
            "mailto" -> !link.schemeSpecificPart.isNullOrBlank()
            else -> false
        }
    require(valid) { "idp.sales-contact must be an https: or mailto: link, or blank for none: $configured" }
    return configured
}

class GetEntitlementsHandler(
    private val identity: IdentityService,
    private val salesContact: String?,
) : MessageHandler<GetEntitlements, EntitlementsResponse> {
    override val messageType = GetEntitlements::class

    override fun handle(message: GetEntitlements): EntitlementsResponse {
        val entitlements = checkNotNull(TenantContext.current().entitlements) { "The tenant filter binds the entitlements" }
        return EntitlementsResponse(
            entitlements.plan,
            entitlements.features,
            entitlements.limits,
            mapOf(Limit.MAX_USERS to identity.invitedOrActiveCount()),
            salesContact,
        )
    }
}
