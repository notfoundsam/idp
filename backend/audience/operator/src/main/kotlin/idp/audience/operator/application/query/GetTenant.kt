package idp.audience.operator.application.query

import idp.sharedkernel.bus.MessageHandler
import idp.sharedkernel.bus.Query
import idp.sharedkernel.bus.TransactionScope
import idp.sharedkernel.tenant.Entitlements
import idp.sharedkernel.tenant.Feature
import idp.sharedkernel.tenant.Limit
import idp.sharedkernel.tenant.Plan
import idp.tenancy.application.TenancyNotFound
import idp.tenancy.application.TenancyService
import java.time.Instant
import java.util.UUID

data class GetTenant(
    val id: UUID,
) : Query<TenantResponse> {
    override val transaction = TransactionScope.PLATFORM
}

data class TenantResponse(
    val id: UUID,
    val name: String,
    val status: String,
    val provisioningStep: String?,
    val offboardingAfter: Instant?,
    val plan: Plan,
    val grants: List<Feature>,
    val overrides: Map<Limit, Long>,
    val entitlements: EffectiveEntitlements,
)

/** Every limit is listed, null when unlimited. */
data class EffectiveEntitlements(
    val features: List<Feature>,
    val limits: Map<Limit, Long?>,
)

class GetTenantHandler(
    private val tenancy: TenancyService,
) : MessageHandler<GetTenant, TenantResponse> {
    override val messageType = GetTenant::class

    override fun handle(message: GetTenant): TenantResponse {
        val tenant = tenancy.tenant(message.id) ?: throw TenancyNotFound(message.id)
        val entitlements = tenant.entitlements
        return TenantResponse(
            tenant.id,
            tenant.name,
            tenant.status.name,
            tenant.provisioningStep,
            tenant.offboardingAfter,
            entitlements.plan,
            entitlements.grants.sorted(),
            entitlements.overrides.toSortedMap(),
            entitlements.effective(),
        )
    }

    private fun Entitlements.effective() =
        EffectiveEntitlements(
            Feature.entries.filter(::has),
            Limit.entries.associateWith(::limit),
        )
}
