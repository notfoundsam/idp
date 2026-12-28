package idp.worker

import idp.catalog.application.ProductAccounts
import idp.outbound.application.ProductService
import idp.outbound.application.ProductServices
import idp.sharedkernel.crypto.SigningKeys
import idp.sharedkernel.tenant.TenantContext
import idp.tenancy.application.TenancyService
import java.time.Clock
import java.time.Duration
import java.util.UUID

/** The longest `docs/product-scim.md` lets a product accept. Well above a turn of a sync, which one token serves. */
private val LIFETIME: Duration = Duration.ofMinutes(5)

/**
 * Where a product of the current tenant takes accounts, with a token the IdP signs for this tenant and this address alone, so a product
 * cannot use it at another one, or for another tenant.
 */
class SignedProductServices(
    private val accounts: ProductAccounts,
    private val tenancy: TenancyService,
    private val keys: SigningKeys,
    private val clock: Clock = Clock.systemUTC(),
) : ProductServices {
    override fun of(productId: UUID): ProductService? {
        val tenantId = TenantContext.current().tenantId
        if (productId !in tenancy.heldProducts(tenantId)) return null
        val url = accounts.scimUrl(productId) ?: return null
        val site = checkNotNull(tenancy.site(tenantId)) { "Tenant $tenantId has no site" }
        val now = clock.instant().epochSecond
        val claims = mapOf("iss" to "https://${site.host}", "aud" to url, "iat" to now, "exp" to now + LIFETIME.seconds)
        return ProductService(url, keys.token(claims))
    }
}
