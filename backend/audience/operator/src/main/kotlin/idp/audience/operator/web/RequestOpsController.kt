package idp.audience.operator.web

import idp.audience.operator.application.command.ApproveRequest
import idp.audience.operator.application.command.CancelRequest
import idp.audience.operator.application.command.RejectRequest
import idp.audience.operator.application.command.RequestAdminReinvite
import idp.audience.operator.application.command.RequestEntitlements
import idp.audience.operator.application.command.SubmitTenantRequest
import idp.audience.operator.application.command.VetoRequest
import idp.audience.operator.application.query.GetRequest
import idp.audience.operator.application.query.ListRequests
import idp.audience.operator.application.query.REQUESTS_ON_A_PAGE
import idp.audience.operator.application.query.RequestResponse
import idp.sharedkernel.bus.CommandBus
import idp.sharedkernel.bus.QueryBus
import idp.sharedkernel.tenant.Feature
import idp.sharedkernel.tenant.Limit
import idp.sharedkernel.tenant.Plan
import org.springframework.http.HttpStatus
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.server.ResponseStatusException
import java.time.Instant
import java.util.UUID

/** Not a data class: `toString` must not print the contact. The elements may be null as far as JSON goes, so they are checked. */
class TenantRequestBody(
    val companyName: String,
    val customerRef: String? = null,
    val subdomain: String? = null,
    val contact: String,
    val plan: Plan,
    val grants: Set<Feature?> = emptySet(),
    val overrides: Map<Limit, Long?> = emptyMap(),
    val products: Set<UUID?> = emptySet(),
)

/** The elements may be null as far as JSON goes, so they are checked rather than trusted. */
data class EntitlementsRequestBody(
    val plan: Plan,
    val grants: Set<Feature?> = emptySet(),
    val overrides: Map<Limit, Long?> = emptyMap(),
    val products: Set<UUID?>? = null,
)

/** Not a data class: `toString` must not print the contact. */
class AdminReinviteRequestBody(
    val contact: String,
)

/** Not a data class: the reason is what an operator wrote about a customer. */
class RejectRequestBody(
    val reason: String,
)

/** Not a data class: the reason is what an operator wrote about a customer. */
class VetoRequestBody(
    val reason: String,
)

data class RequestCreatedResponse(
    val id: UUID,
)

/** [next] is null on the last page. */
data class RequestListResponse(
    val requests: List<RequestResponse>,
    val next: CursorResponse?,
)

/** Every change of a tenant's existence, entitlements or first admin waits here for the approvals of other operators. */
@RestController
@RequestMapping("/api")
class RequestOpsController(
    private val commands: CommandBus,
    private val queries: QueryBus,
) {
    @PostMapping("/requests/tenants")
    @ResponseStatus(HttpStatus.CREATED)
    fun requestTenant(
        @RequestBody body: TenantRequestBody,
    ) = RequestCreatedResponse(
        commands.dispatch(
            SubmitTenantRequest(
                body.companyName,
                body.customerRef,
                body.subdomain,
                body.contact,
                body.plan,
                checked(body.grants),
                checked(body.overrides),
                products(body.products),
            ),
        ),
    )

    @PostMapping("/tenants/{id}/requests/entitlements")
    @ResponseStatus(HttpStatus.CREATED)
    fun requestEntitlements(
        @PathVariable id: UUID,
        @RequestBody body: EntitlementsRequestBody,
    ) = RequestCreatedResponse(
        commands.dispatch(
            RequestEntitlements(
                id,
                body.plan,
                checked(body.grants),
                checked(body.overrides),
                body.products?.let(::products),
            ),
        ),
    )

    /** The answer is the same whether the tenant knows the address or not: the operator sees nothing of it. */
    @PostMapping("/tenants/{id}/requests/admin-reinvite")
    @ResponseStatus(HttpStatus.CREATED)
    fun requestAdminReinvite(
        @PathVariable id: UUID,
        @RequestBody body: AdminReinviteRequestBody,
    ) = RequestCreatedResponse(commands.dispatch(RequestAdminReinvite(id, body.contact)))

    @GetMapping("/requests")
    fun requests(
        @RequestParam("status", required = false) status: String?,
        @RequestParam("limit", required = false) limit: Int?,
        @RequestParam("before", required = false) before: Instant?,
        @RequestParam("beforeId", required = false) beforeId: UUID?,
    ): RequestListResponse {
        val listed = queries.ask(ListRequests(status, pageSize(limit, REQUESTS_ON_A_PAGE), cursor(before, beforeId)))
        return RequestListResponse(listed.requests, listed.next?.response())
    }

    @GetMapping("/requests/{id}")
    fun request(
        @PathVariable id: UUID,
    ): RequestResponse = queries.ask(GetRequest(id))

    @PostMapping("/requests/{id}/approve")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun approve(
        @PathVariable id: UUID,
    ) = commands.dispatch(ApproveRequest(id))

    @PostMapping("/requests/{id}/reject")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun reject(
        @PathVariable id: UUID,
        @RequestBody body: RejectRequestBody,
    ) = commands.dispatch(RejectRequest(id, body.reason))

    @PostMapping("/requests/{id}/veto")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun veto(
        @PathVariable id: UUID,
        @RequestBody body: VetoRequestBody,
    ) = commands.dispatch(VetoRequest(id, body.reason))

    @PostMapping("/requests/{id}/cancel")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun cancel(
        @PathVariable id: UUID,
    ) = commands.dispatch(CancelRequest(id))
}

private fun checked(grants: Set<Feature?>): Set<Feature> = grants.mapTo(mutableSetOf()) { it ?: malformed() }

private fun checked(overrides: Map<Limit, Long?>): Map<Limit, Long> = overrides.mapValues { (_, value) -> value ?: malformed() }

private fun products(ids: Set<UUID?>): Set<UUID> = ids.mapTo(mutableSetOf()) { it ?: malformed() }

private fun malformed(): Nothing = throw ResponseStatusException(HttpStatus.BAD_REQUEST)
