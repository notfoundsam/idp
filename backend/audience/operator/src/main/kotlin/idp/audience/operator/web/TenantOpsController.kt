package idp.audience.operator.web

import idp.audience.operator.application.command.CancelOffboarding
import idp.audience.operator.application.command.OffboardTenant
import idp.audience.operator.application.command.ResumeTenant
import idp.audience.operator.application.command.SuspendTenant
import idp.audience.operator.application.query.GetTenant
import idp.audience.operator.application.query.TenantResponse
import idp.sharedkernel.bus.CommandBus
import idp.sharedkernel.bus.QueryBus
import org.springframework.http.HttpStatus
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController
import java.time.Instant
import java.util.UUID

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
