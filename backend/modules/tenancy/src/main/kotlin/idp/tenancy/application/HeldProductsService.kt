package idp.tenancy.application

import idp.sharedkernel.tenant.PlatformTransaction
import idp.tenancy.adapters.persistence.TenantProducts
import java.util.UUID

/** What `app` asks about the products of a tenant, without the rest of [TenancyService]. */
class HeldProductsService(
    private val transaction: PlatformTransaction,
) {
    private val products = TenantProducts()

    /** On a connection of its own, since the caller is inside a transaction of the tenant. */
    fun holds(
        tenantId: UUID,
        productId: UUID,
    ): Boolean = transaction.executeSeparately { dsl -> products.holds(dsl, tenantId, productId) }
}
