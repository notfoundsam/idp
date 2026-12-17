package idp.audience.operator.application.command

import idp.sharedkernel.bus.Command
import idp.sharedkernel.bus.MessageHandler
import idp.sharedkernel.bus.TransactionScope
import idp.sharedkernel.tenant.Feature
import idp.tenancy.application.TenancyService
import java.util.UUID

data class RevokeFeature(
    val id: UUID,
    val feature: Feature,
) : Command<Unit> {
    override val transaction = TransactionScope.PLATFORM
}

class RevokeFeatureHandler(
    private val tenancy: TenancyService,
) : MessageHandler<RevokeFeature, Unit> {
    override val messageType = RevokeFeature::class

    override fun handle(message: RevokeFeature) = tenancy.revokeFeature(message.id, message.feature, operator(), operatorIp())
}
