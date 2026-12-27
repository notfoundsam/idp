package idp.worker.handlers

import idp.identity.application.DirectoryEvents
import idp.identity.application.DirectoryTokenService
import idp.identity.application.IdentityService
import idp.sharedkernel.outbox.EventHandler
import idp.sharedkernel.outbox.EventScope
import idp.sharedkernel.outbox.OutboxEvent
import idp.tenancy.application.TenancyService
import idp.worker.mail.Mail
import idp.worker.mail.MailDispatcher
import idp.worker.mail.MailTemplate
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

private val DAY: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd")

/**
 * Mails each active admin that a token of their directory ends soon. A retry after a send that failed partway mails again the admins it
 * reached before, in the same order. A token revoked meanwhile needs no mail.
 */
class DirectoryTokenMailHandler(
    private val tokens: DirectoryTokenService,
    private val identity: IdentityService,
    private val tenancy: TenancyService,
    private val mail: MailDispatcher,
) : EventHandler {
    override val name: String = "directory-token-mail"
    override val eventType: String = DirectoryEvents.TOKEN_EXPIRING
    override val scope: EventScope = EventScope.TENANT

    override fun handle(event: OutboxEvent) {
        val token = tokens.tokens().find { it.id == event.aggregateId } ?: return
        val site = tenancy.siteOf(event)
        val variables =
            mapOf(
                "tenant" to site.name,
                "token" to token.name,
                "day" to DAY.format(token.expiresAt.atOffset(ZoneOffset.UTC)),
                "link" to "https://${site.host}/console/admin/directory",
            )
        identity.activeAdmins().forEach { mail.send(Mail(it, MailTemplate.DIRECTORY_TOKEN_EXPIRING, variables)) }
    }
}
