package idp.audience.operator.application.query

import idp.operators.application.OperatorsService
import idp.sharedkernel.bus.MessageHandler
import idp.sharedkernel.bus.Query
import idp.sharedkernel.bus.TransactionScope

/** The newest, of one status or of all, up to the cap of the list. */
data class ListOperatorChanges(
    val status: String?,
) : Query<List<OperatorChangeResponse>> {
    override val transaction = TransactionScope.PLATFORM
}

class ListOperatorChangesHandler(
    private val operators: OperatorsService,
    private val requiredApprovals: Int,
) : MessageHandler<ListOperatorChanges, List<OperatorChangeResponse>> {
    override val messageType = ListOperatorChanges::class

    override fun handle(message: ListOperatorChanges): List<OperatorChangeResponse> {
        val changes = operators.changes(message.status)
        val names = operators.displayNames()
        return changes.map { it.response(requiredApprovals, names) }
    }
}
