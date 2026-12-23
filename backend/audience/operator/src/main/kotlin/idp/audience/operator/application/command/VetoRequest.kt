package idp.audience.operator.application.command

import idp.operators.application.OperatorsService
import idp.sharedkernel.bus.Command
import idp.sharedkernel.bus.MessageHandler
import idp.sharedkernel.bus.TransactionScope
import idp.tenancy.application.TenancyService
import java.util.UUID

/** Not a data class: the reason is what an operator wrote about a customer, and it stays in the request alone. */
class VetoRequest(
    val id: UUID,
    val reason: String,
) : Command<Unit> {
    override val transaction = TransactionScope.PLATFORM
}

/** Any active operator vetoes, the held session keeping it active until the commit. */
class VetoRequestHandler(
    private val tenancy: TenancyService,
    private val operators: OperatorsService,
) : MessageHandler<VetoRequest, Unit> {
    override val messageType = VetoRequest::class

    override fun handle(message: VetoRequest) {
        operators.holdCallerSession()
        tenancy.vetoRequest(message.id, message.reason, operator(), operatorIp())
    }
}
