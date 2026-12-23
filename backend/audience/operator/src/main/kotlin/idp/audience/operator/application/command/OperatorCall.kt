package idp.audience.operator.application.command

import idp.audience.operator.OperatorSecurityConfig
import idp.audience.operator.application.OutsideWorkingHours
import idp.audience.operator.application.WorkingHours
import idp.operators.application.OperatorsService
import idp.sharedkernel.audit.Actor
import idp.sharedkernel.security.AccessDeniedException
import idp.sharedkernel.security.SecurityContext
import idp.sharedkernel.web.ClientIp
import idp.tenancy.application.RequestChannel
import java.time.Clock
import java.util.UUID

/** A handler runs behind Security, so a principal is here, and in this audience it is always an operator. */
internal fun operator(): Actor.Operator = checkNotNull(SecurityContext.currentOrNull()).actor as Actor.Operator

/** The id of the operator of a session. Only `Operator` reaches the messages that ask for it, and its name is its id. */
internal fun operatorId(): UUID = UUID.fromString(operator().name)

/**
 * For every write of a session: the session must still be live inside the command's transaction, which then holds the operator's
 * row, since the check before the command ran in a transaction of its own. A session that ended meanwhile is refused as if it had no
 * principal. A command that changes the operator's row holds it [exclusive]ly.
 */
internal fun OperatorsService.holdCallerSession(exclusive: Boolean = false) {
    val validFrom = checkNotNull(checkNotNull(SecurityContext.currentOrNull()).validFrom)
    if (!holdSession(operatorId(), validFrom, exclusive)) throw AccessDeniedException(authenticated = false)
}

/**
 * First in every handler that submits or approves, from the API and the CLI alike. Rejections, cancellations and the
 * break-glass stay open at any hour, since they stop a change or recover from a lockout. `ArchitectureRules` lists the commands.
 */
internal fun ensureWorkingHours(
    hours: WorkingHours,
    clock: Clock,
) {
    val now = clock.instant()
    hours.nextOpening(now)?.let { throw OutsideWorkingHours(it) }
}

/** As [holdCallerSession] for a session of `ops`. A run of the CLI has no session: IAM let it start, and nothing ends it meanwhile. */
internal fun OperatorsService.holdCallerSessionUnlessCli() {
    if (channel() == RequestChannel.API) holdCallerSession()
}

/** Empty in the CLI, which has no request. */
internal fun operatorIp(): String? = ClientIp.currentOrNull()?.address

/** Each run of the CLI has a name of its own, so the CLI is told apart by its role. */
internal fun channel(): RequestChannel =
    if (checkNotNull(SecurityContext.currentOrNull()).role ==
        OperatorSecurityConfig.OPERATOR_CLI
    ) {
        RequestChannel.CLI
    } else {
        RequestChannel.API
    }
