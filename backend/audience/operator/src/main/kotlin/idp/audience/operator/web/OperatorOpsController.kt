package idp.audience.operator.web

import idp.audience.operator.application.command.AddPasskey
import idp.audience.operator.application.command.ApproveOperatorChange
import idp.audience.operator.application.command.BeginPasskeyAddition
import idp.audience.operator.application.command.CancelOperatorChange
import idp.audience.operator.application.command.OperatorChangeKind
import idp.audience.operator.application.command.RejectOperatorChange
import idp.audience.operator.application.command.RemovePasskey
import idp.audience.operator.application.command.SubmitOperatorChange
import idp.audience.operator.application.command.VetoOperatorChange
import idp.audience.operator.application.query.GetOperatorChange
import idp.audience.operator.application.query.ListOperatorChanges
import idp.audience.operator.application.query.ListOperators
import idp.audience.operator.application.query.ListPasskeys
import idp.audience.operator.application.query.OperatorChangeResponse
import idp.audience.operator.application.query.OperatorResponse
import idp.audience.operator.application.query.PasskeyResponse
import idp.operators.application.OperatorAttestation
import idp.sharedkernel.bus.CommandBus
import idp.sharedkernel.bus.QueryBus
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.springframework.http.HttpStatus
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController
import java.util.UUID

class PasskeyAttestationBody(
    val attestationObject: String,
    val clientDataJson: String,
    val label: String? = null,
)

data class OperatorChangeBody(
    val kind: OperatorChangeKind,
    val displayName: String? = null,
    val email: String? = null,
    val operatorId: UUID? = null,
)

/** Not a data class: the reason is what an operator wrote about a colleague. */
class RejectOperatorChangeBody(
    val reason: String,
)

/** Not a data class: the reason is what an operator wrote about a colleague. */
class VetoOperatorChangeBody(
    val reason: String,
)

data class PasskeyListResponse(
    val passkeys: List<PasskeyResponse>,
)

data class PasskeyCreatedResponse(
    val id: UUID,
)

data class OperatorChangeCreatedResponse(
    val id: UUID,
)

data class OperatorListResponse(
    val operators: List<OperatorResponse>,
)

data class OperatorChangeListResponse(
    val changes: List<OperatorChangeResponse>,
)

/**
 * The passkeys of the operator of the session, and who the operators are. Every change of who is an operator waits here for the
 * approvals of operators other than its author and its target, and a scheduled one for its time, unless an operator vetoes it.
 */
@RestController
@RequestMapping("/api")
class OperatorOpsController(
    private val commands: CommandBus,
    private val queries: QueryBus,
    private val sessions: OperatorSessions,
) {
    @GetMapping("/me/passkeys")
    fun passkeys() = PasskeyListResponse(queries.ask(ListPasskeys()))

    @PostMapping("/me/passkeys/options")
    fun passkeyOptions(http: HttpServletRequest): EnrolmentOptionsResponse {
        val options = commands.dispatch(BeginPasskeyAddition())
        sessions.keepChallenge(http, options.challenge)
        return options.response(http.serverName)
    }

    @PostMapping("/me/passkeys")
    @ResponseStatus(HttpStatus.CREATED)
    fun addPasskey(
        @RequestBody body: PasskeyAttestationBody,
        http: HttpServletRequest,
    ): PasskeyCreatedResponse {
        val attestation = OperatorAttestation(decoded(body.attestationObject), decoded(body.clientDataJson))
        return PasskeyCreatedResponse(commands.dispatch(AddPasskey(attestation, sessions.challenge(http), http.serverName, body.label)))
    }

    @DeleteMapping("/me/passkeys/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun removePasskey(
        @PathVariable id: UUID,
        http: HttpServletRequest,
        response: HttpServletResponse,
    ) {
        val endedAt = commands.dispatch(RemovePasskey(id))
        sessions.continueAfter(http, response, endedAt)
    }

    @GetMapping("/operators")
    fun operators() = OperatorListResponse(queries.ask(ListOperators()))

    @GetMapping("/operator-changes")
    fun changes(
        @RequestParam("status", required = false) status: String?,
    ) = OperatorChangeListResponse(queries.ask(ListOperatorChanges(status)))

    @PostMapping("/operator-changes")
    @ResponseStatus(HttpStatus.CREATED)
    fun submit(
        @RequestBody body: OperatorChangeBody,
    ) = OperatorChangeCreatedResponse(commands.dispatch(SubmitOperatorChange(body.kind, body.displayName, body.email, body.operatorId)))

    @GetMapping("/operator-changes/{id}")
    fun change(
        @PathVariable id: UUID,
    ): OperatorChangeResponse = queries.ask(GetOperatorChange(id))

    @PostMapping("/operator-changes/{id}/approve")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun approve(
        @PathVariable id: UUID,
    ) = commands.dispatch(ApproveOperatorChange(id))

    @PostMapping("/operator-changes/{id}/reject")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun reject(
        @PathVariable id: UUID,
        @RequestBody body: RejectOperatorChangeBody,
    ) = commands.dispatch(RejectOperatorChange(id, body.reason))

    @PostMapping("/operator-changes/{id}/veto")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun veto(
        @PathVariable id: UUID,
        @RequestBody body: VetoOperatorChangeBody,
    ) = commands.dispatch(VetoOperatorChange(id, body.reason))

    @PostMapping("/operator-changes/{id}/cancel")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun cancel(
        @PathVariable id: UUID,
    ) = commands.dispatch(CancelOperatorChange(id))
}
