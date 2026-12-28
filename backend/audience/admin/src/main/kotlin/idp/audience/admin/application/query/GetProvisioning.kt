package idp.audience.admin.application.query

import idp.federation.application.FederationService
import idp.federation.application.ServiceProviderNotFound
import idp.identity.application.IdentityService
import idp.outbound.application.ConnectionView
import idp.outbound.application.OutboundService
import idp.sharedkernel.bus.MessageHandler
import idp.sharedkernel.bus.Query
import java.util.UUID

/** [people] have access and are not blocked, so each has an account while the sync is on. */
class Provisioning(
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
) : MessageHandler<GetProvisioning, Provisioning> {
    override val messageType = GetProvisioning::class

    override fun handle(message: GetProvisioning): Provisioning {
        federation.serviceProvider(message.spId) ?: throw ServiceProviderNotFound(message.spId)
        val people = identity.standings(federation.peopleOf(message.spId)).count { !it.value.blocked }
        return Provisioning(outbound.connection(message.spId), people)
    }
}
