package idp.worker.handlers

import idp.audit.application.OperatorAuditService
import idp.operators.application.OperatorsService
import idp.sharedkernel.audit.Actor
import idp.sharedkernel.crypto.FieldCipher
import idp.sharedkernel.crypto.adapter.OpenBaoKeyManagementService
import idp.sharedkernel.outbox.IdempotentHandler
import idp.sharedkernel.outbox.OutboxDispatcher
import idp.sharedkernel.outbox.OutboxPublisher
import idp.sharedkernel.tenant.PlatformTransaction
import idp.sharedkernel.tenant.TenantTransaction
import idp.sharedkernel.testing.MovableClock
import idp.sharedkernel.testing.TestDatabase
import idp.sharedkernel.testing.TestOpenBao
import idp.tenancy.application.RequestChannel
import idp.tenancy.application.TenancyEvents
import idp.tenancy.application.TenancyService
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import org.springframework.jdbc.core.JdbcTemplate
import java.sql.Timestamp
import java.time.Duration
import java.util.UUID

private const val BASE_DOMAIN = "idp.test"
private const val CONTACT = "new.admin@acme.test"
private val DELAY: Duration = Duration.ofHours(24)
private val AUTHOR = Actor.Operator("arn:aws:iam::123456789012:user/ada")

/** A database of its own with nothing else polling its outbox, so each test dispatches by hand, on a clock it moves. */
private class RequestBoard(
    maxAttempts: Int = 8,
) {
    val database = TestDatabase.migrated()
    val jdbc = JdbcTemplate(database.owner())
    val clock = MovableClock()
    private val kms = OpenBaoKeyManagementService(TestOpenBao.address, TestOpenBao.TOKEN)
    private val contacts = FieldCipher.platform(kms, kms.createKey("platform-${UUID.randomUUID()}"))
    private val opsPlatform = PlatformTransaction(database.pooled("ops_runtime"))
    private val worker = database.pooled("worker_runtime")
    private val workerPlatform = PlatformTransaction(worker)
    val ops = tenancy(opsPlatform)
    private val handler =
        TenantRequestDueHandler(
            tenancy(workerPlatform),
            requiredApprovals = 1,
            OperatorsService(workerPlatform, OperatorAuditService(workerPlatform), clock)::countsApproval,
        )
    private val outbox =
        OutboxDispatcher(
            workerPlatform,
            IdempotentHandler(TenantTransaction(worker)),
            listOf(handler),
            clock,
            retryDelay = Duration.ofSeconds(1),
            maxAttempts = maxAttempts,
        )

    private fun tenancy(platform: PlatformTransaction) =
        TenancyService(
            platform,
            OperatorAuditService(platform),
            OutboxPublisher(clock),
            contacts,
            BASE_DOMAIN,
            clock,
            changeDelay = DELAY,
        )

    /** An active approver since an hour ago, by the clock of the test. */
    fun approver(): Actor.Operator {
        val id = UUID.randomUUID()
        val since = Timestamp.from(clock.instant().minus(Duration.ofHours(1)))
        jdbc.update(
            """
            INSERT INTO platform.operators (id, display_name, email, status, sessions_valid_after, added_by, added_via, approver,
                approver_since)
            VALUES (?, ?, ?, 'ACTIVE', ?, 'test', 'BREAK_GLASS', true, ?)
            """,
            id,
            "Approver $id",
            "$id@ops.test",
            since,
            since,
        )
        return Actor.Operator(id.toString())
    }

    fun tenant(): UUID =
        UUID.randomUUID().also { jdbc.update("INSERT INTO platform.tenants (id, name, status) VALUES (?, 'Acme', 'ACTIVE')", it) }

    /** A re-invite of [tenant] approved by [approver], so it waits for [DELAY]. */
    fun scheduled(
        tenant: UUID,
        approver: Actor.Operator,
    ): UUID {
        val id = ops.requestReinvite(tenant, CONTACT, AUTHOR, RequestChannel.CLI)
        ops.approveRequest(id, approver, 1) { _, _ -> true }
        return id
    }

    /** The alerts go first, so only the due event counts: `OperatorAlertMailHandlerTest` proves them. */
    fun dispatch(): Int {
        jdbc.update("DELETE FROM platform.outbox WHERE event_type = ?", TenancyEvents.REQUEST_ALERT)
        return outbox.dispatch()
    }

    fun due() {
        clock.offset = clock.offset.plus(DELAY).plusMinutes(1)
    }

    fun event(): Map<String, Any?> =
        jdbc.queryForMap("SELECT status, attempts FROM platform.outbox WHERE event_type = ?", TenancyEvents.REQUEST_DUE)

    fun reinviteEvents(): List<UUID?> =
        jdbc.queryForList(
            "SELECT aggregate_id FROM platform.outbox WHERE event_type = ?",
            UUID::class.java,
            TenancyEvents.ADMIN_REINVITE_REQUESTED,
        )

    fun redeliver() {
        jdbc.update(
            "UPDATE platform.outbox SET status = 'PENDING', available_at = ? WHERE event_type = ?",
            Timestamp.from(clock.instant().minus(Duration.ofDays(1))),
            TenancyEvents.REQUEST_DUE,
        )
    }

    fun request(id: UUID): Map<String, Any?> =
        jdbc.queryForMap(
            "SELECT status, failure, version, contact_ciphertext IS NULL AS erased FROM platform.tenant_requests WHERE id = ?",
            id,
        )

    fun journal(action: String): List<Map<String, Any?>> =
        jdbc.queryForList("SELECT actor, details::text AS details FROM platform.operator_audit WHERE action = ?", action)
}

