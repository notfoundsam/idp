package idp.audience.operator.application.command

import idp.operators.application.OperatorsService
import idp.sharedkernel.bus.Command
import idp.sharedkernel.bus.MessageHandler
import idp.sharedkernel.bus.TransactionScope
import idp.tenancy.application.TenancyService
import java.util.UUID

/** Not a data class: the reason is what an operator wrote about a customer, and it stays in the request alone. */
class RejectRequest(
    val id: UUID,
    val reason: String,
) : Command<Unit> {
    override val transaction = TransactionScope.PLATFORM
}

class RejectRequestHandler(
    private val tenancy: TenancyService,
    private val operators: OperatorsService,
) : MessageHandler<RejectRequest, Unit> {
    override val messageType = RejectRequest::class

    override fun handle(message: RejectRequest) {
        operators.holdCallerSession()
        tenancy.rejectRequest(message.id, message.reason, operator(), operatorIp())
    }
}
