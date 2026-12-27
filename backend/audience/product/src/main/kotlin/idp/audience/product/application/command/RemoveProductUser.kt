package idp.audience.product.application.command

import idp.audience.product.application.ProductAccess
import idp.audience.product.application.clientIp
import idp.audience.product.application.currentProduct
import idp.federation.application.FederationService
import idp.sharedkernel.bus.Command
import idp.sharedkernel.bus.MessageHandler

/** Takes the access to the calling product away and nothing else: the user stays in the tenant and in its other services. */
class RemoveProductUser(
    val subject: String,
) : Command<Unit>

class RemoveProductUserHandler(
    private val access: ProductAccess,
    private val federation: FederationService,
) : MessageHandler<RemoveProductUser, Unit> {
    override val messageType = RemoveProductUser::class

    override fun handle(message: RemoveProductUser) {
        val product = currentProduct()
        federation.dismiss(access.serviceProviderOf(product), message.subject, product, clientIp())
    }
}
