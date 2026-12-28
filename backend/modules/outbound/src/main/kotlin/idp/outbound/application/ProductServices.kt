package idp.outbound.application

import java.time.Instant
import java.util.UUID

/** Not a data class: `toString` must not print the token. */
class ProductService(
    /** As the catalog holds it, checked there. */
    val url: String,
    /** Signed by the IdP for the tenant of the current context and this [url] alone, for longer than a turn takes. */
    val token: String,
)

/** One of our products that does not answer as it should, for the current tenant. */
class ProductFailure(
    val productId: UUID,
    val problem: ProvisioningProblem,
    val since: Instant,
)

/** Our own products, whose address no admin gives. Asked at every turn, outside a transaction, so it is always the address of now. */
fun interface ProductServices {
    /** Null for a product that takes no accounts, is stopped, or is none the current tenant holds. */
    fun of(productId: UUID): ProductService?
}
