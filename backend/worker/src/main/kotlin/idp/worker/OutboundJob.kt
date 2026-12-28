package idp.worker

import idp.outbound.application.OutboundService
import idp.sharedkernel.observability.Failures
import idp.sharedkernel.scheduling.JobLease
import idp.sharedkernel.scheduling.ScheduledJob
import idp.sharedkernel.tenant.Feature
import idp.sharedkernel.tenant.TenantContext
import idp.sharedkernel.tenant.TenantStatus
import idp.tenancy.application.TenancyService
import java.time.Duration

/** Compares every service with the IdP once a day, whatever the events said. */
class OutboundJob(
    private val tenancy: TenancyService,
    private val outbound: OutboundService,
    private val failures: Failures,
    override val interval: Duration = Duration.ofDays(1),
) : ScheduledJob {
    override val name: String = "outbound-nightly"

    override fun run(lease: JobLease) {
        tenancy.forEachTenantWithKek(name, lease, failures) { tenant ->
            if (tenant.status == TenantStatus.ACTIVE && tenant.entitlements.has(Feature.OUTBOUND_SCIM)) {
                TenantContext.with(TenantContext(tenant.id, tenant.kekUri)) { outbound.requestNightly() }
            }
        }
    }
}
