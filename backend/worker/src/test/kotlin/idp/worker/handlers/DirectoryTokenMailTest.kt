package idp.worker.handlers

import idp.audit.application.AuditService
import idp.identity.application.DirectoryTokenService
import idp.identity.application.IdentityService
import idp.sharedkernel.audit.Actor
import idp.sharedkernel.crypto.FieldCipher
import idp.sharedkernel.crypto.KeyHierarchy
import idp.sharedkernel.crypto.adapter.OpenBaoKeyManagementService
import idp.sharedkernel.outbox.IdempotentHandler
import idp.sharedkernel.outbox.OutboxDispatcher
import idp.sharedkernel.outbox.OutboxPublisher
import idp.sharedkernel.security.UserRole
import idp.sharedkernel.tenant.PlatformTransaction
import idp.sharedkernel.tenant.TenantContext
import idp.sharedkernel.tenant.TenantTransaction
import idp.sharedkernel.testing.MovableClock
import idp.sharedkernel.testing.TestDatabase
import idp.sharedkernel.testing.TestMailpit
import idp.sharedkernel.testing.TestOpenBao
import idp.tenancy.application.TenancyService
import idp.worker.mail.MailDispatcher
import idp.worker.mail.MailTemplates
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldNotContain
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.mail.javamail.JavaMailSenderImpl
import java.time.Duration
import java.util.UUID

private const val BASE_DOMAIN = "idp.test"
private const val ADMIN = "boss@acme.test"

class DirectoryTokenMailTest :
    FunSpec({
        val mailpit = TestMailpit.start()
        val database = TestDatabase.migrated()
        val jdbc = JdbcTemplate(database.owner())
        val kms = OpenBaoKeyManagementService(TestOpenBao.address, TestOpenBao.TOKEN)
        val runtime = database.role("worker_runtime")
        val transaction = TenantTransaction(runtime)
        val platform = PlatformTransaction(runtime)
        val keys = KeyHierarchy(kms, transaction, platform, Duration.ofMinutes(1))
        val audit = AuditService(transaction, keys)
        val clock = MovableClock()
        val identity = IdentityService(transaction, keys, audit, OutboxPublisher())
        val tokens = DirectoryTokenService(transaction, audit, OutboxPublisher(), clock)
        val contacts = FieldCipher.platform(kms, kms.createKey("platform-${UUID.randomUUID()}"))
        val tenancy = TenancyService(platform, audit, OutboxPublisher(), contacts, BASE_DOMAIN)
        val sender =
            JavaMailSenderImpl().apply {
                host = mailpit.host
                port = mailpit.smtpPort
            }
        val mail = MailDispatcher(sender, { user, _ -> identity.emailOf(user) }, MailTemplates(), "no-reply@idp.test")
        val handler = DirectoryTokenMailHandler(tokens, identity, tenancy, mail)
        val id = database.tenantSchema()
        val kek = kms.createKey("tenant-${UUID.randomUUID()}")
        jdbc.update("INSERT INTO platform.tenants (id, name, status, kek_uri) VALUES (?, 'Acme', 'ACTIVE', ?)", id, kek)
        jdbc.update("INSERT INTO platform.tenant_domains (domain, tenant_id) VALUES (?, ?)", "acme.$BASE_DOMAIN", id)

        fun <T> acting(block: () -> T): T = TenantContext.with(TenantContext(id, kek), block)

        fun dispatch() = OutboxDispatcher(platform, IdempotentHandler(transaction), listOf(handler)).dispatch()

        fun mails() = mailpit.messages().filter { ADMIN in it.to }

        acting {
            keys.createTenantKey()
            val admin = identity.invite(ADMIN, UserRole.TENANT_ADMIN, Actor.System)
            identity.acceptInvitation(checkNotNull(identity.issueInvitation(admin, Actor.System)), Actor.Anonymous)
            identity.invite("ada@acme.test", UserRole.USER, Actor.System)
        }

        afterSpec { mailpit.close() }

        test("every active admin is told once, two weeks before a token ends, and never sees its value") {
            val created = acting { tokens.create("Entra ID", 30, Actor.System) }
            acting { tokens.announceExpiring() }
            dispatch()
            mails().shouldBeEmpty()

            clock.offset = Duration.ofDays(17)
            repeat(2) { acting { tokens.announceExpiring() } }
            dispatch()

            mails() shouldHaveSize 1
            mails().single().run {
                subject shouldBe "The directory token of Acme ends on ${created.token.expiresAt.toString().take(10)}"
                text shouldNotContain created.value
            }
            mailpit.messages() shouldHaveSize 1
        }

        test("a token revoked meanwhile and one that ended already need no mail") {
            val before = mails().size
            val revoked = acting { tokens.create("Revoked", 10, Actor.System) }
            acting { tokens.announceExpiring() }
            acting { tokens.revoke(revoked.token.id, Actor.System) }
            dispatch()
            acting { tokens.create("Forgotten", 1, Actor.System) }
            clock.offset = Duration.ofDays(60)
            acting { tokens.announceExpiring() }
            dispatch()

            mails() shouldHaveSize before
            acting { tokens.authenticate(revoked.value) } shouldBe null
        }
    })
