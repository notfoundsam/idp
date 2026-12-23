package idp.audience.operator.application.command

import idp.operators.application.OperatorChangesService
import idp.operators.application.OperatorsService
import idp.sharedkernel.bus.Command
import idp.sharedkernel.bus.MessageHandler
import idp.sharedkernel.bus.TransactionScope
import java.util.UUID

/** Not a data class: the reason is what an operator wrote about a colleague, and it stays in the change alone. */
class RejectOperatorChange(
    val id: UUID,
    val reason: String,
) : Command<Unit> {
    override val transaction = TransactionScope.PLATFORM
}

class RejectOperatorChangeHandler(
    private val changes: OperatorChangesService,
    private val operators: OperatorsService,
) : MessageHandler<RejectOperatorChange, Unit> {
    override val messageType = RejectOperatorChange::class

    override fun handle(message: RejectOperatorChange) {
        operators.holdCallerSession()
        changes.rejectChange(message.id, message.reason, operator(), operatorIp())
    }
}
