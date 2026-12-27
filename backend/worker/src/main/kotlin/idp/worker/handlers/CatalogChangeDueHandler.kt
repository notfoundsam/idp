package idp.worker.handlers

import idp.catalog.application.CatalogEvents
import idp.catalog.application.CatalogService
import idp.sharedkernel.outbox.EventHandler
import idp.sharedkernel.outbox.EventScope
import idp.sharedkernel.outbox.OutboxEvent
import org.slf4j.LoggerFactory
import java.time.Instant

private val log = LoggerFactory.getLogger(CatalogChangeDueHandler::class.java)

/** As [OperatorChangeDueHandler], for a change of the catalog, counting only the approvals for which [counts] holds. */
class CatalogChangeDueHandler(
    private val catalog: CatalogService,
    private val counts: (String, Instant) -> Boolean,
) : EventHandler {
    override val name: String = "catalog-change-due"
    override val eventType: String = CatalogEvents.CHANGE_DUE
    override val scope: EventScope = EventScope.PLATFORM

    override fun handle(event: OutboxEvent) {
        val outcome = catalog.applyScheduled(event.aggregateId, event.aggregateVersion, counts)
        log.info("Catalog change {} at version {}: {}", event.aggregateId, event.aggregateVersion, outcome)
    }
}
