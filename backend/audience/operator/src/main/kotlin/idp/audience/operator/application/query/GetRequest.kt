package idp.audience.operator.application.query

import idp.catalog.application.CatalogService
import idp.operators.application.OperatorsService
import idp.sharedkernel.bus.MessageHandler
import idp.sharedkernel.bus.Query
import idp.sharedkernel.bus.TransactionScope
import idp.sharedkernel.tenant.Entitlements
import idp.sharedkernel.tenant.Feature
import idp.sharedkernel.tenant.Limit
import idp.sharedkernel.tenant.Plan
import idp.tenancy.application.TenancyService
import idp.tenancy.application.TenantRequestNotFound
import idp.tenancy.application.TenantRequestView
import java.time.Instant
import java.util.UUID

data class GetRequest(
    val id: UUID,
) : Query<RequestResponse> {
    override val transaction = TransactionScope.PLATFORM
}

/**
 * What a request holds, without the address of its contact: operators see its domain alone. Not a data class: the reasons of a
 * rejection and a veto are what an operator wrote about a customer, and `toString` must not print them. An operator acts under its
 * id, and its display name stands beside it; a run of the CLI acts under its IAM name and has none.
 */
class RequestResponse(
    val id: UUID,
    val kind: String,
    val status: String,
    val author: String,
    val authorName: String?,
    val tenantId: UUID?,
    val companyName: String?,
    val customerRef: String?,
    val subdomain: String?,
    val contactMask: String?,
    val from: RequestedEntitlements?,
    val to: RequestedEntitlements?,
    val approvals: List<ApprovalResponse>,
    val requiredApprovals: Int,
    val decidedBy: String?,
    val decidedByName: String?,
    val decidedAt: Instant?,
    val reason: String?,
    val createdAt: Instant,
    val effectiveAt: Instant?,
    val failure: String?,
    val vetoedBy: String?,
    val vetoedByName: String?,
    val vetoedAt: Instant?,
    val vetoReason: String?,
)

data class RequestedEntitlements(
    val plan: Plan,
    val grants: List<Feature>,
    val overrides: Map<Limit, Long>,
    val products: List<RequestedProduct>,
)

/** [name] is that of now, since a product keeps its id and may change its name. */
data class RequestedProduct(
    val id: UUID,
    val name: String,
)

data class ApprovalResponse(
    val operator: String,
    val operatorName: String?,
    val approvedAt: Instant,
)

/** [requiredApprovals] is the setting of now, not of the decision. */
internal fun TenantRequestView.response(
    requiredApprovals: Int,
    operators: OperatorDirectory,
    productNames: Map<UUID, String>,
) = RequestResponse(
    id,
    kind,
    status,
    author,
    operators.nameOf(author),
    tenantId,
    companyName,
    customerRef,
    subdomain,
    contactMask,
    from?.response(fromProducts, productNames),
    to?.response(products, productNames),
    operators.counted(status, approvals, { it.operator }, { it.approvedAt }).map {
        ApprovalResponse(it.operator, operators.nameOf(it.operator), it.approvedAt)
    },
    requiredApprovals,
    decidedBy,
    decidedBy?.let(operators::nameOf),
    decidedAt,
    reason,
    createdAt,
    effectiveAt,
    failure,
    vetoedBy,
    vetoedBy?.let(operators::nameOf),
    vetoedAt,
    vetoReason,
)

private fun Entitlements.response(
    products: Set<UUID>?,
    names: Map<UUID, String>,
) = RequestedEntitlements(
    plan,
    grants.sorted(),
    overrides.toSortedMap(),
    products.orEmpty().map { RequestedProduct(it, names.getValue(it)) }.sortedBy { it.name.lowercase() },
)

internal fun CatalogService.names(): Map<UUID, String> = products().associate { it.id to it.settings.name }

class GetRequestHandler(
    private val tenancy: TenancyService,
    private val operators: OperatorsService,
    private val requiredApprovals: Int,
    private val catalog: CatalogService,
) : MessageHandler<GetRequest, RequestResponse> {
    override val messageType = GetRequest::class

    override fun handle(message: GetRequest): RequestResponse =
        (tenancy.request(message.id) ?: throw TenantRequestNotFound(message.id))
            .response(requiredApprovals, operators.directory(), catalog.names())
}
