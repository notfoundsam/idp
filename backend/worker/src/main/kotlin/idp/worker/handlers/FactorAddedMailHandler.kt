package idp.worker.handlers

import idp.identity.application.IdentityEvents
import idp.sharedkernel.outbox.EventHandler
import idp.sharedkernel.outbox.EventScope
import idp.sharedkernel.outbox.OutboxEvent
import idp.tenancy.application.TenancyService
import idp.worker.mail.Mail
import idp.worker.mail.MailDispatcher
import idp.worker.mail.MailTemplate

/** The first factor counts too: until it is there a password alone stands behind the account, so whoever stole it may have added it. */
class FactorAddedMailHandler private constructor(
    override val name: String,
    override val eventType: String,
    private val factor: String,
    private val tenancy: TenancyService,
    private val mail: MailDispatcher,
) : EventHandler {
    override val scope: EventScope = EventScope.TENANT

    override fun handle(event: OutboxEvent) {
        val site = tenancy.siteOf(event)
        val variables = mapOf("tenant" to site.name, "factor" to factor, "link" to "https://${site.host}/console/security")
        mail.send(Mail(event.aggregateId, MailTemplate.FACTOR_ADDED, variables))
    }

    companion object {
        fun passkey(
            tenancy: TenancyService,
            mail: MailDispatcher,
        ) = FactorAddedMailHandler("passkey-added-mail", IdentityEvents.PASSKEY_REGISTERED, "A passkey", tenancy, mail)

        fun totp(
            tenancy: TenancyService,
            mail: MailDispatcher,
        ) = FactorAddedMailHandler("totp-added-mail", IdentityEvents.TOTP_ENROLLED, "An authenticator app", tenancy, mail)
    }
}
