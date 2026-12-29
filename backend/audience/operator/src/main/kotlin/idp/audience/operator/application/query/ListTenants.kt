package idp.audience.operator.application.query

import idp.catalog.application.CatalogService
import idp.sharedkernel.bus.MessageHandler
import idp.sharedkernel.bus.Query
import idp.sharedkernel.bus.TransactionScope
import idp.sharedkernel.tenant.Plan
import idp.sharedkernel.tenant.TenantStatus
import idp.tenancy.application.ListedCursor
import idp.tenancy.application.TenancyService
import idp.tenancy.application.TenantFilter
import java.time.Instant
import java.util.UUID

data class ListTenants(
    val filter: TenantFilter,
    val limit: Int,
    val before: ListedCursor? = null,
) : Query<List<ListedTenantResponse>> {
    override val transaction = TransactionScope.PLATFORM
}

/** [address] is the domain of the tenant, and [products] are the names of those it holds, whatever their state there. */
data class ListedTenantResponse(
    val id: UUID,
    val name: String,
    val address: String?,
    val status: TenantStatus,
    val plan: Plan,
    val products: List<String>,
    val createdAt: Instant,
)

class ListTenantsHandler(
    private val tenancy: TenancyService,
    private val catalog: CatalogService,
) : MessageHandler<ListTenants, List<ListedTenantResponse>> {
    override val messageType = ListTenants::class

    override fun handle(message: ListTenants): List<ListedTenantResponse> {
        val names = catalog.names()
        return tenancy.tenants(message.filter, message.limit, message.before).map { tenant ->
            ListedTenantResponse(
                tenant.id,
                tenant.name,
                tenant.address,
                tenant.status,
                tenant.plan,
                tenant.products.map { names.getValue(it.productId) }.sortedBy { it.lowercase() },
                tenant.createdAt,
            )
        }
    }
}
