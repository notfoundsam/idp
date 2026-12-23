package idp.audience.operator.application.command

import idp.operators.application.OperatorChangesService
import idp.operators.application.OperatorsService
import idp.sharedkernel.bus.Command
import idp.sharedkernel.bus.MessageHandler
import idp.sharedkernel.bus.TransactionScope
import java.util.UUID

data class CancelOperatorChange(
    val id: UUID,
) : Command<Unit> {
    override val transaction = TransactionScope.PLATFORM
}

class CancelOperatorChangeHandler(
    private val changes: OperatorChangesService,
    private val operators: OperatorsService,
) : MessageHandler<CancelOperatorChange, Unit> {
    override val messageType = CancelOperatorChange::class

    override fun handle(message: CancelOperatorChange) {
        operators.holdCallerSession()
        changes.cancelChange(message.id, operator(), operatorIp())
    }
}
