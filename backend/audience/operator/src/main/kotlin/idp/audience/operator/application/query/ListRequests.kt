package idp.audience.operator.application.query

import idp.sharedkernel.bus.MessageHandler
import idp.sharedkernel.bus.Query
import idp.sharedkernel.bus.TransactionScope
import idp.tenancy.application.TenancyService

/** The newest, of one status or of all, up to the cap of the list. */
data class ListRequests(
    val status: String?,
) : Query<List<RequestResponse>> {
    override val transaction = TransactionScope.PLATFORM
}

class ListRequestsHandler(
    private val tenancy: TenancyService,
    private val requiredApprovals: Int,
) : MessageHandler<ListRequests, List<RequestResponse>> {
    override val messageType = ListRequests::class

    override fun handle(message: ListRequests): List<RequestResponse> =
        tenancy.requests(message.status).map { it.response(requiredApprovals) }
}
