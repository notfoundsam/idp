package idp.audience.operator.application.command

import idp.audience.operator.OperatorSecurityConfig
import idp.sharedkernel.audit.Actor
import idp.sharedkernel.security.SecurityContext
import idp.sharedkernel.web.ClientIp
import idp.tenancy.application.RequestChannel
import java.util.UUID

/** A handler runs behind Security, so a principal is here, and in this audience it is always an operator. */
internal fun operator(): Actor.Operator = checkNotNull(SecurityContext.currentOrNull()).actor as Actor.Operator

/** The id of the operator of a session. Only `Operator` reaches the messages that ask for it, and its name is its id. */
internal fun operatorId(): UUID = UUID.fromString(operator().name)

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
