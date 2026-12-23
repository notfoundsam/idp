package idp.audience.operator.application.command

import idp.audience.operator.application.WorkingHours
import idp.operators.application.OperatorsService
import idp.sharedkernel.audit.AuditTarget
import idp.sharedkernel.bus.Command
import idp.sharedkernel.bus.MessageHandler
import idp.sharedkernel.bus.TransactionScope
import idp.tenancy.application.TenancyService
import java.time.Clock
import java.util.UUID

data class ApproveRequest(
    val id: UUID,
) : Command<Unit> {
    override val transaction = TransactionScope.PLATFORM
}

/**
 * [requiredApprovals] is the setting of now, so lowering it lets the next approval apply a request that waits. Only an active approver
 * approves, and an approval counts as for an operator change: one made before its operator was re-enrolled or removed, removed a
 * passkey or lost the approver flag stays void.
 */
class ApproveRequestHandler(
    private val tenancy: TenancyService,
    private val operators: OperatorsService,
    private val requiredApprovals: Int,
    private val hours: WorkingHours,
    private val clock: Clock,
) : MessageHandler<ApproveRequest, Unit> {
    override val messageType = ApproveRequest::class

    override fun handle(message: ApproveRequest) {
        ensureWorkingHours(hours, clock)
        operators.holdCallerSession()
        operators.ensureApprover(operatorId(), AuditTarget.tenantRequest(message.id, tenantId = null), operatorIp())
        tenancy.approveRequest(message.id, operator(), requiredApprovals, operatorIp(), operators::countsApproval)
    }
}
