package idp.audience.operator.application.command

import idp.sharedkernel.bus.Command
import idp.sharedkernel.bus.MessageHandler
import idp.sharedkernel.bus.TransactionScope
import idp.tenancy.application.BootstrappedServiceTenant
import idp.tenancy.application.TenancyService

/** Not a data class: `toString` must not print the contact. */
class BootstrapServiceTenant(
    val companyName: String,
    val contact: String,
) : Command<BootstrappedServiceTenant> {
    override val transaction = TransactionScope.PLATFORM
}

class BootstrapServiceTenantHandler(
    private val tenancy: TenancyService,
) : MessageHandler<BootstrapServiceTenant, BootstrappedServiceTenant> {
    override val messageType = BootstrapServiceTenant::class

    override fun handle(message: BootstrapServiceTenant): BootstrappedServiceTenant =
        tenancy.bootstrapServiceTenant(message.companyName, message.contact, operator(), channel(), operatorIp())
}
