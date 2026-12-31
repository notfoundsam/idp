package idp.worker.handlers

import idp.audit.application.AuditService
import idp.federation.application.FederationService
import idp.federation.spMetadata
import idp.identity.application.IdentityService
import idp.identity.application.ProfileChange
import idp.outbound.application.Egress
import idp.outbound.application.OutboundService
import idp.outbound.application.OutboundSync
import idp.outbound.testing.FakeScimServer
import idp.outbound.testing.ScimAnswer
import idp.sharedkernel.audit.Actor
import idp.sharedkernel.crypto.FieldCipher
import idp.sharedkernel.crypto.KeyHierarchy
import idp.sharedkernel.crypto.adapter.OpenBaoKeyManagementService
import idp.sharedkernel.migration.TenantSchema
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
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.mail.javamail.JavaMailSenderImpl
import java.time.Duration
import java.util.UUID

private const val BASE_DOMAIN = "idp.test"
private const val ADMIN = "boss@acme.test"

class ProvisioningMailTest :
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
        val federation = FederationService(transaction, keys, audit, identity)
        val egress = Egress(proxy = null, allowLocal = true, deployed = false)
        val outbound = OutboundService(transaction, keys, audit, OutboxPublisher(clock), federation, egress, clock)
        val sync = OutboundSync(transaction, keys, audit, identity, federation, outbound, { null }, egress, clock)
        val contacts = FieldCipher.platform(kms, kms.createKey("platform-${UUID.randomUUID()}"))
        val tenancy = TenancyService(platform, audit, OutboxPublisher(), contacts, BASE_DOMAIN)
        val sender =
            JavaMailSenderImpl().apply {
                host = mailpit.host
                port = mailpit.smtpPort
            }
        val mail = MailDispatcher(sender, { user, _ -> identity.emailOf(user) }, MailTemplates(), "no-reply@idp.test")
        val handler = ProvisioningMailHandler(outbound, federation, identity, tenancy, mail)
        val id = database.tenantSchema()
        val kek = kms.createKey("tenant-${UUID.randomUUID()}")
        jdbc.update("INSERT INTO platform.tenants (id, name, status, kek_uri) VALUES (?, 'Acme', 'ACTIVE', ?)", id, kek)
        jdbc.update("INSERT INTO platform.tenant_domains (domain, tenant_id) VALUES (?, ?)", "acme.$BASE_DOMAIN", id)

        val schema = "\"${TenantSchema(id).name}\""

        fun <T> acting(block: () -> T): T = TenantContext.with(TenantContext(id, kek), block)

        fun dispatch() = OutboxDispatcher(platform, IdempotentHandler(transaction), listOf(handler), clock).dispatch()

        fun mails() = mailpit.messages().filter { ADMIN in it.to }

        acting {
            keys.createTenantKey()
            val admin = identity.invite(ADMIN, UserRole.TENANT_ADMIN, Actor.System)
            identity.acceptInvitation(checkNotNull(identity.issueInvitation(admin, Actor.System)), Actor.Anonymous)
            identity.invite("ada@acme.test", UserRole.USER, Actor.System)
        }

        afterSpec { mailpit.close() }

        /** The turn that is due, with the clock an hour on, as a service that fails is asked. */
        fun turn(sp: UUID) {
            clock.offset += Duration.ofHours(1)
            val turn = jdbc.queryForObject("SELECT turn FROM $schema.scim_connections WHERE sp_id = ?", Long::class.java, sp)!!
            acting { sync.turn(sp, turn) }
        }

        fun failing(server: FakeScimServer): UUID {
            val sp =
                acting {
                    federation.registerServiceProvider(
                        "Wiki <b>",
                        spMetadata("https://${UUID.randomUUID()}.test").toByteArray(),
                        Actor.System,
                    )
                }
            acting {
                federation.assign(sp, listOf(checkNotNull(identity.findByLogin("ada@acme.test")).id), Actor.System)
                outbound.connect(sp, server.url, "service-token", Actor.System)
                sync.check(sp, 1)
                outbound.enable(sp, Actor.System)
            }
            server.answer = { ScimAnswer(401, "secret of the service") }
            turn(sp)
            return sp
        }

        test("every active admin is told once a service failed for a day, with the reason and never the token or the address of a user") {
            FakeScimServer().use { server ->
                val sp = failing(server)
                repeat(22) { turn(sp) }
                dispatch()
                mails().shouldBeEmpty()

                repeat(30) { turn(sp) }
                dispatch()

                mails() shouldHaveSize 1
                mails().single().run {
                    subject shouldBe "Wiki <b> no longer hears from Acme"
                    text shouldContain "it does not accept the token"
                    text shouldContain "https://acme.$BASE_DOMAIN/console/admin/service-providers/$sp/provisioning"
                    listOf("service-token", "secret of", "ada@acme.test", server.url).forEach { text shouldNotContain it }
                }
            }
        }

        test("a service that works again or was paused before the mail left needs none, and the next outage counts from its start") {
            FakeScimServer().use { server ->
                val before = mails().size
                val sp = failing(server)
                repeat(26) { turn(sp) }
                server.answer = { null }
                turn(sp)
                dispatch()
                mails() shouldHaveSize before

                server.answer = { ScimAnswer(401) }
                acting {
                    identity.updateProfile(checkNotNull(identity.findByLogin("ada@acme.test")).id, ProfileChange("Ada", null), Actor.System)
                    outbound.requestAll()
                }
                repeat(26) { turn(sp) }
                acting { outbound.pause(sp, Actor.System) }
                dispatch()
                mails() shouldHaveSize before
            }
        }
    })
