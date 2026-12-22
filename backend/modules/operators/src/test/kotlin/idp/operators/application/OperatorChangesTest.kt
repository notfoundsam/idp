package idp.operators.application

import idp.operators.adapters.persistence.Operators
import idp.operators.domain.AddedVia
import idp.operators.domain.ForbiddenOperatorChange
import idp.operators.domain.InvalidOperator
import idp.operators.domain.InvalidOperatorChange
import idp.operators.domain.Operator
import idp.operators.domain.OperatorChangeKind
import idp.operators.domain.OperatorChangeStatus
import idp.operators.domain.OperatorNameTaken
import idp.operators.domain.PendingOperatorChangeExists
import idp.operators.domain.StaleOperatorChange
import idp.sharedkernel.audit.Actor
import idp.sharedkernel.audit.AuditLog
import idp.sharedkernel.audit.AuditRecord
import idp.sharedkernel.audit.AuditTarget
import idp.sharedkernel.outbox.OutboxPublisher
import idp.sharedkernel.persistence.VersionConflictException
import idp.sharedkernel.tenant.PlatformTransaction
import idp.sharedkernel.testing.MovableClock
import idp.sharedkernel.testing.TestDatabase
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.types.shouldBeInstanceOf
import org.springframework.jdbc.core.JdbcTemplate
import java.sql.Timestamp
import java.time.Duration
import java.time.Instant
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.TimeUnit

private const val IP = "198.51.100.7"
private const val WAIT_SECONDS = 30L
private val CLI = Actor.Operator("arn:aws:sts::123456789012:assumed-role/idp-cli/0123456789abcdef")
private val INVITATION: Duration = Duration.ofHours(72)

private class HookedAudit : AuditLog {
    val changes = CopyOnWriteArrayList<AuditRecord>()

    @Volatile
    var onChange: () -> Unit = {}

    override fun recordChange(record: AuditRecord) {
        changes += record
        onChange()
    }

    override fun recordDenial(record: AuditRecord) = Unit
}

private val UUID.actor get() = Actor.Operator(toString())

private class Board {
    val database = TestDatabase.migrated()
    val sql = JdbcTemplate(database.owner())
    val audit = HookedAudit()
    val clock = MovableClock()
    val transaction = PlatformTransaction(database.pooled("ops_runtime"))
    val ops = OperatorsService(transaction, audit, OutboxPublisher(clock), clock)
    val worker = OperatorsService(PlatformTransaction(database.pooled("worker_runtime")), audit, OutboxPublisher(clock), clock)

    fun invited(
        name: String,
        invitedFor: Duration = INVITATION,
    ): UUID {
        val now = clock.instant()
        val operator = Operator.invited(name, "$name@ops.test", CLI.name, AddedVia.BREAK_GLASS, now, now.plus(invitedFor))
        transaction.execute { dsl -> Operators().add(dsl, operator) }
        return operator.id
    }

    /** An operator with one passkey, as enrolment leaves it. */
    fun active(name: String): UUID =
        invited(name).also { id ->
            sql.update("UPDATE platform.operators SET status = 'ACTIVE', invited_until = NULL WHERE id = ?", id)
            sql.update(
                """
                INSERT INTO platform.operator_passkeys (id, operator_id, credential_id, attested_data, sign_count, backup_eligible, backed_up)
                VALUES (?, ?, ?, ?, 0, false, false)
                """,
                UUID.randomUUID(),
                id,
                UUID.randomUUID().toString().toByteArray(),
                byteArrayOf(1),
            )
        }

    fun approvers(vararg names: String): List<UUID> = names.map(::active)

    fun removeDirectly(id: UUID) {
        sql.update("UPDATE platform.operators SET status = 'REMOVED', invited_until = NULL WHERE id = ?", id)
    }

    fun status(id: UUID): String = sql.queryForObject("SELECT status FROM platform.operators WHERE id = ?", String::class.java, id)!!

