package idp.audience.operator.web

import idp.audience.operator.application.command.CancelOffboarding
import idp.audience.operator.application.command.OffboardTenant
import idp.audience.operator.application.command.ResumeTenant
import idp.audience.operator.application.command.SuspendTenant
import idp.audience.operator.application.query.GetTenant
import idp.audience.operator.application.query.ListTenants
import idp.audience.operator.application.query.ListedTenantResponse
import idp.audience.operator.application.query.TenantResponse
import idp.sharedkernel.bus.CommandBus
import idp.sharedkernel.bus.QueryBus
import idp.sharedkernel.tenant.Plan
import idp.sharedkernel.tenant.TenantStatus
import idp.tenancy.application.ListedCursor
import idp.tenancy.application.TenantFilter
import org.springframework.http.HttpStatus
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController
import java.time.Instant
import java.util.UUID

private const val TENANTS_ON_A_PAGE = 50

/** [next] is null on the last page. */
data class TenantListResponse(
    val tenants: List<ListedTenantResponse>,
    val next: CursorResponse?,
)

data class OffboardingResponse(
    val deletionAfter: Instant,
)

/** What stays direct: an operator stops, resumes or offboards a tenant alone. */
@RestController
@RequestMapping("/api")
class TenantOpsController(
    private val commands: CommandBus,
    private val queries: QueryBus,
) {
    /** One more tenant than asked tells whether there is a next page. */
    @GetMapping("/tenants")
    fun tenants(
        @RequestParam("search", required = false) search: String?,
        @RequestParam("status", required = false) status: Set<TenantStatus>?,
        @RequestParam("plan", required = false) plan: Plan?,
        @RequestParam("limit", required = false) limit: Int?,
        @RequestParam("before", required = false) before: Instant?,
        @RequestParam("beforeId", required = false) beforeId: UUID?,
    ): TenantListResponse {
        val size = pageSize(limit, TENANTS_ON_A_PAGE)
        val read = queries.ask(ListTenants(TenantFilter(search, status.orEmpty(), plan), size + 1, cursor(before, beforeId)))
        val page = read.take(size)
        val next = if (read.size > size) page.last().let { ListedCursor(it.createdAt, it.id).response() } else null
        return TenantListResponse(page, next)
    }

    @GetMapping("/tenants/{id}")
    fun tenant(
        @PathVariable id: UUID,
    ): TenantResponse = queries.ask(GetTenant(id))

    @PostMapping("/tenants/{id}/suspend")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun suspend(
        @PathVariable id: UUID,
    ) = commands.dispatch(SuspendTenant(id))

    @PostMapping("/tenants/{id}/resume")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun resume(
        @PathVariable id: UUID,
    ) = commands.dispatch(ResumeTenant(id))

    @PostMapping("/tenants/{id}/offboarding")
    @ResponseStatus(HttpStatus.ACCEPTED)
    fun offboard(
        @PathVariable id: UUID,
    ) = OffboardingResponse(commands.dispatch(OffboardTenant(id)))

    @DeleteMapping("/tenants/{id}/offboarding")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun cancelOffboarding(
        @PathVariable id: UUID,
    ) = commands.dispatch(CancelOffboarding(id))
}
