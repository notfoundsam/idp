package idp.audience.operator.application.command

import idp.sharedkernel.bus.Command
import idp.sharedkernel.bus.MessageHandler
import idp.sharedkernel.bus.TransactionScope
import idp.sharedkernel.tenant.Limit
import idp.tenancy.application.TenancyService
import java.util.UUID

data class OverrideLimit(
    val id: UUID,
    val limit: Limit,
    val value: Long,
) : Command<Unit> {
    override val transaction = TransactionScope.PLATFORM
}

class OverrideLimitHandler(
    private val tenancy: TenancyService,
) : MessageHandler<OverrideLimit, Unit> {
    override val messageType = OverrideLimit::class

    override fun handle(message: OverrideLimit) = tenancy.overrideLimit(message.id, message.limit, message.value, operator(), operatorIp())
}
