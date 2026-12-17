package idp.audience.admin.application.query

import idp.identity.application.IdentityService
import idp.sharedkernel.bus.MessageHandler
import idp.sharedkernel.bus.Query
import idp.sharedkernel.tenant.Feature
import idp.sharedkernel.tenant.Limit
import idp.sharedkernel.tenant.Plan
import idp.sharedkernel.tenant.TenantContext

class GetEntitlements : Query<EntitlementsResponse>

/** Every limit is listed, null when unlimited, and [usage] says how much of each is taken. */
data class EntitlementsResponse(
    val plan: Plan,
    val features: List<Feature>,
    val limits: Map<Limit, Long?>,
    val usage: Map<Limit, Long>,
)

class GetEntitlementsHandler(
    private val identity: IdentityService,
) : MessageHandler<GetEntitlements, EntitlementsResponse> {
    override val messageType = GetEntitlements::class

    override fun handle(message: GetEntitlements): EntitlementsResponse {
        val entitlements = checkNotNull(TenantContext.current().entitlements) { "The tenant filter binds the entitlements" }
        return EntitlementsResponse(
            entitlements.plan,
            entitlements.features,
            entitlements.limits,
            mapOf(Limit.MAX_USERS to identity.invitedOrActiveCount()),
        )
    }
}
