package idp.worker

import idp.catalog.application.AccountsFailure
import idp.catalog.application.ProductOutages
import idp.outbound.application.OutboundService
import idp.sharedkernel.observability.Failures
import idp.sharedkernel.scheduling.JobLease
import idp.sharedkernel.scheduling.ScheduledJob
import idp.sharedkernel.tenant.Feature
import idp.sharedkernel.tenant.TenantContext
import idp.sharedkernel.tenant.TenantStatus
import idp.tenancy.application.TenancyService
import java.time.Duration

/** Gathers what our products fail with across the tenants, so the operators get one mail for a product and not one for each tenant. */
class ProductOutageJob(
    private val tenancy: TenancyService,
    private val outbound: OutboundService,
    private val outages: ProductOutages,
    private val failures: Failures,
    override val interval: Duration = Duration.ofMinutes(15),
) : ScheduledJob {
    override val name: String = "product-outages"

    override fun run(lease: JobLease) {
        val failing = mutableListOf<AccountsFailure>()
        val completed =
            tenancy.forEachTenantWithKek(name, lease, failures) { tenant ->
                if (tenant.status == TenantStatus.ACTIVE && tenant.entitlements.has(Feature.OUTBOUND_SCIM)) {
                    TenantContext.with(TenantContext(tenant.id, tenant.kekUri)) { outbound.failingProducts() }.forEach {
                        failing += AccountsFailure(it.productId, it.problem.name, it.since)
                    }
                }
            }
        if (completed) outages.report(failing)
    }
}
