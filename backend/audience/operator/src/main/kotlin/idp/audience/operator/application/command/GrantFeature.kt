package idp.audience.operator.application.command

import idp.sharedkernel.bus.Command
import idp.sharedkernel.bus.MessageHandler
import idp.sharedkernel.bus.TransactionScope
import idp.sharedkernel.tenant.Feature
import idp.tenancy.application.TenancyService
import java.util.UUID

data class GrantFeature(
    val id: UUID,
    val feature: Feature,
) : Command<Unit> {
    override val transaction = TransactionScope.PLATFORM
}

class GrantFeatureHandler(
    private val tenancy: TenancyService,
) : MessageHandler<GrantFeature, Unit> {
    override val messageType = GrantFeature::class

    override fun handle(message: GrantFeature) = tenancy.grantFeature(message.id, message.feature, operator(), operatorIp())
}
