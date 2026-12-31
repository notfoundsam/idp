package idp.audience.admin.web

import idp.audience.admin.application.command.ActivateProvisioning
import idp.audience.admin.application.command.CheckProvisioning
import idp.audience.admin.application.command.ConnectProvisioning
import idp.audience.admin.application.command.PauseProvisioning
import idp.audience.admin.application.command.RemoveProvisioning
import idp.audience.admin.application.command.SyncProvisioning
import idp.audience.admin.application.query.AccountsAddress
import idp.audience.admin.application.query.GetProvisioning
import idp.outbound.application.ConnectionView
import idp.outbound.application.ProvisioningProblem
import idp.sharedkernel.bus.CommandBus
import idp.sharedkernel.bus.QueryBus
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

enum class ProvisioningFault {
    UNREACHABLE,
    TLS,
    NOT_ALLOWED,
    UNAUTHORIZED,
    NOT_FOUND,
    THROTTLED,
    SERVER_ERROR,
    NOT_SCIM,
    REFUSED,
    CONFLICT,
    NO_EMAIL,
    NOT_DELETED,
}

/** Not a data class: `toString` must not print the token. */
class ProvisioningConnectionRequest(
    val url: String,
    val token: String,
)

data class AccountProblemResponse(
    val userId: UUID,
    val problem: ProvisioningFault,
)

data class ProvisioningStateResponse(
    val url: String?,
    val enabled: Boolean,
    val checkedAt: Instant?,
    val problem: ProvisioningFault?,
    val problemSince: Instant?,
    val syncedAt: Instant?,
    val working: Boolean,
    val accounts: Int,
    val problemCount: Int,
    val problems: List<AccountProblemResponse>,
)

data class ProvisioningResponse(
    val address: AccountsAddress,
    val connection: ProvisioningStateResponse?,
    val people: Int,
)

/** The names match one to one, as `AdminContractTest` proves. */
private fun ProvisioningProblem.fault() = ProvisioningFault.valueOf(name)

private fun ConnectionView.response() =
    ProvisioningStateResponse(
        url,
        enabled,
        checkedAt,
        problem?.fault(),
        problemSince,
        syncedAt,
        working,
        activeAccounts,
        problemCount,
        problems.map { AccountProblemResponse(it.userId, it.problem.fault()) },
    )

/** The calls of the service itself come from `worker`, never from here. */
@RestController
@RequestMapping("/api/admin/service-providers/{id}/provisioning")
class AdminProvisioningController(
    private val commands: CommandBus,
    private val queries: QueryBus,
) {
    @GetMapping
    fun provisioning(
        @PathVariable id: UUID,
    ) = queries.ask(GetProvisioning(id)).run { ProvisioningResponse(address, connection?.response(), people) }

    @PutMapping
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun connect(
        @PathVariable id: UUID,
        @RequestBody request: ProvisioningConnectionRequest,
    ) = commands.dispatch(ConnectProvisioning(id, request.url, request.token))

    @PostMapping("/check")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun check(
        @PathVariable id: UUID,
    ) = commands.dispatch(CheckProvisioning(id))

    @PostMapping("/activation")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun activate(
        @PathVariable id: UUID,
    ) = commands.dispatch(ActivateProvisioning(id))

    @PostMapping("/pause")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun pause(
        @PathVariable id: UUID,
    ) = commands.dispatch(PauseProvisioning(id))

    @PostMapping("/sync")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun sync(
        @PathVariable id: UUID,
    ) = commands.dispatch(SyncProvisioning(id))

    @DeleteMapping
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun remove(
        @PathVariable id: UUID,
    ) = commands.dispatch(RemoveProvisioning(id))
}
