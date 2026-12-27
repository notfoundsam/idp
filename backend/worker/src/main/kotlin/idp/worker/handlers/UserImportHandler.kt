package idp.worker.handlers

import idp.identity.application.UserImportService
import idp.sharedkernel.outbox.EventHandler
import idp.sharedkernel.outbox.EventScope
import idp.sharedkernel.outbox.OutboxEvent
import idp.sharedkernel.tenant.Feature
import idp.sharedkernel.tenant.TenantContext
import idp.sharedkernel.tenant.TenantStatus
import idp.tenancy.application.TenancyService
import java.util.UUID

/**
 * Takes one step of an import under the plan the tenant has now, so the user limit holds in `worker` too. A tenant that lost the
 * feature or was suspended meanwhile gets no more users and sends no more invitations.
 */
class UserImportHandler(
    override val name: String,
    override val eventType: String,
    private val tenancy: TenancyService,
    private val imports: UserImportService,
    private val step: (UUID, Long) -> Unit,
) : EventHandler {
    override val scope: EventScope = EventScope.TENANT

    override fun handle(event: OutboxEvent) {
        val tenant = tenancy.standing(checkNotNull(event.tenantId))
        val allowed = tenant.status == TenantStatus.ACTIVE && tenant.entitlements.has(Feature.DIRECTORY_IMPORT)
        TenantContext.with(TenantContext.current().copy(entitlements = tenant.entitlements)) {
            if (allowed) step(event.aggregateId, event.aggregateVersion) else imports.stop(event.aggregateId, event.aggregateVersion)
        }
    }
}
