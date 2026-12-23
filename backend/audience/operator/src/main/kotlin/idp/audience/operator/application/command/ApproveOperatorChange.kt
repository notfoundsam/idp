package idp.audience.operator.application.command

import idp.audience.operator.application.WorkingHours
import idp.operators.application.OperatorChangesService
import idp.operators.application.OperatorsService
import idp.sharedkernel.audit.AuditTarget
import idp.sharedkernel.bus.Command
import idp.sharedkernel.bus.MessageHandler
import idp.sharedkernel.bus.TransactionScope
import java.util.UUID

data class ApproveOperatorChange(
    val id: UUID,
) : Command<Unit> {
    override val transaction = TransactionScope.PLATFORM
}

/**
 * The rules of the service are the settings of now, as for a tenant request. Only an active approver approves, its row held until the
 * approval commits, so the flag still holds then.
 */
class ApproveOperatorChangeHandler(
    private val changes: OperatorChangesService,
    private val operators: OperatorsService,
    private val hours: WorkingHours,
) : MessageHandler<ApproveOperatorChange, Unit> {
    override val messageType = ApproveOperatorChange::class

    override fun handle(message: ApproveOperatorChange) {
        hours.ensureOpen()
        operators.holdCallerSession()
        operators.ensureApprover(operatorId(), AuditTarget.operatorChange(message.id), operatorIp())
        changes.approveChange(message.id, operator(), operatorIp())
    }
}
