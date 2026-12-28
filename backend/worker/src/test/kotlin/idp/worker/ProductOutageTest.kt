package idp.worker

import idp.audit.application.AuditService
import idp.audit.application.OperatorAuditService
import idp.catalog.application.ProductOutages
import idp.federation.application.FederationService
import idp.federation.application.ProductSp
import idp.federation.application.SpSettings
import idp.identity.application.IdentityService
import idp.operators.application.OperatorsService
import idp.outbound.application.Egress
import idp.outbound.application.OutboundService
import idp.sharedkernel.audit.Actor
import idp.sharedkernel.crypto.FieldCipher
import idp.sharedkernel.crypto.KeyHierarchy
import idp.sharedkernel.crypto.adapter.OpenBaoKeyManagementService
import idp.sharedkernel.migration.TenantSchema
import idp.sharedkernel.observability.Failures
import idp.sharedkernel.outbox.IdempotentHandler
import idp.sharedkernel.outbox.OutboxDispatcher
import idp.sharedkernel.outbox.OutboxPublisher
import idp.sharedkernel.scheduling.JobLease
import idp.sharedkernel.scheduling.JobLocks
import idp.sharedkernel.scheduling.JobScheduler
import idp.sharedkernel.scheduling.ScheduledJob
import idp.sharedkernel.tenant.PlatformTransaction
import idp.sharedkernel.tenant.TenantContext
import idp.sharedkernel.tenant.TenantTransaction
import idp.sharedkernel.testing.TestDatabase
import idp.sharedkernel.testing.TestMailpit
import idp.sharedkernel.testing.TestOpenBao
import idp.tenancy.application.TenancyService
import idp.worker.handlers.ProductOutageMailHandler
import idp.worker.mail.MailDispatcher
import idp.worker.mail.MailTemplates
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.mail.javamail.JavaMailSenderImpl
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID

private const val OPS_HOST = "ops.idp.test"

/** The job over real tenants, up to the mail in the inbox of an operator. */
class ProductOutageTest :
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
        val federation = FederationService(transaction, keys, audit, IdentityService(transaction, keys, audit, OutboxPublisher()))
        val egress = Egress(proxy = null, allowLocal = true, deployed = false)
        val outbound = OutboundService(transaction, keys, audit, OutboxPublisher(), federation, egress)
        val contacts = FieldCipher.platform(kms, kms.createKey("platform-${UUID.randomUUID()}"))
        val tenancy = TenancyService(platform, audit, OutboxPublisher(), contacts, "idp.test")
        val sender =
            JavaMailSenderImpl().apply {
                host = mailpit.host
                port = mailpit.smtpPort
            }
        val mail = MailDispatcher(sender, { _, _ -> error("An operator is no tenant user") }, MailTemplates(), "no-reply@idp.test")
        val handler = ProductOutageMailHandler(OperatorsService(platform, OperatorAuditService(platform)), mail, OPS_HOST)
        val job = ProductOutageJob(tenancy, outbound, ProductOutages(platform, OutboxPublisher()), Failures())

        afterSpec { mailpit.close() }

        fun run() {
            jdbc.update("DELETE FROM platform.scheduled_locks")
            JobScheduler(listOf(job), JobLocks(platform)).tick()
            OutboxDispatcher(platform, IdempotentHandler(transaction), listOf(handler)).dispatch()
        }

        fun operator(
            email: String,
            status: String,
        ) = jdbc.update(
            """
            INSERT INTO platform.operators (id, email, display_name, status, invited_until, added_by, added_via)
            VALUES (?, ?, ?, ?, now(), 'test', 'BREAK_GLASS')
            """,
            UUID.randomUUID(),
            email,
            email.substringBefore('@'),
            status,
        )

        fun product(name: String): UUID {
            val id = UUID.randomUUID()
            jdbc.update(
                """
                INSERT INTO platform.catalog_products (id, name, entity_id, acs_url, signing_certificates, authn_requests_signed,
                    released_attributes, signed_part, signature_algorithm, scim_url, created_at)
                VALUES (?, ?, ?, 'https://wiki.test/acs', '{}', false, '{}', 'ASSERTION', 'RSA_PSS_SHA256', 'https://wiki.test/scim', now())
                """,
                id,
                name,
                "https://$id.test",
            )
            return id
        }

        /** A tenant whose last turn at [product] ended as one that failed does. */
        fun failing(
            product: UUID,
            since: Instant,
            status: String = "ACTIVE",
            plan: String = "HUB",
        ) {
            val id = database.tenantSchema()
            val kek = kms.createKey("tenant-${UUID.randomUUID()}")
            jdbc.update("INSERT INTO platform.tenants (id, name, status, plan, kek_uri) VALUES (?, 'Acme', ?, ?, ?)", id, status, plan, kek)
            val sp =
                TenantContext.with(TenantContext(id, kek)) {
                    keys.createTenantKey()
                    val wiki =
                        ProductSp(product, "https://$product.test", "Wiki", "https://wiki.test/acs", emptyList(), false, SpSettings(), true)
                    federation.syncProducts({ listOf(wiki) }) { _, _ -> }
                    federation
                        .serviceProviders()
                        .single()
                        .id
                        .also { outbound.enable(it, Actor.System) }
                }
            jdbc.update(
                "UPDATE \"${TenantSchema(id).name}\".scim_connections SET problem = 'UNREACHABLE', problem_since = ? WHERE sp_id = ?",
                since.atOffset(ZoneOffset.UTC),
                sp,
            )
        }

        test("every active operator gets one mail for a product, with the number of tenants that are served and nothing that names one") {
            operator("ada@ops.test", "ACTIVE")
            operator("bob@ops.test", "ACTIVE")
            operator("invited@ops.test", "INVITED")
            operator("gone@ops.test", "REMOVED")
            val product = product("Wiki <b>")
            val since = Instant.now().minus(Duration.ofHours(3))
            failing(product, since)
            failing(product, since.plusSeconds(600))
            failing(product, since.minusSeconds(600), status = "SUSPENDED")
            failing(product, since.minusSeconds(600), plan = "FREE")

            run()
            run()

            val mails = mailpit.messages()
            mails.flatMap { it.to } shouldContainExactlyInAnyOrder listOf("ada@ops.test", "bob@ops.test")
            mails.first().run {
                subject shouldBe "Wiki <b> takes no accounts from $OPS_HOST"
                text shouldContain "Tenants affected so far: 2"
                text shouldContain "it does not answer"
                text shouldContain "https://$OPS_HOST/products/$product"
                text shouldNotContain "Acme"
            }
        }

        test("a job that lost its lease saw only a part of the tenants and tells nothing") {
            val product = product("Board")
            failing(product, Instant.now().minus(Duration.ofHours(3)))

            fun told() =
                jdbc.queryForObject(
                    "SELECT outage_told_at IS NOT NULL FROM platform.catalog_products WHERE id = ?",
                    Boolean::class.java,
                    product,
                )
            val overtaken =
                object : ScheduledJob by job {
                    override fun run(lease: JobLease) {
                        jdbc.update("DELETE FROM platform.scheduled_locks")
                        job.run(lease)
                    }
                }
            jdbc.update("DELETE FROM platform.scheduled_locks")
            JobScheduler(listOf(overtaken), JobLocks(platform)).tick()

            told() shouldBe false

            run()
            told() shouldBe true
        }
    })
