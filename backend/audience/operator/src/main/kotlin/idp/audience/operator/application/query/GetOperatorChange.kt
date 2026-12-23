package idp.audience.operator.application.query

import idp.operators.application.OperatorChangeNotFound
import idp.operators.application.OperatorChangeView
import idp.operators.application.OperatorChangesService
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
 * What a change asks for, with the display name beside each operator id. Not a data class: the reasons of a rejection and a veto are
 * what an operator wrote about a colleague, and `toString` must not print them.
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
    val effectiveAt: Instant?,
    val failure: String?,
    val vetoedBy: UUID?,
    val vetoedByName: String?,
    val vetoedAt: Instant?,
    val vetoReason: String?,
)

/** The required approvals follow the setting of now, not of the decision, raised for a grant of the approver flag. */
internal fun OperatorChangeView.response(operators: OperatorDirectory) =
    OperatorChangeResponse(
        id,
        kind,
        status,
        author,
        operators.nameOf(author.toString()),
        targetOperatorId,
        targetOperatorId?.let { operators.nameOf(it.toString()) },
        displayName,
        email,
        operators.counted(status, approvals, { it.operatorId.toString() }, { it.approvedAt }).map {
            ApprovalResponse(it.operatorId.toString(), operators.nameOf(it.operatorId.toString()), it.approvedAt)
        },
        requiredApprovals,
        decidedBy,
        decidedBy?.let { operators.nameOf(it.toString()) },
        decidedAt,
        reason,
        createdAt,
        effectiveAt,
        failure,
        vetoedBy,
        vetoedBy?.let { operators.nameOf(it.toString()) },
        vetoedAt,
        vetoReason,
    )

class GetOperatorChangeHandler(
    private val changes: OperatorChangesService,
    private val operators: OperatorsService,
) : MessageHandler<GetOperatorChange, OperatorChangeResponse> {
    override val messageType = GetOperatorChange::class

    override fun handle(message: GetOperatorChange): OperatorChangeResponse =
        (changes.change(message.id) ?: throw OperatorChangeNotFound(message.id)).response(operators.directory())
}
