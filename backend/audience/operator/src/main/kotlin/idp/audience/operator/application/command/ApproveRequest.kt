package idp.audience.operator.application.command

import idp.sharedkernel.bus.Command
import idp.sharedkernel.bus.MessageHandler
import idp.sharedkernel.bus.TransactionScope
import idp.tenancy.application.TenancyService
import java.util.UUID

data class ApproveRequest(
    val id: UUID,
) : Command<Unit> {
    override val transaction = TransactionScope.PLATFORM
}

/** [requiredApprovals] is the setting of now, so lowering it lets the next approval apply a request that waits. */
class ApproveRequestHandler(
    private val tenancy: TenancyService,
    private val requiredApprovals: Int,
) : MessageHandler<ApproveRequest, Unit> {
    override val messageType = ApproveRequest::class

    override fun handle(message: ApproveRequest) = tenancy.approveRequest(message.id, operator(), requiredApprovals, operatorIp())
}
