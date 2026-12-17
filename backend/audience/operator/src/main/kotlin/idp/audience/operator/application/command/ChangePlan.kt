package idp.audience.operator.application.command

import idp.sharedkernel.bus.Command
import idp.sharedkernel.bus.MessageHandler
import idp.sharedkernel.bus.TransactionScope
import idp.sharedkernel.tenant.Plan
import idp.tenancy.application.TenancyService
import java.util.UUID

data class ChangePlan(
    val id: UUID,
    val plan: Plan,
) : Command<Unit> {
    override val transaction = TransactionScope.PLATFORM
}

class ChangePlanHandler(
    private val tenancy: TenancyService,
) : MessageHandler<ChangePlan, Unit> {
    override val messageType = ChangePlan::class

    override fun handle(message: ChangePlan) = tenancy.changePlan(message.id, message.plan, operator(), operatorIp())
}
