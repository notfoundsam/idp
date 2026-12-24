package idp.worker.handlers

import idp.audit.application.AuditService
import idp.authentication.application.AuthenticationEvents
import idp.authentication.application.LoginPressureAlert
import idp.identity.application.IdentityService
import idp.sharedkernel.audit.Actor
import idp.sharedkernel.audit.AuditRecord
import idp.sharedkernel.audit.AuditTarget
import idp.sharedkernel.crypto.FieldCipher
import idp.sharedkernel.crypto.KeyHierarchy
import idp.sharedkernel.crypto.adapter.OpenBaoKeyManagementService
import idp.sharedkernel.migration.TenantSchema
import idp.sharedkernel.outbox.IdempotentHandler
import idp.sharedkernel.outbox.NewEvent
import idp.sharedkernel.outbox.OutboxDispatcher
import idp.sharedkernel.outbox.OutboxPublisher
import idp.sharedkernel.security.UserRole
import idp.sharedkernel.tenant.PlatformTransaction
import idp.sharedkernel.tenant.TenantContext
import idp.sharedkernel.tenant.TenantTransaction
import idp.sharedkernel.testing.MailpitServer
import idp.sharedkernel.testing.ReceivedMail
import idp.sharedkernel.testing.TestDatabase
import idp.sharedkernel.testing.TestMailpit
import idp.sharedkernel.testing.TestOpenBao
import idp.tenancy.application.TenancyService
import idp.worker.BASE_DOMAIN
import idp.worker.WorkerApplication
import idp.worker.WorkerEnvironment
import idp.worker.mail.MailAddress
import idp.worker.mail.MailDispatcher
import idp.worker.mail.MailRecipients
import idp.worker.mail.MailTemplates
import io.kotest.assertions.nondeterministic.eventually
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import org.springframework.boot.runApplication
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.mail.javamail.JavaMailSenderImpl
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit
import java.util.UUID
import kotlin.time.Duration.Companion.seconds

private const val ATTACKER_IP = "203.0.113.7"
private const val ADA = "ada@acme.test"
private const val GRACE = "grace@acme.test"
private val TOKEN = Regex("""#token=([\w-]+)""")
private val KEY_CACHE_TTL: Duration = Duration.ofMinutes(1)

/** The refusal, ten minutes before the handling, so a count up to the handling would differ from one up to the refusal. */
private val AT: Instant = Instant.now().minus(Duration.ofMinutes(10)).truncatedTo(ChronoUnit.MILLIS)

/** Answers by the stored address, and with one that cannot be parsed for [failing] until it has failed once. */
private class Recipients(
    private val identity: IdentityService,
) : MailRecipients {
    var failing: UUID? = null

    override fun addressOf(
        userId: UUID,
        which: MailAddress,
    ): String? {
        if (userId == failing) {
            failing = null
            return "not an address@acme.test"
        }
        return identity.emailOf(userId)
    }
}

