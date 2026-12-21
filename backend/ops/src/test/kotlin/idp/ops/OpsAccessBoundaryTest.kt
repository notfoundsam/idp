package idp.ops

import idp.sharedkernel.audit.Actor
import idp.sharedkernel.crypto.KeyManagementService
import idp.sharedkernel.crypto.KeyManagementUnavailableException
import idp.sharedkernel.migration.TenantSchema
import idp.sharedkernel.tenant.Entitlements
import idp.sharedkernel.tenant.Plan
import idp.sharedkernel.testing.Plaintext
import idp.sharedkernel.testing.scan
import idp.tenancy.application.TenancyService
import idp.tenancy.application.TenantCreation
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.comparables.shouldBeGreaterThan
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import org.postgresql.util.PSQLException
import org.springframework.boot.runApplication
import org.springframework.dao.DataAccessException
import org.springframework.jdbc.core.JdbcTemplate
import java.sql.SQLException
import java.util.UUID

/** A typo in a table name fails as bad SQL too, so only this state proves that a right is missing. */
private const val INSUFFICIENT_PRIVILEGE = "42501"

class OpsAccessBoundaryTest :
    FunSpec({
        val environment = OpsEnvironment()
        val runtime = JdbcTemplate(environment.database.role("ops_runtime"))
        val application = runApplication<OpsApplication>(*environment.arguments)
        val api = OpsClient(application.environment.getProperty("local.server.port")).also { it.login(environment.idp) }

        afterSpec { application.close() }

        fun denied(block: () -> Unit) {
            (shouldThrow<DataAccessException>(block).cause as SQLException).sqlState shouldBe INSUFFICIENT_PRIVILEGE
        }

        /** Through the service of `ops`, which seals the contact with the platform KEK, until the API takes requests. */
        fun requestCreation(): UUID =
            application
                .getBean(TenancyService::class.java)
                .submitCreation(TenantCreation("Acme", null, null, CONTACT, Entitlements(Plan.FREE)), Actor.Operator("alice"))

        context("tenant schemas") {
            val tenant = environment.database.tenantSchema()
            environment.sql.update("INSERT INTO platform.tenants (id, name, status) VALUES (?, 'tenant', 'PROVISIONING')", tenant)
            val schema = TenantSchema(tenant).name

            test("ops_runtime cannot read a table of a tenant") {
                denied { runtime.queryForList("""SELECT * FROM "$schema".users""") }
            }

            test("ops_runtime cannot read the wrapped keys of a tenant") {
                denied { runtime.queryForList("""SELECT * FROM "$schema".tenant_keys""") }
            }

            test("ops_runtime cannot take the role of a tenant") {
                shouldThrow<PSQLException> {
                    environment.database.role("ops_runtime").connection.use {
                        it.createStatement().use { statement -> statement.execute("""SET ROLE "$schema"""") }
                    }
                }.message shouldContain "permission denied"
            }

            test("the service runs as ops_runtime") {
                application.getBean(javax.sql.DataSource::class.java).connection.use {
                    it.metaData.userName shouldBe "ops_runtime"
                }
            }
        }

        context("KMS") {
            test("ops wraps with the platform KEK and cannot unwrap, while worker can") {
                val kms = application.getBean(KeyManagementService::class.java)

                val wrapped = kms.wrap(environment.platformKekUri, "secret".toByteArray())

                shouldThrow<KeyManagementUnavailableException> { kms.unwrap(environment.platformKekUri, wrapped) }
                environment.root.unwrap(environment.platformKekUri, wrapped).decodeToString() shouldBe "secret"
            }
        }

        context("contact") {
            test("ops_runtime reads the mask of an application") {
                val id = api.submit("mask")

                runtime.queryForObject(
                    "SELECT contact_mask FROM platform.tenant_applications WHERE id = ?",
                    String::class.java,
                    id,
                ) shouldBe MASK
            }

            test("ops_runtime cannot read the ciphertext") {
                denied { runtime.queryForList("SELECT contact_ciphertext FROM platform.tenant_applications") }
                denied { runtime.queryForList("SELECT * FROM platform.tenant_applications") }
            }

            test("ops_runtime cannot overwrite the ciphertext or the mask") {
                denied { runtime.update("UPDATE platform.tenant_applications SET contact_ciphertext = NULL") }
                denied { runtime.update("UPDATE platform.tenant_applications SET contact_mask = NULL") }
            }

            test("ops_runtime reads the domain of the contact of a request") {
                val id = requestCreation()

                runtime.queryForObject(
                    "SELECT contact_domain FROM platform.tenant_requests WHERE id = ?",
                    String::class.java,
                    id,
                ) shouldBe "acme.example"
            }

            test("ops_runtime cannot read the ciphertext of a request") {
                requestCreation()

                denied { runtime.queryForList("SELECT contact_ciphertext FROM platform.tenant_requests") }
                denied { runtime.queryForList("SELECT * FROM platform.tenant_requests") }
            }

            test("ops_runtime cannot overwrite or erase the contact of a request") {
                denied { runtime.update("UPDATE platform.tenant_requests SET contact_ciphertext = NULL") }
                denied { runtime.update("UPDATE platform.tenant_requests SET contact_domain = NULL") }
                denied { runtime.update("DELETE FROM platform.tenant_requests") }
            }

            test("ops_runtime can leave the address of a new admin and cannot read one back") {
                denied { runtime.queryForList("SELECT * FROM platform.admin_reinvites") }
                denied { runtime.queryForList("SELECT contact_ciphertext FROM platform.admin_reinvites") }
                denied { runtime.update("DELETE FROM platform.admin_reinvites") }
                denied { runtime.update("UPDATE platform.admin_reinvites SET contact_ciphertext = NULL") }
            }

            test("the answer to a new invitation holds nothing, whatever the tenant knows of the address") {
                val tenant = api.tenantOf(api.submit("reinvite"))
                environment.sql.update("UPDATE platform.tenants SET status = 'ACTIVE', version = version + 1 WHERE id = ?", tenant)

                val response = api.post("/api/tenants/$tenant/admin-reinvite", """{"contact":"$CONTACT"}""")

                response.status shouldBe 202
                response.body shouldBe ""
                environment.audit().toString() shouldNotContain CONTACT
            }

            test("the API answers with the mask and never with the contact") {
                val id = api.submit("answer")

                val response = api.get("/api/applications/$id")

                response.status shouldBe 200
                response.json().get("contactMask").asString() shouldBe MASK
                response.body shouldNotContain CONTACT
                response.body shouldNotContain "ciphertext"
            }

            test("the answer to submitting carries only the id") {
                val response =
                    api.post("/api/applications", """{"companyName":"Acme","subdomain":"created","contact":"$CONTACT"}""")

                response.json().propertyNames().toList() shouldBe listOf("id")
            }

            test("a tenant answer holds neither the contact nor the location of its KEK") {
                val tenant = api.tenantOf(api.submit("tenant"))

                val response = api.get("/api/tenants/$tenant")

                response.status shouldBe 200
                response.body shouldNotContain CONTACT
                response.body shouldNotContain "hcvault"
                response.body.lowercase() shouldNotContain "kek"
            }

            test("no table keeps a contact in clear, of an application, a request or a new admin") {
                requestCreation()
                val tenant = api.tenantOf(api.submit("stored"))
                environment.sql.update("UPDATE platform.tenants SET status = 'ACTIVE', version = version + 1 WHERE id = ?", tenant)
                api.post("/api/tenants/$tenant/admin-reinvite", """{"contact":"$CONTACT"}""").status shouldBe 202

                val stored = environment.database.scan(listOf(Plaintext.text("contact", CONTACT)))

                stored.findings.shouldBeEmpty()
                stored.rows.getValue("platform.tenant_applications") shouldBeGreaterThan 0
                stored.rows.getValue("platform.tenant_requests") shouldBeGreaterThan 0
                stored.rows.getValue("platform.admin_reinvites") shouldBeGreaterThan 0
                stored.rows.getValue("platform.operator_audit") shouldBeGreaterThan 0
            }

            test("the audit keeps no contact") {
                api.submit("audit")

                environment.audit().toString() shouldNotContain CONTACT
                environment.audit().toString() shouldNotContain MASK
            }
        }
    })
