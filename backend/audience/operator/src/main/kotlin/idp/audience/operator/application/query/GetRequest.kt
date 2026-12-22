package idp.audience.operator.application.query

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
 * What a request holds, without the address of its contact: operators see its domain alone. Not a data class: the reason is what an
 * operator wrote about a customer, and `toString` must not print it. An operator acts under its id, and its display name stands beside
 * it; a run of the CLI acts under its IAM name and has none.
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
)

data class RequestedEntitlements(
    val plan: Plan,
    val grants: List<Feature>,
    val overrides: Map<Limit, Long>,
)

data class ApprovalResponse(
    val operator: String,
    val operatorName: String?,
    val approvedAt: Instant,
)

/** The display name of each operator by the name it acts under, its id, removed operators included. */
internal fun OperatorsService.displayNames(): Map<String, String> = operators().associate { it.id.toString() to it.displayName }

/** [requiredApprovals] is the setting of now, not of the decision. */
internal fun TenantRequestView.response(
    requiredApprovals: Int,
    names: Map<String, String>,
) = RequestResponse(
    id,
    kind,
    status,
    author,
    names[author],
    tenantId,
    companyName,
    customerRef,
    subdomain,
    contactMask,
    from?.response(),
    to?.response(),
    approvals.map { ApprovalResponse(it.operator, names[it.operator], it.approvedAt) },
    requiredApprovals,
    decidedBy,
    decidedBy?.let(names::get),
    decidedAt,
    reason,
    createdAt,
)

private fun Entitlements.response() = RequestedEntitlements(plan, grants.sorted(), overrides.toSortedMap())

class GetRequestHandler(
    private val tenancy: TenancyService,
    private val operators: OperatorsService,
    private val requiredApprovals: Int,
) : MessageHandler<GetRequest, RequestResponse> {
    override val messageType = GetRequest::class

    override fun handle(message: GetRequest): RequestResponse =
        (tenancy.request(message.id) ?: throw TenantRequestNotFound(message.id)).response(requiredApprovals, operators.displayNames())
}
