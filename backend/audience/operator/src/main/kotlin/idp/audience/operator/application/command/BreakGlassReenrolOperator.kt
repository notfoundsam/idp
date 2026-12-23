package idp.audience.operator.application.command

import idp.operators.application.OperatorChangesService
import idp.sharedkernel.bus.Command
import idp.sharedkernel.bus.MessageHandler
import idp.sharedkernel.bus.TransactionScope
import java.util.UUID

data class BreakGlassReenrolOperator(
    val operatorId: UUID,
) : Command<Unit> {
    override val transaction = TransactionScope.PLATFORM
}

/** Only while too few operators can log in to approve an operator change. */
class BreakGlassReenrolOperatorHandler(
    private val changes: OperatorChangesService,
    private val requiredApprovals: Int,
) : MessageHandler<BreakGlassReenrolOperator, Unit> {
    override val messageType = BreakGlassReenrolOperator::class

    override fun handle(message: BreakGlassReenrolOperator) =
        changes.breakGlassReenrol(message.operatorId, operator(), requiredApprovals, operatorIp())
}
