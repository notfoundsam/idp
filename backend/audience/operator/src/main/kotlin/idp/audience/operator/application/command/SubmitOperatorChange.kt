package idp.audience.operator.application.command

import idp.operators.application.OperatorChangesService
import idp.sharedkernel.bus.Command
import idp.sharedkernel.bus.MessageHandler
import idp.sharedkernel.bus.TransactionScope
import idp.sharedkernel.domain.DomainRuleViolation
import java.util.UUID

class OperatorChangeIncomplete : DomainRuleViolation("An ADD names a display name and an email, a REENROL or a REMOVE an operator")

enum class OperatorChangeRequest {
    ADD,
    REENROL,
    REMOVE,
}

/** [displayName] and [email] name whom an ADD adds, [operatorId] whom a REENROL or a REMOVE targets. */
data class SubmitOperatorChange(
    val kind: OperatorChangeRequest,
    val displayName: String? = null,
    val email: String? = null,
    val operatorId: UUID? = null,
) : Command<UUID> {
    override val transaction = TransactionScope.PLATFORM
}

/** The service refuses an author who is not an active operator, so a run of the CLI submits nothing even past Security. */
class SubmitOperatorChangeHandler(
    private val changes: OperatorChangesService,
) : MessageHandler<SubmitOperatorChange, UUID> {
    override val messageType = SubmitOperatorChange::class

    override fun handle(message: SubmitOperatorChange): UUID =
        when (message.kind) {
            OperatorChangeRequest.ADD ->
                changes.submitAdd(missing(message.displayName), missing(message.email), operator(), operatorIp())
            OperatorChangeRequest.REENROL -> changes.submitReenrol(missing(message.operatorId), operator(), operatorIp())
            OperatorChangeRequest.REMOVE -> changes.submitRemove(missing(message.operatorId), operator(), operatorIp())
        }

    private fun <T> missing(value: T?): T = value ?: throw OperatorChangeIncomplete()
}
