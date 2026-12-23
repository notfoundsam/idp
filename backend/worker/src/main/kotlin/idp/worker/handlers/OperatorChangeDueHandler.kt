package idp.worker.handlers

import idp.operators.application.ApproverGrants
import idp.operators.application.OperatorChangesService
import idp.operators.application.OperatorEvents
import idp.sharedkernel.outbox.EventHandler
import idp.sharedkernel.outbox.EventScope
import idp.sharedkernel.outbox.OutboxEvent
import org.slf4j.LoggerFactory

private val log = LoggerFactory.getLogger(OperatorChangeDueHandler::class.java)

/**
 * Applies an operator change once its delay ran out, under the settings of this task, which match those of `ops`. A change vetoed or
 * already applied since the event was published is left alone, so a redelivery does nothing. A change not due yet, or any failure that
 * is not the change's own, goes back to the outbox. An event the outbox gives up on leaves the change scheduled until a veto.
 */
class OperatorChangeDueHandler(
    private val changes: OperatorChangesService,
    private val requiredApprovals: Int,
    private val grants: ApproverGrants,
) : EventHandler {
    override val name: String = "operator-change-due"
    override val eventType: String = OperatorEvents.CHANGE_DUE
    override val scope: EventScope = EventScope.PLATFORM

    override fun handle(event: OutboxEvent) {
        val outcome = changes.applyScheduled(event.aggregateId, event.aggregateVersion, requiredApprovals, grants)
        log.info("Operator change {} at version {}: {}", event.aggregateId, event.aggregateVersion, outcome)
    }
}
