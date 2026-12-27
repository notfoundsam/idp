package idp.worker.handlers

import idp.catalog.application.CatalogAlert
import idp.catalog.application.CatalogAlertFact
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
        "REGISTER" to "register a product",
        "UPDATE" to "change the settings of a product",
        "ADD_KEY" to "add a key to a product",
        "RESUME" to "let a suspended product run again, with the settings of the change",
        "SUSPEND" to "stop a product for every tenant",
        "REVOKE_KEY" to "take a key from a product",
    )

/** What an alert of any context tells. Each context names its own facts, all of them here under the same names. */
enum class AlertFact {
    SCHEDULED,
    VETOED,
    APPLIED,
    FAILED,
    BREAK_GLASS,
    BREAK_GLASS_REFUSED,
    SUSPENDED,
    KEY_REVOKED,
}

/** An alert of any context, as the mail tells it. */
class Alert(
    val fact: AlertFact,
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
            AlertFact.valueOf(fact.name),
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
            AlertFact.valueOf(fact.name),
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

/** A change of the catalog links to its page, what one operator did at once to the product. */
fun catalogAlert(event: OutboxEvent): Alert =
    event.payload<CatalogAlert>().run {
        val atOnce = fact == CatalogAlertFact.SUSPENDED || fact == CatalogAlertFact.KEY_REVOKED
        Alert(
            AlertFact.valueOf(fact.name),
            "A change of a product",
            kind,
            product,
            author,
            by,
            effectiveAt,
            if (atOnce) "/products/$id" else "/catalog-changes/$id",
            "any active operator",
        )
    }

/**
 * Mails every operator active when the event runs and the security address of the environment, which no operator controls, so a change
 * of who holds power over `ops` or over a tenant's administrators, or of a product that every tenant may hold, never goes unseen. Invited and removed operators get nothing. The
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
                AlertFact.BREAK_GLASS -> "The break-glass of the CLI was used"
                AlertFact.BREAK_GLASS_REFUSED -> "The break-glass of the CLI was tried and refused"
                AlertFact.SCHEDULED -> "${alert.subject} is scheduled"
                AlertFact.VETOED -> "${alert.subject} was vetoed"
                AlertFact.APPLIED -> "${alert.subject} took effect"
                AlertFact.FAILED -> "${alert.subject} failed"
                AlertFact.SUSPENDED -> "A product was suspended"
                AlertFact.KEY_REVOKED -> "A key of a product was revoked"
            }
        val actor =
            when (alert.fact) {
                AlertFact.BREAK_GLASS, AlertFact.BREAK_GLASS_REFUSED -> "Run by: $by"
                AlertFact.SCHEDULED -> "Last approved by: $by"
                AlertFact.VETOED -> "Vetoed by: $by"
                AlertFact.SUSPENDED, AlertFact.KEY_REVOKED -> "Done by: $by"
                AlertFact.APPLIED, AlertFact.FAILED -> "Decided by: worker, once the delay ran out"
            }
        val timing =
            when (alert.fact) {
                AlertFact.BREAK_GLASS, AlertFact.SUSPENDED, AlertFact.KEY_REVOKED -> "It took effect at once, without approvals."
                AlertFact.BREAK_GLASS_REFUSED -> "It changed nothing. Why is in the output of the run."
                AlertFact.SCHEDULED ->
                    "It takes effect at ${moment(checkNotNull(alert.effectiveAt))}. Until then ${alert.vetoers} may veto it in ops."
                AlertFact.VETOED -> "It will not take effect. Why is in ops."
                AlertFact.APPLIED -> "It took effect."
                AlertFact.FAILED -> "It did not take effect. Why is in ops."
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
