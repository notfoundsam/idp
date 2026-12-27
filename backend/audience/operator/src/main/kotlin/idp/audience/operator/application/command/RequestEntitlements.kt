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
import java.util.UUID

/**
 * The whole target state: a grant or an override left out goes. Only [products] may be left out as a whole, and the tenant then keeps
 * those it holds, so nobody loses a product to a request about the plan.
 */
data class RequestEntitlements(
    val tenantId: UUID,
    val plan: Plan,
    val grants: Set<Feature>,
    val overrides: Map<Limit, Long>,
    val products: Set<UUID>? = null,
) : Command<UUID> {
    override val transaction = TransactionScope.PLATFORM
}

class RequestEntitlementsHandler(
    private val tenancy: TenancyService,
    private val operators: OperatorsService,
    private val hours: WorkingHours,
    private val catalog: CatalogService,
) : MessageHandler<RequestEntitlements, UUID> {
    override val messageType = RequestEntitlements::class

    override fun handle(message: RequestEntitlements): UUID {
        hours.ensureOpen()
        operators.holdCallerSessionUnlessCli()
        val held =
            tenancy
                .tenant(message.tenantId)
                ?.products
                .orEmpty()
                .map { it.productId }
        catalog.ensureOffered(message.products.orEmpty() - held.toSet())
        return tenancy.requestEntitlements(
            message.tenantId,
            Entitlements(message.plan, message.grants, message.overrides),
            operator(),
            channel(),
            operatorIp(),
            message.products,
        )
    }
}