    fun timestamp(
        column: String,
        id: UUID,
    ): Instant? = sql.queryForObject("SELECT $column FROM platform.operators WHERE id = ?", Timestamp::class.java, id)?.toInstant()

    fun passkeys(id: UUID): Int =
        sql.queryForObject("SELECT count(*) FROM platform.operator_passkeys WHERE operator_id = ?", Int::class.java, id)!!

    fun enrolments(id: UUID): Int =
        sql.queryForObject("SELECT count(*) FROM platform.operator_enrolments WHERE operator_id = ?", Int::class.java, id)!!

    fun events(): List<Map<String, Any?>> =
        sql.queryForList(
            """
            SELECT aggregate_id, aggregate_version, event_type, tenant_id FROM platform.outbox
            WHERE aggregate_type = 'operator' ORDER BY created_at, aggregate_version
            """,
        )

    fun operatorByEmail(email: String): Map<String, Any?> =
        sql.queryForMap("SELECT * FROM platform.operators WHERE email = ? AND status <> 'REMOVED'", email)

    fun records(action: String) = audit.changes.filter { it.action == action }

    /** Two calls that start together. The audit hook decides how long the first one holds its transaction open. */
    fun <T> race(vararg calls: () -> T): List<Result<T>> {
        val start = CyclicBarrier(calls.size)
        return calls
            .map { call ->
                CompletableFuture.supplyAsync {
                    start.await(WAIT_SECONDS, TimeUnit.SECONDS)
                    runCatching { call() }
                }
            }.map { it.get(WAIT_SECONDS, TimeUnit.SECONDS) }
    }

    /** Each change records after its write and before its commit: both reach the record only if nothing keeps them apart. */
    fun holdUntilBothRecorded() {
        val bothRecorded = CyclicBarrier(2)
        audit.onChange = { runCatching { bothRecorded.await(1, TimeUnit.SECONDS) } }
    }
}

