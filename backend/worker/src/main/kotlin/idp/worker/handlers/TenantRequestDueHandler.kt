package idp.worker.handlers

import idp.sharedkernel.outbox.EventHandler
import idp.sharedkernel.outbox.EventScope
import idp.sharedkernel.outbox.OutboxEvent
import idp.tenancy.application.TenancyEvents
import idp.tenancy.application.TenancyService
import org.slf4j.LoggerFactory
import java.time.Instant

private val log = LoggerFactory.getLogger(TenantRequestDueHandler::class.java)

/**
 * Applies a re-invite once its delay ran out, under the number of approvals of this task, which matches that of `ops`, counting only
 * the approvals for which [counts] holds. Applying publishes the event [ReinviteAdminHandler] acts on, so the invitation itself is the
 * step a re-invite always took. A request vetoed or already applied since the event was published is left alone, so a redelivery does
 * nothing. A request not due yet, or any failure that is not the request's own, goes back to the outbox.
 */
class TenantRequestDueHandler(
    private val tenancy: TenancyService,
    private val requiredApprovals: Int,
    private val counts: (String, Instant) -> Boolean,
) : EventHandler {
    override val name: String = "tenant-request-due"
    override val eventType: String = TenancyEvents.REQUEST_DUE
    override val scope: EventScope = EventScope.PLATFORM

    override fun handle(event: OutboxEvent) {
        val outcome = tenancy.applyScheduledReinvite(event.aggregateId, event.aggregateVersion, requiredApprovals, counts)
        log.info("Tenant request {} at version {}: {}", event.aggregateId, event.aggregateVersion, outcome)
    }
}
