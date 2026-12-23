package idp.audience.operator.application.command

import idp.audience.operator.application.WorkingHours
import idp.operators.application.OperatorsService
import idp.sharedkernel.bus.Command
import idp.sharedkernel.bus.MessageHandler
import idp.sharedkernel.bus.TransactionScope
import idp.sharedkernel.tenant.Entitlements
import idp.sharedkernel.tenant.Feature
import idp.sharedkernel.tenant.Limit
import idp.sharedkernel.tenant.Plan
import idp.tenancy.application.TenancyService
import java.time.Clock
import java.util.UUID

/** The whole target state: a grant or an override left out goes. */
data class RequestEntitlements(
    val tenantId: UUID,
    val plan: Plan,
    val grants: Set<Feature>,
    val overrides: Map<Limit, Long>,
) : Command<UUID> {
    override val transaction = TransactionScope.PLATFORM
}

class RequestEntitlementsHandler(
    private val tenancy: TenancyService,
    private val operators: OperatorsService,
    private val hours: WorkingHours,
    private val clock: Clock,
) : MessageHandler<RequestEntitlements, UUID> {
    override val messageType = RequestEntitlements::class

    override fun handle(message: RequestEntitlements): UUID {
        ensureWorkingHours(hours, clock)
        operators.holdCallerSessionUnlessCli()
        return tenancy.requestEntitlements(
            message.tenantId,
            Entitlements(message.plan, message.grants, message.overrides),
            operator(),
            channel(),
            operatorIp(),
        )
    }
}
