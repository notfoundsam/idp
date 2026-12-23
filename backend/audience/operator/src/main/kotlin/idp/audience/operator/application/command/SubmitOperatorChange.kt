package idp.audience.operator.application.command

import idp.audience.operator.application.WorkingHours
import idp.operators.application.ApproverGrants
import idp.operators.application.OperatorChangesService
import idp.operators.application.OperatorsService
import idp.sharedkernel.bus.Command
import idp.sharedkernel.bus.MessageHandler
import idp.sharedkernel.bus.TransactionScope
import idp.sharedkernel.domain.DomainRuleViolation
import java.time.Clock
import java.util.UUID

class OperatorChangeIncomplete : DomainRuleViolation("An ADD names a display name and an email, any other kind an operator")

enum class OperatorChangeKind {
    ADD,
    REENROL,
    REMOVE,
    GRANT_APPROVER,
    REVOKE_APPROVER,
}

/** [displayName] and [email] name whom an ADD adds, [operatorId] whom any other kind targets. */
data class SubmitOperatorChange(
    val kind: OperatorChangeKind,
    val displayName: String? = null,
    val email: String? = null,
    val operatorId: UUID? = null,
) : Command<UUID> {
    override val transaction = TransactionScope.PLATFORM
}

/**
 * The service refuses an author who is not an active operator, so a run of the CLI submits nothing even past Security. [grants] are
 * the settings of now, which the last approval checks again.
 */
class SubmitOperatorChangeHandler(
    private val changes: OperatorChangesService,
    private val operators: OperatorsService,
    private val grants: ApproverGrants,
    private val hours: WorkingHours,
    private val clock: Clock,
) : MessageHandler<SubmitOperatorChange, UUID> {
    override val messageType = SubmitOperatorChange::class

    override fun handle(message: SubmitOperatorChange): UUID {
        ensureWorkingHours(hours, clock)
        operators.holdCallerSession()
        return when (message.kind) {
            OperatorChangeKind.ADD ->
                changes.submitAdd(missing(message.displayName), missing(message.email), operator(), operatorIp())
            OperatorChangeKind.REENROL -> changes.submitReenrol(missing(message.operatorId), operator(), operatorIp())
            OperatorChangeKind.REMOVE -> changes.submitRemove(missing(message.operatorId), operator(), operatorIp())
            OperatorChangeKind.GRANT_APPROVER ->
                changes.submitGrantApprover(missing(message.operatorId), operator(), grants, operatorIp())
            OperatorChangeKind.REVOKE_APPROVER -> changes.submitRevokeApprover(missing(message.operatorId), operator(), operatorIp())
        }
    }

    private fun <T> missing(value: T?): T = value ?: throw OperatorChangeIncomplete()
}
