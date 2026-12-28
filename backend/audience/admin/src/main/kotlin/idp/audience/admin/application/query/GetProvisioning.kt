package idp.audience.admin.application.query

import idp.catalog.application.ProductAccounts
import idp.federation.application.FederationService
import idp.federation.application.ServiceProviderNotFound
import idp.identity.application.IdentityService
import idp.outbound.application.ConnectionView
import idp.outbound.application.OutboundService
import idp.sharedkernel.bus.MessageHandler
import idp.sharedkernel.bus.Query
import java.util.UUID

/** Who says where the accounts of a service go. */
enum class AccountsAddress {
    ADMIN,

    /** One of our products, whose address the platform knows. */
    PRODUCT,

    /** One of our products that takes no accounts, at least now. */
    NONE,
}

/** [people] have access and are not blocked, so each has an account while the sync is on. */
class Provisioning(
    val address: AccountsAddress,
    val connection: ConnectionView?,
    val people: Int,
)

class GetProvisioning(
    val spId: UUID,
) : Query<Provisioning>

class GetProvisioningHandler(
    private val outbound: OutboundService,
    private val federation: FederationService,
    private val identity: IdentityService,
    private val products: ProductAccounts,
) : MessageHandler<GetProvisioning, Provisioning> {
    override val messageType = GetProvisioning::class

    override fun handle(message: GetProvisioning): Provisioning {
        val sp = federation.serviceProvider(message.spId) ?: throw ServiceProviderNotFound(message.spId)
        val address =
            sp.productId?.let { if (products.scimUrl(it) == null) AccountsAddress.NONE else AccountsAddress.PRODUCT }
                ?: AccountsAddress.ADMIN
        val people = identity.standings(federation.peopleOf(message.spId)).count { !it.value.blocked }
        return Provisioning(address, outbound.connection(message.spId), people)
    }
}
