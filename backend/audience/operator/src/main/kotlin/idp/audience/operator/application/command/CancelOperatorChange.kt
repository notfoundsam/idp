package idp.audience.operator.application.command

import idp.operators.application.OperatorChangesService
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
) : MessageHandler<CancelOperatorChange, Unit> {
    override val messageType = CancelOperatorChange::class

    override fun handle(message: CancelOperatorChange) = changes.cancelChange(message.id, operator(), operatorIp())
}
