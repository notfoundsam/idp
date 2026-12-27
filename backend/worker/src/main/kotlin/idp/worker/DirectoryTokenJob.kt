package idp.worker

import idp.identity.application.DirectoryTokenService
import idp.sharedkernel.observability.Failures
import idp.sharedkernel.scheduling.JobLease
import idp.sharedkernel.scheduling.ScheduledJob
import idp.sharedkernel.tenant.TenantContext
import idp.tenancy.application.TenancyService
import java.time.Duration

/** Finds the directory tokens that end soon, once each. The mails go out by an event, so one that fails is sent again. */
class DirectoryTokenJob(
    private val tenancy: TenancyService,
    private val tokens: DirectoryTokenService,
    private val failures: Failures,
    override val interval: Duration = Duration.ofHours(6),
) : ScheduledJob {
    override val name: String = "directory-tokens"

    override fun run(lease: JobLease) {
        tenancy.forEachTenantWithKek(name, lease, failures) { tenant ->
            TenantContext.with(TenantContext(tenant.id, tenant.kekUri)) { tokens.announceExpiring() }
        }
    }
}
