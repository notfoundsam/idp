package idp.worker.handlers

import idp.catalog.application.CatalogEvents
import idp.catalog.application.ProductOutage
import idp.operators.application.OperatorsService
import idp.outbound.application.ProvisioningProblem
import idp.sharedkernel.outbox.EventHandler
import idp.sharedkernel.outbox.EventScope
import idp.sharedkernel.outbox.OutboxEvent
import idp.worker.mail.AddressedMail
import idp.worker.mail.MailDispatcher
import idp.worker.mail.MailTemplate

private const val ACTIVE = "ACTIVE"

/**
 * Mails every active operator that a product takes no accounts. It names no tenant. A retry after a send that failed partway mails again
 * the operators it reached before.
 */
class ProductOutageMailHandler(
    private val operators: OperatorsService,
    private val mail: MailDispatcher,
    private val opsHost: String,
) : EventHandler {
    override val name: String = "product-outage-mail"
    override val eventType: String = CatalogEvents.OUTAGE
    override val scope: EventScope = EventScope.PLATFORM

    override fun handle(event: OutboxEvent) {
        val outage = event.payload<ProductOutage>()
        val variables =
            mapOf(
                "host" to opsHost,
                "product" to outage.product,
                "since" to minuteOf(outage.since),
                "reason" to ProvisioningProblem.valueOf(outage.problem).reason(),
                "tenants" to "${outage.tenants}",
                "link" to "https://$opsHost/products/${event.aggregateId}",
            )
        operators
            .operators()
            .filter { it.status == ACTIVE }
            .forEach { mail.send(AddressedMail(it.email, it.id, MailTemplate.PRODUCT_OUTAGE, variables)) }
    }
}