class OperatorChangesTest :
    FunSpec({
        context("submitting") {
            test("an added operator is a pending change with a checked name, recorded without the address") {
                Board().run {
                    val author = active("ada")

                    val id = ops.submitAdd(" Grace Hopper ", "Grace@Ops.Test", author.actor, IP)

                    val change = ops.change(id).shouldNotBeNull()
                    change.kind shouldBe OperatorChangeKind.ADD
                    change.status shouldBe OperatorChangeStatus.PENDING
                    change.author shouldBe author
                    change.displayName shouldBe "Grace Hopper"
                    change.email shouldBe "grace@ops.test"
                    change.targetOperatorId.shouldBeNull()
                    change.approvals.shouldBeEmpty()
                    records("operator_change.submitted") shouldContainExactly
                        listOf(
                            AuditRecord(
                                author.actor,
                                "operator_change.submitted",
                                AuditTarget.operatorChange(id),
                                IP,
                                mapOf(
                                    "kind" to "ADD",
                                ),
                            ),
                        )
                }
            }

            test("a re-enrolment and a removal name their target in the record") {
                Board().run {
                    val author = active("ada")
                    val target = active("bob")
                    val other = invited("carol")

                    val reenrol = ops.submitReenrol(target, author.actor)
                    val remove = ops.submitRemove(other, author.actor)

                    ops.change(reenrol).shouldNotBeNull().targetOperatorId shouldBe target
                    ops.change(remove).shouldNotBeNull().kind shouldBe OperatorChangeKind.REMOVE
                    records("operator_change.submitted").map { it.details } shouldContainExactly
                        listOf(mapOf("kind" to "REENROL", "operator" to "$target"), mapOf("kind" to "REMOVE", "operator" to "$other"))
                }
            }

            test("an added operator is refused while an operator holds the address or the display name, in any case") {
                Board().run {
                    val author = active("ada")
                    invited("bob")

                    shouldThrow<OperatorNameTaken> { ops.submitAdd("Robert", "BOB@ops.test", author.actor) }
                    shouldThrow<OperatorNameTaken> { ops.submitAdd("BOB", "robert@ops.test", author.actor) }
                    shouldThrow<OperatorNameTaken> { ops.submitAdd("Ada", "ada2@ops.test", author.actor) }
                    ops.changes(null).shouldBeEmpty()
                }
            }

            test("a removed operator frees the address and the display name") {
                Board().run {
                    val author = active("ada")
                    removeDirectly(invited("bob"))

                    ops.submitAdd("bob", "bob@ops.test", author.actor).shouldNotBeNull()
                }
            }

            test("an added operator is refused while a pending change adds the same address or display name") {
                Board().run {
                    val author = active("ada")
                    ops.submitAdd("Grace", "grace@ops.test", author.actor)

                    shouldThrow<OperatorNameTaken> { ops.submitAdd("Other", "GRACE@ops.test", author.actor) }
                    shouldThrow<OperatorNameTaken> { ops.submitAdd("grace", "other@ops.test", author.actor) }
                }
            }

            test("an added operator needs a valid name") {
                Board().run {
                    shouldThrow<InvalidOperator> { ops.submitAdd("Grace", "no address", active("ada").actor) }
                }
            }

            test("a re-enrolment or removal is refused for a removed or unknown operator") {
                Board().run {
                    val author = active("ada")
                    val removed = invited("bob").also(::removeDirectly)
                    val unknown = UUID.randomUUID()

                    shouldThrow<ForbiddenOperatorChange> { ops.submitReenrol(removed, author.actor) }.message shouldBe
                        "Operator $removed is removed"
                    shouldThrow<ForbiddenOperatorChange> { ops.submitRemove(removed, author.actor) }
                    shouldThrow<OperatorNotFound> { ops.submitRemove(unknown, author.actor) }
                    shouldThrow<OperatorNotFound> { ops.submitReenrol(unknown, author.actor) }
                }
            }

            test("one pending change per target operator") {
                Board().run {
                    val author = active("ada")
                    val target = active("bob")
                    ops.submitReenrol(target, author.actor)

                    shouldThrow<PendingOperatorChangeExists> { ops.submitRemove(target, author.actor) }
                    shouldThrow<PendingOperatorChangeExists> { ops.submitReenrol(target, active("carol").actor) }
                }
            }

            test("is for an active operator alone: never a name of the CLI, an invited, removed or unknown operator") {
                Board().run {
                    val invited = invited("bob")
                    val removed = active("carol").also(::removeDirectly)

                    listOf(CLI, invited.actor, removed.actor, UUID.randomUUID().actor).forEach { actor ->
                        shouldThrow<ForbiddenOperatorChange> { ops.submitAdd("Grace", "grace@ops.test", actor) }.message shouldBe
                            "Only an active operator acts on operator changes"
                    }
                    ops.changes(null).shouldBeEmpty()
                }
            }

            test("two concurrent changes of one target leave one") {
                Board().run {
                    val (ada, bob) = approvers("ada", "bob")
                    val target = active("carol")
                    holdUntilBothRecorded()

                    val outcomes = race({ ops.submitRemove(target, ada.actor) }, { ops.submitReenrol(target, bob.actor) })

                    outcomes.count { it.isSuccess } shouldBe 1
                    outcomes.mapNotNull { it.exceptionOrNull() }.single().shouldBeInstanceOf<PendingOperatorChangeExists>()
                    ops.changes("PENDING") shouldHaveSize 1
                }
            }

            test("two concurrent additions of one address leave one") {
                Board().run {
                    val (ada, bob) = approvers("ada", "bob")
                    holdUntilBothRecorded()

                    val outcomes =
                        race({ ops.submitAdd("Grace", "grace@ops.test", ada.actor) }, { ops.submitAdd("G", "grace@ops.test", bob.actor) })

                    outcomes.count { it.isSuccess } shouldBe 1
                    outcomes.mapNotNull { it.exceptionOrNull() }.single().shouldBeInstanceOf<OperatorNameTaken>()
                }
            }
        }

        context("approving") {
            test("the N-th approval adds the operator, invites it and records each step") {
                Board().run {
                    val (author, first, second) = approvers("ada", "bob", "carol")
                    val id = ops.submitAdd("Grace", "grace@ops.test", author.actor)

                    ops.approveChange(id, first.actor, requiredApprovals = 2, IP)
                    ops.change(id).shouldNotBeNull().status shouldBe OperatorChangeStatus.PENDING
                    events().shouldBeEmpty()
                    ops.approveChange(id, second.actor, requiredApprovals = 2, IP)

                    val change = ops.change(id).shouldNotBeNull()
                    change.status shouldBe OperatorChangeStatus.APPROVED
                    change.decidedBy shouldBe second
                    change.approvals.map { it.operatorId } shouldContainExactly listOf(first, second)
                    val operator = operatorByEmail("grace@ops.test")
                    val operatorId = operator["id"] as UUID
                    operator["status"] shouldBe "INVITED"
                    operator["display_name"] shouldBe "Grace"
                    operator["added_via"] shouldBe "REQUEST"
                    operator["added_by"] shouldBe "$author"
                    Duration.between(timestamp("created_at", operatorId), timestamp("invited_until", operatorId)) shouldBe INVITATION
                    events() shouldContainExactly
                        listOf(
                            mapOf(
                                "aggregate_id" to operatorId,
                                "aggregate_version" to 0L,
                                "event_type" to OperatorEvents.ENROLMENT_REQUESTED,
                                "tenant_id" to null,
                            ),
                        )
                    records("operator_change.approved").map { it.actor to it.details } shouldContainExactly
                        listOf(
                            first.actor to mapOf("kind" to "ADD", "approvals" to "1", "required" to "2"),
                            second.actor to mapOf("kind" to "ADD", "approvals" to "2", "required" to "2"),
                        )
                    records("operator.added") shouldContainExactly
                        listOf(
                            AuditRecord(
                                second.actor,
                                "operator.added",
                                AuditTarget.operator(operatorId),
                                IP,
                                mapOf("change_id" to "$id", "author" to "$author"),
                            ),
                        )
                    records("operator_change.applied") shouldContainExactly
                        listOf(
                            AuditRecord(
                                second.actor,
                                "operator_change.applied",
                                AuditTarget.operatorChange(id),
                                IP,
                                mapOf("kind" to "ADD", "operator" to "$operatorId"),
                            ),
                        )
                    worker.issueEnrolment(operatorId).shouldNotBeNull().email shouldBe "grace@ops.test"
                }
            }

            test("a re-enrolment drops the passkeys, the links and every session, and invites again") {
                Board().run {
                    val (author, approver) = approvers("ada", "bob")
                    val target = active("carol")
                    val before = clock.instant()
                    clock.offset = Duration.ofMinutes(1)
                    val id = ops.submitReenrol(target, author.actor)

                    ops.approveChange(id, approver.actor, requiredApprovals = 1, IP)

                    status(target) shouldBe "INVITED"
                    passkeys(target) shouldBe 0
                    ops.sessionValid(target, before) shouldBe false
                    val now = timestamp("sessions_valid_after", target).shouldNotBeNull()
                    Duration.between(now, timestamp("invited_until", target)) shouldBe INVITATION
                    events().single()["aggregate_id"] shouldBe target
                    events().single()["aggregate_version"] shouldBe 1L
                    records("operator.reenrolled").single().target shouldBe AuditTarget.operator(target)
                    records("operator_change.applied").single().details shouldBe mapOf("kind" to "REENROL", "operator" to "$target")
                }
            }

            test("a re-enrolment of an invited operator spends the links already mailed") {
                Board().run {
                    val (author, approver) = approvers("ada", "bob")
                    val target = invited("carol")
                    val mailed = worker.issueEnrolment(target).shouldNotBeNull()
                    val id = ops.submitReenrol(target, author.actor)

                    ops.approveChange(id, approver.actor, requiredApprovals = 1)

                    enrolments(target) shouldBe 0
                    shouldThrow<EnrolmentNotValid> { ops.enrolmentOptions(mailed.token) }
                    status(target) shouldBe "INVITED"
                }
            }

            test("a removal drops the passkeys, the links and every session, and frees the name") {
                Board().run {
                    val (author, approver) = approvers("ada", "bob")
                    val target = active("carol")
                    val invitedTarget = invited("dave")
                    worker.issueEnrolment(invitedTarget).shouldNotBeNull()
                    val before = clock.instant()
                    clock.offset = Duration.ofMinutes(1)

                    ops.approveChange(ops.submitRemove(target, author.actor), approver.actor, requiredApprovals = 1, IP)
                    ops.approveChange(ops.submitRemove(invitedTarget, author.actor), approver.actor, requiredApprovals = 1, IP)

                    status(target) shouldBe "REMOVED"
                    passkeys(target) shouldBe 0
                    ops.sessionValid(target, before) shouldBe false
                    timestamp("sessions_valid_after", target).shouldNotBeNull().isAfter(before) shouldBe true
                    status(invitedTarget) shouldBe "REMOVED"
                    enrolments(invitedTarget) shouldBe 0
                    timestamp("invited_until", invitedTarget).shouldBeNull()
                    events().shouldBeEmpty()
                    records("operator.removed").map { it.target } shouldContainExactly
                        listOf(AuditTarget.operator(target), AuditTarget.operator(invitedTarget))
                    ops.submitAdd("carol", "carol@ops.test", author.actor).shouldNotBeNull()
                }
            }

            test("is refused to the author, the target and a name of the CLI, and once per operator") {
                Board().run {
                    val (author, approver) = approvers("ada", "bob")
                    val target = active("carol")
                    val id = ops.submitRemove(target, author.actor)

                    shouldThrow<ForbiddenOperatorChange> { ops.approveChange(id, author.actor, 2) }
                    shouldThrow<ForbiddenOperatorChange> { ops.approveChange(id, target.actor, 2) }
                    shouldThrow<ForbiddenOperatorChange> { ops.approveChange(id, CLI, 2) }
                    ops.approveChange(id, approver.actor, 2)
                    shouldThrow<ForbiddenOperatorChange> { ops.approveChange(id, approver.actor, 2) }.message shouldBe
                        "$approver already approved change $id"

                    ops.change(id).shouldNotBeNull().approvals shouldHaveSize 1
                    records("operator_change.approved") shouldHaveSize 1
                }
            }

            test("a repeated approval applies once the required number was lowered") {
                Board().run {
                    val (author, approver) = approvers("ada", "bob")
                    val target = active("carol")
                    val id = ops.submitRemove(target, author.actor)
                    ops.approveChange(id, approver.actor, requiredApprovals = 2)

                    ops.approveChange(id, approver.actor, requiredApprovals = 1)

                    ops.change(id).shouldNotBeNull().run {
                        status shouldBe OperatorChangeStatus.APPROVED
                        approvals shouldHaveSize 1
                    }
                    status(target) shouldBe "REMOVED"
                    records("operator_change.approved").last().details["approvals"] shouldBe "1"
                }
            }

            test("two concurrent approvals: one fails on the version and stores nothing") {
                Board().run {
                    val (author, first, second) = approvers("ada", "bob", "carol")
                    val id = ops.submitRemove(active("dave"), author.actor)
                    holdUntilBothRecorded()

                    val outcomes = race({ ops.approveChange(id, first.actor, 3) }, { ops.approveChange(id, second.actor, 3) })

                    outcomes.count { it.isSuccess } shouldBe 1
                    outcomes.mapNotNull { it.exceptionOrNull() }.single().shouldBeInstanceOf<VersionConflictException>()
                    ops.change(id).shouldNotBeNull().approvals shouldHaveSize 1
                }
            }

            test("an addition whose name an operator took meanwhile is stale and rolls back") {
                Board().run {
                    val (author, approver) = approvers("ada", "bob")
                    val id = ops.submitAdd("Grace", "grace@ops.test", author.actor)
                    invited("grace")

                    shouldThrow<StaleOperatorChange> { ops.approveChange(id, approver.actor, 1) }.message shouldBe
                        "Change $id no longer applies: an operator holds the email or display name"

                    ops.change(id).shouldNotBeNull().run {
                        status shouldBe OperatorChangeStatus.PENDING
                        approvals.shouldBeEmpty()
                    }
                    events().shouldBeEmpty()
                }
            }

            test("a re-enrolment or removal of an operator removed meanwhile is stale") {
                Board().run {
                    val (author, approver) = approvers("ada", "bob")
                    val reenrolled = active("carol")
                    val removed = active("dave")
                    val reenrol = ops.submitReenrol(reenrolled, author.actor)
                    val remove = ops.submitRemove(removed, author.actor)
                    removeDirectly(reenrolled)
                    removeDirectly(removed)

                    shouldThrow<StaleOperatorChange> { ops.approveChange(reenrol, approver.actor, 1) }
                    shouldThrow<StaleOperatorChange> { ops.approveChange(remove, approver.actor, 1) }.message shouldContain "removed"

                    ops.changes("PENDING") shouldHaveSize 2
                }
            }

            test("an unknown change is not found") {
                Board().run {
                    val unknown = UUID.randomUUID()

                    shouldThrow<OperatorChangeNotFound> { ops.approveChange(unknown, active("ada").actor, 1) }.message shouldBe
                        "No operator change $unknown"
                }
            }
        }

        context("rejecting and cancelling") {
            test("a rejection keeps the reason in the change, not in the record, and frees the target") {
                Board().run {
                    val (author, approver) = approvers("ada", "bob")
                    val target = active("carol")
                    val id = ops.submitRemove(target, author.actor)

                    ops.rejectChange(id, "keep carol", approver.actor, IP)

                    ops.change(id).shouldNotBeNull().run {
                        status shouldBe OperatorChangeStatus.REJECTED
                        reason shouldBe "keep carol"
                        decidedBy shouldBe approver
                        decidedAt.shouldNotBeNull()
                    }
                    records("operator_change.rejected") shouldContainExactly
                        listOf(
                            AuditRecord(
                                approver.actor,
                                "operator_change.rejected",
                                AuditTarget.operatorChange(id),
                                IP,
                                mapOf(
                                    "kind" to "REMOVE",
                                ),
                            ),
                        )
                    status(target) shouldBe "ACTIVE"
                    ops.submitRemove(target, author.actor).shouldNotBeNull()
                }
            }

            test("a rejection is refused to the author and the target") {
                Board().run {
                    val author = active("ada")
                    val target = active("carol")
                    val id = ops.submitRemove(target, author.actor)

                    shouldThrow<ForbiddenOperatorChange> { ops.rejectChange(id, "no", author.actor) }
                    shouldThrow<ForbiddenOperatorChange> { ops.rejectChange(id, "no", target.actor) }
                    ops.change(id).shouldNotBeNull().status shouldBe OperatorChangeStatus.PENDING
                }
            }

            test("only the author cancels, and a decided change stays as it is") {
                Board().run {
                    val (author, other) = approvers("ada", "bob")
                    val id = ops.submitAdd("Grace", "grace@ops.test", author.actor)

                    shouldThrow<ForbiddenOperatorChange> { ops.cancelChange(id, other.actor) }
                    ops.cancelChange(id, author.actor, IP)
                    shouldThrow<ForbiddenOperatorChange> { ops.approveChange(id, other.actor, 1) }

                    ops.change(id).shouldNotBeNull().status shouldBe OperatorChangeStatus.CANCELLED
                    records("operator_change.cancelled") shouldContainExactly
                        listOf(
                            AuditRecord(
                                author.actor,
                                "operator_change.cancelled",
                                AuditTarget.operatorChange(id),
                                IP,
                                mapOf(
                                    "kind" to "ADD",
                                ),
                            ),
                        )
                    ops.submitAdd("Grace", "grace@ops.test", author.actor).shouldNotBeNull()
                }
            }
        }

        context("listing") {
            test("lists the newest first, by status") {
                Board().run {
                    val author = active("ada")
                    val first = ops.submitAdd("Grace", "grace@ops.test", author.actor)
                    clock.offset = Duration.ofSeconds(1)
                    val second = ops.submitAdd("Hedy", "hedy@ops.test", author.actor)
                    ops.cancelChange(first, author.actor)

                    ops.changes(null).map { it.id } shouldContainExactly listOf(second, first)
                    ops.changes("PENDING").map { it.id } shouldContainExactly listOf(second)
                    ops.changes("CANCELLED").map { it.id } shouldContainExactly listOf(first)
                    ops.change(UUID.randomUUID()).shouldBeNull()
                }
            }

            test("refuses an unknown status") {
                Board().run {
                    shouldThrow<InvalidOperatorChange> { ops.changes("pending") }.message shouldBe "No change status 'pending'"
                }
            }
        }

        context("break-glass add") {
            test("invites the operator, names the CLI run and records it") {
                Board().run {
                    val id = ops.breakGlassAdd(" Ada ", "Ada@Ops.test", CLI, requiredApprovals = 1, IP)

                    val operator = operatorByEmail("ada@ops.test")
                    operator["id"] shouldBe id
                    operator["display_name"] shouldBe "Ada"
                    operator["status"] shouldBe "INVITED"
                    operator["added_via"] shouldBe "BREAK_GLASS"
                    operator["added_by"] shouldBe CLI.name
                    events().single()["aggregate_id"] shouldBe id
                    records("operator.break_glass_added") shouldContainExactly
                        listOf(AuditRecord(CLI, "operator.break_glass_added", AuditTarget.operator(id), IP))
                }
            }

            test("is allowed while fewer than N+1 operators are active or invited, then points to an operator change") {
                Board().run {
                    approvers("ada", "bob")

                    ops.breakGlassAdd("carol", "carol@ops.test", CLI, requiredApprovals = 2)

                    shouldThrow<BreakGlassNotNeeded> {
                        ops.breakGlassAdd(
                            "dave",
                            "dave@ops.test",
                            CLI,
                            requiredApprovals = 2,
                        )
                    }.message shouldBe
                        "3 operators can already log in or enrol, enough for 2 approvals: submit an operator change in ops instead"
                    ops.breakGlassAdd("dave", "dave@ops.test", CLI, requiredApprovals = 3).shouldNotBeNull()
                }
            }

            test("expired invitations do not block it") {
                Board().run {
                    ops.breakGlassAdd("ada", "ada@ops.test", CLI, requiredApprovals = 1)
                    ops.breakGlassAdd("bob", "bob@ops.test", CLI, requiredApprovals = 1)
                    shouldThrow<BreakGlassNotNeeded> { ops.breakGlassAdd("carol", "carol@ops.test", CLI, requiredApprovals = 1) }
                    clock.offset = INVITATION

                    ops.breakGlassAdd("carol", "carol@ops.test", CLI, requiredApprovals = 1).shouldNotBeNull()
                }
            }

            test("is refused for a name an operator holds, and a removed one frees it") {
                Board().run {
                    removeDirectly(invited("bob"))
                    invited("ada")

                    shouldThrow<OperatorNameTaken> { ops.breakGlassAdd("Other", "ADA@ops.test", CLI, requiredApprovals = 5) }
                    ops.breakGlassAdd("bob", "bob@ops.test", CLI, requiredApprovals = 5).shouldNotBeNull()
                }
            }

            test("checks the name and the number of approvals") {
                Board().run {
                    shouldThrow<InvalidOperator> { ops.breakGlassAdd("ada", "no address", CLI, requiredApprovals = 1) }
                    shouldThrow<IllegalArgumentException> { ops.breakGlassAdd("ada", "ada@ops.test", CLI, requiredApprovals = 0) }
                }
            }

            test("two concurrent runs at the boundary: one passes") {
                Board().run {
                    active("ada")
                    holdUntilBothRecorded()

                    val outcomes =
                        race(
                            { ops.breakGlassAdd("bob", "bob@ops.test", CLI, requiredApprovals = 1) },
                            { ops.breakGlassAdd("carol", "carol@ops.test", CLI, requiredApprovals = 1) },
                        )

                    outcomes.count { it.isSuccess } shouldBe 1
                    outcomes.mapNotNull { it.exceptionOrNull() }.single().shouldBeInstanceOf<BreakGlassNotNeeded>()
                    records("operator.break_glass_added") shouldHaveSize 1
                }
            }
        }

        context("break-glass re-enrolment") {
            test("invites again an operator who lost every passkey and records it") {
                Board().run {
                    val id = active("ada")
                    active("bob")
                    val before = clock.instant()
                    clock.offset = Duration.ofMinutes(1)

                    ops.breakGlassReenrol(id, CLI, requiredApprovals = 2, IP)

                    status(id) shouldBe "INVITED"
                    passkeys(id) shouldBe 0
                    ops.sessionValid(id, before) shouldBe false
                    events().single()["aggregate_id"] shouldBe id
                    records("operator.break_glass_reenrolled") shouldContainExactly
                        listOf(AuditRecord(CLI, "operator.break_glass_reenrolled", AuditTarget.operator(id), IP))
                }
            }

            test("is allowed while fewer than N+1 operators are active, live invitations aside") {
                Board().run {
                    val ada = active("ada")
                    invited("bob")
                    invited("carol")

                    ops.breakGlassReenrol(ada, CLI, requiredApprovals = 1)
                    val (dave, erin) = approvers("dave", "erin")

                    shouldThrow<BreakGlassNotNeeded> { ops.breakGlassReenrol(dave, CLI, requiredApprovals = 1) }
                    ops.breakGlassReenrol(erin, CLI, requiredApprovals = 2)
                }
            }

            test("renews an expired invitation only where a new one would fit") {
                Board().run {
                    val expired = invited("ada", invitedFor = Duration.ofMinutes(1))
                    val expiredToo = invited("bob", invitedFor = Duration.ofMinutes(1))
                    clock.offset = Duration.ofMinutes(2)

                    ops.breakGlassReenrol(expired, CLI, requiredApprovals = 1)
                    status(expired) shouldBe "INVITED"
                    timestamp("invited_until", expired).shouldNotBeNull() shouldBe
                        timestamp("sessions_valid_after", expired)!!.plus(INVITATION)
                    worker.issueEnrolment(expired).shouldNotBeNull()
                    invited("carol")

                    shouldThrow<BreakGlassNotNeeded> { ops.breakGlassReenrol(expiredToo, CLI, requiredApprovals = 1) }
                }
            }

            test("renews a live invitation while fewer than N+1 are active, spending the links already mailed") {
                Board().run {
                    val live = invited("ada")
                    invited("bob")
                    val mailed = worker.issueEnrolment(live).shouldNotBeNull()

                    ops.breakGlassReenrol(live, CLI, requiredApprovals = 1)

                    enrolments(live) shouldBe 0
                    shouldThrow<EnrolmentNotValid> { ops.enrolmentOptions(mailed.token) }
                }
            }

            test("is refused for a removed or unknown operator") {
                Board().run {
                    val removed = invited("ada").also(::removeDirectly)

                    shouldThrow<ForbiddenOperatorChange> { ops.breakGlassReenrol(removed, CLI, requiredApprovals = 1) }
                    shouldThrow<OperatorNotFound> { ops.breakGlassReenrol(UUID.randomUUID(), CLI, requiredApprovals = 1) }
                    records("operator.break_glass_reenrolled").shouldBeEmpty()
                }
            }
        }
    })
