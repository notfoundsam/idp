package idp.worker.handlers

import idp.audit.application.OperatorAuditService
import idp.operators.application.ApprovalRules
import idp.operators.application.OperatorChangesService
import idp.operators.application.OperatorEmailDomains
import idp.operators.application.OperatorEvents
import idp.operators.application.OperatorsService
import idp.sharedkernel.audit.Actor
import idp.sharedkernel.outbox.IdempotentHandler
import idp.sharedkernel.outbox.OutboxDispatcher
import idp.sharedkernel.outbox.OutboxPublisher
import idp.sharedkernel.tenant.PlatformTransaction
import idp.sharedkernel.tenant.TenantTransaction
import idp.sharedkernel.testing.MailpitServer
import idp.sharedkernel.testing.ReceivedMail
import idp.sharedkernel.testing.TestDatabase
import idp.sharedkernel.testing.TestMailpit
import idp.worker.SECURITY_ADDRESS
import idp.worker.WorkerApplication
import idp.worker.WorkerEnvironment
import idp.worker.mail.MailDispatcher
import idp.worker.mail.MailRecipients
import idp.worker.mail.MailTemplates
import io.kotest.assertions.nondeterministic.eventually
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import org.springframework.boot.runApplication
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.mail.javamail.JavaMailSenderImpl
import java.time.Duration
import java.util.UUID
import kotlin.time.Duration.Companion.seconds

private const val EMAIL = "ada@ops.test"
private const val OPS_HOST = "ops.idp.test"
private const val CLI = "arn:aws:iam::123456789012:user/ada"
private const val ENROLMENT = OperatorEvents.ENROLMENT_REQUESTED
private val TOKEN = Regex("""#token=([\w-]+)""")

private fun tokenOf(mail: ReceivedMail): String = TOKEN.find(mail.text).shouldNotBeNull().groupValues[1]

/** A database of its own with nothing else polling its outbox, so each test dispatches by hand. */
private class Platform(
    mailpit: MailpitServer,
) {
    val database = TestDatabase.migrated()
    val jdbc = JdbcTemplate(database.owner())
    private val opsPlatform = PlatformTransaction(database.pooled("ops_runtime"))
    private val worker = database.pooled("worker_runtime")
    private val workerPlatform = PlatformTransaction(worker)
    val ops = OperatorsService(opsPlatform, OperatorAuditService(opsPlatform))
    val changes =
        OperatorChangesService(
            opsPlatform,
            OperatorAuditService(opsPlatform),
            OutboxPublisher(),
            OperatorEmailDomains(listOf("ops.test")),
            ApprovalRules(1, 2, Duration.ZERO),
            Duration.ofHours(24),
        )
    private val sender =
        JavaMailSenderImpl().apply {
            host = mailpit.host
            port = mailpit.smtpPort
        }
    private val nobody = MailRecipients { _, _ -> error("An operator is no tenant user") }
    private val handler =
        OperatorEnrolmentMailHandler(
            OperatorsService(workerPlatform, OperatorAuditService(workerPlatform)),
            workerPlatform,
            MailDispatcher(sender, nobody, MailTemplates(), "no-reply@idp.test"),
            OPS_HOST,
        )
    private val outbox =
        OutboxDispatcher(workerPlatform, IdempotentHandler(TenantTransaction(worker)), listOf(handler), retryDelay = Duration.ofSeconds(1))

    fun invite(email: String = EMAIL): UUID = changes.breakGlassAdd(email, email, Actor.Operator(CLI))

    fun dispatch() = outbox.dispatch()

    /** Only the enrolments: each break-glass run also publishes an alert, which no handler here takes. */
    fun redeliver() {
        jdbc.update("UPDATE platform.outbox SET status = 'PENDING', available_at = now() WHERE event_type = ?", ENROLMENT)
    }

    fun status(): String? = jdbc.queryForObject("SELECT status FROM platform.outbox WHERE event_type = ?", String::class.java, ENROLMENT)

    fun enrolments(): Int = jdbc.queryForObject("SELECT count(*) FROM platform.operator_enrolments", Int::class.java)!!
}

