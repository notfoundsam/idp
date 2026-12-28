package idp.worker.seed

import idp.sharedkernel.audit.Actor
import idp.sharedkernel.tenant.Entitlements
import idp.sharedkernel.tenant.Plan
import idp.tenancy.application.RequestChannel
import idp.tenancy.application.TenantCreation
import idp.worker.WorkerEnvironment
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import java.io.ByteArrayOutputStream
import java.io.PrintStream
import java.time.Instant
import java.util.UUID

private const val ADA = "ada@acme.example"
private const val GRACE = "grace@acme.example"
private val AUTHOR = Actor.Operator("alice")
private val ALL: (String, Instant) -> Boolean = { _, _ -> true }

class LocalReinvitesTest :
    FunSpec({
        val environment = WorkerEnvironment()
        val jdbc = environment.jdbc
        val ops = environment.operatorService()
        val local = "--spring.profiles.active=local"

        class Run(
            val code: Int,
            val out: String,
            val err: String,
        )

        fun run(vararg arguments: String): Run {
            val out = ByteArrayOutputStream()
            val err = ByteArrayOutputStream()
            val code = runLocalReinvites(*environment.arguments, *arguments, out = PrintStream(out), err = PrintStream(err))
            return Run(code, out.toString().trim(), err.toString().trim())
        }

        fun activeTenant(): UUID {
            val creation = TenantCreation("Acme", null, null, ADA, Entitlements(Plan.FREE))
            val request = ops.submitCreation(creation, AUTHOR, RequestChannel.API)
            ops.approveRequest(request, Actor.Operator("bob"), 1, counts = ALL)
            val tenant = jdbc.queryForObject("SELECT tenant_id FROM platform.tenant_requests WHERE id = ?", UUID::class.java, request)!!
            jdbc.update("UPDATE platform.tenants SET status = 'ACTIVE', version = version + 1 WHERE id = ?", tenant)
            return tenant
        }

        fun suspend(tenant: UUID) =
            jdbc.update("UPDATE platform.tenants SET status = 'SUSPENDED', version = version + 1 WHERE id = ?", tenant)

        fun status(request: UUID): String? =
            jdbc.queryForObject("SELECT status FROM platform.tenant_requests WHERE id = ?", String::class.java, request)

        /** The re-invites of a tenant as author, approver and status, without their order. */
        fun reinvites(tenant: UUID): List<String?> =
            jdbc.queryForList(
                """
                SELECT r.author || ' ' || coalesce(a.operator, '-') || ' ' || r.status
                FROM platform.tenant_requests r LEFT JOIN platform.tenant_request_approvals a ON a.request_id = r.id
                WHERE r.kind = 'REINVITE' AND r.tenant_id = ?
                """,
                String::class.java,
                tenant,
            )

        listOf(emptyList(), listOf("prod"), listOf("staging"), listOf("local", "prod"), listOf("local", "staging")).forEach { profiles ->
            test("refuses to run in the profile ${profiles.ifEmpty { listOf("default") }.joinToString(",")} and requests nothing") {
                val tenant = activeTenant()
                val settings = profiles.takeIf { it.isNotEmpty() }?.let { listOf("--spring.profiles.active=${it.joinToString(",")}") }

                val run = run(*settings.orEmpty().toTypedArray(), "$tenant", ADA)

                run.code shouldBe 2
                run.err shouldBe "refused: reinvite-local runs only in the local profile"
                reinvites(tenant) shouldBe emptyList()
            }
        }

        mapOf(
            "no argument" to emptyList(),
            "an address before any tenant" to listOf(ADA),
            "a tenant without an address" to listOf("${UUID.randomUUID()}"),
            "a tenant without an address before another" to listOf("${UUID.randomUUID()}", "${UUID.randomUUID()}", ADA),
            "a tenant that is no id" to listOf("acme", ADA),
        ).forEach { (name, arguments) ->
            test("with $name prints its usage and starts nothing") {
                val run = run(local, *arguments.toTypedArray())

                run.code shouldBe 1
                run.err shouldBe "usage: reinvite-local (<tenant-id> <contact>...)..."
            }
        }

        test("requests and approves each re-invite of each tenant as two operators, and leaves the delay to worker") {
            val first = activeTenant()
            val second = activeTenant()

            val run = run(local, "$first", ADA, GRACE, "$second", ADA)

            run.code shouldBe 0
            run.err shouldBe ""
            val lines = run.out.lines()
            lines.take(3).map { it.substringBeforeLast(' ') } shouldContainExactly
                listOf("requested $ADA", "requested $GRACE", "requested $ADA")
            lines.drop(3).toSet() shouldBe lines.take(3).map { "approved REINVITE ${it.substringAfterLast(' ')}" }.toSet()
            reinvites(first) shouldContainExactly List(2) { "local-seed local-seed-approver SCHEDULED" }
            reinvites(second) shouldContainExactly listOf("local-seed local-seed-approver SCHEDULED")
        }

        test("settles what an earlier run left pending first, and a refusal there does not fail this run") {
            val stale = activeTenant()
            val left = ops.requestReinvite(stale, ADA, AUTHOR, RequestChannel.API)
            suspend(stale)
            val tenant = activeTenant()

            val run = run(local, "$tenant", ADA)

            run.code shouldBe 0
            run.err shouldBe "refused REINVITE $left: ForbiddenTenantChange"
            status(left) shouldBe "REJECTED"
            reinvites(tenant) shouldContainExactly listOf("local-seed local-seed-approver SCHEDULED")
        }

        test("reports a re-invite it may not request by the rule it breaks, and still requests the others") {
            val suspended = activeTenant().also(::suspend)
            val tenant = activeTenant()

            val run = run(local, "$suspended", ADA, "$tenant", GRACE)

            run.code shouldBe 1
            run.err shouldBe "refused $ADA: ForbiddenTenantChange"
            reinvites(suspended) shouldBe emptyList()
            reinvites(tenant) shouldContainExactly listOf("local-seed local-seed-approver SCHEDULED")
        }
    })
