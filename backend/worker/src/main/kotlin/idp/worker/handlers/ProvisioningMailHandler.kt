package idp.worker.handlers

import idp.federation.application.FederationService
import idp.identity.application.IdentityService
import idp.outbound.application.OutboundEvents
import idp.outbound.application.OutboundService
import idp.sharedkernel.outbox.EventHandler
import idp.sharedkernel.outbox.EventScope
import idp.sharedkernel.outbox.OutboxEvent
import idp.tenancy.application.TenancyService
import idp.worker.mail.Mail
import idp.worker.mail.MailDispatcher
import idp.worker.mail.MailTemplate

/**
 * Mails each active admin that a service was not reached for a day. A retry after a send that failed partway mails again the admins it
 * reached before, in the same order. A connection that works again, is paused or gone needs no mail.
 */
class ProvisioningMailHandler(
    private val outbound: OutboundService,
    private val federation: FederationService,
    private val identity: IdentityService,
    private val tenancy: TenancyService,
    private val mail: MailDispatcher,
) : EventHandler {
    override val name: String = "provisioning-mail"
    override val eventType: String = OutboundEvents.BROKEN
    override val scope: EventScope = EventScope.TENANT

    override fun handle(event: OutboxEvent) {
        val connection = outbound.connection(event.aggregateId)?.takeIf { it.enabled } ?: return
        val problem = connection.problem ?: return
        val service = federation.serviceProvider(event.aggregateId) ?: return
        val site = tenancy.siteOf(event)
        val variables =
            mapOf(
                "tenant" to site.name,
                "service" to service.name,
                "since" to minuteOf(checkNotNull(connection.problemSince)),
                "reason" to problem.reason(),
                "link" to "https://${site.host}/console/admin/service-providers/${service.id}/provisioning",
            )
        identity.activeAdmins().forEach { mail.send(Mail(it, MailTemplate.PROVISIONING_BROKEN, variables)) }
    }
}
