package idp.worker.seed

import idp.audit.application.OperatorAuditService
import idp.operators.application.OperatorsService
import idp.sharedkernel.audit.Actor
import idp.sharedkernel.tenant.Entitlements
import idp.sharedkernel.tenant.Plan
import idp.sharedkernel.tenant.PlatformTransaction
import idp.tenancy.application.RequestChannel
import idp.tenancy.application.TenancyService
import idp.tenancy.application.TenantCreation
import idp.worker.BASE_DOMAIN
import idp.worker.WorkerEnvironment
import idp.worker.operatorJournalTenancy
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldNotContain
import org.springframework.jdbc.datasource.DriverManagerDataSource
import java.io.ByteArrayOutputStream
import java.io.PrintStream
import java.sql.Timestamp
import java.time.Duration
import java.time.Instant
import java.util.UUID

private val ALL: (String, Instant) -> Boolean = { _, _ -> true }

private const val CONTACT = "admin@acme.example"
private val AUTHOR = Actor.Operator("alice")

class LocalApproverTest :
    FunSpec({
        val environment = WorkerEnvironment()
        val jdbc = environment.jdbc
        val ops = environment.operatorService()
        val local = "--spring.profiles.active=local"

        fun requestCreation(): UUID =
            ops.submitCreation(TenantCreation("Acme", null, null, CONTACT, Entitlements(Plan.FREE)), AUTHOR, RequestChannel.API)

        fun status(request: UUID): String? =
            jdbc.queryForObject("SELECT status FROM platform.tenant_requests WHERE id = ?", String::class.java, request)

        fun approvers(request: UUID): List<String?> =
            jdbc.queryForList("SELECT operator FROM platform.tenant_request_approvals WHERE request_id = ?", String::class.java, request)

        fun createdAgo(
            request: UUID,
            ago: Duration,
        ) = jdbc.update(
            "UPDATE platform.tenant_requests SET created_at = ? WHERE id = ?",
            Timestamp.from(Instant.now().minus(ago)),
            request,
        )

        fun pending(): Int? = jdbc.queryForObject("SELECT count(*) FROM platform.tenant_requests WHERE status = 'PENDING'", Int::class.java)

        fun activeTenant(): UUID {
            val request = requestCreation()
            ops.approveRequest(request, Actor.Operator("bob"), 1, counts = ALL)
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
                operatorJournalTenancy(
                    PlatformTransaction(provisioner),
                    environment.kms,
                    environment.platformKekUri,
                    BASE_DOMAIN,
                    Duration.ofHours(24),
                )
            return LocalApprover(tenancy, PrintStream(out), PrintStream(err))
        }

        listOf(emptyList(), listOf("--spring.profiles.active=prod"), listOf("--spring.profiles.active=staging")).forEach { profile ->
            test("refuses to run in ${profile.ifEmpty { listOf("the default profile") }.single()} and approves nothing") {
                val request = requestCreation()

                try {
                    runLocalApproval(*environment.arguments, *profile.toTypedArray()) shouldBe 2

                    status(request) shouldBe "PENDING"
                    approvers(request).shouldBeEmpty()
                } finally {
                    ops.cancelRequest(request, AUTHOR, RequestChannel.API)
                }
            }
        }

        listOf("prod", "staging").forEach { deployed ->
            test("refuses to run with the $deployed profile beside the local one") {
                val request = requestCreation()

                try {
                    runLocalApproval(*environment.arguments, "--spring.profiles.active=local,$deployed") shouldBe 2

                    status(request) shouldBe "PENDING"
                } finally {
                    ops.cancelRequest(request, AUTHOR, RequestChannel.API)
                }
            }
        }

        test("approves every pending request in the local profile as the local approver, and the creation makes its tenant") {
            val creation = requestCreation()
            val tenant = activeTenant()
            val reinvite = ops.requestReinvite(tenant, CONTACT, AUTHOR, RequestChannel.API)
            val entitlements = ops.requestEntitlements(tenant, Entitlements(Plan.HUB), AUTHOR, RequestChannel.API)
            jdbc.update("DELETE FROM platform.operator_audit")

            runLocalApproval(*environment.arguments, local) shouldBe 0

            listOf(creation, reinvite, entitlements).forEach { approvers(it) shouldContainExactly listOf("local-seed-approver") }
            listOf(creation, entitlements).forEach { status(it) shouldBe "APPROVED" }
            status(reinvite) shouldBe "SCHEDULED"
            jdbc.queryForObject(
                "SELECT effective_at - decided_at = interval 'PT24H' FROM platform.tenant_requests WHERE id = ?",
                Boolean::class.java,
                reinvite,
            ) shouldBe true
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

        test("the local worker counts the approvals of the local approver, and of operators by their rule") {
            val platform = PlatformTransaction(environment.database.pooled("worker_runtime"))
            val counts = localApprovalCounts(OperatorsService(platform, OperatorAuditService(platform)))
            val approver = environment.approver()

            counts(LOCAL_APPROVER.name, Instant.now()) shouldBe true
            counts(approver.name, Instant.now()) shouldBe true
            counts(approver.name, Instant.now().minus(Duration.ofDays(1))) shouldBe false
            counts("alice", Instant.now()) shouldBe false
            counts(UUID.randomUUID().toString(), Instant.now()) shouldBe false
        }

        test("prints each approval oldest first, and with nothing pending prints nothing") {
            val first = requestCreation()
            val second = requestCreation()
            createdAgo(first, Duration.ofMinutes(2))
            createdAgo(second, Duration.ofMinutes(1))
            val out = ByteArrayOutputStream()
            val err = ByteArrayOutputStream()

            approver(out, err).run() shouldBe 0
            approver(out, err).run() shouldBe 0

            out.toString().trim().lines() shouldBe listOf("approved CREATE $first", "approved CREATE $second")
            err.toString() shouldBe ""
        }

        test("a request it may not apply is reported by the rule it breaks and rejected, and the others are still approved") {
            val tenant = activeTenant()
            val stale = ops.requestReinvite(tenant, CONTACT, AUTHOR, RequestChannel.API)
            jdbc.update("UPDATE platform.tenants SET status = 'SUSPENDED', version = version + 1 WHERE id = ?", tenant)
            val creation = requestCreation()
            val out = ByteArrayOutputStream()
            val err = ByteArrayOutputStream()

            approver(out, err).run() shouldBe 1

            err.toString().trim() shouldBe "refused REINVITE $stale: ForbiddenTenantChange"
            err.toString() shouldNotContain CONTACT
            out.toString().trim() shouldBe "approved CREATE $creation"
            status(stale) shouldBe "REJECTED"
            jdbc.queryForObject("SELECT reason FROM platform.tenant_requests WHERE id = ?", String::class.java, stale) shouldBe
                "The local approver could not apply it: ForbiddenTenantChange"
            pending() shouldBe 0
            approver(out, err).run() shouldBe 0
        }

        test("a request it can neither apply nor reject stays pending and ends the run") {
            val tenant = activeTenant()
            val own = ops.requestReinvite(tenant, CONTACT, LOCAL_APPROVER, RequestChannel.API)
            val err = ByteArrayOutputStream()

            try {
                approver(ByteArrayOutputStream(), err).run() shouldBe 1

                err.toString().trim() shouldBe "refused REINVITE $own: ForbiddenRequestChange"
                status(own) shouldBe "PENDING"
            } finally {
                ops.cancelRequest(own, LOCAL_APPROVER, RequestChannel.API)
            }
        }

        test("approves more pending requests than one list holds") {
            jdbc.update(
                """
                INSERT INTO platform.tenant_requests (id, kind, status, author, company_name, subdomain, plan, grants, overrides)
                SELECT gen_random_uuid(), 'CREATE', 'PENDING', 'alice', 'Bulk', 'bulk-' || n, 'FREE', '{}', '{}'
                FROM generate_series(1, 101) AS n
                """,
            )
            val out = ByteArrayOutputStream()

            approver(out, ByteArrayOutputStream()).run() shouldBe 0

            out
                .toString()
                .trim()
                .lines()
                .size shouldBe 101
            pending() shouldBe 0
        }
    })
