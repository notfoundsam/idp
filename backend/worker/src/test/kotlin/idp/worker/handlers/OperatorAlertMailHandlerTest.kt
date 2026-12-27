package idp.worker.handlers

import idp.audit.application.OperatorAuditService
import idp.catalog.application.CatalogAlert
import idp.catalog.application.CatalogAlertFact
import idp.catalog.application.CatalogEvents
import idp.operators.application.ApprovalRules
import idp.operators.application.BreakGlassNotNeeded
import idp.operators.application.OperatorAlert
import idp.operators.application.OperatorAlertFact
import idp.operators.application.OperatorChangesService
import idp.operators.application.OperatorEmailDomains
import idp.operators.application.OperatorEvents
import idp.operators.application.OperatorsService
import idp.sharedkernel.audit.Actor
import idp.sharedkernel.outbox.IdempotentHandler
import idp.sharedkernel.outbox.NewEvent
import idp.sharedkernel.outbox.OutboxDispatcher
import idp.sharedkernel.outbox.OutboxPublisher
import idp.sharedkernel.tenant.PlatformTransaction
import idp.sharedkernel.tenant.TenantTransaction
import idp.sharedkernel.testing.MailpitServer
import idp.sharedkernel.testing.ReceivedMail
import idp.sharedkernel.testing.TestDatabase
import idp.sharedkernel.testing.TestMailpit
import idp.tenancy.application.TenancyEvents
import idp.tenancy.application.TenantRequestAlert
import idp.tenancy.application.TenantRequestAlertFact
import idp.worker.mail.MailDispatcher
import idp.worker.mail.MailRecipients
import idp.worker.mail.MailTemplates
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import jakarta.mail.Address
import jakarta.mail.internet.MimeMessage
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.jdbc.datasource.DriverManagerDataSource
import org.springframework.mail.MailSendException
import org.springframework.mail.javamail.JavaMailSenderImpl
import java.sql.Timestamp
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID

private const val OPS_HOST = "ops.idp.test"
private const val SECURITY = "security@soc.example"
private const val CLI = "arn:aws:iam::123456789012:user/ada"
private val NOW: Instant = Instant.parse("2026-12-23T09:30:00Z")
private val DAY: Duration = Duration.ofHours(24)

/** Mailpit, but a send to [refused] fails as a rejection by the server would. */
private class RefusingSender(
    mailpit: MailpitServer,
) : JavaMailSenderImpl() {
    @Volatile
    var refused: String? = null

    init {
        host = mailpit.host
        port = mailpit.smtpPort
    }

    override fun doSend(
        mimeMessages: Array<out MimeMessage>,
        originalMessages: Array<out Any>?,
    ) {
        val to = mimeMessages.flatMap { it.allRecipients.orEmpty().map(Address::toString) }
        if (refused in to) throw MailSendException("The server refused a recipient")
        super.doSend(mimeMessages, originalMessages)
    }
}

