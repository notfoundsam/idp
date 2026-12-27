package idp.audience.operator.application.command

import idp.audience.operator.application.WorkingHours
import idp.catalog.application.CatalogService
import idp.operators.application.OperatorsService
import idp.sharedkernel.bus.Command
import idp.sharedkernel.bus.MessageHandler
import idp.sharedkernel.bus.TransactionScope
import idp.sharedkernel.tenant.Entitlements
import idp.sharedkernel.tenant.Feature
import idp.sharedkernel.tenant.Limit
import idp.sharedkernel.tenant.Plan
import idp.tenancy.application.TenancyService
import idp.tenancy.application.TenantCreation
import java.util.UUID

/** Not a data class: `toString` must not print the contact. */
class SubmitTenantRequest(
    val companyName: String,
    val customerRef: String?,
    val subdomain: String?,
    val contact: String,
    val plan: Plan,
    val grants: Set<Feature>,
    val overrides: Map<Limit, Long>,
    val products: Set<UUID> = emptySet(),
) : Command<UUID> {
    override val transaction = TransactionScope.PLATFORM
}

class SubmitTenantRequestHandler(
    private val tenancy: TenancyService,
    private val operators: OperatorsService,
    private val hours: WorkingHours,
    private val catalog: CatalogService,
) : MessageHandler<SubmitTenantRequest, UUID> {
    override val messageType = SubmitTenantRequest::class

    override fun handle(message: SubmitTenantRequest): UUID {
        hours.ensureOpen()
        operators.holdCallerSessionUnlessCli()
        catalog.ensureOffered(message.products)
        return tenancy.submitCreation(
            TenantCreation(
                message.companyName,
                message.customerRef,
                message.subdomain,
                message.contact,
                Entitlements(message.plan, message.grants, message.overrides),
                message.products,
            ),
            operator(),
            channel(),
            operatorIp(),
        )
    }
}
