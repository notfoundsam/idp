package idp.audience.operator.application.command

import idp.operators.application.OperatorsService
import idp.sharedkernel.bus.Command
import idp.sharedkernel.bus.MessageHandler
import idp.sharedkernel.bus.TransactionScope
import idp.tenancy.application.TenancyService
import java.util.UUID

data class CancelRequest(
    val id: UUID,
) : Command<Unit> {
    override val transaction = TransactionScope.PLATFORM
}

class CancelRequestHandler(
    private val tenancy: TenancyService,
    private val operators: OperatorsService,
) : MessageHandler<CancelRequest, Unit> {
    override val messageType = CancelRequest::class

    override fun handle(message: CancelRequest) {
        operators.holdCallerSessionUnlessCli()
        tenancy.cancelRequest(message.id, operator(), channel(), operatorIp())
    }
}