/** A database of its own with nothing else polling its outbox, so each test dispatches by hand. */
private class Alerts(
    mailpit: MailpitServer,
    zone: String = "Europe/Berlin",
) {
    val database = TestDatabase.migrated()
    val jdbc = JdbcTemplate(database.owner())
    private val opsPlatform = PlatformTransaction(database.role("ops_runtime"))
    private val worker = database.role("worker_runtime")
    private val workerPlatform = PlatformTransaction(worker)

    /** `ops` on a clock that stands still, so a scheduled change takes effect at a known time. */
    val changes =
        OperatorChangesService(
            opsPlatform,
            OperatorAuditService(opsPlatform),
            OutboxPublisher(),
            OperatorEmailDomains(listOf("ops.test")),
            ApprovalRules(1, 5, Duration.ZERO),
            DAY,
            Clock.fixed(NOW, ZoneOffset.UTC),
        )
    val sender = RefusingSender(mailpit)
    private val nobody = MailRecipients { _, _ -> error("An operator is no tenant user") }
    private val mail = MailDispatcher(sender, nobody, MailTemplates(), "no-reply@idp.test")
    private val operators = OperatorsService(workerPlatform, OperatorAuditService(workerPlatform))
    private val handlers =
        listOf(
            OperatorAlertMailHandler(
                "operator-alert-mail",
                OperatorEvents.ALERT,
                ::operatorAlert,
                operators,
                mail,
                OPS_HOST,
                " $SECURITY ",
                zone,
            ),
            OperatorAlertMailHandler(
                "tenant-request-alert-mail",
                TenancyEvents.REQUEST_ALERT,
                ::tenantRequestAlert,
                operators,
                mail,
                OPS_HOST,
                SECURITY,
                zone,
            ),
            OperatorAlertMailHandler("catalog-alert-mail", CatalogEvents.ALERT, ::catalogAlert, operators, mail, OPS_HOST, SECURITY, zone),
        )
    private val outbox =
        OutboxDispatcher(workerPlatform, IdempotentHandler(TenantTransaction(worker)), handlers, retryDelay = Duration.ofSeconds(1))

    /** Written straight into its table, so no enrolment mail leaves for it, and an approver since before [NOW]. */
    fun operator(
        name: String,
        status: String = "ACTIVE",
        approver: Boolean = status == "ACTIVE",
    ): UUID {
        val id = UUID.randomUUID()
        val before = Timestamp.from(NOW.minus(Duration.ofHours(1)))
        jdbc.update(
            """
            INSERT INTO platform.operators (id, display_name, email, status, invited_until, sessions_valid_after, added_by, added_via,
                approver, approver_since)
            VALUES (?, ?, ?, ?, ?, ?, 'test', 'BREAK_GLASS', ?, ?)
            """,
            id,
            name,
            "${name.lowercase()}@ops.test",
            status,
            if (status == "INVITED") Timestamp.from(Instant.now().plus(DAY)) else null,
            before,
            approver,
            if (approver) before else null,
        )
        return id
    }

    fun publish(
        type: String,
        id: UUID,
        payload: Any,
    ) = opsPlatform.execute { dsl -> OutboxPublisher().publish(dsl, NewEvent("test", id, 1, type, payload)) }

    /** Until the outbox is empty, since one run claims a batch of events. */
    fun dispatch(): Int = generateSequence { outbox.dispatch() }.takeWhile { it > 0 }.sum()

    fun redeliver() {
        jdbc.update("UPDATE platform.outbox SET status = 'PENDING', available_at = now() WHERE event_type IN (?, ?)", *types)
    }

    fun alertStatus(): String? =
        jdbc.queryForObject("SELECT status FROM platform.outbox WHERE event_type IN (?, ?)", String::class.java, *types)

    private val types = arrayOf(OperatorEvents.ALERT, TenancyEvents.REQUEST_ALERT)
}

private fun ReceivedMail.bodies() = listOf(subject, text, html)

/** Mailpit hands the text back with the line ends of SMTP. */
private val ReceivedMail.textLines get() = text.lines().map { it.trimEnd('\r') }