class OperatorEnrolmentMailHandlerTest :
    FunSpec({
        val mailpit = TestMailpit.start()
        afterSpec { mailpit.close() }

        beforeTest {
            mailpit.acceptRecipients()
            mailpit.clear()
        }

        test("mails the operator a link to ops that keeps a working token in the fragment, and logs a security event") {
            Platform(mailpit).run {
                SecurityEvents().use { events ->
                    val operator = invite()

                    dispatch() shouldBe 2

                    val mail = mailpit.messages().single()
                    mail.to.shouldContainExactly(EMAIL)
                    mail.subject shouldBe "Enrol your passkey for $OPS_HOST"
                    mail.text shouldContain "https://$OPS_HOST/enrol#token="
                    mail.html shouldContain "href=\"https://$OPS_HOST/enrol#token="
                    mail.text shouldNotContain "?token"
                    ops.enrolmentOptions(tokenOf(mail)).name shouldBe EMAIL
                    status() shouldBe "DONE"
                    events.lines shouldContainExactly listOf("event=operator.enrolment_mailed operator=$operator")
                }
            }
        }

        test("an operator removed or active by the time the event runs gets no mail, and the event finishes") {
            Platform(mailpit).run {
                val removed = invite()
                val active = invite("grace@ops.test")
                jdbc.update("UPDATE platform.operators SET status = 'REMOVED', invited_until = NULL WHERE id = ?", removed)
                jdbc.update("UPDATE platform.operators SET status = 'ACTIVE', invited_until = NULL WHERE id = ?", active)

                dispatch() shouldBe 4

                mailpit.messages().shouldBeEmpty()
                enrolments() shouldBe 0
                jdbc.queryForList("SELECT status FROM platform.outbox", String::class.java).toSet() shouldBe setOf("DONE")
            }
        }

        test("a failed send rolls the token back, and the retry mails a new one") {
            Platform(mailpit).run {
                SecurityEvents().use { events ->
                    invite()
                    mailpit.rejectRecipients()

                    dispatch()

                    status() shouldBe "PENDING"
                    enrolments() shouldBe 0
                    mailpit.messages().shouldBeEmpty()
                    events.lines.shouldBeEmpty()

                    mailpit.acceptRecipients()
                    redeliver()
                    dispatch()

                    status() shouldBe "DONE"
                    enrolments() shouldBe 1
                    ops.enrolmentOptions(tokenOf(mailpit.messages().single())).name shouldBe EMAIL
                }
            }
        }

        test("a redelivered event mails a second link of the same invitation, and both open it") {
            Platform(mailpit).run {
                invite()

                dispatch()
                redeliver()
                dispatch()

                val tokens = mailpit.messages().also { it shouldHaveSize 2 }.map(::tokenOf)
                tokens[0] shouldNotBe tokens[1]
                tokens.forEach { ops.enrolmentOptions(it).name shouldBe EMAIL }
                enrolments() shouldBe 2
            }
        }

        test("the running worker mails the link of an operator added in ops, and the alert of the break-glass to the security address") {
            val environment = WorkerEnvironment()
            runApplication<WorkerApplication>(
                *environment.arguments,
                "--spring.mail.host=${mailpit.host}",
                "--spring.mail.port=${mailpit.smtpPort}",
                "--spring.mail.properties.mail.smtp.auth=false",
                "--spring.mail.properties.mail.smtp.starttls.enable=false",
                "--spring.mail.properties.mail.smtp.starttls.required=false",
            ).use {
                val platform = PlatformTransaction(environment.database.pooled("ops_runtime"))
                val ops = OperatorsService(platform, OperatorAuditService(platform))
                val changes =
                    OperatorChangesService(
                        platform,
                        OperatorAuditService(platform),
                        OutboxPublisher(),
                        OperatorEmailDomains(listOf("ops.test")),
                        ApprovalRules(1, 2, Duration.ZERO),
                        Duration.ofHours(24),
                    )

                changes.breakGlassAdd(EMAIL, EMAIL, Actor.Operator(CLI))

                eventually(30.seconds) { mailpit.messages() shouldHaveSize 2 }
                val mail = mailpit.messages().single { it.to == listOf(EMAIL) }
                mailpit.messages().single { it.to == listOf(SECURITY_ADDRESS) }.subject shouldBe
                    "The break-glass of the CLI was used on $OPS_HOST"
                mail.text shouldContain "https://$OPS_HOST/enrol#token="
                ops.enrolmentOptions(tokenOf(mail)).name shouldBe EMAIL
            }
        }
    })
