package idp.worker.handlers

import idp.audit.application.OperatorAuditService
import idp.operators.application.ApprovalRules
import idp.operators.application.OperatorChangesService
import idp.operators.application.OperatorEmailDomains
import idp.operators.application.OperatorEvents
import idp.sharedkernel.audit.Actor
import idp.sharedkernel.outbox.IdempotentHandler
import idp.sharedkernel.outbox.OutboxDispatcher
import idp.sharedkernel.outbox.OutboxPublisher
import idp.sharedkernel.tenant.PlatformTransaction
import idp.sharedkernel.tenant.TenantTransaction
import idp.sharedkernel.testing.MovableClock
import idp.sharedkernel.testing.TestDatabase
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import org.springframework.jdbc.core.JdbcTemplate
import java.time.Duration
import java.util.UUID

private const val CLI = "arn:aws:iam::123456789012:user/ada"
private val DELAY: Duration = Duration.ofHours(24)
private val DOMAINS = OperatorEmailDomains(listOf("ops.test"))

private val RULES = ApprovalRules(1, 5, Duration.ofDays(30))

/** A database of its own with nothing else polling its outbox, so each test dispatches by hand, on a clock it moves. */
private class ChangeBoard(
    maxAttempts: Int = 8,
) {
    val database = TestDatabase.migrated()
    val jdbc = JdbcTemplate(database.owner())
    val clock = MovableClock()
    private val opsPlatform = PlatformTransaction(database.pooled("ops_runtime"))
    private val worker = database.pooled("worker_runtime")
    private val workerPlatform = PlatformTransaction(worker)
    val ops = changesOn(opsPlatform, RULES)

    /** The break-glass with so many approvals that it always finds too few operators, and no cap. */
    private val breakGlass = changesOn(opsPlatform, ApprovalRules(100, 101, Duration.ZERO))
    private val handler = OperatorChangeDueHandler(changesOn(workerPlatform, RULES))

    private fun changesOn(
        platform: PlatformTransaction,
        rules: ApprovalRules,
    ) = OperatorChangesService(platform, OperatorAuditService(platform), OutboxPublisher(clock), DOMAINS, rules, DELAY, clock)

    private val outbox =
        OutboxDispatcher(
            workerPlatform,
            IdempotentHandler(TenantTransaction(worker)),
            listOf(handler),
            clock,
            retryDelay = Duration.ofSeconds(1),
            maxAttempts = maxAttempts,
        )

    /** An active approver, as enrolment and the break-glass leave it. */
    fun approver(name: String): UUID {
        val id = breakGlass.breakGlassAdd(name, "$name@ops.test", Actor.Operator(CLI))
        jdbc.update("UPDATE platform.operators SET status = 'ACTIVE', invited_until = NULL WHERE id = ?", id)
        breakGlass.breakGlassGrantApprover(id, Actor.Operator(CLI))
        return id
    }

    /**
     * A removal of a new operator by [author], approved by [approver] a minute later, so it waits for [DELAY]. The enrolment mails of
     * the break-glass leave the outbox first, so only the change's event is left in it.
     */
    fun scheduledRemoval(
        author: UUID,
        approver: UUID,
    ): Pair<UUID, UUID> {
        val target = approver("target-${UUID.randomUUID()}")
        jdbc.update("DELETE FROM platform.outbox")
        val id = ops.submitRemove(target, Actor.Operator("$author"))
        clock.offset = clock.offset.plusMinutes(1)
        ops.approveChange(id, Actor.Operator("$approver"))
        return id to target
    }

    /** The alerts go first, so only the due event counts: `OperatorAlertMailHandlerTest` proves them. */
    fun dispatch(): Int {
        jdbc.update("DELETE FROM platform.outbox WHERE event_type = ?", OperatorEvents.ALERT)
        return outbox.dispatch()
    }

    fun due() {
        clock.offset = clock.offset.plus(DELAY).plusMinutes(1)
    }

    fun event(): Map<String, Any?> =
        jdbc.queryForMap("SELECT status, attempts FROM platform.outbox WHERE event_type = ?", OperatorEvents.CHANGE_DUE)

    fun redeliver() {
        jdbc.update(
            "UPDATE platform.outbox SET status = 'PENDING', available_at = now() - interval '1 day' WHERE event_type = ?",
            OperatorEvents.CHANGE_DUE,
        )
    }

    fun change(id: UUID): Map<String, Any?> =
        jdbc.queryForMap("SELECT status, failure, version FROM platform.operator_changes WHERE id = ?", id)

    fun operatorStatus(id: UUID): String =
        jdbc.queryForObject("SELECT status FROM platform.operators WHERE id = ?", String::class.java, id)!!

    fun journal(action: String): List<Map<String, Any?>> =
        jdbc.queryForList("SELECT actor, details::text AS details FROM platform.operator_audit WHERE action = ?", action)
}

