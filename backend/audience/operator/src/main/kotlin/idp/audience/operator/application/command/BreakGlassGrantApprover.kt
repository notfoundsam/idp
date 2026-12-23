package idp.audience.operator.application.command

import idp.operators.application.OperatorChangesService
import idp.sharedkernel.bus.Command
import idp.sharedkernel.bus.MessageHandler
import idp.sharedkernel.bus.TransactionScope
import java.util.UUID

data class BreakGlassGrantApprover(
    val operatorId: UUID,
) : Command<Unit> {
    override val transaction = TransactionScope.PLATFORM
}

/** Only while too few approvers can log in or enrol to approve an operator change, and never past the cap of approvers. */
class BreakGlassGrantApproverHandler(
    private val changes: OperatorChangesService,
    private val requiredApprovals: Int,
    private val maxApprovers: Int,
) : MessageHandler<BreakGlassGrantApprover, Unit> {
    override val messageType = BreakGlassGrantApprover::class

    override fun handle(message: BreakGlassGrantApprover) =
        changes.breakGlassGrantApprover(message.operatorId, operator(), requiredApprovals, maxApprovers, operatorIp())
}
