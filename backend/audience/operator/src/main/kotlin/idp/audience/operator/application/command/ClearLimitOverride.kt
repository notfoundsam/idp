package idp.audience.operator.application.command

import idp.sharedkernel.bus.Command
import idp.sharedkernel.bus.MessageHandler
import idp.sharedkernel.bus.TransactionScope
import idp.sharedkernel.tenant.Limit
import idp.tenancy.application.TenancyService
import java.util.UUID

data class ClearLimitOverride(
    val id: UUID,
    val limit: Limit,
) : Command<Unit> {
    override val transaction = TransactionScope.PLATFORM
}

class ClearLimitOverrideHandler(
    private val tenancy: TenancyService,
) : MessageHandler<ClearLimitOverride, Unit> {
    override val messageType = ClearLimitOverride::class

    override fun handle(message: ClearLimitOverride) = tenancy.clearLimitOverride(message.id, message.limit, operator(), operatorIp())
}
