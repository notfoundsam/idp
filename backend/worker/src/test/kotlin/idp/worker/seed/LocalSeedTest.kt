package idp.worker.seed

import idp.sharedkernel.migration.TenantSchema
import idp.sharedkernel.testing.TestMailpit
import idp.tenancy.application.TenancyEvents
import idp.worker.WorkerApplication
import idp.worker.WorkerEnvironment
import idp.worker.mail.Mail
import idp.worker.mail.MailDispatcher
import idp.worker.mail.MailTemplate
import idp.worker.mail.MailTemplates
import io.kotest.assertions.nondeterministic.eventually
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldStartWith
import org.springframework.boot.runApplication
import org.springframework.mail.javamail.JavaMailSender
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.util.UUID
import kotlin.time.Duration.Companion.seconds

private val LOCAL_TENANTS = listOf("acme.idp.test", "globex.idp.test")

class LocalSeedTest :
    FunSpec({
        test("the seed does not run outside the local profile") {
            runApplication<WorkerApplication>(*WorkerEnvironment().arguments).use { context ->
                context.getBeansOfType(LocalSeed::class.java).keys.shouldBeEmpty()
            }
        }

        context("in the local profile") {
            val environment = WorkerEnvironment()
            val jdbc = environment.jdbc
            val spMetadata = "${System.getProperty("idp.simplesamlphp.config")}/sp-metadata.xml"
            val arguments =
                environment.arguments + "--spring.profiles.active=local" + "--LOCAL_SP_METADATA=$spMetadata" +
                    "--EGRESS_ALLOW_LOCAL=true"

            fun tenants(): List<String> =
                jdbc
                    .queryForList(
                        """
                    SELECT d.domain FROM platform.tenant_domains d
                    JOIN platform.tenants t ON t.id = d.tenant_id WHERE t.status = 'ACTIVE'
                    """,
                        String::class.java,
                    ).filterNotNull()

            fun tenantIds(): List<UUID> = jdbc.queryForList("SELECT id FROM platform.tenants", UUID::class.java).filterNotNull()

            fun wrappedKey(id: UUID): ByteArray =
                jdbc.queryForObject("SELECT wrapped_key FROM \"${TenantSchema(id).name}\".tenant_keys", ByteArray::class.java)!!

            test("two active tenants appear with migrated schemas") {
                runApplication<WorkerApplication>(*arguments).use { context ->
                    tenants() shouldContainExactlyInAnyOrder LOCAL_TENANTS

                    tenantIds().forEach { id ->
                        val schema = TenantSchema(id).name
                        val history = "SELECT count(*) FROM \"$schema\".flyway_schema_history WHERE success"
                        (jdbc.queryForObject(history, Int::class.java)!! > 0) shouldBe true
                    }

                    val port = context.environment.getProperty("local.server.port")
                    val readiness =
                        HttpClient.newHttpClient().send(
                            HttpRequest.newBuilder(URI("http://localhost:$port/actuator/health/readiness")).build(),
                            HttpResponse.BodyHandlers.ofString(),
                        )
                    readiness.statusCode() shouldBe 200
                }
            }

            test("the tenants come from creation requests, approved by a second operator as in ops") {
                jdbc
                    .queryForList("SELECT kind, status, author FROM platform.tenant_requests")
                    .shouldContainExactlyInAnyOrder(
                        List(2) { mapOf("kind" to "CREATE", "status" to "APPROVED", "author" to "local-seed") },
                    )
                jdbc.queryForList("SELECT operator FROM platform.tenant_request_approvals", String::class.java) shouldBe
                    listOf("local-seed-approver", "local-seed-approver")
                jdbc.queryForList(
                    "SELECT status FROM platform.outbox WHERE event_type = ?",
                    String::class.java,
                    TenancyEvents.APPROVED,
                ) shouldContainExactlyInAnyOrder listOf("DONE", "DONE")
                jdbc.queryForObject(
                    "SELECT count(*) FROM platform.operator_audit WHERE action = 'tenant.approved' AND actor LIKE '%local-seed%'",
                    Int::class.java,
                ) shouldBe 2
            }

            fun plans() =
                jdbc
                    .queryForList(
                        "SELECT d.domain, t.plan FROM platform.tenant_domains d JOIN platform.tenants t ON t.id = d.tenant_id",
                    ).associate { it["domain"] to it["plan"] }

            fun grants() =
                jdbc
                    .queryForList(
                        """
                        SELECT d.domain, g.feature FROM platform.tenant_feature_grants g
                        JOIN platform.tenant_domains d ON d.tenant_id = g.tenant_id
                        """,
                    ).map { it["domain"] to it["feature"] }

            test("acme is on HUB, globex on FREE with its own address granted, and nothing answers at ops-sso") {
                plans() shouldBe mapOf("acme.idp.test" to "HUB", "globex.idp.test" to "FREE")
                grants() shouldBe listOf("globex.idp.test" to "CUSTOM_SUBDOMAIN")
            }

            test("each tenant gets a KEK and a tenant key under it") {
                val kms = environment.kms

                tenantIds().forEach { id ->
                    val kekUri = jdbc.queryForObject("SELECT kek_uri FROM platform.tenants WHERE id = ?", String::class.java, id)!!

                    kekUri shouldStartWith "hcvault://transit/"
                    kms.unwrap(kekUri, wrappedKey(id)).size shouldBe 32
                }
            }

            test("a restart changes nothing") {
                val keys = tenantIds().associateWith(::wrappedKey)

                runApplication<WorkerApplication>(*arguments).close()

                tenants() shouldContainExactlyInAnyOrder LOCAL_TENANTS
                jdbc.queryForObject("SELECT count(*) FROM platform.tenants", Int::class.java) shouldBe 2
                jdbc.queryForObject("SELECT count(*) FROM platform.tenant_requests", Int::class.java) shouldBe 2
                plans()["acme.idp.test"] shouldBe "HUB"
                tenantIds().forEach { id -> wrappedKey(id) shouldBe keys[id] }
            }

            test("a restart leaves an existing tenant as it is, whatever changed on it since") {
                val acme = "(SELECT tenant_id FROM platform.tenant_domains WHERE domain = 'acme.idp.test')"
                jdbc.update("UPDATE platform.tenants SET plan = 'FREE' WHERE id = $acme")

                try {
                    runApplication<WorkerApplication>(*arguments).close()

                    plans() shouldBe mapOf("acme.idp.test" to "FREE", "globex.idp.test" to "FREE")
                    jdbc.queryForObject(
                        "SELECT count(*) FROM platform.operator_audit WHERE action = 'tenant.plan_changed'",
                        Int::class.java,
                    ) shouldBe
                        0
                } finally {
                    jdbc.update("UPDATE platform.tenants SET plan = 'HUB' WHERE id = $acme")
                }
            }

            test("acme gets the users, the SimpleSAMLphp SP and one assignment, also after the restart") {
                val acme =
                    jdbc.queryForObject(
                        "SELECT tenant_id FROM platform.tenant_domains WHERE domain = 'acme.idp.test'",
                        UUID::class.java,
                    )!!
                val schema = TenantSchema(acme).name

                fun count(sql: String) = jdbc.queryForObject(sql.replace("{schema}", "\"$schema\""), Int::class.java)

                count("SELECT count(*) FROM {schema}.users WHERE status = 'ACTIVE'") shouldBe 3
                count("SELECT count(*) FROM {schema}.totp_credentials WHERE confirmed_at IS NOT NULL") shouldBe 3
                count("SELECT count(*) FROM {schema}.password_credentials") shouldBe 3
                count("SELECT count(*) FROM {schema}.sp_assignments") shouldBe 1
                jdbc.queryForMap(
                    "SELECT entity_id, released_attributes::text AS attributes FROM \"$schema\".service_providers WHERE product_id IS NULL",
                ) shouldBe
                    mapOf(
                        "entity_id" to "https://sp.idp.test/simplesaml/module.php/saml/sp/metadata/default-sp",
                        "attributes" to "{DISPLAY_NAME,EMAIL}",
                    )
            }

            test("the products take their accounts at the local SCIM service") {
                jdbc.queryForList("SELECT scim_url FROM platform.catalog_products", String::class.java) shouldContainExactlyInAnyOrder
                    listOf("http://scim:8080/expenses/scim/v2", "http://scim:8080/time-clock/scim/v2")
            }

            test("each product exists once after the restarts too, and acme alone holds them") {
                fun services() =
                    tenants().sorted().associateWith { domain ->
                        val tenant =
                            jdbc.queryForObject(
                                "SELECT tenant_id FROM platform.tenant_domains WHERE domain = ?",
                                UUID::class.java,
                                domain,
                            )!!
                        jdbc
                            .queryForList(
                                "SELECT entity_id FROM \"${TenantSchema(tenant).name}\".service_providers " +
                                    "WHERE product_id IS NOT NULL AND enabled",
                                String::class.java,
                            ).toSet()
                    }

                runApplication<WorkerApplication>(*arguments).use {
                    eventually(30.seconds) {
                        services() shouldBe
                            mapOf(
                                "acme.idp.test" to setOf("https://expenses.idp.test/saml", "https://time-clock.idp.test/saml"),
                                "globex.idp.test" to emptySet(),
                            )
                    }
                }
                jdbc.queryForList("SELECT name FROM platform.catalog_products", String::class.java) shouldContainExactlyInAnyOrder
                    listOf("Expenses", "Time Clock")
            }

            test("mail goes to Mailpit without TLS or a password") {
                TestMailpit.start().use { mailpit ->
                    val mailServer = arrayOf("--MAIL_HOST=${mailpit.host}", "--MAIL_PORT=${mailpit.smtpPort}")

                    runApplication<WorkerApplication>(*arguments, *mailServer).use { context ->
                        val sender = context.getBean(JavaMailSender::class.java)

                        MailDispatcher(sender, { _, _ -> "ada@acme.test" }, MailTemplates(), "no-reply@idp.test")
                            .send(Mail(UUID.randomUUID(), MailTemplate.EMAIL_CHANGED, mapOf("tenant" to "Acme")))

                        // Invitations of the seeded admins still waiting in the outbox may arrive too.
                        mailpit.messages().filter { "ada@acme.test" in it.to } shouldHaveSize 1
                    }
                }
            }
        }
    })
