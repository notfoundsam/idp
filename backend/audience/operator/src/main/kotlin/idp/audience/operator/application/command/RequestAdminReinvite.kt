package idp.audience.operator.application.command

import idp.audience.operator.application.WorkingHours
import idp.operators.application.OperatorsService
import idp.sharedkernel.bus.Command
import idp.sharedkernel.bus.MessageHandler
import idp.sharedkernel.bus.TransactionScope
import idp.tenancy.application.TenancyService
import java.time.Clock
import java.util.UUID

/** Not a data class: `toString` must not print the contact. */
class RequestAdminReinvite(
    val tenantId: UUID,
    val contact: String,
) : Command<UUID> {
    override val transaction = TransactionScope.PLATFORM
}

/** Its approval leaves a sealed address for `worker`, which alone can reach the tenant. See `docs/security/tenant-admin-recovery-runbook.md`. */
class RequestAdminReinviteHandler(
    private val tenancy: TenancyService,
    private val operators: OperatorsService,
    private val hours: WorkingHours,
    private val clock: Clock,
) : MessageHandler<RequestAdminReinvite, UUID> {
    override val messageType = RequestAdminReinvite::class

    override fun handle(message: RequestAdminReinvite): UUID {
        ensureWorkingHours(hours, clock)
        operators.holdCallerSessionUnlessCli()
        return tenancy.requestReinvite(message.tenantId, message.contact, operator(), channel(), operatorIp())
    }
}
