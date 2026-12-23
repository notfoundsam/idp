package idp.audience.operator.application.query

import idp.operators.application.OperatorsService
import idp.sharedkernel.bus.MessageHandler
import idp.sharedkernel.bus.Query
import idp.sharedkernel.bus.TransactionScope
import java.time.Instant
import java.util.UUID

/** Every operator, removed ones included, the oldest first. */
class ListOperators : Query<List<OperatorResponse>> {
    override val transaction = TransactionScope.PLATFORM
}

/** The address is shown in full: it is staff data, and approvers check where an enrolment link goes. */
data class OperatorResponse(
    val id: UUID,
    val displayName: String,
    val email: String,
    val status: String,
    val invitedUntil: Instant?,
    val addedVia: String,
    val createdAt: Instant,
    val approver: Boolean,
    val approverSince: Instant?,
)

class ListOperatorsHandler(
    private val operators: OperatorsService,
) : MessageHandler<ListOperators, List<OperatorResponse>> {
    override val messageType = ListOperators::class

    override fun handle(message: ListOperators): List<OperatorResponse> =
        operators.operators().map {
            OperatorResponse(
                it.id,
                it.displayName,
                it.email,
                it.status,
                it.invitedUntil,
                it.addedVia,
                it.createdAt,
                it.approver,
                it.approverSince,
            )
        }
}
