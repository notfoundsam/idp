package idp.audience.operator.application.query

import idp.catalog.application.CatalogService
import idp.sharedkernel.bus.MessageHandler
import idp.sharedkernel.bus.Query
import idp.sharedkernel.bus.TransactionScope
import idp.sharedkernel.tenant.Feature
import idp.sharedkernel.tenant.Limit
import idp.sharedkernel.tenant.Plan
import idp.sharedkernel.tenant.TenantStatus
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
    val address: String?,
    val status: TenantStatus,
    val provisioningStep: String?,
    val offboardingAfter: Instant?,
    val plan: Plan,
    val grants: List<Feature>,
    val overrides: Map<Limit, Long>,
    val entitlements: EffectiveEntitlements,
    val products: List<TenantProductResponse>,
)

/**
 * [state] is `PENDING` until `worker` brought the Service Provider of the product to the tenant, and `CONFLICT` while the tenant has one
 * of its own under the same entity ID. A [suspended] product is stopped for every tenant.
 */
data class TenantProductResponse(
    val id: UUID,
    val name: String,
    val state: String,
    val suspended: Boolean,
)

/** Every limit is listed, null when unlimited. */
data class EffectiveEntitlements(
    val features: List<Feature>,
    val limits: Map<Limit, Long?>,
)

class GetTenantHandler(
    private val tenancy: TenancyService,
    private val catalog: CatalogService,
) : MessageHandler<GetTenant, TenantResponse> {
    override val messageType = GetTenant::class

    override fun handle(message: GetTenant): TenantResponse {
        val tenant = tenancy.tenant(message.id) ?: throw TenancyNotFound(message.id)
        val entitlements = tenant.entitlements
        val products = catalog.products().associateBy { it.id }
        return TenantResponse(
            tenant.id,
            tenant.name,
            tenancy.address(tenant.id),
            tenant.status,
            tenant.provisioningStep,
            tenant.offboardingAfter,
            entitlements.plan,
            entitlements.grants.sorted(),
            entitlements.overrides.toSortedMap(),
            EffectiveEntitlements(entitlements.features, entitlements.limits),
            tenant.products
                .map { held ->
                    val product = products.getValue(held.productId)
                    TenantProductResponse(held.productId, product.settings.name, held.state, product.suspendedAt != null)
                }.sortedBy { it.name.lowercase() },
        )
    }
}
