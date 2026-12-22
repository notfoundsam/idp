package idp.audience.operator.application.query

import idp.operators.application.OperatorChangeNotFound
import idp.operators.application.OperatorChangeView
import idp.operators.application.OperatorsService
import idp.sharedkernel.bus.MessageHandler
import idp.sharedkernel.bus.Query
import idp.sharedkernel.bus.TransactionScope
import java.time.Instant
import java.util.UUID

data class GetOperatorChange(
    val id: UUID,
) : Query<OperatorChangeResponse> {
    override val transaction = TransactionScope.PLATFORM
}

/**
 * What a change asks for, with the display name beside each operator id. Not a data class: the reason is what an operator wrote about
 * a colleague, and `toString` must not print it.
 */
class OperatorChangeResponse(
    val id: UUID,
    val kind: String,
    val status: String,
    val author: UUID,
    val authorName: String?,
    val operatorId: UUID?,
    val operatorName: String?,
    val displayName: String?,
    val email: String?,
    val approvals: List<ApprovalResponse>,
    val requiredApprovals: Int,
    val decidedBy: UUID?,
    val decidedByName: String?,
    val decidedAt: Instant?,
    val reason: String?,
    val createdAt: Instant,
)

/** [requiredApprovals] is the setting of now, not of the decision. */
internal fun OperatorChangeView.response(
    requiredApprovals: Int,
    names: Map<String, String>,
) = OperatorChangeResponse(
    id,
    kind,
    status,
    author,
    names[author.toString()],
    targetOperatorId,
    targetOperatorId?.let { names[it.toString()] },
    displayName,
    email,
    approvals.map { ApprovalResponse(it.operatorId.toString(), names[it.operatorId.toString()], it.approvedAt) },
    requiredApprovals,
    decidedBy,
    decidedBy?.let { names[it.toString()] },
    decidedAt,
    reason,
    createdAt,
)

class GetOperatorChangeHandler(
    private val operators: OperatorsService,
    private val requiredApprovals: Int,
) : MessageHandler<GetOperatorChange, OperatorChangeResponse> {
    override val messageType = GetOperatorChange::class

    override fun handle(message: GetOperatorChange): OperatorChangeResponse =
        (operators.change(message.id) ?: throw OperatorChangeNotFound(message.id)).response(requiredApprovals, operators.displayNames())
}
