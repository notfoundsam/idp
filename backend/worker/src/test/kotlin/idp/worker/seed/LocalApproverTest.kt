package idp.worker.seed

import idp.sharedkernel.audit.Actor
import idp.sharedkernel.tenant.Entitlements
import idp.sharedkernel.tenant.Plan
import idp.sharedkernel.tenant.PlatformTransaction
import idp.tenancy.application.TenancyService
import idp.tenancy.application.TenantCreation
import idp.worker.BASE_DOMAIN
import idp.worker.WorkerEnvironment
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldNotContain
import org.springframework.jdbc.datasource.DriverManagerDataSource
import java.io.ByteArrayOutputStream
import java.io.PrintStream
import java.util.UUID

private const val CONTACT = "admin@acme.example"
private val AUTHOR = Actor.Operator("alice")

class LocalApproverTest :
    FunSpec({
        val environment = WorkerEnvironment()
        val jdbc = environment.jdbc
        val ops = environment.operatorService()
        val local = "--spring.profiles.active=local"

        fun requestCreation(): UUID = ops.submitCreation(TenantCreation("Acme", null, null, CONTACT, Entitlements(Plan.FREE)), AUTHOR)

        fun status(request: UUID): String? =
            jdbc.queryForObject("SELECT status FROM platform.tenant_requests WHERE id = ?", String::class.java, request)

        fun approvers(request: UUID): List<String?> =
            jdbc.queryForList("SELECT operator FROM platform.tenant_request_approvals WHERE request_id = ?", String::class.java, request)

        fun pending(): Int? = jdbc.queryForObject("SELECT count(*) FROM platform.tenant_requests WHERE status = 'PENDING'", Int::class.java)

        fun activeTenant(): UUID {
            val request = requestCreation()
            ops.approveRequest(request, Actor.Operator("bob"), 1)
            val tenant = jdbc.queryForObject("SELECT tenant_id FROM platform.tenant_requests WHERE id = ?", UUID::class.java, request)!!
            jdbc.update("UPDATE platform.tenants SET status = 'ACTIVE', version = version + 1 WHERE id = ?", tenant)
            return tenant
        }

        fun approver(
            out: ByteArrayOutputStream,
            err: ByteArrayOutputStream,
        ): LocalApprover {
            val provisioner =
                DriverManagerDataSource(
                    "${environment.database.url}?options=-c%20role%3Didp_owner",
                    "provisioner",
                    "provisioner",
                )
            val tenancy: TenancyService =
                localOperatorTenancy(PlatformTransaction(provisioner), environment.kms, environment.platformKekUri, BASE_DOMAIN)
            return LocalApprover(tenancy, PrintStream(out), PrintStream(err))
        }

        listOf(emptyList(), listOf("--spring.profiles.active=prod"), listOf("--spring.profiles.active=staging")).forEach { profile ->
            test("refuses to run in ${profile.ifEmpty { listOf("the default profile") }.single()} and approves nothing") {
                val request = requestCreation()

                runLocalApproval(*environment.arguments, *profile.toTypedArray()) shouldBe 2

                status(request) shouldBe "PENDING"
                approvers(request).shouldBeEmpty()
                ops.cancelRequest(request, AUTHOR)
            }
        }

        listOf("prod", "staging").forEach { deployed ->
            test("refuses to run with the $deployed profile beside the local one") {
                val request = requestCreation()

                runLocalApproval(*environment.arguments, "--spring.profiles.active=local,$deployed") shouldBe 2

                status(request) shouldBe "PENDING"
                ops.cancelRequest(request, AUTHOR)
            }
        }

        test("approves every pending request in the local profile as the local approver, and the creation makes its tenant") {
            val creation = requestCreation()
            val tenant = activeTenant()
            val reinvite = ops.requestReinvite(tenant, CONTACT, AUTHOR)
            val entitlements = ops.requestEntitlements(tenant, Entitlements(Plan.HUB), AUTHOR)
            jdbc.update("DELETE FROM platform.operator_audit")

            runLocalApproval(*environment.arguments, local) shouldBe 0

            listOf(creation, reinvite, entitlements).forEach {
                status(it) shouldBe "APPROVED"
                approvers(it) shouldContainExactly listOf("local-seed-approver")
            }
            jdbc.queryForObject(
                "SELECT tenant_id IS NOT NULL FROM platform.tenant_requests WHERE id = ?",
                Boolean::class.java,
                creation,
            ) shouldBe
                true
            jdbc.queryForObject("SELECT plan FROM platform.tenants WHERE id = ?", String::class.java, tenant) shouldBe "HUB"
            jdbc
                .queryForList(
                    "SELECT actor FROM platform.operator_audit WHERE action = 'tenant.request_approved'",
                    String::class.java,
                ).toSet() shouldBe setOf("local-seed-approver")
        }

        test("prints each approval oldest first, and with nothing pending prints nothing") {
            val first = requestCreation()
            val second = requestCreation()
            val out = ByteArrayOutputStream()
            val err = ByteArrayOutputStream()

            approver(out, err).run() shouldBe 0
            approver(out, err).run() shouldBe 0

            out.toString().trim().lines() shouldBe listOf("approved CREATE $first", "approved CREATE $second")
            err.toString() shouldBe ""
        }

        test("a request it may not apply is reported by the rule it breaks, and the others are still approved") {
            val tenant = activeTenant()
            val stale = ops.requestReinvite(tenant, CONTACT, AUTHOR)
            jdbc.update("UPDATE platform.tenants SET status = 'SUSPENDED', version = version + 1 WHERE id = ?", tenant)
            val creation = requestCreation()
            val out = ByteArrayOutputStream()
            val err = ByteArrayOutputStream()

            approver(out, err).run() shouldBe 1

            err.toString().trim() shouldBe "refused REINVITE $stale: ForbiddenTenantChange"
            err.toString() shouldNotContain CONTACT
            out.toString().trim() shouldBe "approved CREATE $creation"
            status(stale) shouldBe "PENDING"
            ops.cancelRequest(stale, AUTHOR)
            pending() shouldBe 0
        }
    })
