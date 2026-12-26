package idp.worker.handlers

import idp.audit.application.AuditService
import idp.authentication.application.AuthenticationService
import idp.identity.application.IdentityService
import idp.operators.application.OpsHost
import idp.sharedkernel.audit.Actor
import idp.sharedkernel.crypto.KeyHierarchy
import idp.sharedkernel.migration.TenantSchema
import idp.sharedkernel.outbox.OutboxEvent
import idp.sharedkernel.security.UserRole
import idp.sharedkernel.security.UserStatus
import idp.sharedkernel.tenant.TenantContext
import idp.sharedkernel.testing.ReceivedMail
import idp.sharedkernel.testing.TestMailpit
import idp.tenancy.application.RequestChannel
import idp.tenancy.application.TenancyEvents
import idp.worker.BASE_DOMAIN
import idp.worker.SECURITY_ADDRESS
import idp.worker.WorkerApplication
import idp.worker.WorkerEnvironment
import io.kotest.assertions.nondeterministic.eventually
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import org.springframework.boot.runApplication
import org.springframework.context.ConfigurableApplicationContext
import java.security.MessageDigest
import java.time.Instant
import java.util.UUID
import kotlin.time.Duration.Companion.seconds

private val ALL: (String, Instant) -> Boolean = { _, _ -> true }

private const val ADMIN = "new.admin@acme.test"
private const val JOURNAL_PAGE = 100
private val OPS_HOST = OpsHost.of(BASE_DOMAIN)
private val OPERATOR = Actor.Operator("alice")
private val TOKEN = Regex("""#token=([\w-]+)""")

private fun WorkerEnvironment.tenant(context: ConfigurableApplicationContext): TenantContext {
    val id = database.tenantSchema()
    val kekUri = kms.createKey("tenant-${UUID.randomUUID()}")
    jdbc.update("INSERT INTO platform.tenants (id, name, status, kek_uri) VALUES (?, 'Acme', 'ACTIVE', ?)", id, kekUri)
    jdbc.update("INSERT INTO platform.tenant_domains (domain, tenant_id) VALUES (?, ?)", "${id.toString().take(8)}.idp.test", id)
    return TenantContext(id, kekUri).also { tenant ->
        TenantContext.with(tenant) { context.getBean(KeyHierarchy::class.java).createTenantKey() }
    }
}

private fun TenantContext.table(name: String) = "\"${TenantSchema(tenantId).name}\".$name"

private fun tokenOf(mail: ReceivedMail): String = TOKEN.find(mail.text).shouldNotBeNull().groupValues[1]

