package idp.audience.operator.application.command

import idp.sharedkernel.bus.Command
import idp.sharedkernel.bus.MessageHandler
import idp.sharedkernel.bus.TransactionScope
import idp.tenancy.application.TenancyService
import java.util.UUID

/** Not a data class: `toString` must not print the contact. */
class ReinviteServiceTenantAdmin(
    val contact: String,
) : Command<UUID> {
    override val transaction = TransactionScope.PLATFORM
}

/** Break-glass of the CLI, for when no operator can log in to approve. See `docs/security/tenant-admin-recovery-runbook.md`. */
class ReinviteServiceTenantAdminHandler(
    private val tenancy: TenancyService,
) : MessageHandler<ReinviteServiceTenantAdmin, UUID> {
    override val messageType = ReinviteServiceTenantAdmin::class

    override fun handle(message: ReinviteServiceTenantAdmin): UUID =
        tenancy.reinviteServiceTenantAdmin(message.contact, operator(), channel(), operatorIp())
}
