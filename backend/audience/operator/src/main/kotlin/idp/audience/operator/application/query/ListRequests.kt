package idp.audience.operator.application.query

import idp.catalog.application.CatalogService
import idp.operators.application.OperatorsService
import idp.sharedkernel.bus.MessageHandler
import idp.sharedkernel.bus.Query
import idp.sharedkernel.bus.TransactionScope
import idp.tenancy.application.ListedCursor
import idp.tenancy.application.TenancyService

const val REQUESTS_ON_A_PAGE = 100

/** Of one status or of all: every one that waits for an operator, and the decided ones page by page. */
data class ListRequests(
    val status: String?,
    val limit: Int = REQUESTS_ON_A_PAGE,
    val before: ListedCursor? = null,
) : Query<ListedRequests> {
    override val transaction = TransactionScope.PLATFORM
}

/** [next] starts the page after this one, null on the last. */
class ListedRequests(
    val requests: List<RequestResponse>,
    val next: ListedCursor?,
)

class ListRequestsHandler(
    private val tenancy: TenancyService,
    private val operators: OperatorsService,
    private val requiredApprovals: Int,
    private val catalog: CatalogService,
) : MessageHandler<ListRequests, ListedRequests> {
    override val messageType = ListRequests::class

    override fun handle(message: ListRequests): ListedRequests {
        val page = tenancy.requests(message.status, message.limit, message.before)
        val directory = operators.directory()
        val names = catalog.names()
        return ListedRequests(page.requests.map { it.response(requiredApprovals, directory, names) }, page.next)
    }
}