class ReinviteAdminHandlerTest :
    FunSpec({
        val mailpit = TestMailpit.start()
        val environment = WorkerEnvironment()
        val context =
            runApplication<WorkerApplication>(
                *environment.arguments,
                "--spring.mail.host=${mailpit.host}",
                "--spring.mail.port=${mailpit.smtpPort}",
                "--spring.mail.properties.mail.smtp.auth=false",
                "--spring.mail.properties.mail.smtp.starttls.enable=false",
                "--spring.mail.properties.mail.smtp.starttls.required=false",
            )
        val identity = context.getBean(IdentityService::class.java)
        val authentication = context.getBean(AuthenticationService::class.java)
        val operator = environment.operatorService()
        val approver = environment.approver()

        afterSpec {
            context.close()
            mailpit.close()
        }

        beforeTest { mailpit.clear() }

        /** Each re-invite also alerts the operators and the security address, as the last test here shows: those mails are left out. */
        fun received(): List<ReceivedMail> = mailpit.messages().filterNot { it.subject.endsWith(" on $OPS_HOST") }

        suspend fun mails(count: Int): List<ReceivedMail> {
            lateinit var received: List<ReceivedMail>
            eventually(30.seconds) {
                received = received()
                received shouldHaveSize count
            }
            environment.settled()
            return received
        }

        suspend fun TenantContext.active(email: String): UUID {
            val user = TenantContext.with(this) { identity.invite(email, UserRole.TENANT_ADMIN, Actor.System) }
            val invitation = mails(1).single()
            TenantContext.with(this) { identity.acceptInvitation(tokenOf(invitation), Actor.Anonymous) }
            mailpit.clear()
            return user
        }

        /**
         * Submitted by one operator and approved by an approver, which schedules it at once here, so `worker` applies it as soon as it
         * polls and publishes the event under the request.
         */
        fun reinvite(tenant: TenantContext): UUID =
            operator.requestReinvite(tenant.tenantId, ADMIN, OPERATOR, RequestChannel.API).also {
                operator.approveRequest(it, approver, 1, counts = ALL)
            }

        /** Re-invite requests of [tenant] that still hold a contact. */
        fun contacts(tenant: TenantContext): Int =
            environment.jdbc.queryForObject(
                "SELECT count(*) FROM platform.tenant_requests WHERE tenant_id = ? AND (contact_ciphertext IS NOT NULL OR contact_domain IS NOT NULL)",
                Int::class.java,
                tenant.tenantId,
            )!!

        test("a new address becomes an invited admin who gets the usual mail, and the contact is erased") {
            val tenant = environment.tenant(context)

            reinvite(tenant)

            val mail = mails(1).single()
            mail.to.shouldContainExactly(ADMIN)
            mail.text shouldContain "/invite#token="
            val user = TenantContext.with(tenant) { identity.findByEmail(ADMIN) }.shouldNotBeNull()
            user.role shouldBe UserRole.TENANT_ADMIN
            user.status shouldBe UserStatus.INVITED
            eventually(30.seconds) { contacts(tenant) shouldBe 0 }
        }

        test("the request stays as history once its contact is erased") {
            val tenant = environment.tenant(context)

            val request = reinvite(tenant)

            mails(1)
            eventually(30.seconds) { contacts(tenant) shouldBe 0 }
            environment.jdbc.queryForObject(
                "SELECT status FROM platform.tenant_requests WHERE id = ?",
                String::class.java,
                request,
            ) shouldBe "APPROVED"
        }

        test("a pending request publishes nothing and keeps its contact") {
            val tenant = environment.tenant(context)

            operator.requestReinvite(tenant.tenantId, ADMIN, OPERATOR, RequestChannel.API)

            environment.jdbc.queryForObject(
                "SELECT count(*) FROM platform.outbox WHERE tenant_id = ? AND event_type = ?",
                Int::class.java,
                tenant.tenantId,
                TenancyEvents.ADMIN_REINVITE_REQUESTED,
            ) shouldBe 0
            contacts(tenant) shouldBe 1
        }

        test("a first admin whose link expired gets a new one on the same account") {
            val tenant = environment.tenant(context)
            val first = TenantContext.with(tenant) { identity.inviteFirstAdmin(ADMIN) }
            val expired = tokenOf(mails(1).single())
            mailpit.clear()

            reinvite(tenant)

            val fresh = tokenOf(mails(1).single())
            TenantContext.with(tenant) { identity.invitationOwner(expired) }.shouldBeNull()
            TenantContext.with(tenant) { identity.invitationOwner(fresh) } shouldBe first
        }

        test("the only admin who lost everything starts over, and no session of the old life survives") {
            val tenant = environment.tenant(context)
            val admin = tenant.active(ADMIN)
            val session = UUID.randomUUID().toString()
            environment.jdbc.update(
                """
                INSERT INTO ${tenant.table("sso_sessions")} (id, user_id, token_hash, factors, authenticated_at, last_seen_at)
                VALUES (?, ?, ?, '{PASSWORD}', now(), now())
                """.trimIndent(),
                UUID.randomUUID(),
                admin,
                MessageDigest.getInstance("SHA-256").digest(session.toByteArray()),
            )
            TenantContext.with(tenant) { authentication.resolveSession(session) }.shouldNotBeNull()
            environment.trustDevice(tenant, admin)

            reinvite(tenant)

            val invitation = tokenOf(mails(1).single())
            TenantContext.with(tenant) { identity.user(admin) }.shouldNotBeNull().status shouldBe UserStatus.INVITED
            TenantContext.with(tenant) { identity.acceptInvitation(invitation, Actor.Anonymous) }
            TenantContext.with(tenant) { authentication.resolveSession(session) }.shouldBeNull()
            environment.devices(tenant) shouldBe 0
            val journal = TenantContext.with(tenant) { context.getBean(AuditService::class.java).read(JOURNAL_PAGE) }
            journal.single { it.action == "session.revoked_for_user" }.details.shouldNotBeNull()["devices"] shouldBe "1"
        }

        // The mail leaves before the transaction that issued its token commits, since a failed send has to take the token back.
        test("a link works once its event is done, however long after the mail the commit comes") {
            val tenant = environment.tenant(context)
            val invitations = tenant.table("invitations")
            environment.jdbc.execute(
                """
                CREATE FUNCTION ${tenant.table("slow_commit")}() RETURNS trigger LANGUAGE plpgsql
                    AS 'BEGIN PERFORM pg_sleep(1); RETURN NULL; END';
                CREATE CONSTRAINT TRIGGER slow_commit AFTER INSERT OR UPDATE ON $invitations DEFERRABLE INITIALLY DEFERRED
                    FOR EACH ROW EXECUTE FUNCTION ${tenant.table("slow_commit")}();
                """.trimIndent(),
            )

            tenant.active(ADMIN)
        }

        test("the journal of the tenant shows a system action and never the operator") {
            val tenant = environment.tenant(context)
            tenant.active(ADMIN)

            reinvite(tenant)

            mails(1)
            val actors =
                environment.jdbc.queryForList(
                    "SELECT actor_type FROM ${tenant.table("audit_entries")} WHERE action = 'user.reinvited'",
                    String::class.java,
                )
            actors.shouldContainExactly("SYSTEM")
        }

        test("worker applies the scheduled request in the operator journal under its approver, never in the tenant's") {
            val tenant = environment.tenant(context)

            val request = reinvite(tenant)

            mails(1)
            val applied =
                environment.jdbc.queryForMap(
                    "SELECT actor, details::text AS details FROM platform.operator_audit " +
                        "WHERE action = 'tenant.admin_reinvite_requested' AND tenant_id = ?",
                    tenant.tenantId,
                )
            applied["actor"] shouldBe approver.name
            applied["details"].toString() shouldContain "\"applied_by\": \"worker\""
            applied["details"].toString() shouldContain "\"request_id\": \"$request\""
            environment.jdbc.queryForObject(
                "SELECT count(*) FROM ${tenant.table("audit_entries")} WHERE action LIKE 'tenant%'",
                Int::class.java,
            ) shouldBe 0
        }

        test("the address stays out of the outbox and the audit of the operator") {
            val tenant = environment.tenant(context)

            reinvite(tenant)

            environment.jdbc
                .queryForList("SELECT payload::text FROM platform.outbox WHERE tenant_id = ?", String::class.java, tenant.tenantId)
                .forEach { it.toString() shouldNotContain ADMIN }
            environment.jdbc
                .queryForList("SELECT * FROM platform.operator_audit WHERE tenant_id = ?", tenant.tenantId)
                .toString() shouldNotContain ADMIN
            mails(1)
        }

        test("a repeated event finds no contact and sends nothing") {
            val tenant = environment.tenant(context)
            val request = reinvite(tenant)
            mails(1)
            eventually(30.seconds) { contacts(tenant) shouldBe 0 }
            mailpit.clear()
            val handler = context.getBean(ReinviteAdminHandler::class.java)
            val event =
                OutboxEvent(
                    UUID.randomUUID(),
                    tenant.tenantId,
                    TenancyEvents.REINVITE_AGGREGATE,
                    request,
                    0,
                    TenancyEvents.ADMIN_REINVITE_REQUESTED,
                    UUID.randomUUID(),
                    null,
                    0,
                    "{}",
                )

            handler.handle(event)

            received().shouldBeEmpty()
        }

        test("an event that names another tenant than its request invites nobody and keeps the contact") {
            val tenant = environment.tenant(context)
            val other = environment.tenant(context)
            val request = operator.requestReinvite(tenant.tenantId, ADMIN, OPERATOR, RequestChannel.API)
            environment.jdbc.update("UPDATE platform.tenant_requests SET status = 'APPROVED' WHERE id = ?", request)
            val event =
                OutboxEvent(
                    UUID.randomUUID(),
                    other.tenantId,
                    TenancyEvents.REINVITE_AGGREGATE,
                    request,
                    0,
                    TenancyEvents.ADMIN_REINVITE_REQUESTED,
                    UUID.randomUUID(),
                    null,
                    0,
                    "{}",
                )

            shouldThrow<IllegalStateException> { context.getBean(ReinviteAdminHandler::class.java).handle(event) }

            TenantContext.with(other) { identity.findByEmail(ADMIN) }.shouldBeNull()
            contacts(tenant) shouldBe 1
            received().shouldBeEmpty()
        }

        test("the approver and the security address get the alerts of the schedule and the apply, naming the host, never the contact") {
            val tenant = environment.tenant(context)

            val request = reinvite(tenant)

            mails(1)
            lateinit var alerts: List<ReceivedMail>
            eventually(30.seconds) {
                alerts = mailpit.messages().filter { "https://$OPS_HOST/requests/$request" in it.text }
                alerts shouldHaveSize 4
            }
            alerts.map { it.subject to it.to.single() }.toSet() shouldBe
                setOf("is scheduled", "took effect")
                    .flatMap { fact ->
                        listOf(SECURITY_ADDRESS, "${approver.name}@ops.test").map {
                            "A tenant request $fact on $OPS_HOST" to
                                it
                        }
                    }.toSet()
            alerts.forEach { mail ->
                mail.text shouldContain "Who it is about: ${tenant.tenantId.toString().take(8)}.$BASE_DOMAIN"
                mail.text shouldContain "Submitted by: ${OPERATOR.name}"
                listOf(mail.subject, mail.text, mail.html).forEach { it shouldNotContain ADMIN }
            }
        }
    })