/** A database, the services the handler reads and an outbox dispatcher that only the test drives. */
private class Pressure(
    mailpit: MailpitServer,
) {
    val database = TestDatabase.migrated()
    val jdbc = JdbcTemplate(database.owner())
    val kms = OpenBaoKeyManagementService(TestOpenBao.address, TestOpenBao.TOKEN)
    val runtime = database.role("worker_runtime")
    val transaction = TenantTransaction(runtime)
    val platform = PlatformTransaction(runtime)
    val keys = KeyHierarchy(kms, transaction, platform, KEY_CACHE_TTL)
    val audit = AuditService(transaction, keys)
    val identity = IdentityService(transaction, keys, audit, OutboxPublisher())
    val tenancy =
        TenancyService(
            platform,
            audit,
            OutboxPublisher(),
            FieldCipher.platform(kms, kms.createKey("platform-${UUID.randomUUID()}")),
            BASE_DOMAIN,
        )
    val recipients = Recipients(identity)
    val sender =
        JavaMailSenderImpl().apply {
            host = mailpit.host
            port = mailpit.smtpPort
        }
    val handler =
        LoginPressureMailHandler(identity, audit, tenancy, MailDispatcher(sender, recipients, MailTemplates(), "no-reply@idp.test"))
    val tenant = tenant()

    private fun tenant(): TenantContext {
        val id = database.tenantSchema()
        val kekUri = kms.createKey("tenant-${UUID.randomUUID()}")
        jdbc.update("INSERT INTO platform.tenants (id, name, status, kek_uri) VALUES (?, 'Acme', 'ACTIVE', ?)", id, kekUri)
        jdbc.update("INSERT INTO platform.tenant_domains (domain, tenant_id) VALUES (?, ?)", "${id.toString().take(8)}.$BASE_DOMAIN", id)
        return TenantContext(id, kekUri).also { TenantContext.with(it) { keys.createTenantKey() } }
    }

    val host: String
        get() = jdbc.queryForObject("SELECT domain FROM platform.tenant_domains WHERE tenant_id = ?", String::class.java, tenant.tenantId)!!

    fun <T> acting(block: () -> T): T = TenantContext.with(tenant, block)

    fun invited(
        email: String,
        role: UserRole = UserRole.TENANT_ADMIN,
    ): UUID = acting { identity.invite(email, role, Actor.System) }

    fun active(
        email: String,
        role: UserRole = UserRole.TENANT_ADMIN,
    ): UUID =
        invited(email, role).also { user ->
            acting { identity.acceptInvitation(checkNotNull(identity.issueInvitation(user, Actor.System)), Actor.Anonymous) }
        }

    fun failedLogin(
        at: Instant,
        user: UUID?,
    ) {
        val record = AuditRecord(Actor.Anonymous, "login.failed", user?.let(AuditTarget::user), ATTACKER_IP, mapOf("factor" to "PASSWORD"))
        acting { AuditService(transaction, keys, Clock.fixed(at, ZoneOffset.UTC)).recordDenial(record) }
    }

    fun publish(
        budget: LoginPressureAlert.Budget = LoginPressureAlert.Budget.UNKNOWN,
        steps: LoginPressureAlert.Steps = LoginPressureAlert.Steps.CREDENTIAL,
    ) {
        val alert = LoginPressureAlert(budget, steps, AT)
        acting {
            transaction.execute { dsl ->
                OutboxPublisher().publish(
                    dsl,
                    NewEvent(AuthenticationEvents.LOGIN_AGGREGATE, tenant.tenantId, 0, AuthenticationEvents.LOGIN_PRESSURE, alert),
                )
            }
        }
    }

    fun dispatch() {
        OutboxDispatcher(platform, IdempotentHandler(transaction), listOf(handler), retryDelay = Duration.ofSeconds(1)).dispatch()
    }

    fun redeliver() {
        jdbc.update("UPDATE platform.outbox SET status = 'PENDING', attempts = 0, available_at = now()")
    }

    fun status(): String =
        jdbc.queryForObject(
            "SELECT status FROM platform.outbox WHERE event_type = ?",
            String::class.java,
            AuthenticationEvents.LOGIN_PRESSURE,
        )!!

    fun processed(): Int =
        jdbc.queryForObject(
            """SELECT count(*) FROM "${TenantSchema(tenant.tenantId).name}".processed_events WHERE handler = 'login-pressure-mail'""",
            Int::class.java,
        )!!
}

