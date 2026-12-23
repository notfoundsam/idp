package idp.audience.operator.application.command

import idp.operators.application.OperatorChangesService
import idp.operators.application.OperatorsService
import idp.sharedkernel.bus.Command
import idp.sharedkernel.bus.MessageHandler
import idp.sharedkernel.bus.TransactionScope
import java.util.UUID

data class ApproveOperatorChange(
    val id: UUID,
) : Command<Unit> {
    override val transaction = TransactionScope.PLATFORM
}

/** [requiredApprovals] is the setting of now, as for a tenant request. */
class ApproveOperatorChangeHandler(
    private val changes: OperatorChangesService,
    private val operators: OperatorsService,
    private val requiredApprovals: Int,
) : MessageHandler<ApproveOperatorChange, Unit> {
    override val messageType = ApproveOperatorChange::class

    override fun handle(message: ApproveOperatorChange) {
        operators.holdCallerSession()
        changes.approveChange(message.id, operator(), requiredApprovals, operatorIp())
    }
}
