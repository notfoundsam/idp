package idp.audience.operator.application.query

import idp.catalog.application.CatalogService
import idp.operators.application.OperatorsService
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
    private val operators: OperatorsService,
    private val requiredApprovals: Int,
    private val catalog: CatalogService,
) : MessageHandler<ListRequests, List<RequestResponse>> {
    override val messageType = ListRequests::class

    override fun handle(message: ListRequests): List<RequestResponse> {
        val requests = tenancy.requests(message.status)
        val directory = operators.directory()
        val names = catalog.names()
        return requests.map { it.response(requiredApprovals, directory, names) }
    }
}