class OperatorChangeDueHandlerTest :
    FunSpec({
        test("applies a change once its delay ran out, recorded in the operator journal under its last approver") {
            ChangeBoard().run {
                val (author, approver) = approver("ada") to approver("bob")
                val (id, target) = scheduledRemoval(author, approver)

                dispatch() shouldBe 0
                operatorStatus(target) shouldBe "ACTIVE"
                due()
                dispatch() shouldBe 1

                operatorStatus(target) shouldBe "REMOVED"
                change(id)["status"] shouldBe "APPROVED"
                event()["status"] shouldBe "DONE"
                journal("operator_change.applied").map { it["actor"] } shouldContainExactly listOf("$approver")
                journal("operator_change.applied").single()["details"].toString() shouldContain "\"applied_by\": \"worker\""
                journal("operator.removed").single()["details"].toString() shouldContain "\"change_id\": \"$id\""
            }
        }

        test("an event delivered before the change is due goes back to the outbox and changes nothing") {
            ChangeBoard().run {
                val (id, target) = scheduledRemoval(approver("ada"), approver("bob"))
                redeliver()

                dispatch() shouldBe 1

                event()["status"] shouldBe "PENDING"
                event()["attempts"] shouldBe 1
                change(id)["status"] shouldBe "SCHEDULED"
                operatorStatus(target) shouldBe "ACTIVE"
                due()
                dispatch() shouldBe 1
                change(id)["status"] shouldBe "APPROVED"
            }
        }

        test("a change vetoed meanwhile is left alone, and the event finishes") {
            ChangeBoard().run {
                val author = approver("ada")
                val (id, target) = scheduledRemoval(author, approver("bob"))
                ops.vetoChange(id, "not now", Actor.Operator("$author"))
                due()

                dispatch() shouldBe 1

                event()["status"] shouldBe "DONE"
                change(id)["status"] shouldBe "VETOED"
                operatorStatus(target) shouldBe "ACTIVE"
                journal("operator_change.applied").shouldBeEmpty()
                journal("operator_change.failed").shouldBeEmpty()
                journal("operator_change.vetoed").map { it["actor"] } shouldContainExactly listOf("$author")
                journal("operator_change.vetoed").single()["details"].toString() shouldNotContain "not now"
            }
        }

        test("a change whose approval went void fails for good, recorded in the operator journal, and the event finishes") {
            ChangeBoard().run {
                val approver = approver("bob")
                val (id, target) = scheduledRemoval(approver("ada"), approver)
                jdbc.update("UPDATE platform.operators SET approver = false, approver_since = NULL WHERE id = ?", approver)
                due()

                dispatch() shouldBe 1

                event()["status"] shouldBe "DONE"
                change(id)["status"] shouldBe "FAILED"
                change(id)["failure"] shouldBe "Change $id holds 0 of the 1 approvals it needs"
                operatorStatus(target) shouldBe "ACTIVE"
                journal("operator_change.failed").map { it["actor"] } shouldContainExactly listOf("$approver")
            }
        }

        test("a redelivery after the change applied does nothing") {
            ChangeBoard().run {
                val (id, _) = scheduledRemoval(approver("ada"), approver("bob"))
                due()
                dispatch()
                val version = change(id)["version"]

                redeliver()
                dispatch() shouldBe 1

                event()["status"] shouldBe "DONE"
                change(id)["version"] shouldBe version
                journal("operator_change.applied").size shouldBe 1
                journal("operator.removed").size shouldBe 1
            }
        }

        test("an event the outbox gave up on leaves the change scheduled until an operator vetoes it, past its time too") {
            ChangeBoard(maxAttempts = 1).run {
                val author = approver("ada")
                val (id, target) = scheduledRemoval(author, approver("bob"))
                redeliver()

                dispatch() shouldBe 1

                event()["status"] shouldBe "DEAD"
                change(id)["status"] shouldBe "SCHEDULED"
                operatorStatus(target) shouldBe "ACTIVE"
                due()
                ops.vetoChange(id, "stuck", Actor.Operator("$author"))
                change(id)["status"] shouldBe "VETOED"
                ops.submitRemove(target, Actor.Operator("$author"))
            }
        }
    })
