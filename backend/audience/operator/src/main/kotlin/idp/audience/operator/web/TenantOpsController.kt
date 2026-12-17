package idp.audience.operator.web

import idp.audience.operator.application.command.ApproveApplication
import idp.audience.operator.application.command.CancelOffboarding
import idp.audience.operator.application.command.ChangePlan
import idp.audience.operator.application.command.ClearLimitOverride
import idp.audience.operator.application.command.GrantFeature
import idp.audience.operator.application.command.OffboardTenant
import idp.audience.operator.application.command.OverrideLimit
import idp.audience.operator.application.command.ResumeTenant
import idp.audience.operator.application.command.RevokeFeature
import idp.audience.operator.application.command.SubmitApplication
import idp.audience.operator.application.command.SuspendTenant
import idp.audience.operator.application.command.reinvite.ReinviteAdmin
import idp.audience.operator.application.query.ApplicationResponse
import idp.audience.operator.application.query.GetApplication
import idp.audience.operator.application.query.GetTenant
import idp.audience.operator.application.query.TenantResponse
import idp.sharedkernel.bus.CommandBus
import idp.sharedkernel.bus.QueryBus
import idp.sharedkernel.tenant.Feature
import idp.sharedkernel.tenant.Limit
import idp.sharedkernel.tenant.Plan
import org.springframework.http.HttpStatus
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController
import java.time.Instant
import java.util.UUID

/** Not a data class: `toString` must not print the contact. */
class SubmitApplicationRequest(
    val companyName: String,
    val subdomain: String,
    val contact: String,
)

/** Not a data class: `toString` must not print the contact. */
class ReinviteAdminRequest(
    val contact: String,
)

data class ChangePlanRequest(
    val plan: Plan,
)

data class OverrideLimitRequest(
    val value: Long,
)

data class ApplicationCreatedResponse(
    val id: UUID,
)

data class OffboardingResponse(
    val deletionAfter: Instant,
)

@RestController
@RequestMapping("/api")
class TenantOpsController(
    private val commands: CommandBus,
    private val queries: QueryBus,
) {
    @PostMapping("/applications")
    @ResponseStatus(HttpStatus.CREATED)
    fun submit(
        @RequestBody request: SubmitApplicationRequest,
    ) = ApplicationCreatedResponse(commands.dispatch(SubmitApplication(request.companyName, request.subdomain, request.contact)))

    @GetMapping("/applications/{id}")
    fun application(
        @PathVariable id: UUID,
    ): ApplicationResponse = queries.ask(GetApplication(id))

    @PostMapping("/applications/{id}/approve")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun approve(
        @PathVariable id: UUID,
    ) = commands.dispatch(ApproveApplication(id))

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

    /** Answers the same whether the tenant knows the address or not: the operator sees nothing of it. */
    @PostMapping("/tenants/{id}/admin-reinvite")
    @ResponseStatus(HttpStatus.ACCEPTED)
    fun reinviteAdmin(
        @PathVariable id: UUID,
        @RequestBody request: ReinviteAdminRequest,
    ) = commands.dispatch(ReinviteAdmin(id, request.contact))

    @PutMapping("/tenants/{id}/plan")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun changePlan(
        @PathVariable id: UUID,
        @RequestBody request: ChangePlanRequest,
    ) = commands.dispatch(ChangePlan(id, request.plan))

    @PutMapping("/tenants/{id}/features/{feature}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun grantFeature(
        @PathVariable id: UUID,
        @PathVariable feature: Feature,
    ) = commands.dispatch(GrantFeature(id, feature))

    @DeleteMapping("/tenants/{id}/features/{feature}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun revokeFeature(
        @PathVariable id: UUID,
        @PathVariable feature: Feature,
    ) = commands.dispatch(RevokeFeature(id, feature))

    @PutMapping("/tenants/{id}/limits/{limit}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun overrideLimit(
        @PathVariable id: UUID,
        @PathVariable limit: Limit,
        @RequestBody request: OverrideLimitRequest,
    ) = commands.dispatch(OverrideLimit(id, limit, request.value))

    @DeleteMapping("/tenants/{id}/limits/{limit}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun clearLimitOverride(
        @PathVariable id: UUID,
        @PathVariable limit: Limit,
    ) = commands.dispatch(ClearLimitOverride(id, limit))
}
