package idp.audience.operator.application.command

import idp.audience.operator.application.WorkingHours
import idp.operators.application.ApproverGrants
import idp.operators.application.OperatorChangesService
import idp.operators.application.OperatorsService
import idp.sharedkernel.bus.Command
import idp.sharedkernel.bus.MessageHandler
import idp.sharedkernel.bus.TransactionScope
import java.time.Clock
import java.util.UUID

data class ApproveOperatorChange(
    val id: UUID,
) : Command<Unit> {
    override val transaction = TransactionScope.PLATFORM
}

/** [requiredApprovals] and [grants] are the settings of now, as for a tenant request. */
class ApproveOperatorChangeHandler(
    private val changes: OperatorChangesService,
    private val operators: OperatorsService,
    private val requiredApprovals: Int,
    private val grants: ApproverGrants,
    private val hours: WorkingHours,
    private val clock: Clock,
) : MessageHandler<ApproveOperatorChange, Unit> {
    override val messageType = ApproveOperatorChange::class

    override fun handle(message: ApproveOperatorChange) {
        ensureWorkingHours(hours, clock)
        operators.holdCallerSession()
        changes.approveChange(message.id, operator(), requiredApprovals, grants, operatorIp())
    }
}
