package idp.audience.operator.application.command

import idp.operators.application.OperatorChangesService
import idp.sharedkernel.bus.Command
import idp.sharedkernel.bus.MessageHandler
import idp.sharedkernel.bus.TransactionScope
import java.util.UUID

data class BreakGlassAddOperator(
    val displayName: String,
    val email: String,
) : Command<UUID> {
    override val transaction = TransactionScope.PLATFORM
}

/** Only while too few operators can log in or enrol to approve an operator change, so a quorum can always be rebuilt. */
class BreakGlassAddOperatorHandler(
    private val changes: OperatorChangesService,
    private val requiredApprovals: Int,
) : MessageHandler<BreakGlassAddOperator, UUID> {
    override val messageType = BreakGlassAddOperator::class

    override fun handle(message: BreakGlassAddOperator): UUID =
        changes.breakGlassAdd(message.displayName, message.email, operator(), requiredApprovals, operatorIp())
}
