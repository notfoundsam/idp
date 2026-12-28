package idp.catalog.application

import idp.catalog.adapters.persistence.Products
import idp.sharedkernel.tenant.PlatformTransaction
import java.util.UUID

/** Which of our products take the accounts of their users from the IdP, and where. */
class ProductAccounts(
    private val transaction: PlatformTransaction,
) {
    private val products = Products()

    /**
     * Null for a product that takes none, is stopped or does not exist. As the catalog says now, on a connection of its own, since a
     * tenant role cannot read `platform`.
     */
    fun scimUrl(productId: UUID): String? =
        transaction.executeSeparately { dsl ->
            products
                .find(dsl, productId)
                ?.takeIf { it.suspendedAt == null }
                ?.settings
                ?.scimUrl
        }
}