class LoginPressureMailHandlerTest :
    FunSpec({
        val mailpit = TestMailpit.start()
        afterSpec { mailpit.close() }

        beforeTest {
            mailpit.acceptRecipients()
            mailpit.clear()
        }

        fun recipients(mails: List<ReceivedMail>) = mails.flatMap { it.to }

        context("the counts") {
            test("cover the hour up to the refusal, never up to the handling") {
                Pressure(mailpit).run {
                    val ada = active(ADA)
                    val grace = active(GRACE, UserRole.USER)
                    failedLogin(AT.minus(Duration.ofHours(1)).minusMillis(1), ada)
                    failedLogin(AT.minus(Duration.ofHours(1)), ada)
                    failedLogin(AT.minus(Duration.ofMinutes(30)), ada)
                    failedLogin(AT.minus(Duration.ofMinutes(20)), grace)
                    failedLogin(AT.minus(Duration.ofMinutes(10)), null)
                    failedLogin(AT, grace)
                    failedLogin(AT.plusMillis(1), grace)
                    failedLogin(AT.plus(Duration.ofMinutes(5)), null)
                    publish()

                    dispatch()

                    val mail = mailpit.messages().single()
                    mail.text shouldContain "5 sign-in attempts failed, and they named 2 accounts"
                    mail.html shouldContain "5 sign-in attempts failed, and they named 2 accounts"
                    mail.text shouldContain "At ${AT.atOffset(ZoneOffset.UTC).toString().take(16).replace('T', ' ')} UTC,"
                }
            }

            test("are zero in a tenant without failed logins") {
                Pressure(mailpit).run {
                    active(ADA)
                    publish()

                    dispatch()

                    mailpit.messages().single().text shouldContain "0 sign-in attempts failed, and they named 0 accounts"
                }
            }
        }

        context("the recipients") {
            test("are the active admins, never blocked or invited admins or plain users") {
                Pressure(mailpit).run {
                    active(ADA)
                    active(GRACE)
                    val blocked = active("blocked@acme.test")
                    acting { identity.block(blocked, Actor.System) }
                    invited("invited@acme.test")
                    active("user@acme.test", UserRole.USER)
                    publish()

                    dispatch()

                    recipients(mailpit.messages()).shouldContainExactlyInAnyOrder(ADA, GRACE)
                    status() shouldBe "DONE"
                }
            }

            test("are nobody in a tenant without an active admin, and the event finishes") {
                Pressure(mailpit).run {
                    invited(ADA)
                    publish()

                    dispatch()

                    mailpit.messages() shouldHaveSize 0
                    status() shouldBe "DONE"
                }
            }
        }

        context("the mail") {
            test("is in English, says what the counts cover, what is limited, where the details are and what to do") {
                Pressure(mailpit).run {
                    active(ADA)
                    publish()

                    dispatch()

                    val mail = mailpit.messages().single()
                    mail.subject shouldBe "Sign-ins to Acme are limited"
                    listOf(mail.text, mail.html).forEach { body ->
                        body shouldContain "a limit on sign-ins to Acme ran out"
                        body shouldContain "These counts cover only the attempts that got past the limits"
                        body shouldContain "checking passwords and codes is limited for new devices"
                        body shouldContain "Devices that signed in before work as usual."
                        body shouldContain "The journal of the console"
                        body shouldContain "we recommend requiring a passkey"
                    }
                    mail.text shouldContain "https://$host/console/admin/audit"
                    mail.html shouldContain """href="https://$host/console/admin/audit""""
                }
            }

            test("says devices that signed in before are limited when their budget ran out, and spares new devices") {
                Pressure(mailpit).run {
                    active(ADA)
                    publish(budget = LoginPressureAlert.Budget.KNOWN)

                    dispatch()

                    val mail = mailpit.messages().single()
                    mail.text shouldContain "checking passwords and codes is limited for devices that signed in before."
                    mail.text shouldContain "New devices have a limit of their own."
                    mail.text shouldNotContain "work as usual"
                    mail.text shouldNotContain "every device"
                }
            }

            test("names the steps that are limited") {
                mapOf(
                    LoginPressureAlert.Steps.NAVIGATION to "opening the sign-in is limited",
                    LoginPressureAlert.Steps.MAIL to "sending recovery mails is limited",
                ).forEach { (steps, text) ->
                    mailpit.clear()
                    Pressure(mailpit).run {
                        active(ADA)
                        publish(steps = steps)

                        dispatch()

                        mailpit.messages().single().text shouldContain text
                    }
                }
            }

            test("reaches the log of security events with the tenant, budget, steps and count of admins, and no address") {
                Pressure(mailpit).run {
                    active(ADA)
                    active(GRACE)
                    publish()

                    val lines = SecurityEvents().use { events -> dispatch().let { events.lines } }

                    lines.filter { it.startsWith("event=login.pressure_mailed") } shouldContainExactly
                        listOf("event=login.pressure_mailed tenant=${tenant.tenantId} budget=unknown steps=credential admins=2")
                    lines.forEach { it shouldNotContain "@" }
                }
            }

            test("holds no login and no address") {
                Pressure(mailpit).run {
                    val ada = active(ADA)
                    val grace = active(GRACE)
                    failedLogin(AT.minus(Duration.ofMinutes(1)), ada)
                    failedLogin(AT.minus(Duration.ofMinutes(1)), grace)
                    publish()

                    dispatch()

                    val mails = mailpit.messages()
                    recipients(mails).shouldContainExactlyInAnyOrder(ADA, GRACE)
                    mails.forEach { mail ->
                        listOf(mail.subject, mail.text, mail.html).forEach { part ->
                            part shouldNotContain "@"
                            part shouldNotContain ATTACKER_IP
                            part shouldNotContain ada.toString()
                            part shouldNotContain grace.toString()
                        }
                    }
                }
            }
        }

        context("a delivery") {
            test("that succeeded and comes again mails nobody") {
                Pressure(mailpit).run {
                    active(ADA)
                    active(GRACE)
                    publish()
                    dispatch()

                    redeliver()
                    dispatch()

                    recipients(mailpit.messages()).shouldContainExactlyInAnyOrder(ADA, GRACE)
                    processed() shouldBe 1
                }
            }

            test("that failed partway goes back to the outbox, and the retry mails again the admins it reached") {
                Pressure(mailpit).run {
                    val admins = listOf(active(ADA) to ADA, active(GRACE) to GRACE).sortedBy { it.first.toString() }
                    recipients.failing = admins.last().first
                    publish()

                    dispatch()

                    status() shouldBe "PENDING"
                    processed() shouldBe 0
                    recipients(mailpit.messages()).shouldContainExactly(admins.first().second)

                    redeliver()
                    dispatch()

                    status() shouldBe "DONE"
                    processed() shouldBe 1
                    recipients(
                        mailpit.messages(),
                    ).shouldContainExactlyInAnyOrder(admins.first().second, admins.first().second, admins.last().second)
                }
            }
        }

        test("worker mails the admins of a tenant whose login budget ran out through the outbox") {
            val environment = WorkerEnvironment()
            runApplication<WorkerApplication>(
                *environment.arguments,
                "--spring.mail.host=${mailpit.host}",
                "--spring.mail.port=${mailpit.smtpPort}",
                "--spring.mail.properties.mail.smtp.auth=false",
                "--spring.mail.properties.mail.smtp.starttls.enable=false",
                "--spring.mail.properties.mail.smtp.starttls.required=false",
            ).use { context ->
                val id = environment.database.tenantSchema()
                val kekUri = environment.kms.createKey("tenant-${UUID.randomUUID()}")
                environment.jdbc.update(
                    "INSERT INTO platform.tenants (id, name, status, kek_uri) VALUES (?, 'Acme', 'ACTIVE', ?)",
                    id,
                    kekUri,
                )
                environment.jdbc.update("INSERT INTO platform.tenant_domains (domain, tenant_id) VALUES (?, ?)", "acme.$BASE_DOMAIN", id)
                val tenant = TenantContext(id, kekUri)
                val identity = context.getBean(IdentityService::class.java)
                TenantContext.with(tenant) { context.getBean(KeyHierarchy::class.java).createTenantKey() }
                TenantContext.with(tenant) { identity.invite(ADA, UserRole.TENANT_ADMIN, Actor.System) }
                lateinit var invitation: ReceivedMail
                eventually(30.seconds) { invitation = mailpit.messages().single() }
                val token = checkNotNull(TOKEN.find(invitation.text)).groupValues[1]
                TenantContext.with(tenant) { identity.acceptInvitation(token, Actor.Anonymous) }
                mailpit.clear()

                TenantContext.with(tenant) {
                    context.getBean(TenantTransaction::class.java).execute { dsl ->
                        OutboxPublisher().publish(
                            dsl,
                            NewEvent(
                                AuthenticationEvents.LOGIN_AGGREGATE,
                                id,
                                0,
                                AuthenticationEvents.LOGIN_PRESSURE,
                                LoginPressureAlert(LoginPressureAlert.Budget.UNKNOWN, LoginPressureAlert.Steps.CREDENTIAL, AT),
                            ),
                        )
                    }
                }

                eventually(30.seconds) {
                    val mail = mailpit.messages().single()
                    mail.to.shouldContainExactly(ADA)
                    mail.subject shouldBe "Sign-ins to Acme are limited"
                }
            }
        }
    })
