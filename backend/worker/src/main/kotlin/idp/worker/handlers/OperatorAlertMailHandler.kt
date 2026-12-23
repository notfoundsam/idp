package idp.worker.handlers

import idp.operators.application.OperatorAlert
import idp.operators.application.OperatorAlertFact
import idp.operators.application.OperatorEvents
import idp.operators.application.OperatorsService
import idp.sharedkernel.outbox.EventHandler
import idp.sharedkernel.outbox.EventScope
import idp.sharedkernel.outbox.OutboxEvent
import idp.tenancy.application.TenancyEvents
import idp.tenancy.application.TenantRequestAlert
import idp.worker.mail.AddressedMail
import idp.worker.mail.MailDispatcher
import idp.worker.mail.MailTemplate
import org.slf4j.LoggerFactory
import java.time.DateTimeException
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

private val securityEvents = LoggerFactory.getLogger("idp.security")
private val TIME: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")
private const val ACTIVE = "ACTIVE"
private const val NONE = "-"

/** One address, as Terraform checks it: a local part, an `@` and a domain, no spaces. */
private val ADDRESS = Regex("""[^@\s]+@[^@\s]+\.[^@\s]+""")

private val KINDS =
    mapOf(
        "ADD" to "add an operator",
        "REENROL" to "re-enrol an operator: its passkeys and sessions go, and it enrols again",
        "REMOVE" to "remove an operator",
        "GRANT_APPROVER" to "make an operator an approver",
        "REVOKE_APPROVER" to "take the approver flag from an operator",
        "REINVITE" to "invite the first admin of a tenant again",
    )

/** The settings both alert handlers share, checked once at startup. */
class OperatorAlerts private constructor(
    private val securityAddress: String,
    private val zone: ZoneId,
) {
    fun handler(
        source: AlertSource,
        operators: OperatorsService,
        mail: MailDispatcher,
        opsHost: String,
    ) = OperatorAlertMailHandler(source, operators, mail, opsHost, securityAddress, zone)

    companion object {
        /** [zone] is that of the working hours of `ops`, in which a scheduled change's time is shown besides UTC. */
        fun of(
            securityAddress: String,
            zone: String,
        ): OperatorAlerts {
            val address = securityAddress.trim()
            require(ADDRESS.matches(address)) { "idp.ops.security-alert-email must be one email address" }
            val zoneId =
                try {
                    ZoneId.of(zone.trim())
                } catch (_: DateTimeException) {
                    throw IllegalArgumentException("idp.ops.working-hours.zone must name a time zone such as Europe/Berlin, not '$zone'")
                }
            return OperatorAlerts(address, zoneId)
        }
    }
}

/** Which context's alerts a handler mails. */
enum class AlertSource(
    val eventType: String,
    val handlerName: String,
) {
    OPERATORS(OperatorEvents.ALERT, "operator-alert-mail"),
    TENANT_REQUESTS(TenancyEvents.REQUEST_ALERT, "tenant-request-alert-mail"),
}

/** The facts of both contexts: those of tenant requests are a subset of those of operators. */
private enum class Fact {
    SCHEDULED,
    VETOED,
    APPLIED,
    FAILED,
    BREAK_GLASS,
}

/** An alert of either context, as the mail tells it. */
private class Alert(
    val fact: Fact,
    val subject: String,
    val kind: String,
    val target: String?,
    val author: String,
    val by: String?,
    val effectiveAt: Instant?,
    val path: String,
    val vetoers: String,
)

/**
 * Mails every operator active when the event runs and the security address of the environment, which no operator controls, so a change
 * of who holds power over `ops` or over a tenant's administrators never goes unseen. Invited and removed operators get nothing. The
 * mail names operators and the tenant's host, never an address or a tenant's contact, and links to the page in `ops`. A failed send
 * goes back to the outbox, and so does a redelivery: a platform event has no `processed_events`, so a retry or a redelivery mails
 * again whoever already got it. The operator journal takes no `Actor.System`, so the mail is a security event instead, as for an
 * enrolment mail.
 */
