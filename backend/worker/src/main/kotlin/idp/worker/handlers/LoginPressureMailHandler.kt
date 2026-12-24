package idp.worker.handlers

import idp.audit.application.AuditService
import idp.authentication.application.AuthenticationEvents
import idp.authentication.application.LoginPressureAlert
import idp.identity.application.IdentityService
import idp.sharedkernel.outbox.EventHandler
import idp.sharedkernel.outbox.EventScope
import idp.sharedkernel.outbox.OutboxEvent
import idp.tenancy.application.TenancyService
import idp.worker.mail.Mail
import idp.worker.mail.MailDispatcher
import idp.worker.mail.MailTemplate
import org.slf4j.LoggerFactory
import java.time.Duration
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

private val securityEvents = LoggerFactory.getLogger("idp.security")
private val TIME: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm 'UTC'")
private val WINDOW: Duration = Duration.ofHours(1)

private val STEPS =
    mapOf(
        "navigation" to "opening the sign-in",
        "credential" to "checking passwords and codes",
        "mail" to "sending recovery mails",
    )

/**
 * Mails each active admin of the tenant in English, as every mail is, with counts only: no login, no address. The counts are of the hour
 * up to the refusal, never up to the handling, so a late or repeated delivery reports the same hour. `processed_events` commits only
 * after the whole handler, so a send that fails partway goes back to the outbox, and the retry mails again the admins it reached before
 * the failure. The admins go in the order of their ids, so the retry reaches them in the same order.
 */
class LoginPressureMailHandler(
    private val identity: IdentityService,
    private val audit: AuditService,
    private val tenancy: TenancyService,
    private val mail: MailDispatcher,
) : EventHandler {
    override val name: String = "login-pressure-mail"
    override val eventType: String = AuthenticationEvents.LOGIN_PRESSURE
    override val scope: EventScope = EventScope.TENANT

    override fun handle(event: OutboxEvent) {
        val alert = event.payload<LoginPressureAlert>()
        val failed = audit.failedLogins(alert.at.minus(WINDOW), alert.at)
        val site = tenancy.siteOf(event)
        val variables =
            mapOf(
                "tenant" to site.name,
                "time" to TIME.format(alert.at.atOffset(ZoneOffset.UTC)),
                "limits" to limits(alert),
                "attempts" to failed.attempts.toString(),
                "accounts" to failed.accounts.toString(),
                "link" to "https://${site.host}/console/admin/audit",
            )
        val admins = identity.activeAdmins()
        admins.forEach { mail.send(Mail(it, MailTemplate.LOGIN_PRESSURE, variables)) }
        securityEvents.info(
            "event=login.pressure_mailed tenant={} budget={} steps={} admins={}",
            event.aggregateId,
            alert.budget,
            alert.steps,
            admins.size,
        )
    }

    /** Only the budget of unknown devices spares the devices that signed in before. */
    private fun limits(alert: LoginPressureAlert): String {
        val what = STEPS[alert.steps] ?: "sign-ins"
        return when (alert.budget) {
            "unknown" -> "For now, $what is limited for new devices. Devices that signed in before work as usual."
            else -> "For now, $what is limited for every device, including those that signed in before."
        }
    }
}