class OperatorAlertMailHandlerTest :
    FunSpec({
        val mailpit = TestMailpit.start()
        afterSpec { mailpit.close() }

        beforeTest {
            mailpit.acceptRecipients()
            mailpit.clear()
        }

        test("a scheduled change mails every active operator and the security address, with its time and who may veto it") {
            Alerts(mailpit).run {
                SecurityEvents().use { events ->
                    val ada = operator("Ada")
                    val bob = operator("Bob")
                    val erin = operator("Erin", approver = false)
                    operator("Carol", status = "INVITED", approver = true)
                    operator("Dave", status = "REMOVED")
                    val id = changes.submitRemove(erin, Actor.Operator("$ada"))
                    changes.approveChange(id, Actor.Operator("$bob"))

                    dispatch()

                    val mails = mailpit.messages()
                    mails.map { it.to.single() } shouldContainExactlyInAnyOrder
                        listOf(SECURITY, "ada@ops.test", "bob@ops.test", "erin@ops.test")
                    mails.map { it.text }.toSet() shouldHaveSize 1
                    val mail = mails.first()
                    mail.subject shouldBe "An operator change is scheduled on $OPS_HOST"
                    mail.text shouldContain "What: remove an operator"
                    mail.text shouldContain "Who it is about: Erin"
                    mail.text shouldContain "Submitted by: Ada"
                    mail.text shouldContain "Last approved by: Bob"
                    mail.text shouldContain
                        "It takes effect at 2026-12-24 09:30 UTC (2026-12-24 10:30 Europe/Berlin). " +
                        "Until then any active operator other than its target may veto it in ops."
                    mail.text shouldContain "https://$OPS_HOST/operator-changes/$id"
                    mail.html shouldContain "href=\"https://$OPS_HOST/operator-changes/$id\""
                    mail.bodies().forEach { it shouldNotContain "@ops.test" }
                    alertStatus() shouldBe "DONE"
                    events.lines shouldContainExactly
                        listOf("event=operator.alert_mailed alert=${OperatorEvents.ALERT} fact=SCHEDULED id=$id operators=3")
                }
            }
        }

        test("in a zone of UTC the time is shown once") {
            Alerts(mailpit, zone = "UTC").run {
                val id = UUID.randomUUID()
                publish(
                    OperatorEvents.ALERT,
                    id,
                    OperatorAlert(OperatorAlertFact.SCHEDULED, id, "ADD", "Grace", "x", "y", NOW),
                )

                dispatch()

                mailpit.messages().single().text shouldContain "It takes effect at 2026-12-23 09:30 UTC. Until then"
            }
        }

        test("a break-glass run names the CLI and links to the operators, and the security address gets it with no operator active") {
            Alerts(mailpit).run {
                operator("Carol", status = "INVITED", approver = true)
                val added = changes.breakGlassAdd("Ada", "ada@ops.test", Actor.Operator(CLI))

                dispatch()

                val mail = mailpit.messages().single()
                mail.to.shouldContainExactly(SECURITY)
                mail.subject shouldBe "The break-glass of the CLI was used on $OPS_HOST"
                mail.text shouldContain "What: add an operator"
                mail.text shouldContain "Who it is about: Ada"
                mail.text shouldContain "Run by: $CLI"
                mail.text shouldContain "It took effect at once, without approvals."
                mail.textLines shouldContain "https://$OPS_HOST/operators"
                mail.text shouldNotContain "$added"
                mail.bodies().forEach { it shouldNotContain "ada@ops.test" }
            }
        }

        test("a refused break-glass run says it changed nothing, with no name for an addition the rules refused") {
            Alerts(mailpit).run {
                operator("Ada")
                operator("Bob")

                shouldThrow<BreakGlassNotNeeded> { changes.breakGlassAdd("Mallory", "mallory@ops.test", Actor.Operator(CLI)) }
                dispatch()

                val mails = mailpit.messages()
                mails.map { it.to.single() } shouldContainExactlyInAnyOrder listOf(SECURITY, "ada@ops.test", "bob@ops.test")
                val mail = mails.first()
                mail.subject shouldBe "The break-glass of the CLI was tried and refused on $OPS_HOST"
                mail.text shouldContain "What: add an operator"
                mail.text shouldContain "Who it is about: -"
                mail.text shouldContain "Run by: $CLI"
                mail.text shouldContain "It changed nothing. Why is in the output of the run."
                mail.textLines shouldContain "https://$OPS_HOST/operators"
                mail.bodies().forEach { it shouldNotContain "allory" }
            }
        }

        test("every fact and kind of either context renders, with its link and no placeholder left") {
            Alerts(mailpit).run {
                val kinds = listOf("ADD", "REENROL", "REMOVE", "GRANT_APPROVER", "REVOKE_APPROVER")
                val operatorAlerts =
                    OperatorAlertFact.entries.flatMap { fact ->
                        kinds.map { kind -> OperatorAlert(fact, UUID.randomUUID(), kind, "Grace", CLI, CLI, NOW.plus(DAY)) }
                    }
                val requestAlerts =
                    TenantRequestAlertFact.entries.map { fact ->
                        TenantRequestAlert(fact, UUID.randomUUID(), "REINVITE", "acme.idp.test", "alice", "bob", NOW.plus(DAY))
                    }
                operatorAlerts.forEach { publish(OperatorEvents.ALERT, it.id, it) }
                requestAlerts.forEach { publish(TenancyEvents.REQUEST_ALERT, it.id, it) }

                dispatch()

                val toSecurity = mailpit.messages().onEach { it.to.single() shouldBe SECURITY }
                toSecurity shouldHaveSize operatorAlerts.size + requestAlerts.size
                toSecurity.forEach { mail -> mail.bodies().forEach { it shouldNotContain "{{" } }
                val breakGlass = setOf(OperatorAlertFact.BREAK_GLASS, OperatorAlertFact.BREAK_GLASS_REFUSED)
                operatorAlerts.forEach { alert ->
                    val path = if (alert.fact in breakGlass) "/operators" else "/operator-changes/${alert.id}"
                    toSecurity.filter { "https://$OPS_HOST$path" in it.textLines } shouldHaveSize
                        if (alert.fact in breakGlass) kinds.size * breakGlass.size else 1
                }
                val requests = toSecurity.filter { it.subject.startsWith("A tenant request") }
                requests.map { it.subject } shouldContainExactlyInAnyOrder
                    listOf("is scheduled", "was vetoed", "took effect", "failed").map { "A tenant request $it on $OPS_HOST" }
                requests.forEach { mail ->
                    mail.text shouldContain "What: invite the first admin of a tenant again"
                    mail.text shouldContain "Who it is about: acme.idp.test"
                    mail.text shouldContain "Submitted by: alice"
                }
                requests.single { "scheduled" in it.subject }.text shouldContain "Until then any active operator may veto it in ops."
                requests.single { "vetoed" in it.subject }.text shouldContain "Vetoed by: bob"
                requests.single { "took effect" in it.subject }.text shouldContain "Decided by: worker"
                kinds.forEach { kind -> toSecurity.count { "What: $kind" in it.textLines } shouldBe 0 }
            }
        }

        test("every fact of the catalog renders, names the product and links to the change or to the product") {
            Alerts(mailpit).run {
                val ada = operator("Ada")
                val waiting = setOf(CatalogAlertFact.SCHEDULED, CatalogAlertFact.VETOED, CatalogAlertFact.APPLIED, CatalogAlertFact.FAILED)
                val alerts =
                    waiting.flatMap { fact ->
                        listOf("REGISTER", "UPDATE", "ADD_KEY", "RESUME").map { kind ->
                            CatalogAlert(fact, UUID.randomUUID(), kind, "Wiki", "$ada", "$ada", NOW.plus(DAY))
                        }
                    } +
                        CatalogAlert(CatalogAlertFact.SUSPENDED, UUID.randomUUID(), "SUSPEND", "Wiki", "$ada", "$ada", null) +
                        CatalogAlert(CatalogAlertFact.KEY_REVOKED, UUID.randomUUID(), "REVOKE_KEY", "Wiki", "$ada", "$ada", null)
                alerts.map { it.fact }.toSet() shouldBe CatalogAlertFact.entries.toSet()
                alerts.forEach { publish(CatalogEvents.ALERT, it.id, it) }

                dispatch()

                val toSecurity = mailpit.messages().filter { it.to.single() == SECURITY }
                toSecurity shouldHaveSize alerts.size
                toSecurity.forEach { mail ->
                    mail.bodies().forEach { it shouldNotContain "{{" }
                    mail.text shouldContain "Who it is about: Wiki"
                    mail.text shouldContain "Submitted by: Ada"
                }
                alerts.forEach { alert ->
                    val path = if (alert.fact in waiting) "/catalog-changes/${alert.id}" else "/products/${alert.id}"
                    val mail = toSecurity.single { "https://$OPS_HOST$path" in it.textLines }
                    mail.textLines.none { "What: ${alert.kind}" in it } shouldBe true
                }
                val stopped = toSecurity.single { it.subject == "A product was suspended on $OPS_HOST" }
                stopped.text shouldContain "What: stop a product for every tenant"
                stopped.text shouldContain "Done by: Ada"
                stopped.text shouldContain "It took effect at once, without approvals."
                toSecurity.single { it.subject == "A key of a product was revoked on $OPS_HOST" }.text shouldContain "Done by: Ada"
                toSecurity.count { "Until then any active operator may veto it in ops." in it.text } shouldBe 4
            }
        }

        test("an operator's id is shown by its display name, a name that is no operator as it is, and a value cannot leave its line") {
            Alerts(mailpit).run {
                val ada = operator("Ada")
                val id = UUID.randomUUID()
                publish(
                    OperatorEvents.ALERT,
                    id,
                    OperatorAlert(
                        OperatorAlertFact.VETOED,
                        id,
                        "UNKNOWN",
                        "Mallory\r\nBcc: x@evil.test <b>",
                        "$ada",
                        "local-operator",
                        null,
                    ),
                )

                dispatch()

                val mail = mailpit.messages().first()
                mail.textLines shouldContain "Submitted by: Ada"
                mail.textLines shouldContain "Vetoed by: local-operator"
                mail.textLines shouldContain "What: UNKNOWN"
                mail.textLines shouldContain "Who it is about: Mallory Bcc: x@evil.test <b>"
                mail.html shouldContain "Mallory Bcc: x@evil.test &lt;b&gt;"
            }
        }

        test("a failed send goes back to the outbox, and the retry mails everyone again") {
            Alerts(mailpit).run {
                SecurityEvents().use { events ->
                    operator("Ada")
                    val id = UUID.randomUUID()
                    publish(OperatorEvents.ALERT, id, OperatorAlert(OperatorAlertFact.APPLIED, id, "ADD", "Grace", "x", null, null))
                    mailpit.rejectRecipients()

                    dispatch()

                    alertStatus() shouldBe "PENDING"
                    mailpit.messages().shouldBeEmpty()
                    events.lines.shouldBeEmpty()

                    mailpit.acceptRecipients()
                    redeliver()
                    dispatch()

                    alertStatus() shouldBe "DONE"
                    mailpit.messages().map { it.to.single() } shouldContainExactlyInAnyOrder listOf(SECURITY, "ada@ops.test")
                    events.lines shouldHaveSize 1
                }
            }
        }

        test("a send that fails for one operator goes back to the outbox, and the retry mails the security address again") {
            Alerts(mailpit).run {
                SecurityEvents().use { events ->
                    operator("Ada")
                    operator("Bob")
                    val id = UUID.randomUUID()
                    publish(OperatorEvents.ALERT, id, OperatorAlert(OperatorAlertFact.APPLIED, id, "ADD", "Grace", "x", null, null))
                    sender.refused = "bob@ops.test"

                    dispatch()

                    alertStatus() shouldBe "PENDING"
                    mailpit.messages().map { it.to.single() } shouldContain SECURITY
                    mailpit.messages().map { it.to.single() } shouldNotContain "bob@ops.test"
                    events.lines.shouldBeEmpty()

                    sender.refused = null
                    redeliver()
                    dispatch()

                    alertStatus() shouldBe "DONE"
                    mailpit.messages().count { it.to.single() == SECURITY } shouldBe 2
                    mailpit.messages().count { it.to.single() == "bob@ops.test" } shouldBe 1
                    events.lines shouldHaveSize 1
                }
            }
        }

        test("a redelivered alert mails everyone a second time and logs it again") {
            Alerts(mailpit).run {
                SecurityEvents().use { events ->
                    operator("Ada")
                    val id = UUID.randomUUID()
                    publish(
                        TenancyEvents.REQUEST_ALERT,
                        id,
                        TenantRequestAlert(TenantRequestAlertFact.FAILED, id, "REINVITE", null, "a", null, null),
                    )

                    dispatch()
                    redeliver()
                    dispatch()

                    mailpit.messages() shouldHaveSize 4
                    events.lines shouldContainExactly
                        List(2) { "event=operator.alert_mailed alert=${TenancyEvents.REQUEST_ALERT} fact=FAILED id=$id operators=1" }
                    mailpit.messages().first().text shouldContain "Who it is about: -"
                }
            }
        }

        test("the settings refuse a security address that is not one address and a zone that is no zone") {
            val mail = MailDispatcher(JavaMailSenderImpl(), { _, _ -> null }, MailTemplates(), "no-reply@idp.test")
            val unused = PlatformTransaction(DriverManagerDataSource())
            val operators = OperatorsService(unused, OperatorAuditService(unused))
            val handler = { address: String, zone: String ->
                OperatorAlertMailHandler("alert", OperatorEvents.ALERT, ::operatorAlert, operators, mail, OPS_HOST, address, zone)
            }
            listOf("", "security", "a@b.example, c@d.example", "a b@c.example").forEach { address ->
                shouldThrow<IllegalArgumentException> { handler(address, "UTC") }.message shouldBe
                    "idp.ops.security-alert-email must be one email address"
            }
            shouldThrow<IllegalArgumentException> { handler(SECURITY, "Mars/Olympus") }.message shouldContain
                "idp.ops.working-hours.zone must name a time zone"
        }
    })
