package idp.ops

import idp.sharedkernel.crypto.KeyManagementService
import idp.sharedkernel.crypto.KeyManagementUnavailableException
import idp.sharedkernel.migration.TenantSchema
import idp.sharedkernel.testing.Plaintext
import idp.sharedkernel.testing.scan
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
        val port = application.environment.getProperty("local.server.port")
        val api = environment.signedIn(port, OPERATOR_EMAIL, OPERATOR_NAME)
        val approver = environment.signedIn(port, APPROVER_EMAIL, APPROVER_NAME)

        afterSpec { application.close() }

        fun denied(block: () -> Unit) {
            (shouldThrow<DataAccessException>(block).cause as SQLException).sqlState shouldBe INSUFFICIENT_PRIVILEGE
        }

        fun activeTenant(): UUID =
            api.createTenant(approver).also {
                environment.sql.update("UPDATE platform.tenants SET status = 'ACTIVE', version = version + 1 WHERE id = ?", it)
            }

        fun requestReinvite(tenant: UUID): OpsResponse =
            api.post("/api/tenants/$tenant/requests/admin-reinvite", """{"contact":"$CONTACT"}""")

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
            test("ops_runtime reads the domain of the contact of a request") {
                val id = api.submit()

                runtime.queryForObject(
                    "SELECT contact_domain FROM platform.tenant_requests WHERE id = ?",
                    String::class.java,
                    id,
                ) shouldBe "acme.example"
            }

            test("ops_runtime cannot read the ciphertext of a request") {
                api.submit()

                denied { runtime.queryForList("SELECT contact_ciphertext FROM platform.tenant_requests") }
                denied { runtime.queryForList("SELECT * FROM platform.tenant_requests") }
            }

            test("ops_runtime erases the contact of a request, but cannot overwrite it or delete the request") {
                val id = api.submit()

                shouldThrow<DataAccessException> {
                    runtime.update("UPDATE platform.tenant_requests SET contact_ciphertext = '\\x01' WHERE id = ?", id)
                }.message shouldContain "can only be erased"
                shouldThrow<DataAccessException> {
                    runtime.update("UPDATE platform.tenant_requests SET contact_domain = 'evil.example' WHERE id = ?", id)
                }.message shouldContain "can only be erased"
                denied { runtime.update("DELETE FROM platform.tenant_requests") }
                runtime.update("UPDATE platform.tenant_requests SET contact_ciphertext = NULL, contact_domain = NULL WHERE id = ?", id)
            }

            test("the answer to a re-invite request carries only its id, whatever the tenant knows of the address") {
                val response = requestReinvite(activeTenant())

                response.status shouldBe 201
                response.json().propertyNames().toList() shouldBe listOf("id")
                environment.audit().toString() shouldNotContain CONTACT
            }

            test("the API answers with the domain of the contact and never with the contact") {
                val tenant = activeTenant()
                val requests = listOf(api.submit(), UUID.fromString(requestReinvite(tenant).json().get("id").asString()))

                requests.forEach { id ->
                    val response = api.get("/api/requests/$id")
                    response.status shouldBe 200
                    response.json().get("contactMask").asString() shouldBe REQUEST_MASK
                    response.body shouldNotContain CONTACT
                    response.body shouldNotContain "ciphertext"
                }
                api.get("/api/requests").body shouldNotContain CONTACT
            }

            test("a scheduled re-invite shows the domain of its contact alone until a veto or a failure erases it") {
                val tenant = activeTenant()
                val vetoed = UUID.fromString(requestReinvite(tenant).json().get("id").asString()).also(approver::approve)
                val failed = UUID.fromString(requestReinvite(tenant).json().get("id").asString()).also(approver::approve)

                listOf(vetoed, failed).forEach { id ->
                    val response = api.get("/api/requests/$id")
                    response.json().get("status").asString() shouldBe "SCHEDULED"
                    response.json().get("contactMask").asString() shouldBe REQUEST_MASK
                    response.body shouldNotContain CONTACT
                }
                api.post("/api/requests/$vetoed/veto", """{"reason":"no"}""").status shouldBe 204
                environment.sql.update("UPDATE platform.tenants SET status = 'SUSPENDED', version = version + 1 WHERE id = ?", tenant)
                environment.applyDueRequest(failed)

                listOf(vetoed, failed).forEach { id ->
                    val response = api.get("/api/requests/$id")
                    response.json().get("contactMask").isNull shouldBe true
                    response.body shouldNotContain CONTACT
                }
                environment.database
                    .scan(listOf(Plaintext.text("contact", CONTACT)))
                    .findings
                    .shouldBeEmpty()
            }

            test("the answer to a tenant request carries only the id") {
                val response = api.post("/api/requests/tenants", """{"companyName":"Acme","contact":"$CONTACT","plan":"FREE"}""")

                response.json().propertyNames().toList() shouldBe listOf("id")
            }

            test("a tenant answer holds neither the contact nor the location of its KEK") {
                val tenant = api.createTenant(approver)

                val response = api.get("/api/tenants/$tenant")

                response.status shouldBe 200
                response.body shouldNotContain CONTACT
                response.body shouldNotContain "hcvault"
                response.body.lowercase() shouldNotContain "kek"
            }

            test("no table keeps a contact in clear, of a tenant request or a re-invite request") {
                val tenant = activeTenant()
                approver.approve(UUID.fromString(requestReinvite(tenant).json().get("id").asString()))

                val stored = environment.database.scan(listOf(Plaintext.text("contact", CONTACT)))

                stored.findings.shouldBeEmpty()
                stored.rows.getValue("platform.tenant_requests") shouldBeGreaterThan 1
                stored.rows.getValue("platform.outbox") shouldBeGreaterThan 0
                stored.rows.getValue("platform.operator_audit") shouldBeGreaterThan 0
            }

            test("the audit keeps no contact") {
                api.submit()

                environment.audit().toString() shouldNotContain CONTACT
                environment.audit().toString() shouldNotContain REQUEST_MASK
            }
        }
    })
