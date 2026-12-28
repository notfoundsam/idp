package idp.audience.admin.application.command

import idp.catalog.application.ProductAccounts
import idp.federation.application.FederationService
import idp.federation.application.ServiceProviderNotFound
import idp.outbound.application.OutboundService
import idp.sharedkernel.bus.Command
import idp.sharedkernel.bus.MessageHandler
import idp.sharedkernel.domain.Conflict
import idp.sharedkernel.security.RequiresFeature
import idp.sharedkernel.security.RequiresFreshAuthentication
import idp.sharedkernel.tenant.Feature
import java.util.UUID

/** Decides which system learns of the users of the tenant. Not a data class: `toString` must not print the token. */
@RequiresFeature(Feature.OUTBOUND_SCIM)
class ConnectProvisioning(
    val spId: UUID,
    val url: String,
    val token: String,
) : Command<Unit>,
    RequiresFreshAuthentication

class ConnectProvisioningHandler(
    private val outbound: OutboundService,
) : MessageHandler<ConnectProvisioning, Unit> {
    override val messageType = ConnectProvisioning::class

    override fun handle(message: ConnectProvisioning) =
        outbound.connect(message.spId, message.url, message.token, currentAdmin(), clientIp())
}

@RequiresFeature(Feature.OUTBOUND_SCIM)
class CheckProvisioning(
    val spId: UUID,
) : Command<Unit>,
    RequiresFreshAuthentication

class CheckProvisioningHandler(
    private val outbound: OutboundService,
) : MessageHandler<CheckProvisioning, Unit> {
    override val messageType = CheckProvisioning::class

    override fun handle(message: CheckProvisioning) = outbound.checkAgain(message.spId)
}

@RequiresFeature(Feature.OUTBOUND_SCIM)
class ActivateProvisioning(
    val spId: UUID,
) : Command<Unit>,
    RequiresFreshAuthentication

class ActivateProvisioningHandler(
    private val outbound: OutboundService,
    private val federation: FederationService,
    private val products: ProductAccounts,
) : MessageHandler<ActivateProvisioning, Unit> {
    override val messageType = ActivateProvisioning::class

    override fun handle(message: ActivateProvisioning) {
        val sp = federation.serviceProvider(message.spId) ?: throw ServiceProviderNotFound(message.spId)
        sp.productId?.let { products.scimUrl(it) ?: throw ProductTakesNoAccounts(sp.id) }
        outbound.enable(sp.id, currentAdmin(), clientIp())
    }
}

class ProductTakesNoAccounts(
    spId: UUID,
) : Conflict("The product behind Service Provider $spId takes no accounts")

/** Whoever leaves while it is off keeps their account in the service, so an old login is not enough. */
class PauseProvisioning(
    val spId: UUID,
) : Command<Unit>,
    RequiresFreshAuthentication

class PauseProvisioningHandler(
    private val outbound: OutboundService,
) : MessageHandler<PauseProvisioning, Unit> {
    override val messageType = PauseProvisioning::class

    override fun handle(message: PauseProvisioning) = outbound.pause(message.spId, currentAdmin(), clientIp())
}

@RequiresFeature(Feature.OUTBOUND_SCIM)
class SyncProvisioning(
    val spId: UUID,
) : Command<Unit>,
    RequiresFreshAuthentication

class SyncProvisioningHandler(
    private val outbound: OutboundService,
) : MessageHandler<SyncProvisioning, Unit> {
    override val messageType = SyncProvisioning::class

    override fun handle(message: SyncProvisioning) = outbound.syncAgain(message.spId, currentAdmin(), clientIp())
}

class RemoveProvisioning(
    val spId: UUID,
) : Command<Unit>,
    RequiresFreshAuthentication

class RemoveProvisioningHandler(
    private val outbound: OutboundService,
) : MessageHandler<RemoveProvisioning, Unit> {
    override val messageType = RemoveProvisioning::class

    override fun handle(message: RemoveProvisioning) = outbound.remove(message.spId, currentAdmin(), clientIp())
}