class TenantRequestDueHandlerTest :
    FunSpec({
        test("applies a re-invite once its delay ran out, recorded in the operator journal under its last approver") {
            RequestBoard().run {
                val approver = approver()
                val id = scheduled(tenant(), approver)

                dispatch() shouldBe 0
                reinviteEvents().shouldBeEmpty()
                due()
                dispatch() shouldBe 1

                request(id)["status"] shouldBe "APPROVED"
                request(id)["erased"] shouldBe false
                event()["status"] shouldBe "DONE"
                reinviteEvents() shouldContainExactly listOf(id)
                journal("tenant.admin_reinvite_requested").map { it["actor"] } shouldContainExactly listOf(approver.name)
                journal("tenant.admin_reinvite_requested").single()["details"].toString() shouldContain "\"applied_by\": \"worker\""
                journal("tenant.admin_reinvite_requested").single()["details"].toString() shouldNotContain CONTACT
            }
        }

        test("an event delivered before the request is due goes back to the outbox and changes nothing") {
            RequestBoard().run {
                val id = scheduled(tenant(), approver())
                redeliver()

                dispatch() shouldBe 1

                event()["status"] shouldBe "PENDING"
                event()["attempts"] shouldBe 1
                request(id)["status"] shouldBe "SCHEDULED"
                reinviteEvents().shouldBeEmpty()
                due()
                dispatch() shouldBe 1
                request(id)["status"] shouldBe "APPROVED"
            }
        }

        test("a request vetoed meanwhile is left alone, and the event finishes") {
            RequestBoard().run {
                val vetoing = approver()
                val id = scheduled(tenant(), approver())
                ops.vetoRequest(id, "wrong address", vetoing)
                due()

                dispatch() shouldBe 1

                event()["status"] shouldBe "DONE"
                request(id)["status"] shouldBe "VETOED"
                request(id)["erased"] shouldBe true
                reinviteEvents().shouldBeEmpty()
                journal("tenant.admin_reinvite_requested").shouldBeEmpty()
                journal("tenant_request.failed").shouldBeEmpty()
                journal("tenant_request.vetoed").map { it["actor"] } shouldContainExactly listOf(vetoing.name)
                journal("tenant_request.vetoed").single()["details"].toString() shouldNotContain "wrong address"
            }
        }

        test("a request whose approval went void fails for good, erases its contact, and the event finishes") {
            RequestBoard().run {
                val approver = approver()
                val id = scheduled(tenant(), approver)
                jdbc.update("UPDATE platform.operators SET approver = false, approver_since = NULL WHERE id = ?::uuid", approver.name)
                due()

                dispatch() shouldBe 1

                event()["status"] shouldBe "DONE"
                request(id)["status"] shouldBe "FAILED"
                request(id)["failure"] shouldBe "Request $id holds 0 of the 1 approvals it needs"
                request(id)["erased"] shouldBe true
                reinviteEvents().shouldBeEmpty()
                journal("tenant_request.failed").map { it["actor"] } shouldContainExactly listOf(approver.name)
            }
        }

        test("an approval by no operator, such as one of the CLI, never counts") {
            RequestBoard().run {
                val id = scheduled(tenant(), Actor.Operator("bob"))
                due()

                dispatch() shouldBe 1

                request(id)["status"] shouldBe "FAILED"
            }
        }

        test("a tenant suspended meanwhile fails the request") {
            RequestBoard().run {
                val tenant = tenant()
                val id = scheduled(tenant, approver())
                jdbc.update("UPDATE platform.tenants SET status = 'SUSPENDED' WHERE id = ?", tenant)
                due()

                dispatch() shouldBe 1

                request(id)["status"] shouldBe "FAILED"
                request(id)["failure"] shouldBe "A tenant in SUSPENDED takes no new admin"
                reinviteEvents().shouldBeEmpty()
            }
        }

        test("a redelivery after the request applied does nothing") {
            RequestBoard().run {
                val id = scheduled(tenant(), approver())
                due()
                dispatch()
                dispatch()
                val version = request(id)["version"]

                redeliver()
                dispatch() shouldBe 1

                event()["status"] shouldBe "DONE"
                request(id)["version"] shouldBe version
                reinviteEvents() shouldContainExactly listOf(id)
                journal("tenant.admin_reinvite_requested").size shouldBe 1
            }
        }

        test("an event the outbox gave up on leaves the request scheduled until an operator vetoes it, past its time too") {
            RequestBoard(maxAttempts = 1).run {
                val id = scheduled(tenant(), approver())
                redeliver()

                dispatch() shouldBe 1

                event()["status"] shouldBe "DEAD"
                request(id)["status"] shouldBe "SCHEDULED"
                due()
                ops.vetoRequest(id, "stuck", approver())
                request(id)["status"] shouldBe "VETOED"
                ops
                    .request(id)
                    .shouldNotBeNull()
                    .contactMask
                    .shouldBeNull()
            }
        }
    })
