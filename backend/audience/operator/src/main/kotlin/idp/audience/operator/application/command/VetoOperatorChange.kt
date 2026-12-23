package idp.audience.operator.application.command

import idp.operators.application.OperatorChangesService
import idp.operators.application.OperatorsService
import idp.sharedkernel.bus.Command
import idp.sharedkernel.bus.MessageHandler
import idp.sharedkernel.bus.TransactionScope
import java.util.UUID

/** Not a data class: the reason is what an operator wrote about a colleague, and it stays in the change alone. */
class VetoOperatorChange(
    val id: UUID,
    val reason: String,
) : Command<Unit> {
    override val transaction = TransactionScope.PLATFORM
}

class VetoOperatorChangeHandler(
    private val changes: OperatorChangesService,
    private val operators: OperatorsService,
) : MessageHandler<VetoOperatorChange, Unit> {
    override val messageType = VetoOperatorChange::class

    override fun handle(message: VetoOperatorChange) {
        operators.holdCallerSession()
        changes.vetoChange(message.id, message.reason, operator(), operatorIp())
    }
}
