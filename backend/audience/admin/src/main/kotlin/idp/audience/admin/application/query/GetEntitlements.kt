package idp.audience.admin.application.query

import idp.identity.application.IdentityService
import idp.sharedkernel.bus.MessageHandler
import idp.sharedkernel.bus.Query
import idp.sharedkernel.tenant.Entitlements
import idp.sharedkernel.tenant.Feature
import idp.sharedkernel.tenant.Limit
import idp.sharedkernel.tenant.Plan
import idp.sharedkernel.tenant.TenantContext

class GetEntitlements : Query<EntitlementsView>

/** Every limit is listed, null when unlimited, and [usage] says how much of each is taken. */
data class EntitlementsView(
    val plan: Plan,
    val features: List<Feature>,
    val limits: Map<Limit, Long?>,
    val usage: Map<Limit, Long>,
)

class GetEntitlementsHandler(
    private val identity: IdentityService,
) : MessageHandler<GetEntitlements, EntitlementsView> {
    override val messageType = GetEntitlements::class

    override fun handle(message: GetEntitlements): EntitlementsView {
        val entitlements = TenantContext.current().entitlements ?: Entitlements.DEFAULT
        return EntitlementsView(
            entitlements.plan,
            Feature.entries.filter(entitlements::has),
            Limit.entries.associateWith(entitlements::limit),
            mapOf(Limit.MAX_USERS to identity.invitedOrActiveCount().toLong()),
        )
    }
}