class OperatorAlertMailHandler(
    private val source: AlertSource,
    private val operators: OperatorsService,
    private val mail: MailDispatcher,
    private val opsHost: String,
    private val securityAddress: String,
    private val zone: ZoneId,
) : EventHandler {
    override val name: String = source.handlerName
    override val eventType: String = source.eventType
    override val scope: EventScope = EventScope.PLATFORM

    override fun handle(event: OutboxEvent) {
        val everyone = operators.operators()
        val names = everyone.associate { it.id.toString() to it.displayName }
        val alert =
            when (source) {
                AlertSource.OPERATORS -> event.payload<OperatorAlert>().toAlert()
                AlertSource.TENANT_REQUESTS -> event.payload<TenantRequestAlert>().toAlert()
            }
        val variables = variables(alert) { names[it] ?: it }
        val active = everyone.filter { it.status == ACTIVE }
        mail.send(AddressedMail.toSecurity(securityAddress, MailTemplate.OPERATOR_ALERT, variables))
        active.forEach { mail.send(AddressedMail(it.email, it.id, MailTemplate.OPERATOR_ALERT, variables)) }
        securityEvents.info(
            "event=operator.alert_mailed alert={} fact={} id={} operators={}",
            event.eventType,
            alert.fact,
            event.aggregateId,
            active.size,
        )
    }

    private fun variables(
        alert: Alert,
        nameOf: (String) -> String,
    ): Map<String, String> {
        val by = alert.by?.let(nameOf) ?: NONE
        val headline =
            when (alert.fact) {
                Fact.BREAK_GLASS -> "The break-glass of the CLI was used"
                Fact.SCHEDULED -> "${alert.subject} is scheduled"
                Fact.VETOED -> "${alert.subject} was vetoed"
                Fact.APPLIED -> "${alert.subject} took effect"
                Fact.FAILED -> "${alert.subject} failed"
            }
        val actor =
            when (alert.fact) {
                Fact.BREAK_GLASS -> "Run by: $by"
                Fact.SCHEDULED -> "Last approved by: $by"
                Fact.VETOED -> "Vetoed by: $by"
                Fact.APPLIED, Fact.FAILED -> "Decided by: worker, once the delay ran out"
            }
        val timing =
            when (alert.fact) {
                Fact.BREAK_GLASS -> "It took effect at once, without approvals."
                Fact.SCHEDULED ->
                    "It takes effect at ${moment(checkNotNull(alert.effectiveAt))}. Until then ${alert.vetoers} may veto it in ops."
                Fact.VETOED -> "It will not take effect. Why is in ops."
                Fact.APPLIED -> "It took effect."
                Fact.FAILED -> "It did not take effect. Why is in ops."
            }
        return mapOf(
            "host" to opsHost,
            "headline" to headline,
            "kind" to (KINDS[alert.kind] ?: alert.kind),
            "target" to (alert.target ?: NONE),
            "author" to nameOf(alert.author),
            "actor" to actor,
            "timing" to timing,
            "link" to "https://$opsHost${alert.path}",
        )
    }

    /** In UTC, and in the zone of the working hours as well unless that is UTC. */
    private fun moment(instant: Instant): String {
        val utc = "${TIME.format(instant.atOffset(ZoneOffset.UTC))} UTC"
        if (zone.normalized() == ZoneOffset.UTC) return utc
        return "$utc (${TIME.format(instant.atZone(zone))} ${zone.id})"
    }

    private fun OperatorAlert.toAlert(): Alert {
        val breakGlass = fact == OperatorAlertFact.BREAK_GLASS
        return Alert(
            Fact.valueOf(fact.name),
            "An operator change",
            kind,
            target,
            author,
            by,
            effectiveAt,
            if (breakGlass) "/operators" else "/operator-changes/$id",
            "any active operator other than its target",
        )
    }

    private fun TenantRequestAlert.toAlert(): Alert =
        Alert(
            Fact.valueOf(fact.name),
            "A tenant request",
            kind,
            tenant,
            author,
            by,
            effectiveAt,
            "/requests/$id",
            "any active operator",
        )
}
