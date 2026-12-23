package idp.worker.handlers

import idp.operators.application.OperatorAlert
import idp.operators.application.OperatorAlertFact
import idp.operators.application.OperatorsService
import idp.sharedkernel.outbox.EventHandler
import idp.sharedkernel.outbox.EventScope
import idp.sharedkernel.outbox.OutboxEvent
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

/** An alert of either context, as the mail tells it. The facts of tenant requests are a subset of those of operators. */
class Alert(
    val fact: OperatorAlertFact,
    val subject: String,
    val kind: String,
    val target: String?,
    val author: String,
    val by: String?,
    val effectiveAt: Instant?,
    val path: String,
    val vetoers: String,
)

/** An [OperatorAlert]: a run of the break-glass links to the operators, a change to its page. */
fun operatorAlert(event: OutboxEvent): Alert =
    event.payload<OperatorAlert>().run {
        val breakGlass = fact == OperatorAlertFact.BREAK_GLASS || fact == OperatorAlertFact.BREAK_GLASS_REFUSED
        Alert(
            fact,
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

fun tenantRequestAlert(event: OutboxEvent): Alert =
    event.payload<TenantRequestAlert>().run {
        Alert(
            OperatorAlertFact.valueOf(fact.name),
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

/**
 * Mails every operator active when the event runs and the security address of the environment, which no operator controls, so a change
 * of who holds power over `ops` or over a tenant's administrators never goes unseen. Invited and removed operators get nothing. The
 * mail names operators and the tenant's host, never an address or a tenant's contact, and links to the page in `ops`. A failed send
 * goes back to the outbox, and so does a redelivery: a platform event has no `processed_events`, so a retry or a redelivery mails
 * again whoever already got it. The operator journal takes no `Actor.System`, so the mail is a security event instead, as for an
 * enrolment mail.
 */
class OperatorAlertMailHandler(
    override val name: String,
    override val eventType: String,
    private val parse: (OutboxEvent) -> Alert,
    private val operators: OperatorsService,
    private val mail: MailDispatcher,
    private val opsHost: String,
    securityAddress: String,
    zone: String,
) : EventHandler {
    override val scope: EventScope = EventScope.PLATFORM

    /** One address, read at startup, so a task without it fails at once rather than when an alert first goes out. */
    private val securityAddress =
        securityAddress.trim().also { require(ADDRESS.matches(it)) { "idp.ops.security-alert-email must be one email address" } }

    /** That of the working hours of `ops`, in which a scheduled change's time is shown besides UTC. */
    private val zone =
        try {
            ZoneId.of(zone.trim())
        } catch (_: DateTimeException) {
            throw IllegalArgumentException("idp.ops.working-hours.zone must name a time zone such as Europe/Berlin, not '$zone'")
        }

    override fun handle(event: OutboxEvent) {
        val everyone = operators.operators()
        val names = everyone.associate { it.id.toString() to it.displayName }
        val alert = parse(event)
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
                OperatorAlertFact.BREAK_GLASS -> "The break-glass of the CLI was used"
                OperatorAlertFact.BREAK_GLASS_REFUSED -> "The break-glass of the CLI was tried and refused"
                OperatorAlertFact.SCHEDULED -> "${alert.subject} is scheduled"
                OperatorAlertFact.VETOED -> "${alert.subject} was vetoed"
                OperatorAlertFact.APPLIED -> "${alert.subject} took effect"
                OperatorAlertFact.FAILED -> "${alert.subject} failed"
            }
        val actor =
            when (alert.fact) {
                OperatorAlertFact.BREAK_GLASS, OperatorAlertFact.BREAK_GLASS_REFUSED -> "Run by: $by"
                OperatorAlertFact.SCHEDULED -> "Last approved by: $by"
                OperatorAlertFact.VETOED -> "Vetoed by: $by"
                OperatorAlertFact.APPLIED, OperatorAlertFact.FAILED -> "Decided by: worker, once the delay ran out"
            }
        val timing =
            when (alert.fact) {
                OperatorAlertFact.BREAK_GLASS -> "It took effect at once, without approvals."
                OperatorAlertFact.BREAK_GLASS_REFUSED -> "It changed nothing. Why is in the output of the run."
                OperatorAlertFact.SCHEDULED ->
                    "It takes effect at ${moment(checkNotNull(alert.effectiveAt))}. Until then ${alert.vetoers} may veto it in ops."
                OperatorAlertFact.VETOED -> "It will not take effect. Why is in ops."
                OperatorAlertFact.APPLIED -> "It took effect."
                OperatorAlertFact.FAILED -> "It did not take effect. Why is in ops."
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
}
