package idp.audience.operator.application.command

import idp.operators.application.OperatorsService
import idp.sharedkernel.bus.Command
import idp.sharedkernel.bus.MessageHandler
import idp.sharedkernel.bus.TransactionScope
import idp.tenancy.application.TenancyService
import java.util.UUID

data class SuspendTenant(
    val id: UUID,
) : Command<Unit> {
    override val transaction = TransactionScope.PLATFORM
}

class SuspendTenantHandler(
    private val tenancy: TenancyService,
    private val operators: OperatorsService,
) : MessageHandler<SuspendTenant, Unit> {
    override val messageType = SuspendTenant::class

    override fun handle(message: SuspendTenant) {
        operators.holdCallerSessionUnlessCli()
        tenancy.suspend(message.id, operator(), operatorIp())
    }
}
