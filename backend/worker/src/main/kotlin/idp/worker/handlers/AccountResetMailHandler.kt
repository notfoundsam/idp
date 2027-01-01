package idp.worker.handlers

import idp.identity.application.IdentityEvents
import idp.sharedkernel.outbox.EventHandler
import idp.sharedkernel.outbox.EventScope
import idp.sharedkernel.outbox.OutboxEvent
import idp.tenancy.application.TenancyService
import idp.worker.mail.Mail
import idp.worker.mail.MailDispatcher
import idp.worker.mail.MailTemplate

/** Tells the owner of an account what somebody else may have reset. A user without an email reads of it at a later login instead. */
class AccountResetMailHandler private constructor(
    override val name: String,
    override val eventType: String,
    private val template: MailTemplate,
    private val path: String,
    private val tenancy: TenancyService,
    private val mail: MailDispatcher,
) : EventHandler {
    override val scope: EventScope = EventScope.TENANT

    override fun handle(event: OutboxEvent) {
        val site = tenancy.siteOf(event)
        mail.send(Mail(event.aggregateId, template, mapOf("tenant" to site.name, "link" to "https://${site.host}$path")))
    }

    companion object {
        /** Whoever set the password read the mail with the link, so the way back is another link and not a login. */
        fun password(
            tenancy: TenancyService,
            mail: MailDispatcher,
        ) = AccountResetMailHandler(
            "password-changed-mail",
            IdentityEvents.PASSWORD_RESET,
            MailTemplate.PASSWORD_CHANGED,
            "/login/forgot-password",
            tenancy,
            mail,
        )

        fun mfa(
            tenancy: TenancyService,
            mail: MailDispatcher,
        ) = AccountResetMailHandler(
            "mfa-reset-mail",
            IdentityEvents.MFA_RESET,
            MailTemplate.MFA_RESET,
            "/console/security",
            tenancy,
            mail,
        )
    }
}
