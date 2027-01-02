package idp.audience.product.application.command

import idp.audience.product.application.ProductAccess
import idp.audience.product.application.clientIp
import idp.audience.product.application.currentProduct
import idp.federation.application.FederationService
import idp.identity.application.IdentityService
import idp.sharedkernel.bus.Command
import idp.sharedkernel.bus.MessageHandler
import idp.sharedkernel.security.UserStatus

/** [subject] is the NameID of the user's logins to the product. The product never learns the ID the IdP knows the user by. */
class ProductUser(
    val subject: String,
    val status: UserStatus,
    val created: Boolean,
)

/** Names the user by one of the two logins. Not a data class: `toString` must not print it or the name. */
class EnsureProductUser(
    val email: String?,
    val username: String?,
    val name: String?,
) : Command<ProductUser>

class EnsureProductUserHandler(
    private val access: ProductAccess,
    private val identity: IdentityService,
    private val federation: FederationService,
) : MessageHandler<EnsureProductUser, ProductUser> {
    override val messageType = EnsureProductUser::class

    override fun handle(message: EnsureProductUser): ProductUser {
        val product = currentProduct()
        val sp = access.serviceProviderOf(product)
        val user = identity.ensureUser(message.email, message.name, product, clientIp(), message.username)
        return ProductUser(federation.admit(sp, user.id, product, clientIp()), user.status, user.created)
    }
}
