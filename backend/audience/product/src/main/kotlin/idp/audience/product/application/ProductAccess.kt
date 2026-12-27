package idp.audience.product.application

import idp.federation.application.FederationService
import idp.sharedkernel.audit.Actor
import idp.sharedkernel.security.SecurityContext
import idp.sharedkernel.tenant.TenantContext
import idp.sharedkernel.web.ClientIp
import idp.tenancy.application.HeldProductsService
import java.util.UUID

/** The tenant does not hold the product, or the product is suspended for everyone. */
class ProductNotEnabled : RuntimeException("The tenant does not hold the product")

/** The tenant holds the product and `worker` has not brought it yet, or the tenant connected its entity ID itself. */
class ProductNotReady : RuntimeException("The product has no Service Provider in the tenant yet")

internal fun clientIp(): String? = ClientIp.currentOrNull()?.address

/** Every message here has a permission that only a product holds, so Security let it through only with a checked token. */
internal fun currentProduct(): Actor.Product = checkNotNull(SecurityContext.currentOrNull()).actor as Actor.Product

/** Finds the calling product in the tenant. What it holds is asked only when its Service Provider is not there. */
class ProductAccess(
    private val federation: FederationService,
    private val held: HeldProductsService,
) {
    fun serviceProviderOf(product: Actor.Product): UUID =
        federation.runningProduct(product.id)
            ?: throw if (held.holds(TenantContext.current().tenantId, product.id)) ProductNotReady() else ProductNotEnabled()
}
