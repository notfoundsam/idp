package idp.operators.application

import idp.operators.adapters.persistence.BREAK_GLASS_LOCK
import idp.operators.adapters.persistence.Operators
import idp.operators.domain.AddedVia
import idp.operators.domain.ForbiddenOperatorChange
import idp.operators.domain.InvalidOperator
import idp.operators.domain.InvalidOperatorChange
import idp.operators.domain.Operator
import idp.operators.domain.OperatorChangeNotDue
import idp.operators.domain.OperatorChangeNotScheduled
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
import idp.sharedkernel.testing.awaitLockWaits
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import io.kotest.matchers.types.shouldBeInstanceOf
import org.springframework.jdbc.core.JdbcTemplate
import java.sql.Timestamp
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit
import java.util.Collections
import java.util.IdentityHashMap
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.TimeUnit

private const val IP = "198.51.100.7"
private const val WAIT_SECONDS = 30L
private val CLI = Actor.Operator("arn:aws:sts::123456789012:assumed-role/idp-cli/0123456789abcdef")
private val INVITATION: Duration = Duration.ofHours(72)
private val DOMAINS = OperatorEmailDomains(listOf("ops.test"))

/** The settings of the rules that bound new approvers: the cap and the cooldown. */
private class Grants(
    val max: Int,
    val cooldown: Duration,
)

/** Room for any number of approvers at any time, so only a test of the cap or the cooldown meets them. */
private val OPEN = Grants(Int.MAX_VALUE, Duration.ZERO)
private val MONTH: Duration = Duration.ofDays(30)

private fun rules(
    requiredApprovals: Int = 1,
    grants: Grants = OPEN,
) = ApprovalRules(requiredApprovals, grants.max, grants.cooldown)

/** No delay, so `worker` may apply a change as soon as its last approval scheduled it. */
private val NOW: Duration = Duration.ZERO

private class HookedAudit : AuditLog {
    val changes = CopyOnWriteArrayList<AuditRecord>()

    @Volatile
    var onChange: () -> Unit = {}

    override fun recordChange(record: AuditRecord) {
        changes += record
        onChange()
    }

    val denials = CopyOnWriteArrayList<AuditRecord>()

    override fun recordDenial(record: AuditRecord) {
        denials += record
    }
}

private val UUID.actor get() = Actor.Operator(toString())

private class Board {
    val database = TestDatabase.migrated()
    val sql = JdbcTemplate(database.owner())
    val audit = HookedAudit()
    val clock = MovableClock()
    val transaction = PlatformTransaction(database.pooled("ops_runtime"))
    val ops = OperatorsService(transaction, audit, clock)
    val workerTransaction = PlatformTransaction(database.pooled("worker_runtime"))
    val worker = OperatorsService(workerTransaction, audit, clock)

    /** How each service here was built, so a test asks for the same task under other settings of the rules, see [under]. */
    private val builds = Collections.synchronizedMap(IdentityHashMap<OperatorChangesService, (ApprovalRules) -> OperatorChangesService>())

    /** The service of a task of `ops`, or of `worker` on [transaction] `worker_runtime`, under N = 1 and room for any grant. */
    fun service(
        transaction: PlatformTransaction = this.transaction,
        domains: OperatorEmailDomains = DOMAINS,
        delay: Duration = NOW,
        clock: java.time.Clock = this.clock,
    ): OperatorChangesService =
        remember(rules()) { OperatorChangesService(transaction, audit, OutboxPublisher(this.clock), domains, it, delay, clock) }

    private fun remember(
        rules: ApprovalRules,
        build: (ApprovalRules) -> OperatorChangesService,
    ): OperatorChangesService = build(rules).also { builds[it] = build }

    /** The same task under the settings of [rules]. */
    fun OperatorChangesService.under(rules: ApprovalRules): OperatorChangesService = remember(rules, builds.getValue(this))

    val changes = service()

    /** The service of `worker`, on its own role, which applies what [changes] scheduled. */
    val applier = service(workerTransaction)

    /** What the handler of `ops` does: the approver checked on its held row, then the approval, in one transaction. */
    fun OperatorChangesService.approve(
        id: UUID,
        actor: Actor.Operator,
        ip: String? = null,
    ) = transaction.execute {
        runCatching { UUID.fromString(actor.name) }.getOrNull()?.let { ops.ensureApprover(it, AuditTarget.operatorChange(id), ip) }
        approveChange(id, actor, ip)
    }

    /** An approval under [requiredApprovals] and [grants], without what `worker` does next. */
    fun OperatorChangesService.approveChange(
        id: UUID,
        actor: Actor.Operator,
        requiredApprovals: Int,
        grants: Grants,
        ip: String? = null,
    ) = under(rules(requiredApprovals, grants)).approve(id, actor, ip)

    /**
     * An approval under settings that never refuse a grant, followed by what `worker` does once the change is due, if it scheduled one,
     * under [requiredApprovals] as well.
     */
    fun OperatorChangesService.approveChange(
        id: UUID,
        actor: Actor.Operator,
        requiredApprovals: Int,
        ip: String? = null,
    ) {
        approveChange(id, actor, requiredApprovals, OPEN, ip)
        applyDue(id, requiredApprovals)
    }

    fun OperatorChangesService.submitGrantApprover(
        operatorId: UUID,
        actor: Actor.Operator,
        grants: Grants,
    ) = under(rules(grants = grants)).submitGrantApprover(operatorId, actor)

    fun OperatorChangesService.breakGlassAdd(
        displayName: String,
        email: String,
        actor: Actor.Operator,
        requiredApprovals: Int,
        ip: String? = null,
    ) = under(rules(requiredApprovals)).breakGlassAdd(displayName, email, actor, ip)

    fun OperatorChangesService.breakGlassReenrol(
        operatorId: UUID,
        actor: Actor.Operator,
        requiredApprovals: Int,
        ip: String? = null,
    ) = under(rules(requiredApprovals)).breakGlassReenrol(operatorId, actor, ip)

    fun OperatorChangesService.breakGlassGrantApprover(
        operatorId: UUID,
        actor: Actor.Operator,
        requiredApprovals: Int,
        maxApprovers: Int = Int.MAX_VALUE,
        ip: String? = null,
    ) = under(ApprovalRules(requiredApprovals, maxApprovers, Duration.ZERO)).breakGlassGrantApprover(operatorId, actor, ip)

    /** What `worker` does with change [id] once it is due, if it is scheduled: under [grants], by [by] at the version of the change. */
    fun applyDue(
        id: UUID,
        requiredApprovals: Int,
        grants: Grants = OPEN,
        by: OperatorChangesService = applier,
    ): ScheduledChangeOutcome? {
        val version = scheduledVersion(id) ?: return null
        return by.under(rules(requiredApprovals, grants)).applyScheduled(id, version)
    }

    /** The services of `ops` and `worker` under an `idp.ops.change-delay` of [delay]. */
    fun delayed(delay: Duration) = service(delay = delay) to service(workerTransaction, delay = delay)

    /** The service of a `worker` whose `idp.ops.operator-email-domains` holds [domains]. */
    fun applierAllowing(vararg domains: String) = service(workerTransaction, OperatorEmailDomains(domains.toList()))

    fun changeColumn(
        column: String,
        id: UUID,
    ): Any? = sql.queryForObject("SELECT $column FROM platform.operator_changes WHERE id = ?", Any::class.java, id)

    /** The service of a `worker` whose clock stands at [instant]. */
    fun applierAt(instant: Instant) = service(workerTransaction, clock = java.time.Clock.fixed(instant, ZoneOffset.UTC))

    fun scheduledVersion(id: UUID): Long? =
        sql
            .queryForList("SELECT version FROM platform.operator_changes WHERE id = ? AND status = 'SCHEDULED'", Long::class.java, id)
            .singleOrNull()

    fun dueEvents(): List<Map<String, Any?>> =
        sql.queryForList(
            "SELECT aggregate_id, aggregate_version, available_at FROM platform.outbox WHERE event_type = ? ORDER BY created_at",
            OperatorEvents.CHANGE_DUE,
        )

    fun invited(
        name: String,
        invitedFor: Duration = INVITATION,
    ): UUID {
        val now = clock.instant()
        val operator = Operator.invited(name, "$name@ops.test", CLI.name, AddedVia.BREAK_GLASS, now, now.plus(invitedFor))
        transaction.execute { dsl -> Operators().add(dsl, operator) }
        return operator.id
    }

    /** An operator with one passkey, as enrolment leaves it, and an [approver] since it was invited unless told otherwise. */
    fun active(
        name: String,
        approver: Boolean = true,
    ): UUID =
        invited(name).also { id ->
            sql.update("UPDATE platform.operators SET status = 'ACTIVE', invited_until = NULL WHERE id = ?", id)
            if (approver) makeApprover(id)
            addPasskey(id)
        }

    fun makeApprover(id: UUID) {
        sql.update("UPDATE platform.operators SET approver = true, approver_since = sessions_valid_after WHERE id = ?", id)
    }

    fun approverSince(id: UUID): Instant? = timestamp("approver_since", id)

    fun addPasskey(operator: UUID): UUID =
        UUID.randomUUID().also { id ->
            sql.update(
                """
                INSERT INTO platform.operator_passkeys (id, operator_id, credential_id, attested_data, sign_count, backup_eligible, backed_up)
                VALUES (?, ?, ?, ?, 0, false, false)
                """,
                id,
                operator,
                UUID.randomUUID().toString().toByteArray(),
                byteArrayOf(1),
            )
        }

    fun approvers(vararg names: String): List<UUID> = names.map(::active)

    fun removeDirectly(id: UUID) {
        sql.update(
            "UPDATE platform.operators SET status = 'REMOVED', invited_until = NULL, approver = false, approver_since = NULL WHERE id = ?",
            id,
        )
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
            WHERE aggregate_type = 'operator' AND event_type <> ? ORDER BY created_at, aggregate_version
            """,
            OperatorEvents.ALERT,
        )

    /** The alerts in the order they were published, with the fields `worker` reads from the payload. */
    fun alerts(): List<Map<String, Any?>> =
        sql.queryForList(
            """
            SELECT aggregate_type, aggregate_id, tenant_id, payload->>'fact' AS fact, (payload->>'id')::uuid AS id,
                payload->>'kind' AS kind, payload->>'target' AS target, payload->>'author' AS author, payload->>'by' AS by,
                payload->>'effectiveAt' AS effective_at, payload::text AS payload
            FROM platform.outbox WHERE event_type = ? ORDER BY created_at, aggregate_version
            """,
            OperatorEvents.ALERT,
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

    /**
     * A service whose two calls both read before either writes: an approval reads the clock once, right after it read the change, so
     * the barrier opens only once both read the same version, however long one of them stalls first.
     */
    fun changesReadingTogether(): OperatorChangesService {
        val bothRead = CyclicBarrier(2)
        val hooked =
            object : java.time.Clock() {
                override fun instant(): Instant = clock.instant().also { bothRead.await(WAIT_SECONDS, TimeUnit.SECONDS) }

                override fun getZone() = clock.zone

                override fun withZone(zone: java.time.ZoneId?) = this
            }
        return service(clock = hooked)
    }

    /** The service of a task whose `idp.ops.operator-email-domains` holds [domains]. */
    fun changesAllowing(vararg domains: String) = service(domains = OperatorEmailDomains(domains.toList()))

    /** The service of a task whose clock stands at [instant], so a test reaches the edge of the cooldown to the microsecond. */
    fun changesAt(instant: Instant) = service(clock = java.time.Clock.fixed(instant, ZoneOffset.UTC))

    fun isApprover(id: UUID): Boolean = approverSince(id) != null

    fun count(table: String): Int = sql.queryForObject("SELECT count(*) FROM platform.$table", Int::class.java)!!

    fun activate(id: UUID) {
        sql.update("UPDATE platform.operators SET status = 'ACTIVE', invited_until = NULL WHERE id = ?", id)
    }

    /** A decided change written directly, so a test can fill the list past its cap. */
    fun decidedChange(
        author: UUID,
        createdAt: Instant,
    ) {
        sql.update(
            """
            INSERT INTO platform.operator_changes (id, kind, display_name, email, status, submitted_by, created_at)
            VALUES (?, 'ADD', ?, ?, 'CANCELLED', ?, ?)
            """,
            UUID.randomUUID(),
            "n${createdAt.toEpochMilli()}",
            "n${createdAt.toEpochMilli()}@ops.test",
            author.toString(),
            Timestamp.from(createdAt),
        )
    }

    /**
     * Holds the passkeys of [operator] as a login holds the one it used until it commits, runs [reenrol] meanwhile, and returns the
     * login time of that session, read once the re-enrolment waits for it.
     */
    fun loginDuring(
        operator: UUID,
        reenrol: () -> Unit,
    ): Instant =
        database.owner().connection.use { login ->
            login.autoCommit = false
            login.prepareStatement("SELECT id FROM platform.operator_passkeys WHERE operator_id = ? FOR UPDATE").use {
                it.setObject(1, operator)
                it.executeQuery().close()
            }
            val reenrolment = CompletableFuture.runAsync(reenrol)
            val waited = sql.awaitLockWaits { reenrolment.isDone }
            clock.offset = clock.offset.plusMinutes(1)
            val loggedInAt = clock.instant().truncatedTo(ChronoUnit.MICROS)
            login.commit()
            reenrolment.get(WAIT_SECONDS, TimeUnit.SECONDS)
            waited shouldBe true
            loggedInAt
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

                    val id = changes.submitAdd(" Grace Hopper ", "Grace@Ops.Test", author.actor, IP)

                    val change = changes.change(id).shouldNotBeNull()
                    change.kind shouldBe "ADD"
                    change.status shouldBe "PENDING"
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

                    val reenrol = changes.submitReenrol(target, author.actor)
                    val remove = changes.submitRemove(other, author.actor)

                    changes.change(reenrol).shouldNotBeNull().targetOperatorId shouldBe target
                    changes.change(remove).shouldNotBeNull().kind shouldBe "REMOVE"
                    records("operator_change.submitted").map { it.details } shouldContainExactly
                        listOf(mapOf("kind" to "REENROL", "operator" to "$target"), mapOf("kind" to "REMOVE", "operator" to "$other"))
                }
            }

            test("an added operator is refused while an operator holds the address or the display name, in any case") {
                Board().run {
                    val author = active("ada")
                    invited("bob")

                    shouldThrow<OperatorNameTaken> { changes.submitAdd("Robert", "BOB@ops.test", author.actor) }
                    shouldThrow<OperatorNameTaken> { changes.submitAdd("BOB", "robert@ops.test", author.actor) }
                    shouldThrow<OperatorNameTaken> { changes.submitAdd("Ada", "ada2@ops.test", author.actor) }
                    changes.changes(null).shouldBeEmpty()
                }
            }

            test("a removed operator frees the address and the display name") {
                Board().run {
                    val author = active("ada")
                    removeDirectly(invited("bob"))

                    changes.submitAdd("bob", "bob@ops.test", author.actor).shouldNotBeNull()
                }
            }

            test("an added operator is refused while a pending change adds the same address or display name") {
                Board().run {
                    val author = active("ada")
                    changes.submitAdd("Grace", "grace@ops.test", author.actor)

                    shouldThrow<OperatorNameTaken> { changes.submitAdd("Other", "GRACE@ops.test", author.actor) }
                    shouldThrow<OperatorNameTaken> { changes.submitAdd("grace", "other@ops.test", author.actor) }
                }
            }

            test("an added operator needs a valid name") {
                Board().run {
                    shouldThrow<InvalidOperator> { changes.submitAdd("Grace", "no address", active("ada").actor) }
                }
            }

            test("an added operator's address must be in a corporate domain, compared in lower case") {
                Board().run {
                    val author = active("ada")
                    val corporate = changesAllowing("ops.test", "corp.example")
                    val before = audit.changes.size

                    listOf("grace@other.test", "grace@sub.ops.test", "grace@evilops.test", "grace@ops.test.evil").forEach { email ->
                        shouldThrow<OperatorEmailDomainRefused> { corporate.submitAdd("Grace", email, author.actor) }
                    }

                    count("operator_changes") shouldBe 0
                    audit.changes.size shouldBe before
                    corporate.change(corporate.submitAdd("Grace", "Grace@OPS.Test", author.actor)).shouldNotBeNull().email shouldBe
                        "grace@ops.test"
                    corporate.submitAdd("Linus", "linus@Corp.Example", author.actor).shouldNotBeNull()
                }
            }

            test("a malformed address stays an invalid operator, whatever its domain") {
                Board().run {
                    shouldThrow<InvalidOperator> { changes.submitAdd("Grace", "grace@@ops.test", active("ada").actor) }
                }
            }

            test("a re-enrolment or removal is refused for a removed or unknown operator") {
                Board().run {
                    val author = active("ada")
                    val removed = invited("bob").also(::removeDirectly)
                    val unknown = UUID.randomUUID()

                    shouldThrow<ForbiddenOperatorChange> { changes.submitReenrol(removed, author.actor) }.message shouldBe
                        "Operator $removed is removed"
                    shouldThrow<ForbiddenOperatorChange> { changes.submitRemove(removed, author.actor) }
                    shouldThrow<OperatorNotFound> { changes.submitRemove(unknown, author.actor) }
                    shouldThrow<OperatorNotFound> { changes.submitReenrol(unknown, author.actor) }
                }
            }

            test("one pending change per target operator") {
                Board().run {
                    val author = active("ada")
                    val target = active("bob")
                    changes.submitReenrol(target, author.actor)

                    shouldThrow<PendingOperatorChangeExists> { changes.submitRemove(target, author.actor) }
                    shouldThrow<PendingOperatorChangeExists> { changes.submitReenrol(target, active("carol").actor) }
                }
            }

            test("is for an active operator alone: never a name of the CLI, an invited, removed or unknown operator") {
                Board().run {
                    val invited = invited("bob")
                    val removed = active("carol").also(::removeDirectly)

                    listOf(CLI, invited.actor, removed.actor, UUID.randomUUID().actor).forEach { actor ->
                        shouldThrow<ForbiddenOperatorChange> { changes.submitAdd("Grace", "grace@ops.test", actor) }.message shouldBe
                            "Only an active operator acts on operator changes"
                    }
                    changes.changes(null).shouldBeEmpty()
                }
            }

            test("two concurrent changes of one target leave one") {
                Board().run {
                    val (ada, bob) = approvers("ada", "bob")
                    val target = active("carol")
                    holdUntilBothRecorded()

                    val outcomes = race({ changes.submitRemove(target, ada.actor) }, { changes.submitReenrol(target, bob.actor) })

                    outcomes.count { it.isSuccess } shouldBe 1
                    outcomes.mapNotNull { it.exceptionOrNull() }.single().shouldBeInstanceOf<PendingOperatorChangeExists>()
                    changes.changes("PENDING") shouldHaveSize 1
                }
            }

            test("two concurrent additions of one address leave one") {
                Board().run {
                    val (ada, bob) = approvers("ada", "bob")
                    holdUntilBothRecorded()

                    val outcomes =
                        race(
                            { changes.submitAdd("Grace", "grace@ops.test", ada.actor) },
                            { changes.submitAdd("G", "grace@ops.test", bob.actor) },
                        )

                    outcomes.count { it.isSuccess } shouldBe 1
                    outcomes.mapNotNull { it.exceptionOrNull() }.single().shouldBeInstanceOf<OperatorNameTaken>()
                }
            }
        }

        context("approving") {
            test("the N-th approval adds the operator, invites it and records each step") {
                Board().run {
                    val (author, first, second) = approvers("ada", "bob", "carol")
                    val id = changes.submitAdd("Grace", "grace@ops.test", author.actor)

                    changes.approveChange(id, first.actor, requiredApprovals = 2, IP)
                    changes.change(id).shouldNotBeNull().status shouldBe "PENDING"
                    events().shouldBeEmpty()
                    changes.approveChange(id, second.actor, requiredApprovals = 2, IP)

                    val change = changes.change(id).shouldNotBeNull()
                    change.status shouldBe "APPROVED"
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
                                null,
                                mapOf("change_id" to "$id", "author" to "$author", "applied_by" to "worker"),
                            ),
                        )
                    records("operator_change.applied") shouldContainExactly
                        listOf(
                            AuditRecord(
                                second.actor,
                                "operator_change.applied",
                                AuditTarget.operatorChange(id),
                                null,
                                mapOf("kind" to "ADD", "operator" to "$operatorId", "applied_by" to "worker"),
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
                    val id = changes.submitReenrol(target, author.actor)

                    changes.approveChange(id, approver.actor, requiredApprovals = 1, IP)

                    status(target) shouldBe "INVITED"
                    approverSince(target).shouldNotBeNull()
                    passkeys(target) shouldBe 0
                    ops.sessionValid(target, before) shouldBe false
                    val now = timestamp("sessions_valid_after", target).shouldNotBeNull()
                    Duration.between(now, timestamp("invited_until", target)) shouldBe INVITATION
                    events().single()["aggregate_id"] shouldBe target
                    events().single()["aggregate_version"] shouldBe 1L
                    records("operator.reenrolled").single().target shouldBe AuditTarget.operator(target)
                    records("operator_change.applied").single().details shouldBe
                        mapOf("kind" to "REENROL", "operator" to "$target", "applied_by" to "worker")
                }
            }

            test("a re-enrolment waits for a login that holds a passkey, and the session of that login ends too") {
                Board().run {
                    val (author, approver) = approvers("ada", "bob")
                    val target = active("carol")
                    val id = changes.submitReenrol(target, author.actor)

                    val loggedInAt = loginDuring(target) { changes.approveChange(id, approver.actor, requiredApprovals = 1) }

                    passkeys(target) shouldBe 0
                    activate(target)
                    ops.sessionValid(target, loggedInAt) shouldBe false
                }
            }

            test("a re-enrolment of an invited operator spends the links already mailed") {
                Board().run {
                    val (author, approver) = approvers("ada", "bob")
                    val target = invited("carol")
                    val mailed = worker.issueEnrolment(target).shouldNotBeNull()
                    val id = changes.submitReenrol(target, author.actor)

                    changes.approveChange(id, approver.actor, requiredApprovals = 1)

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

                    changes.approveChange(changes.submitRemove(target, author.actor), approver.actor, requiredApprovals = 1, IP)
                    changes.approveChange(changes.submitRemove(invitedTarget, author.actor), approver.actor, requiredApprovals = 1, IP)

                    status(target) shouldBe "REMOVED"
                    approverSince(target).shouldBeNull()
                    ops.operators().single { it.id == target }.approver shouldBe false
                    passkeys(target) shouldBe 0
                    ops.sessionValid(target, before) shouldBe false
                    timestamp("sessions_valid_after", target).shouldNotBeNull().isAfter(before) shouldBe true
                    status(invitedTarget) shouldBe "REMOVED"
                    enrolments(invitedTarget) shouldBe 0
                    timestamp("invited_until", invitedTarget).shouldBeNull()
                    events().shouldBeEmpty()
                    records("operator.removed").map { it.target } shouldContainExactly
                        listOf(AuditTarget.operator(target), AuditTarget.operator(invitedTarget))
                    changes.submitAdd("carol", "carol@ops.test", author.actor).shouldNotBeNull()
                }
            }

            test("is refused to the author, the target and a name of the CLI, and once per operator") {
                Board().run {
                    val (author, approver) = approvers("ada", "bob")
                    val target = active("carol")
                    val id = changes.submitRemove(target, author.actor)

                    shouldThrow<ForbiddenOperatorChange> { changes.approveChange(id, author.actor, 2) }
                    shouldThrow<ForbiddenOperatorChange> { changes.approveChange(id, target.actor, 2) }
                    shouldThrow<ForbiddenOperatorChange> { changes.approveChange(id, CLI, 2) }
                    changes.approveChange(id, approver.actor, 2)
                    shouldThrow<ForbiddenOperatorChange> { changes.approveChange(id, approver.actor, 2) }.message shouldBe
                        "$approver already approved change $id"

                    changes.change(id).shouldNotBeNull().approvals shouldHaveSize 1
                    records("operator_change.approved") shouldHaveSize 1
                }
            }

            test("a repeated approval applies once the required number was lowered") {
                Board().run {
                    val (author, approver) = approvers("ada", "bob")
                    val target = active("carol")
                    val id = changes.submitRemove(target, author.actor)
                    changes.approveChange(id, approver.actor, requiredApprovals = 2)

                    changes.approveChange(id, approver.actor, requiredApprovals = 1)

                    changes.change(id).shouldNotBeNull().run {
                        status shouldBe "APPROVED"
                        approvals shouldHaveSize 1
                    }
                    status(target) shouldBe "REMOVED"
                    records("operator_change.approved").last().details["approvals"] shouldBe "1"
                }
            }

            test("two concurrent approvals: one fails on the version and stores nothing") {
                Board().run {
                    val (author, first, second) = approvers("ada", "bob", "carol")
                    val id = changes.submitRemove(active("dave"), author.actor)
                    val together = changesReadingTogether()

                    val outcomes = race({ together.approveChange(id, first.actor, 3) }, { together.approveChange(id, second.actor, 3) })

                    outcomes.count { it.isSuccess } shouldBe 1
                    outcomes.mapNotNull { it.exceptionOrNull() }.single().shouldBeInstanceOf<VersionConflictException>()
                    changes.change(id).shouldNotBeNull().approvals shouldHaveSize 1
                }
            }

            test("an addition whose name an operator took meanwhile is stale and rolls back") {
                Board().run {
                    val (author, approver) = approvers("ada", "bob")
                    val id = changes.submitAdd("Grace", "grace@ops.test", author.actor)
                    invited("grace")

                    shouldThrow<StaleOperatorChange> { changes.approveChange(id, approver.actor, 1) }.message shouldBe
                        "Change $id no longer applies: an operator holds the email or display name"

                    changes.change(id).shouldNotBeNull().run {
                        status shouldBe "PENDING"
                        approvals.shouldBeEmpty()
                    }
                    events().shouldBeEmpty()
                }
            }

            test("an addition whose domain left the setting since it was submitted is refused and rolls back") {
                Board().run {
                    val (author, approver) = approvers("ada", "bob")
                    val id = changes.submitAdd("Grace", "grace@ops.test", author.actor)

                    shouldThrow<OperatorEmailDomainRefused> { changesAllowing("corp.example").approveChange(id, approver.actor, 1) }

                    changes.change(id).shouldNotBeNull().run {
                        status shouldBe "PENDING"
                        approvals.shouldBeEmpty()
                    }
                    sql.queryForObject("SELECT count(*) FROM platform.operators WHERE email = 'grace@ops.test'", Int::class.java) shouldBe 0
                    events().shouldBeEmpty()
                }
            }

            test("a re-enrolment or removal of an operator removed meanwhile is stale") {
                Board().run {
                    val (author, approver) = approvers("ada", "bob")
                    val reenrolled = active("carol")
                    val removed = active("dave")
                    val reenrol = changes.submitReenrol(reenrolled, author.actor)
                    val remove = changes.submitRemove(removed, author.actor)
                    removeDirectly(reenrolled)
                    removeDirectly(removed)

                    shouldThrow<StaleOperatorChange> { changes.approveChange(reenrol, approver.actor, 1) }
                    shouldThrow<StaleOperatorChange> { changes.approveChange(remove, approver.actor, 1) }.message shouldContain "removed"

                    changes.changes("PENDING") shouldHaveSize 2
                }
            }

            test("an approval by an operator removed or re-enrolled since no longer counts") {
                Board().run {
                    val (author, removed, reenrolled, third, fourth) = approvers("ada", "bob", "carol", "dave", "erin")
                    val target = active("frank")
                    val id = changes.submitRemove(target, author.actor)
                    changes.approveChange(id, removed.actor, requiredApprovals = 2)
                    changes.approveChange(id, reenrolled.actor, requiredApprovals = 3)
                    removeDirectly(removed)
                    changes.breakGlassReenrol(reenrolled, CLI, requiredApprovals = 10)

                    changes.approveChange(id, third.actor, requiredApprovals = 2, IP)

                    changes.change(id).shouldNotBeNull().status shouldBe "PENDING"
                    status(target) shouldBe "ACTIVE"
                    records("operator_change.approved").last().details["approvals"] shouldBe "1"
                    changes.approveChange(id, fourth.actor, requiredApprovals = 2)
                    changes.change(id).shouldNotBeNull().status shouldBe "APPROVED"
                    status(target) shouldBe "REMOVED"
                }
            }

            test("an approval stays void once its re-enrolled operator enrolled again, and that operator approves anew") {
                Board().run {
                    val (author, approver, other) = approvers("ada", "bob", "carol")
                    val target = active("dave")
                    val id = changes.submitRemove(target, author.actor)
                    changes.approveChange(id, approver.actor, requiredApprovals = 2)
                    changes.breakGlassReenrol(approver, CLI, requiredApprovals = 10)
                    activate(approver)

                    changes.approveChange(id, other.actor, requiredApprovals = 2)

                    changes.change(id).shouldNotBeNull().status shouldBe "PENDING"
                    records("operator_change.approved").last().details["approvals"] shouldBe "1"
                    changes.approveChange(id, approver.actor, requiredApprovals = 2)
                    changes.change(id).shouldNotBeNull().run {
                        status shouldBe "APPROVED"
                        approvals.map { it.operatorId } shouldContainExactly listOf(other, approver)
                    }
                    status(target) shouldBe "REMOVED"
                }
            }

            test("an approval made before its operator removed a passkey is void") {
                Board().run {
                    val (author, approver, other) = approvers("ada", "bob", "carol")
                    val id = changes.submitRemove(active("dave"), author.actor)
                    changes.approveChange(id, approver.actor, requiredApprovals = 2)
                    ops.removePasskey(approver, addPasskey(approver))

                    changes.approveChange(id, other.actor, requiredApprovals = 2)

                    changes.change(id).shouldNotBeNull().status shouldBe "PENDING"
                    records("operator_change.approved").last().details["approvals"] shouldBe "1"
                }
            }

            test("is refused to an active operator who is not an approver, and stores nothing") {
                Board().run {
                    val author = active("ada")
                    val other = active("bob", approver = false)
                    val id = changes.submitRemove(active("carol"), author.actor)

                    shouldThrow<ApproverRequired> { changes.approveChange(id, other.actor, requiredApprovals = 1, IP) }

                    changes.change(id).shouldNotBeNull().run {
                        status shouldBe "PENDING"
                        approvals.shouldBeEmpty()
                    }
                    records("operator_change.approved").shouldBeEmpty()
                    audit.denials shouldContainExactly
                        listOf(AuditRecord(other.actor, "access.approver_required", AuditTarget.operatorChange(id), IP))
                }
            }

            test("an approval stops counting once its operator is no longer an approver") {
                Board().run {
                    val (author, first, second) = approvers("ada", "bob", "carol")
                    val target = active("dave")
                    val id = changes.submitRemove(target, author.actor)
                    changes.approveChange(id, first.actor, requiredApprovals = 2)
                    sql.update("UPDATE platform.operators SET approver = false, approver_since = NULL WHERE id = ?", first)

                    changes.approveChange(id, second.actor, requiredApprovals = 2)

                    changes.change(id).shouldNotBeNull().status shouldBe "PENDING"
                    records("operator_change.approved").last().details["approvals"] shouldBe "1"
                    shouldThrow<ApproverRequired> { changes.approveChange(id, first.actor, requiredApprovals = 2) }
                    status(target) shouldBe "ACTIVE"
                }
            }

            test("an approval made before its operator became an approver again stays void, and that operator approves anew") {
                Board().run {
                    val (author, first, second) = approvers("ada", "bob", "carol")
                    val id = changes.submitRemove(active("dave"), author.actor)
                    changes.approveChange(id, first.actor, requiredApprovals = 2)
                    clock.offset = Duration.ofMinutes(1)
                    sql.update("UPDATE platform.operators SET approver_since = ? WHERE id = ?", Timestamp.from(clock.instant()), first)
                    clock.offset = Duration.ofMinutes(2)

                    changes.approveChange(id, second.actor, requiredApprovals = 2)

                    changes.change(id).shouldNotBeNull().status shouldBe "PENDING"
                    records("operator_change.approved").last().details["approvals"] shouldBe "1"
                    changes.approveChange(id, first.actor, requiredApprovals = 2)
                    changes.change(id).shouldNotBeNull().run {
                        status shouldBe "APPROVED"
                        approvals.map { it.operatorId } shouldContainExactly listOf(second, first)
                    }
                }
            }

            test("an approval waits for a re-enrolment of its approver in progress and is refused once that commits") {
                Board().run {
                    val (author, approver) = approvers("ada", "bob")
                    val id = changes.submitRemove(active("carol"), author.actor)
                    val paused = ClockPausedUntilLockWait(clock, sql)
                    val reenrolling = service(clock = paused)

                    val reenrolment = CompletableFuture.supplyAsync { reenrolling.breakGlassReenrol(approver, CLI, requiredApprovals = 10) }
                    paused.reached.await(WAIT_SECONDS, TimeUnit.SECONDS) shouldBe true
                    val approval = runCatching { changes.approveChange(id, approver.actor, requiredApprovals = 2) }
                    reenrolment.get(WAIT_SECONDS, TimeUnit.SECONDS)

                    paused.waited shouldBe true
                    approval.exceptionOrNull().shouldBeInstanceOf<ApproverRequired>()
                    changes
                        .change(id)
                        .shouldNotBeNull()
                        .approvals
                        .shouldBeEmpty()
                }
            }

            test("an unknown change is not found") {
                Board().run {
                    val unknown = UUID.randomUUID()

                    shouldThrow<OperatorChangeNotFound> { changes.approveChange(unknown, active("ada").actor, 1) }.message shouldBe
                        "No operator change $unknown"
                }
            }
        }

        context("scheduling and applying") {
            val day = Duration.ofHours(24)

            test("the last approval schedules the change for the delay later and asks worker to apply it then, changing nothing yet") {
                Board().run {
                    val (author, first, second) = approvers("ada", "bob", "carol")
                    val (ops, _) = delayed(day)
                    val id = ops.submitAdd("Grace", "grace@ops.test", author.actor)
                    ops.approveChange(id, first.actor, 2, OPEN, IP)
                    dueEvents().shouldBeEmpty()

                    ops.approveChange(id, second.actor, 2, OPEN, IP)

                    val change = ops.change(id).shouldNotBeNull()
                    change.status shouldBe "SCHEDULED"
                    change.decidedBy shouldBe second
                    change.effectiveAt shouldBe change.decidedAt!!.plus(day)
                    change.failure.shouldBeNull()
                    change.approvals.map { it.operatorId } shouldContainExactly listOf(first, second)
                    scheduledVersion(id) shouldBe 2L
                    dueEvents().single().run {
                        get("aggregate_id") shouldBe id
                        get("aggregate_version") shouldBe 2L
                        (get("available_at") as Timestamp).toInstant() shouldBe change.effectiveAt
                    }
                    records("operator_change.scheduled") shouldContainExactly
                        listOf(
                            AuditRecord(
                                second.actor,
                                "operator_change.scheduled",
                                AuditTarget.operatorChange(id),
                                IP,
                                mapOf("kind" to "ADD", "effective_at" to "${change.effectiveAt}"),
                            ),
                        )
                    count("operators") shouldBe 3
                    events().shouldBeEmpty()
                    records("operator_change.applied").shouldBeEmpty()
                    ops.changes("SCHEDULED").map { it.id } shouldContainExactly listOf(id)
                    ops.changes(null).map { it.id } shouldContainExactly listOf(id)
                    shouldThrow<ForbiddenOperatorChange> { ops.rejectChange(id, "no", first.actor) }.message shouldBe
                        "Change $id is already SCHEDULED"
                    shouldThrow<ForbiddenOperatorChange> { ops.cancelChange(id, author.actor) }
                    shouldThrow<ForbiddenOperatorChange> { ops.approveChange(id, active("dave").actor, 2, OPEN) }
                }
            }

            test("a scheduled change holds its target, its names and the one place of a grant as a pending one does") {
                Board().run {
                    val (author, approver) = approvers("ada", "bob")
                    val target = active("carol", approver = false)
                    val (ops, _) = delayed(day)
                    ops.approveChange(ops.submitAdd("Grace", "grace@ops.test", author.actor), approver.actor, 1, OPEN)
                    ops.approveChange(ops.submitGrantApprover(target, author.actor, OPEN), approver.actor, 1, OPEN)

                    shouldThrow<OperatorNameTaken> { ops.submitAdd("Other", "grace@ops.test", author.actor) }
                    shouldThrow<OperatorNameTaken> { ops.submitAdd("Grace", "other@ops.test", author.actor) }
                    shouldThrow<PendingOperatorChangeExists> { ops.submitRemove(target, author.actor) }
                    shouldThrow<PendingApproverGrantExists> {
                        ops.submitGrantApprover(active("dave", approver = false), author.actor, Grants(3, Duration.ZERO))
                    }
                }
            }

            test("worker refuses a change before its time, so the outbox retries it, and applies it from then on") {
                Board().run {
                    val (author, approver) = approvers("ada", "bob")
                    val target = active("carol")
                    val (ops, worker) = delayed(day)
                    val id = ops.submitRemove(target, author.actor)
                    ops.approveChange(id, approver.actor, 1, OPEN)
                    val effectiveAt =
                        ops
                            .change(id)
                            .shouldNotBeNull()
                            .effectiveAt
                            .shouldNotBeNull()

                    clock.offset = day.minusSeconds(1)
                    shouldThrow<OperatorChangeNotDue> { applyDue(id, 1, by = worker) }.message shouldBe
                        "Change $id takes effect at $effectiveAt"
                    status(target) shouldBe "ACTIVE"
                    ops.change(id).shouldNotBeNull().status shouldBe "SCHEDULED"

                    clock.offset = day.plusSeconds(1)
                    applyDue(id, 1, by = worker) shouldBe ScheduledChangeOutcome.APPLIED

                    status(target) shouldBe "REMOVED"
                    ops.change(id).shouldNotBeNull().run {
                        status shouldBe "APPROVED"
                        decidedBy shouldBe approver
                        this.effectiveAt shouldBe effectiveAt
                    }
                    changeColumn("version", id) shouldBe 2L
                }
            }

            test("a redelivery after the apply and an event of an older version do nothing") {
                Board().run {
                    val (author, approver) = approvers("ada", "bob")
                    val target = active("carol")
                    val id = changes.submitReenrol(target, author.actor)
                    changes.approveChange(id, approver.actor, 1, OPEN)
                    val version = scheduledVersion(id).shouldNotBeNull()

                    applier.applyScheduled(id, version - 1) shouldBe ScheduledChangeOutcome.SKIPPED
                    status(target) shouldBe "ACTIVE"
                    applier.applyScheduled(id, version) shouldBe ScheduledChangeOutcome.APPLIED
                    applier.applyScheduled(id, version) shouldBe ScheduledChangeOutcome.SKIPPED
                    applier.applyScheduled(UUID.randomUUID(), 1) shouldBe ScheduledChangeOutcome.SKIPPED

                    records("operator.reenrolled") shouldHaveSize 1
                    records("operator_change.applied") shouldHaveSize 1
                    events() shouldHaveSize 1
                }
            }

            test("a vetoed change is left alone") {
                Board().run {
                    val (author, approver) = approvers("ada", "bob")
                    val target = active("carol")
                    val id = changes.submitRemove(target, author.actor)
                    changes.approveChange(id, approver.actor, 1, OPEN)
                    val version = scheduledVersion(id).shouldNotBeNull()
                    changes.vetoChange(id, "not now", author.actor)

                    applier.applyScheduled(id, version) shouldBe ScheduledChangeOutcome.SKIPPED

                    status(target) shouldBe "ACTIVE"
                    changeColumn("status", id) shouldBe "VETOED"
                }
            }

            test("approvals voided while the change waited fail it for good, recorded under its last approver") {
                Board().run {
                    val (author, first, second) = approvers("ada", "bob", "carol")
                    val target = active("dave")
                    val id = changes.submitRemove(target, author.actor)
                    changes.approveChange(id, first.actor, 2, OPEN)
                    changes.approveChange(id, second.actor, 2, OPEN)
                    changes.breakGlassReenrol(first, CLI, requiredApprovals = 10)

                    applyDue(id, 2) shouldBe ScheduledChangeOutcome.FAILED

                    status(target) shouldBe "ACTIVE"
                    val change = changes.change(id).shouldNotBeNull()
                    change.status shouldBe "FAILED"
                    change.failure shouldBe "Change $id holds 1 of the 2 approvals it needs"
                    change.approvals shouldHaveSize 2
                    changeColumn("version", id) shouldBe 3L
                    records("operator_change.failed") shouldContainExactly
                        listOf(
                            AuditRecord(
                                second.actor,
                                "operator_change.failed",
                                AuditTarget.operatorChange(id),
                                null,
                                mapOf("kind" to "REMOVE", "failure" to "${change.failure}", "applied_by" to "worker"),
                            ),
                        )
                    records("operator.removed").shouldBeEmpty()
                    changes.submitRemove(target, author.actor).shouldNotBeNull()
                }
            }

            test("the approvals are counted under the setting of worker, and a grant needs every approver active by then") {
                Board().run {
                    val (author, approver, other) = approvers("ada", "bob", "carol")
                    val removal = changes.submitRemove(active("dave", approver = false), author.actor)
                    changes.approveChange(removal, approver.actor, 1, OPEN)
                    val target = active("erin", approver = false)
                    val grant = changes.submitGrantApprover(target, author.actor, OPEN)
                    changes.approveChange(grant, approver.actor, 1, OPEN)
                    changes.approveChange(grant, other.actor, 1, OPEN)
                    changes.breakGlassGrantApprover(active("frank", approver = false), CLI, requiredApprovals = 10)

                    applyDue(removal, 2) shouldBe ScheduledChangeOutcome.FAILED
                    applyDue(grant, 1) shouldBe ScheduledChangeOutcome.FAILED

                    changes.change(grant).shouldNotBeNull().failure shouldBe "Change $grant holds 2 of the 3 approvals it needs"
                    isApprover(target) shouldBe false
                }
            }

            test("a target removed, a name taken, a domain left out of the setting or the cap fail the change") {
                Board().run {
                    val (author, approver) = approvers("ada", "bob")
                    val target = active("carol", approver = false)
                    val remove = changes.submitRemove(target, author.actor)
                    val add = changes.submitAdd("Grace", "grace@ops.test", author.actor)
                    val other = changes.submitAdd("Linus", "linus@ops.test", author.actor)
                    val granted = active("dave", approver = false)
                    val grant = changes.submitGrantApprover(granted, author.actor, OPEN)
                    listOf(remove, add, other, grant).forEach { changes.approveChange(it, approver.actor, 1, OPEN) }
                    removeDirectly(target)
                    invited("grace")

                    applyDue(remove, 1) shouldBe ScheduledChangeOutcome.FAILED
                    applyDue(add, 1) shouldBe ScheduledChangeOutcome.FAILED
                    applyDue(other, 1, by = applierAllowing("corp.example")) shouldBe ScheduledChangeOutcome.FAILED
                    applyDue(grant, 1, Grants(2, Duration.ZERO)) shouldBe ScheduledChangeOutcome.FAILED

                    changes.change(remove).shouldNotBeNull().failure shouldBe "Change $remove no longer applies: the operator is removed"
                    changes.change(add).shouldNotBeNull().failure shouldBe
                        "Change $add no longer applies: an operator holds the email or display name"
                    changes.change(other).shouldNotBeNull().failure shouldBe "An operator's email must be in one of the corporate domains"
                    changes.change(grant).shouldNotBeNull().failure shouldBe
                        "2 operators are approvers already, as many as idp.ops.max-approvers allows"
                    count("operators") shouldBe 5
                    isApprover(granted) shouldBe false
                    records("operator_change.failed").map { it.target } shouldContainExactly
                        listOf(remove, add, other, grant).map(AuditTarget::operatorChange)
                }
            }

            test("the cooldown counts from when the last grant took effect, and fails a grant that would apply before its end") {
                Board().run {
                    val (author, bob) = approvers("ada", "bob")
                    val (carol, dave) = listOf("carol", "dave").map { active(it, approver = false) }
                    val start = clock.instant().plus(Duration.ofHours(1)).truncatedTo(ChronoUnit.MICROS)
                    val grants = Grants(10, MONTH)
                    val first =
                        changesAt(
                            start,
                        ).run { submitGrantApprover(carol, author.actor, grants).also { approveChange(it, bob.actor, 1, grants) } }
                    val effectiveAt = start.plus(day)
                    sql.update("UPDATE platform.operator_changes SET effective_at = ? WHERE id = ?", Timestamp.from(effectiveAt), first)
                    applyDue(first, 1, grants, applierAt(effectiveAt.plus(day))) shouldBe ScheduledChangeOutcome.APPLIED
                    val earliest = effectiveAt.plus(MONTH)

                    shouldThrow<ApproverCooldown> {
                        changesAt(earliest.minusNanos(1_000)).submitGrantApprover(dave, author.actor, grants)
                    }.earliest shouldBe earliest
                    val second = changesAt(earliest.minus(day)).submitGrantApprover(dave, author.actor, OPEN)
                    changesAt(earliest.minus(day)).run {
                        approveChange(second, bob.actor, 1, OPEN)
                        approveChange(second, carol.actor, 1, OPEN)
                    }

                    applyDue(second, 1, grants, applierAt(earliest.minusNanos(1_000))) shouldBe ScheduledChangeOutcome.FAILED
                    changes.change(second).shouldNotBeNull().failure shouldBe
                        "The last approver joined less than idp.ops.approver-grant-cooldown ago: the next one may join from $earliest"
                    isApprover(dave) shouldBe false
                }
            }

            test("a failure gives way to a veto committed while the apply waited, and writes nothing") {
                Board().run {
                    val (author, approver) = approvers("ada", "bob")
                    val target = active("carol")
                    val id = changes.submitRemove(target, author.actor)
                    changes.approveChange(id, approver.actor, 1, OPEN)
                    val version = scheduledVersion(id).shouldNotBeNull()

                    val outcome =
                        database.owner().connection.use { removal ->
                            removal.autoCommit = false
                            removal
                                .prepareStatement(
                                    "UPDATE platform.operators SET status = 'REMOVED', approver = false, approver_since = NULL WHERE id = ?",
                                ).use {
                                    it.setObject(1, target)
                                    it.executeUpdate()
                                }
                            val apply = CompletableFuture.supplyAsync { applier.applyScheduled(id, version) }
                            sql.awaitLockWaits(1) shouldBe true
                            val veto = CompletableFuture.runAsync { changes.vetoChange(id, "not now", author.actor) }
                            sql.awaitLockWaits(2) shouldBe true
                            removal.commit()
                            veto.get(WAIT_SECONDS, TimeUnit.SECONDS)
                            apply.get(WAIT_SECONDS, TimeUnit.SECONDS)
                        }

                    outcome shouldBe ScheduledChangeOutcome.SKIPPED
                    changeColumn("status", id) shouldBe "VETOED"
                    changeColumn("failure", id).shouldBeNull()
                    records("operator_change.failed").shouldBeEmpty()
                }
            }

            test("two applies of one change at once apply it once") {
                Board().run {
                    val (author, approver) = approvers("ada", "bob")
                    val id = changes.submitAdd("Grace", "grace@ops.test", author.actor)
                    changes.approveChange(id, approver.actor, 1, OPEN)
                    val version = scheduledVersion(id).shouldNotBeNull()

                    val outcomes = race({ applier.applyScheduled(id, version) }, { applier.applyScheduled(id, version) })

                    outcomes.map { it.getOrThrow() }.toSet() shouldBe setOf(ScheduledChangeOutcome.APPLIED, ScheduledChangeOutcome.SKIPPED)
                    sql.queryForObject("SELECT count(*) FROM platform.operators WHERE email = 'grace@ops.test'", Int::class.java) shouldBe 1
                    records("operator.added") shouldHaveSize 1
                    changes.change(id).shouldNotBeNull().status shouldBe "APPROVED"
                }
            }
        }

        context("approver changes") {
            test("a grant makes an active operator an approver from its last approval on, without ending its sessions, and records it") {
                Board().run {
                    val (author, approver) = approvers("ada", "bob")
                    val target = active("carol", approver = false)
                    val sessionsValidAfter = timestamp("sessions_valid_after", target)
                    clock.offset = Duration.ofMinutes(1)

                    val id = changes.submitGrantApprover(target, author.actor, IP)
                    changes.change(id).shouldNotBeNull().run {
                        kind shouldBe "GRANT_APPROVER"
                        targetOperatorId shouldBe target
                        requiredApprovals shouldBe 1
                    }
                    isApprover(target) shouldBe false
                    changes.approveChange(id, approver.actor, requiredApprovals = 1, IP)

                    val change = changes.change(id).shouldNotBeNull()
                    change.status shouldBe "APPROVED"
                    approverSince(target).shouldNotBeNull().isBefore(change.decidedAt) shouldBe false
                    timestamp("sessions_valid_after", target) shouldBe sessionsValidAfter
                    ops.countsApproval("$target", clock.instant().plusSeconds(1)) shouldBe true
                    records("operator_change.submitted").single().details shouldBe
                        mapOf("kind" to "GRANT_APPROVER", "operator" to "$target")
                    records("operator.approver_granted") shouldContainExactly
                        listOf(
                            AuditRecord(
                                approver.actor,
                                "operator.approver_granted",
                                AuditTarget.operator(target),
                                null,
                                mapOf("change_id" to "$id", "author" to "$author", "applied_by" to "worker"),
                            ),
                        )
                    records("operator_change.applied").single().details shouldBe
                        mapOf("kind" to "GRANT_APPROVER", "operator" to "$target", "applied_by" to "worker")
                    events().shouldBeEmpty()
                }
            }

            test("a grant needs every active approver but its author, with 3, 4 and 5 approvers alike") {
                listOf(3, 4, 5).forEach { size ->
                    Board().run {
                        val all = approvers(*Array(size) { "approver$it" })
                        val author = all.first()
                        val others = all.drop(1)
                        val target = active("target", approver = false)
                        val id = changes.submitGrantApprover(target, author.actor, OPEN)

                        others.dropLast(1).forEach { changes.approveChange(id, it.actor, requiredApprovals = 1) }
                        changes.change(id).shouldNotBeNull().run {
                            status shouldBe "PENDING"
                            requiredApprovals shouldBe size - 1
                        }
                        isApprover(target) shouldBe false
                        changes.approveChange(id, others.last().actor, requiredApprovals = 1)

                        changes.change(id).shouldNotBeNull().status shouldBe "APPROVED"
                        isApprover(target) shouldBe true
                        records("operator_change.approved").map { it.details["required"] }.toSet() shouldBe setOf("${size - 1}")
                    }
                }
            }

            test("an approver who stays away blocks a grant until it is no longer active, and an invited approver is not waited for") {
                Board().run {
                    val (author, bob, carol, absent) = approvers("ada", "bob", "carol", "dave")
                    invited("erin").also(::makeApprover)
                    val target = active("frank", approver = false)
                    val id = changes.submitGrantApprover(target, author.actor, OPEN)

                    changes.approveChange(id, bob.actor, requiredApprovals = 1)
                    changes.approveChange(id, carol.actor, requiredApprovals = 1)
                    changes.change(id).shouldNotBeNull().run {
                        status shouldBe "PENDING"
                        requiredApprovals shouldBe 3
                    }
                    shouldThrow<ForbiddenOperatorChange> { changes.approveChange(id, carol.actor, requiredApprovals = 1) }

                    removeDirectly(absent)
                    changes.change(id).shouldNotBeNull().requiredApprovals shouldBe 2
                    changes.approveChange(id, carol.actor, requiredApprovals = 1)

                    changes.change(id).shouldNotBeNull().status shouldBe "APPROVED"
                    isApprover(target) shouldBe true
                }
            }

            test("a grant never needs fewer approvals than the setting") {
                Board().run {
                    val (author, approver) = approvers("ada", "bob")
                    val target = active("carol", approver = false)
                    val id = changes.submitGrantApprover(target, author.actor, OPEN)

                    changes
                        .under(rules(3))
                        .change(id)
                        .shouldNotBeNull()
                        .requiredApprovals shouldBe 3
                    changes.approveChange(id, approver.actor, requiredApprovals = 3)

                    changes.change(id).shouldNotBeNull().status shouldBe "PENDING"
                    records("operator_change.approved").single().details["required"] shouldBe "3"
                }
            }

            test("a revocation, a re-enrolment and a removal of an approver need N alone, however many approvers stay away") {
                Board().run {
                    val (author, approver) = approvers("ada", "bob", "carol", "dave")
                    val (revoked, reenrolled, removed) = approvers("erin", "frank", "grace")
                    val sessionsValidAfter = timestamp("sessions_valid_after", revoked)
                    clock.offset = Duration.ofMinutes(1)

                    val revocation = changes.submitRevokeApprover(revoked, author.actor, IP)
                    val reenrolment = changes.submitReenrol(reenrolled, author.actor)
                    val removal = changes.submitRemove(removed, author.actor)
                    listOf(revocation, reenrolment, removal).forEach { id ->
                        changes.change(id).shouldNotBeNull().requiredApprovals shouldBe 1
                        changes.approveChange(id, approver.actor, requiredApprovals = 1, IP)
                        changes.change(id).shouldNotBeNull().status shouldBe "APPROVED"
                    }

                    isApprover(revoked) shouldBe false
                    status(revoked) shouldBe "ACTIVE"
                    timestamp("sessions_valid_after", revoked) shouldBe sessionsValidAfter
                    ops.countsApproval("$revoked", clock.instant().minusSeconds(1)) shouldBe false
                    isApprover(reenrolled) shouldBe true
                    isApprover(removed) shouldBe false
                    records("operator.approver_revoked") shouldContainExactly
                        listOf(
                            AuditRecord(
                                approver.actor,
                                "operator.approver_revoked",
                                AuditTarget.operator(revoked),
                                null,
                                mapOf("change_id" to "$revocation", "author" to "$author", "applied_by" to "worker"),
                            ),
                        )
                }
            }

            test("a revoked approver's approval no longer counts, and one granted again approves anew") {
                Board().run {
                    val (author, first, second) = approvers("ada", "bob", "carol")
                    val waiting = changes.submitAdd("Grace", "grace@ops.test", author.actor)
                    changes.approveChange(waiting, first.actor, requiredApprovals = 2)
                    clock.offset = Duration.ofMinutes(1)

                    changes.approveChange(changes.submitRevokeApprover(first, author.actor), second.actor, requiredApprovals = 1)
                    changes.breakGlassGrantApprover(first, CLI, requiredApprovals = 2, maxApprovers = 5)
                    changes.approveChange(waiting, second.actor, requiredApprovals = 2)

                    changes.change(waiting).shouldNotBeNull().status shouldBe "PENDING"
                    clock.offset = Duration.ofMinutes(2)
                    changes.approveChange(waiting, first.actor, requiredApprovals = 2)
                    changes.change(waiting).shouldNotBeNull().status shouldBe "APPROVED"
                }
            }

            test(
                "a grant is for an active operator who is no approver, a revocation for an approver, neither for a removed or unknown one",
            ) {
                Board().run {
                    val author = active("ada")
                    val approver = active("bob")
                    val invited = invited("carol")
                    val operator = active("dave", approver = false)
                    val removed = invited("erin").also(::removeDirectly)

                    shouldThrow<ForbiddenOperatorChange> { changes.submitGrantApprover(invited, author.actor, OPEN) }.message shouldBe
                        "Only an active operator becomes an approver"
                    shouldThrow<ForbiddenOperatorChange> { changes.submitGrantApprover(approver, author.actor, OPEN) }.message shouldBe
                        "Operator $approver is an approver already"
                    shouldThrow<ForbiddenOperatorChange> { changes.submitRevokeApprover(operator, author.actor) }.message shouldBe
                        "Operator $operator is no approver"
                    shouldThrow<ForbiddenOperatorChange> { changes.submitGrantApprover(removed, author.actor, OPEN) }
                    shouldThrow<ForbiddenOperatorChange> { changes.submitRevokeApprover(removed, author.actor) }
                    shouldThrow<OperatorNotFound> { changes.submitGrantApprover(UUID.randomUUID(), author.actor, OPEN) }
                    shouldThrow<OperatorNotFound> { changes.submitRevokeApprover(UUID.randomUUID(), author.actor) }
                    shouldThrow<ForbiddenOperatorChange> { changes.submitGrantApprover(operator, CLI, OPEN) }
                    shouldThrow<ForbiddenOperatorChange> { changes.submitRevokeApprover(approver, CLI) }
                    count("operator_changes") shouldBe 0
                    records("operator_change.submitted").shouldBeEmpty()
                }
            }

            test("one grant waits at a time, beside one change per target") {
                Board().run {
                    val author = active("ada")
                    val (carol, dave, erin) = listOf("carol", "dave", "erin").map { active(it, approver = false) }
                    val first = changes.submitGrantApprover(carol, author.actor, OPEN)

                    shouldThrow<PendingApproverGrantExists> { changes.submitGrantApprover(dave, author.actor, OPEN) }
                    shouldThrow<PendingOperatorChangeExists> { changes.submitRemove(carol, author.actor) }
                    changes.submitRemove(erin, author.actor)
                    shouldThrow<PendingOperatorChangeExists> { changes.submitGrantApprover(erin, author.actor, OPEN) }
                    changes.cancelChange(first, author.actor)
                    changes.submitGrantApprover(dave, author.actor, OPEN)
                    count("operator_changes") shouldBe 3
                }
            }

            test("two concurrent grants leave one") {
                Board().run {
                    val author = active("ada")
                    val bob = active("bob", approver = false)
                    val carol = active("carol", approver = false)
                    holdUntilBothRecorded()

                    val outcomes =
                        race(
                            { changes.submitGrantApprover(bob, author.actor, OPEN) },
                            { changes.submitGrantApprover(carol, author.actor, OPEN) },
                        )

                    outcomes.count { it.isSuccess } shouldBe 1
                    outcomes.mapNotNull { it.exceptionOrNull() }.single().shouldBeInstanceOf<PendingApproverGrantExists>()
                }
            }

            test("the cap counts every approver not removed, an invited one too, and a second grant waits behind the first, not the cap") {
                Board().run {
                    val author = active("ada")
                    val invitedApprover = invited("bob").also(::makeApprover)
                    val carol = active("carol", approver = false)
                    val dave = active("dave", approver = false)
                    val capped = Grants(3, Duration.ZERO)

                    val waiting = changes.submitGrantApprover(carol, author.actor, capped)
                    shouldThrow<PendingApproverGrantExists> { changes.submitGrantApprover(dave, author.actor, capped) }
                    changes.cancelChange(waiting, author.actor)
                    invited("erin").also(::makeApprover)
                    shouldThrow<ApproverCapReached> { changes.submitGrantApprover(dave, author.actor, capped) }.message shouldBe
                        "3 operators are approvers already, as many as idp.ops.max-approvers allows"
                    removeDirectly(invitedApprover)
                    changes.submitGrantApprover(dave, author.actor, capped).shouldNotBeNull()
                    count("operator_changes") shouldBe 2
                }
            }

            test("the cap is checked again by the last approval, which rolls back") {
                Board().run {
                    val (author, approver) = approvers("ada", "bob")
                    val target = active("carol", approver = false)
                    val id = changes.submitGrantApprover(target, author.actor, Grants(3, Duration.ZERO))
                    invited("dave").also(::makeApprover)

                    shouldThrow<ApproverCapReached> {
                        changes.approveChange(id, approver.actor, requiredApprovals = 1, Grants(3, Duration.ZERO))
                    }

                    changes.change(id).shouldNotBeNull().run {
                        status shouldBe "PENDING"
                        approvals.shouldBeEmpty()
                    }
                    isApprover(target) shouldBe false
                    records("operator.approver_granted").shouldBeEmpty()
                    changes.approveChange(id, approver.actor, requiredApprovals = 1, Grants(4, Duration.ZERO))
                    applyDue(id, 1, Grants(4, Duration.ZERO)) shouldBe ScheduledChangeOutcome.APPLIED
                    isApprover(target) shouldBe true
                }
            }

            test("a new approver follows the last grant of a change only once the cooldown ran out, to the microsecond") {
                Board().run {
                    val (author, bob) = approvers("ada", "bob")
                    val (carol, dave) = listOf("carol", "dave").map { active(it, approver = false) }
                    val start = clock.instant().plus(Duration.ofHours(1)).truncatedTo(ChronoUnit.MICROS)
                    val grants = Grants(10, MONTH)
                    val first =
                        changesAt(
                            start,
                        ).run { submitGrantApprover(carol, author.actor, grants).also { approveChange(it, bob.actor, 1, grants) } }
                    applyDue(first, 1, grants, applierAt(start)) shouldBe ScheduledChangeOutcome.APPLIED
                    val earliest = start.plus(MONTH)

                    shouldThrow<ApproverCooldown> {
                        changesAt(earliest.minusNanos(1_000)).submitGrantApprover(dave, author.actor, grants)
                    }.earliest shouldBe earliest
                    count("operator_changes") shouldBe 1

                    val id = changesAt(earliest).submitGrantApprover(dave, author.actor, grants)
                    changesAt(earliest).run {
                        approveChange(id, bob.actor, 1, grants)
                        approveChange(id, carol.actor, 1, grants)
                    }
                    applyDue(id, 1, grants, applierAt(earliest)) shouldBe ScheduledChangeOutcome.APPLIED
                    isApprover(dave) shouldBe true
                }
            }

            test("the cooldown is checked again by the last approval, under the setting of the approving task") {
                Board().run {
                    val (author, bob) = approvers("ada", "bob")
                    val (carol, dave) = listOf("carol", "dave").map { active(it, approver = false) }
                    val start = clock.instant().plus(Duration.ofHours(1)).truncatedTo(ChronoUnit.MICROS)
                    val first =
                        changesAt(
                            start,
                        ).run { submitGrantApprover(carol, author.actor, OPEN).also { approveChange(it, bob.actor, 1, OPEN) } }
                    applyDue(first, 1, OPEN, applierAt(start))
                    val later = changesAt(start.plus(Duration.ofDays(2)))
                    val id = later.submitGrantApprover(dave, author.actor, Grants(10, Duration.ofDays(1)))
                    later.approveChange(id, bob.actor, 1, OPEN)

                    shouldThrow<ApproverCooldown> { later.approveChange(id, carol.actor, 1, Grants(10, MONTH)) }.earliest shouldBe
                        start.plus(MONTH)

                    changes.change(id).shouldNotBeNull().run {
                        status shouldBe "PENDING"
                        approvals.map { it.operatorId } shouldContainExactly listOf(bob)
                    }
                    isApprover(dave) shouldBe false
                }
            }

            test("the cooldown counts neither a grant of the break-glass nor one that never applied") {
                Board().run {
                    val author = active("ada")
                    val (carol, dave, erin) = listOf("carol", "dave", "erin").map { active(it, approver = false) }
                    val grants = Grants(10, MONTH)
                    changes.breakGlassGrantApprover(carol, CLI, requiredApprovals = 5, maxApprovers = 10)
                    changes.cancelChange(changes.submitGrantApprover(dave, author.actor, grants), author.actor)

                    changes.submitGrantApprover(erin, author.actor, grants)

                    count("operator_changes") shouldBe 2
                }
            }

            test("the cooldown counts no grant that was vetoed or failed, though both have a time they would have taken effect") {
                Board().run {
                    val (author, bob) = approvers("ada", "bob")
                    val (carol, dave, erin) = listOf("carol", "dave", "erin").map { active(it, approver = false) }
                    val grants = Grants(10, MONTH)
                    val vetoed = changes.submitGrantApprover(carol, author.actor, grants)
                    changes.approveChange(vetoed, bob.actor, 1, grants)
                    changes.vetoChange(vetoed, "not carol", author.actor)
                    val failed = changes.submitGrantApprover(dave, author.actor, grants)
                    changes.approveChange(failed, bob.actor, 1, grants)
                    removeDirectly(dave)
                    applyDue(failed, 1, grants) shouldBe ScheduledChangeOutcome.FAILED
                    changeColumn("effective_at", vetoed).shouldNotBeNull()
                    changeColumn("effective_at", failed).shouldNotBeNull()

                    val id = changes.submitGrantApprover(erin, author.actor, grants)
                    changes.approveChange(id, bob.actor, 1, grants)

                    applyDue(id, 1, grants) shouldBe ScheduledChangeOutcome.APPLIED
                    isApprover(erin) shouldBe true
                }
            }

            test("the cooldown at the last approval counts to when the grant would take effect, a delay after the approval") {
                Board().run {
                    val (author, bob) = approvers("ada", "bob")
                    val (carol, dave) = listOf("carol", "dave").map { active(it, approver = false) }
                    val start = clock.instant().plus(Duration.ofHours(1)).truncatedTo(ChronoUnit.MICROS)
                    val first =
                        changesAt(
                            start,
                        ).run { submitGrantApprover(carol, author.actor, OPEN).also { approveChange(it, bob.actor, 1, OPEN) } }
                    applyDue(first, 1, OPEN, applierAt(start)) shouldBe ScheduledChangeOutcome.APPLIED
                    val earliest = start.plus(MONTH)
                    val grants = Grants(10, MONTH)
                    val approvingAt = { hoursBefore: Long ->
                        service(
                            delay = Duration.ofHours(24),
                            clock = java.time.Clock.fixed(earliest.minusSeconds(hoursBefore * 3600), ZoneOffset.UTC),
                        )
                    }
                    val id = changesAt(start.plus(Duration.ofDays(1))).submitGrantApprover(dave, author.actor, Grants(10, Duration.ZERO))
                    approvingAt(26).approveChange(id, bob.actor, 1, grants)

                    shouldThrow<ApproverCooldown> { approvingAt(25).approveChange(id, carol.actor, 1, grants) }.earliest shouldBe earliest
                    changes.change(id).shouldNotBeNull().status shouldBe "PENDING"
                    approvingAt(23).approveChange(id, carol.actor, 1, grants)

                    changes.change(id).shouldNotBeNull().run {
                        status shouldBe "SCHEDULED"
                        effectiveAt shouldBe earliest.plus(Duration.ofHours(1))
                    }
                }
            }

            test("worker fails a grant whose target was re-enrolled, removed or made an approver meanwhile, and a stale revocation") {
                Board().run {
                    val (author, approver) = approvers("ada", "bob")
                    val scheduledGrantOf = { target: UUID ->
                        changes.submitGrantApprover(target, author.actor, OPEN).also { changes.approveChange(it, approver.actor, 1, OPEN) }
                    }
                    val failure = { id: UUID ->
                        applyDue(id, 1) shouldBe ScheduledChangeOutcome.FAILED
                        changeColumn("failure", id) as String
                    }

                    val reenrolled = active("carol", approver = false)
                    val reenrolledGrant = scheduledGrantOf(reenrolled)
                    changes.breakGlassReenrol(reenrolled, CLI, requiredApprovals = 10)
                    failure(reenrolledGrant) shouldBe "Change $reenrolledGrant no longer applies: the operator is not active"

                    val removed = active("dave", approver = false)
                    val removedGrant = scheduledGrantOf(removed)
                    removeDirectly(removed)
                    failure(removedGrant) shouldBe "Change $removedGrant no longer applies: the operator is removed"

                    val flagged = active("erin", approver = false)
                    val flaggedGrant = scheduledGrantOf(flagged)
                    changes.breakGlassGrantApprover(flagged, CLI, requiredApprovals = 10)
                    failure(flaggedGrant) shouldBe "Change $flaggedGrant no longer applies: the operator is an approver already"

                    val unflagged = active("frank")
                    val revocation = changes.submitRevokeApprover(unflagged, author.actor)
                    changes.approveChange(revocation, approver.actor, 1, OPEN)
                    sql.update("UPDATE platform.operators SET approver = false, approver_since = NULL WHERE id = ?", unflagged)
                    failure(revocation) shouldBe "Change $revocation no longer applies: the operator is no approver"

                    records("operator.approver_granted").shouldBeEmpty()
                    records("operator.approver_revoked").shouldBeEmpty()
                    isApprover(reenrolled) shouldBe false
                }
            }

            test(
                "a grant counts its approvers once it holds the lock of the break-glass, so it waits for an approver the break-glass adds",
            ) {
                Board().run {
                    val (author, bob) = approvers("ada", "bob")
                    val target = active("carol", approver = false)
                    val newcomer = active("dave", approver = false)
                    val id = changes.submitGrantApprover(target, author.actor, OPEN)
                    changes.approveChange(id, bob.actor, 1, OPEN)

                    database.owner().connection.use { run ->
                        run.autoCommit = false
                        run.prepareStatement("SELECT pg_advisory_xact_lock(?)").use {
                            it.setLong(1, BREAK_GLASS_LOCK)
                            it.execute()
                        }
                        val apply = CompletableFuture.supplyAsync { applyDue(id, 1) }
                        val waited = sql.awaitLockWaits { apply.isDone }
                        run
                            .prepareStatement(
                                "UPDATE platform.operators SET approver = true, approver_since = sessions_valid_after WHERE id = ?",
                            ).use {
                                it.setObject(1, newcomer)
                                it.executeUpdate()
                            }
                        run.commit()

                        apply.get(WAIT_SECONDS, TimeUnit.SECONDS) shouldBe ScheduledChangeOutcome.FAILED
                        waited shouldBe true
                    }
                    changeColumn("failure", id) shouldBe "Change $id holds 1 of the 2 approvals it needs"
                    isApprover(target) shouldBe false
                }
            }

            test("a re-enrolment mails a link only to an address still in a corporate domain") {
                Board().run {
                    val (author, approver) = approvers("ada", "bob")
                    val target = active("carol")
                    val corporate = changesAllowing("corp.example")

                    shouldThrow<OperatorEmailDomainRefused> { corporate.submitReenrol(target, author.actor) }
                    val id = changes.submitReenrol(target, author.actor)
                    shouldThrow<OperatorEmailDomainRefused> { corporate.approveChange(id, approver.actor, 1, OPEN) }
                    changes.approveChange(id, approver.actor, 1, OPEN)
                    applyDue(id, 1, by = applierAllowing("corp.example")) shouldBe ScheduledChangeOutcome.FAILED
                    shouldThrow<OperatorEmailDomainRefused> { corporate.breakGlassReenrol(target, CLI, requiredApprovals = 10) }

                    changeColumn("failure", id) shouldBe "An operator's email must be in one of the corporate domains"
                    status(target) shouldBe "ACTIVE"
                    passkeys(target) shouldBe 1
                    events().shouldBeEmpty()
                }
            }

            test(
                "a grant whose target left, was re-enrolled or became an approver meanwhile is stale, as a revocation of one who lost the flag",
            ) {
                Board().run {
                    val (author, approver) = approvers("ada", "bob")
                    val (carol, dave, erin) = listOf("carol", "dave", "erin").map { active(it, approver = false) }

                    val left = changes.submitGrantApprover(erin, author.actor, OPEN)
                    removeDirectly(erin)
                    shouldThrow<StaleOperatorChange> { changes.approveChange(left, approver.actor, 1) }.message shouldContain "removed"
                    changes.cancelChange(left, author.actor)

                    val reinvited = changes.submitGrantApprover(dave, author.actor, OPEN)
                    sql.update(
                        "UPDATE platform.operators SET status = 'INVITED', invited_until = ? WHERE id = ?",
                        Timestamp.from(clock.instant().plus(INVITATION)),
                        dave,
                    )
                    shouldThrow<StaleOperatorChange> { changes.approveChange(reinvited, approver.actor, 1) }.message shouldContain
                        "not active"
                    changes.cancelChange(reinvited, author.actor)

                    val frank = active("frank")
                    val revocation = changes.submitRevokeApprover(frank, author.actor)
                    sql.update("UPDATE platform.operators SET approver = false, approver_since = NULL WHERE id = ?", frank)
                    shouldThrow<StaleOperatorChange> { changes.approveChange(revocation, approver.actor, 1) }.message shouldContain
                        "no approver"

                    val granted = changes.submitGrantApprover(carol, author.actor, OPEN)
                    changes.breakGlassGrantApprover(carol, CLI, requiredApprovals = 5, maxApprovers = 10)
                    shouldThrow<StaleOperatorChange> { changes.approveChange(granted, approver.actor, 1) }.message shouldContain
                        "an approver already"
                    records("operator.approver_granted").shouldBeEmpty()
                    records("operator.approver_revoked").shouldBeEmpty()
                }
            }
        }

        context("rejecting and cancelling") {
            test("a rejection keeps the reason in the change, not in the record, and frees the target") {
                Board().run {
                    val (author, approver) = approvers("ada", "bob")
                    val target = active("carol")
                    val id = changes.submitRemove(target, author.actor)

                    changes.rejectChange(id, "keep carol", approver.actor, IP)

                    changes.change(id).shouldNotBeNull().run {
                        status shouldBe "REJECTED"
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
                    changes.submitRemove(target, author.actor).shouldNotBeNull()
                }
            }

            test("a rejection is refused to the author and the target") {
                Board().run {
                    val author = active("ada")
                    val target = active("carol")
                    val id = changes.submitRemove(target, author.actor)

                    shouldThrow<ForbiddenOperatorChange> { changes.rejectChange(id, "no", author.actor) }
                    shouldThrow<ForbiddenOperatorChange> { changes.rejectChange(id, "no", target.actor) }
                    changes.change(id).shouldNotBeNull().status shouldBe "PENDING"
                }
            }

            test("only the author cancels, and a decided change stays as it is") {
                Board().run {
                    val (author, other) = approvers("ada", "bob")
                    val id = changes.submitAdd("Grace", "grace@ops.test", author.actor)

                    shouldThrow<ForbiddenOperatorChange> { changes.cancelChange(id, other.actor) }
                    changes.cancelChange(id, author.actor, IP)
                    shouldThrow<ForbiddenOperatorChange> { changes.approveChange(id, other.actor, 1) }

                    changes.change(id).shouldNotBeNull().status shouldBe "CANCELLED"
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
                    changes.submitAdd("Grace", "grace@ops.test", author.actor).shouldNotBeNull()
                }
            }
        }

        context("vetoing") {
            test("any active operator but the target vetoes a scheduled change, the reason kept in the change alone") {
                Board().run {
                    val (author, approver) = approvers("ada", "bob")
                    val other = active("carol", approver = false)
                    val targets = listOf("dave", "erin", "frank").map { active(it, approver = false) }
                    val ids = targets.map { changes.submitRemove(it, author.actor) }
                    ids.forEach { changes.approveChange(it, approver.actor, 1, OPEN) }
                    val before = clock.instant().truncatedTo(ChronoUnit.MICROS)

                    ids.zip(listOf(author, approver, other)).forEach { (id, by) -> changes.vetoChange(id, " not now ", by.actor, IP) }

                    ids.zip(listOf(author, approver, other)).forEach { (id, by) ->
                        changes.change(id).shouldNotBeNull().run {
                            status shouldBe "VETOED"
                            vetoedBy shouldBe by
                            (vetoedAt.shouldNotBeNull() >= before) shouldBe true
                            vetoReason shouldBe "not now"
                            decidedBy shouldBe approver
                            effectiveAt.shouldNotBeNull()
                        }
                        changeColumn("version", id) shouldBe 2L
                    }
                    records("operator_change.vetoed") shouldContainExactly
                        ids.zip(listOf(author, approver, other)).map { (id, by) ->
                            AuditRecord(by.actor, "operator_change.vetoed", AuditTarget.operatorChange(id), IP, mapOf("kind" to "REMOVE"))
                        }
                    targets.forEach { status(it) shouldBe "ACTIVE" }
                }
            }

            test("a vetoed change stays as it is: worker skips it and nobody approves, rejects or cancels it") {
                Board().run {
                    val (author, approver, other) = approvers("ada", "bob", "carol")
                    val target = active("dave")
                    val id = changes.submitReenrol(target, author.actor)
                    changes.approveChange(id, approver.actor, 1, OPEN)
                    val version = scheduledVersion(id).shouldNotBeNull()
                    changes.vetoChange(id, "not now", other.actor)

                    applier.applyScheduled(id, version) shouldBe ScheduledChangeOutcome.SKIPPED
                    applier.applyScheduled(id, version + 1) shouldBe ScheduledChangeOutcome.SKIPPED
                    shouldThrow<ForbiddenOperatorChange> { changes.approveChange(id, other.actor, 1, OPEN) }
                    shouldThrow<ForbiddenOperatorChange> { changes.rejectChange(id, "no", other.actor) }
                    shouldThrow<ForbiddenOperatorChange> { changes.cancelChange(id, author.actor) }

                    changes.change(id).shouldNotBeNull().status shouldBe "VETOED"
                    passkeys(target) shouldBe 1
                    records("operator.reenrolled").shouldBeEmpty()
                    records("operator_change.applied").shouldBeEmpty()
                    events().shouldBeEmpty()
                }
            }

            test("is refused to the target, a name of the CLI, an invited, removed or unknown operator") {
                Board().run {
                    val (author, approver) = approvers("ada", "bob")
                    val target = active("carol")
                    val id = changes.submitRemove(target, author.actor)
                    changes.approveChange(id, approver.actor, 1, OPEN)
                    val invited = invited("dave")
                    val removed = active("erin").also(::removeDirectly)

                    shouldThrow<ForbiddenOperatorChange> { changes.vetoChange(id, "keep me", target.actor) }.message shouldBe
                        "The target of change $id cannot veto it"
                    listOf(CLI, invited.actor, removed.actor, UUID.randomUUID().actor).forEach { actor ->
                        shouldThrow<ForbiddenOperatorChange> { changes.vetoChange(id, "no", actor) }.message shouldBe
                            "Only an active operator acts on operator changes"
                    }

                    changes.change(id).shouldNotBeNull().status shouldBe "SCHEDULED"
                    changeColumn("version", id) shouldBe 1L
                    records("operator_change.vetoed").shouldBeEmpty()
                }
            }

            test("is a conflict unless the change is scheduled: pending, applied, failed, rejected or vetoed already") {
                Board().run {
                    val (author, approver, other) = approvers("ada", "bob", "carol")
                    val pending = changes.submitRemove(active("dave"), author.actor)
                    val applied = changes.submitRemove(active("erin"), author.actor).also { changes.approveChange(it, approver.actor, 1) }
                    val failed =
                        active("frank").let { target ->
                            changes.submitRemove(target, author.actor).also {
                                changes.approveChange(it, approver.actor, 1, OPEN)
                                removeDirectly(target)
                                applyDue(it, 1) shouldBe ScheduledChangeOutcome.FAILED
                            }
                        }
                    val rejected = changes.submitRemove(active("grace"), author.actor).also { changes.rejectChange(it, "no", other.actor) }
                    val vetoed =
                        changes.submitRemove(active("heidi"), author.actor).also {
                            changes.approveChange(it, approver.actor, 1, OPEN)
                            changes.vetoChange(it, "no", other.actor)
                        }

                    mapOf(pending to "PENDING", applied to "APPROVED", failed to "FAILED", rejected to "REJECTED", vetoed to "VETOED")
                        .forEach { (id, status) ->
                            shouldThrow<OperatorChangeNotScheduled> { changes.vetoChange(id, "no", author.actor) }.message shouldBe
                                "Change $id is $status, not scheduled"
                            changes.change(id).shouldNotBeNull().status shouldBe status
                        }
                    shouldThrow<OperatorChangeNotFound> { changes.vetoChange(UUID.randomUUID(), "no", author.actor) }
                    records("operator_change.vetoed") shouldHaveSize 1
                }
            }

            test("needs a reason of 1 to 500 characters, and writes nothing without one") {
                Board().run {
                    val (author, approver) = approvers("ada", "bob")
                    val id = changes.submitRemove(active("carol"), author.actor)
                    changes.approveChange(id, approver.actor, 1, OPEN)

                    listOf("", "   ", "x".repeat(501)).forEach { reason ->
                        shouldThrow<InvalidOperatorChange> { changes.vetoChange(id, reason, author.actor) }
                    }
                    changes.change(id).shouldNotBeNull().status shouldBe "SCHEDULED"
                    records("operator_change.vetoed").shouldBeEmpty()

                    changes.vetoChange(id, "x".repeat(500), author.actor)
                    changes.change(id).shouldNotBeNull().vetoReason shouldBe "x".repeat(500)
                }
            }

            test("is allowed past the change's time while worker has not applied it") {
                Board().run {
                    val (author, approver) = approvers("ada", "bob")
                    val target = active("carol")
                    val (ops, _) = delayed(Duration.ofHours(24))
                    val id = ops.submitRemove(target, author.actor)
                    ops.approveChange(id, approver.actor, 1, OPEN)
                    clock.offset = Duration.ofDays(3)

                    ops.vetoChange(id, "the outbox gave up", author.actor)

                    changes.change(id).shouldNotBeNull().status shouldBe "VETOED"
                    status(target) shouldBe "ACTIVE"
                }
            }

            test("frees the target, the email and display name of an addition and the place of a grant") {
                Board().run {
                    val (author, approver) = approvers("ada", "bob")
                    val target = active("carol", approver = false)
                    val add = changes.submitAdd("Grace", "grace@ops.test", author.actor)
                    val remove = changes.submitRemove(target, author.actor)
                    val grant = changes.submitGrantApprover(active("dave", approver = false), author.actor, OPEN)
                    listOf(add, remove, grant).forEach { changes.approveChange(it, approver.actor, 1, OPEN) }
                    shouldThrow<OperatorNameTaken> { changes.submitAdd("Grace", "other@ops.test", author.actor) }
                    shouldThrow<PendingOperatorChangeExists> { changes.submitGrantApprover(target, author.actor, OPEN) }
                    shouldThrow<PendingApproverGrantExists> {
                        changes.submitGrantApprover(active("erin", approver = false), author.actor, OPEN)
                    }

                    listOf(add, remove, grant).forEach { changes.vetoChange(it, "not now", author.actor) }

                    changes.submitAdd("Grace", "grace@ops.test", author.actor).shouldNotBeNull()
                    changes.submitGrantApprover(target, author.actor, OPEN).shouldNotBeNull()
                }
            }

            test("a veto that waits for an apply finds the change applied and is refused") {
                Board().run {
                    val (author, approver) = approvers("ada", "bob")
                    val target = active("carol")
                    val id = changes.submitRemove(target, author.actor)
                    changes.approveChange(id, approver.actor, 1, OPEN)
                    val version = scheduledVersion(id).shouldNotBeNull()

                    val (outcome, veto) =
                        database.owner().connection.use { holder ->
                            holder.autoCommit = false
                            holder.prepareStatement("SELECT id FROM platform.operators WHERE id = ? FOR SHARE").use {
                                it.setObject(1, target)
                                it.executeQuery().close()
                            }
                            val apply = CompletableFuture.supplyAsync { applier.applyScheduled(id, version) }
                            sql.awaitLockWaits(1) shouldBe true
                            val veto = CompletableFuture.supplyAsync { runCatching { changes.vetoChange(id, "not now", author.actor) } }
                            sql.awaitLockWaits(2) shouldBe true
                            holder.commit()
                            apply.get(WAIT_SECONDS, TimeUnit.SECONDS) to veto.get(WAIT_SECONDS, TimeUnit.SECONDS)
                        }

                    outcome shouldBe ScheduledChangeOutcome.APPLIED
                    veto.exceptionOrNull().shouldBeInstanceOf<OperatorChangeNotScheduled>()
                    status(target) shouldBe "REMOVED"
                    changes.change(id).shouldNotBeNull().run {
                        status shouldBe "APPROVED"
                        vetoedBy.shouldBeNull()
                    }
                    records("operator_change.vetoed").shouldBeEmpty()
                }
            }

            test("an apply that waits for a veto finds the change vetoed and does nothing") {
                Board().run {
                    val (author, approver) = approvers("ada", "bob")
                    val target = active("carol")
                    val id = changes.submitRemove(target, author.actor)
                    changes.approveChange(id, approver.actor, 1, OPEN)
                    val version = scheduledVersion(id).shouldNotBeNull()
                    var applying: CompletableFuture<ScheduledChangeOutcome>? = null
                    audit.onChange = {
                        audit.onChange = {}
                        applying = CompletableFuture.supplyAsync { applier.applyScheduled(id, version) }
                        sql.awaitLockWaits(1) shouldBe true
                    }

                    changes.vetoChange(id, "not now", author.actor)

                    applying.shouldNotBeNull().get(WAIT_SECONDS, TimeUnit.SECONDS) shouldBe ScheduledChangeOutcome.SKIPPED
                    status(target) shouldBe "ACTIVE"
                    changes.change(id).shouldNotBeNull().status shouldBe "VETOED"
                    records("operator.removed").shouldBeEmpty()
                    records("operator_change.applied").shouldBeEmpty()
                    records("operator_change.failed").shouldBeEmpty()
                }
            }

            test("the target is refused before it waits for an apply that holds the change and waits for the target") {
                Board().run {
                    val (author, approver) = approvers("ada", "bob")
                    val target = active("carol")
                    val id = changes.submitRemove(target, author.actor)
                    changes.approveChange(id, approver.actor, 1, OPEN)
                    val version = scheduledVersion(id).shouldNotBeNull()

                    val outcome =
                        transaction
                            .execute { dsl ->
                                Operators().share(dsl, target)
                                val apply = CompletableFuture.supplyAsync { applier.applyScheduled(id, version) }
                                sql.awaitLockWaits(1) shouldBe true
                                shouldThrow<ForbiddenOperatorChange> { changes.vetoChange(id, "keep me", target.actor) }
                                apply
                            }.get(WAIT_SECONDS, TimeUnit.SECONDS)

                    outcome shouldBe ScheduledChangeOutcome.APPLIED
                    status(target) shouldBe "REMOVED"
                }
            }
        }

        context("alerts") {
            val day = Duration.ofHours(24)

            test("a schedule and an apply each publish one alert in their transaction, naming the target and never an address") {
                Board().run {
                    val (author, approver) = approvers("ada", "bob")
                    val (ops, worker) = delayed(day)
                    val id = ops.submitAdd("Grace", "grace@ops.test", author.actor)
                    alerts().shouldBeEmpty()

                    ops.approveChange(id, approver.actor, 1, OPEN)

                    val effectiveAt =
                        ops
                            .change(id)
                            .shouldNotBeNull()
                            .effectiveAt
                            .shouldNotBeNull()
                    alerts().single().run {
                        get("aggregate_type") shouldBe OperatorEvents.CHANGE_AGGREGATE
                        get("aggregate_id") shouldBe id
                        get("tenant_id").shouldBeNull()
                        get("fact") shouldBe "SCHEDULED"
                        get("id") shouldBe id
                        get("kind") shouldBe "ADD"
                        get("target") shouldBe "Grace"
                        get("author") shouldBe "$author"
                        get("by") shouldBe "$approver"
                        Instant.parse(get("effective_at") as String) shouldBe effectiveAt
                    }

                    clock.offset = day
                    applyDue(id, 1, by = worker) shouldBe ScheduledChangeOutcome.APPLIED

                    alerts().map { it["fact"] } shouldContainExactly listOf("SCHEDULED", "APPLIED")
                    alerts().last().run {
                        get("id") shouldBe id
                        get("target") shouldBe "Grace"
                        get("by").shouldBeNull()
                    }
                    alerts().forEach { (it["payload"] as String) shouldNotContain "@" }
                }
            }

            test("a veto and a failed apply each publish one alert, and the target of a re-enrolment or removal is named") {
                Board().run {
                    val (author, first, second) = approvers("ada", "bob", "carol")
                    val vetoed = changes.submitRemove(active("dave", approver = false), author.actor)
                    changes.approveChange(vetoed, first.actor, 1, OPEN)
                    changes.vetoChange(vetoed, "not now", second.actor)
                    val failing = changes.submitReenrol(active("erin", approver = false), author.actor)
                    changes.approveChange(failing, first.actor, 2, OPEN)
                    changes.approveChange(failing, second.actor, 2, OPEN)
                    sql.update("UPDATE platform.operators SET approver = false, approver_since = NULL WHERE id = ?", first)

                    applyDue(failing, 2) shouldBe ScheduledChangeOutcome.FAILED

                    alerts().map { listOf(it["fact"], it["id"], it["kind"], it["target"], it["by"]) } shouldContainExactly
                        listOf(
                            listOf("SCHEDULED", vetoed, "REMOVE", "dave", "$first"),
                            listOf("VETOED", vetoed, "REMOVE", "dave", "$second"),
                            listOf("SCHEDULED", failing, "REENROL", "erin", "$second"),
                            listOf("FAILED", failing, "REENROL", "erin", null),
                        )
                }
            }

            test("a grant and a revocation of the flag alert as every other change") {
                Board().run {
                    val (author, approver) = approvers("ada", "bob")
                    val granted = active("carol", approver = false)
                    val grant = changes.submitGrantApprover(granted, author.actor, OPEN)
                    changes.approveChange(grant, approver.actor, 1)
                    val revoke = changes.submitRevokeApprover(granted, author.actor)
                    changes.approveChange(revoke, approver.actor, 1)

                    alerts().map { listOf(it["fact"], it["kind"], it["target"]) } shouldContainExactly
                        listOf(
                            listOf("SCHEDULED", "GRANT_APPROVER", "carol"),
                            listOf("APPLIED", "GRANT_APPROVER", "carol"),
                            listOf("SCHEDULED", "REVOKE_APPROVER", "carol"),
                            listOf("APPLIED", "REVOKE_APPROVER", "carol"),
                        )
                }
            }

            test("submitting, a first approval, a rejection, a cancellation and every refused step but the break-glass publish none") {
                Board().run {
                    val (author, first, second) = approvers("ada", "bob", "carol")
                    val rejected = changes.submitRemove(active("dave", approver = false), author.actor)
                    changes.approveChange(rejected, first.actor, 2, OPEN)
                    changes.rejectChange(rejected, "no", second.actor)
                    val cancelled = changes.submitAdd("Grace", "grace@ops.test", author.actor)
                    changes.cancelChange(cancelled, author.actor)
                    val stale = changes.submitAdd("Heidi", "heidi@ops.test", author.actor)
                    changes.breakGlassAdd("Heidi", "heidi2@ops.test", CLI, requiredApprovals = 10)
                    shouldThrow<StaleOperatorChange> { changes.approveChange(stale, first.actor, 1, OPEN) }
                    shouldThrow<OperatorChangeNotScheduled> { changes.vetoChange(stale, "no", first.actor) }
                    shouldThrow<BreakGlassNotNeeded> { changes.breakGlassAdd("Ivan", "ivan@ops.test", CLI, requiredApprovals = 1) }

                    alerts().map { it["fact"] } shouldContainExactly listOf("BREAK_GLASS", "BREAK_GLASS_REFUSED")
                }
            }

            test("every refused break-glass run publishes one alert from a transaction of its own, which outlives the refused one") {
                Board().run {
                    val (ada, bob, carol) = approvers("ada", "bob", "carol")
                    val unknown = UUID.randomUUID()

                    shouldThrow<BreakGlassNotNeeded> { changes.breakGlassAdd("Dave", "dave@ops.test", CLI, requiredApprovals = 1) }
                    shouldThrow<OperatorEmailDomainRefused> { changes.breakGlassAdd("Dave", "dave@other.test", CLI, requiredApprovals = 5) }
                    shouldThrow<BreakGlassNotNeeded> { changes.breakGlassReenrol(bob, CLI, requiredApprovals = 1) }
                    shouldThrow<OperatorNotFound> { changes.breakGlassReenrol(unknown, CLI, requiredApprovals = 5) }
                    shouldThrow<ForbiddenOperatorChange> { transaction.execute { changes.breakGlassGrantApprover(carol, CLI, 5) } }

                    val alerts = alerts()
                    alerts.map { listOf(it["aggregate_type"], it["fact"], it["kind"], it["target"]) } shouldContainExactly
                        listOf(
                            listOf(OperatorEvents.AGGREGATE, "BREAK_GLASS_REFUSED", "ADD", null),
                            listOf(OperatorEvents.AGGREGATE, "BREAK_GLASS_REFUSED", "ADD", null),
                            listOf(OperatorEvents.AGGREGATE, "BREAK_GLASS_REFUSED", "REENROL", "bob"),
                            listOf(OperatorEvents.AGGREGATE, "BREAK_GLASS_REFUSED", "REENROL", null),
                            listOf(OperatorEvents.AGGREGATE, "BREAK_GLASS_REFUSED", "GRANT_APPROVER", "carol"),
                        )
                    alerts.map { it["id"] }.drop(2) shouldContainExactly listOf(bob, unknown, carol)
                    alerts.take(2).forEach { it["aggregate_id"] shouldBe it["id"] }
                    alerts.forEach {
                        it["author"] shouldBe CLI.name
                        it["by"] shouldBe CLI.name
                        (it["payload"] as String) shouldNotContain "dave"
                    }
                    count("operators") shouldBe 3
                    status(ada) shouldBe "ACTIVE"
                    status(bob) shouldBe "ACTIVE"
                    audit.changes.filter { it.action.startsWith("operator.break_glass") }.shouldBeEmpty()
                }
            }

            test("every break-glass run publishes one alert from its own transaction, naming the CLI run") {
                Board().run {
                    val added = changes.breakGlassAdd("Ada", "ada@ops.test", CLI, requiredApprovals = 1)
                    changes.breakGlassReenrol(added, CLI, requiredApprovals = 1)
                    changes.breakGlassGrantApprover(added, CLI, requiredApprovals = 1, maxApprovers = 5)

                    alerts().map {
                        listOf(
                            it["aggregate_type"],
                            it["aggregate_id"],
                            it["fact"],
                            it["id"],
                            it["kind"],
                            it["target"],
                        )
                    } shouldContainExactly
                        listOf(
                            listOf(OperatorEvents.AGGREGATE, added, "BREAK_GLASS", added, "ADD", "Ada"),
                            listOf(OperatorEvents.AGGREGATE, added, "BREAK_GLASS", added, "REENROL", "Ada"),
                            listOf(OperatorEvents.AGGREGATE, added, "BREAK_GLASS", added, "GRANT_APPROVER", "Ada"),
                        )
                    alerts().forEach {
                        it["author"] shouldBe CLI.name
                        it["by"] shouldBe CLI.name
                        it["effective_at"].shouldBeNull()
                        it["tenant_id"].shouldBeNull()
                        (it["payload"] as String) shouldNotContain "ada@ops.test"
                    }
                }
            }
        }

        context("listing") {
            test("lists the newest first, by status") {
                Board().run {
                    val author = active("ada")
                    val first = changes.submitAdd("Grace", "grace@ops.test", author.actor)
                    clock.offset = Duration.ofSeconds(1)
                    val second = changes.submitAdd("Hedy", "hedy@ops.test", author.actor)
                    changes.cancelChange(first, author.actor)

                    changes.changes(null).map { it.id } shouldContainExactly listOf(second, first)
                    changes.changes("PENDING").map { it.id } shouldContainExactly listOf(second)
                    changes.changes("CANCELLED").map { it.id } shouldContainExactly listOf(first)
                    changes.change(UUID.randomUUID()).shouldBeNull()
                }
            }

            test("never leaves out a pending change, however many decided ones came after it") {
                Board().run {
                    val author = active("ada")
                    val pending = changes.submitAdd("Grace", "grace@ops.test", author.actor)
                    val start = clock.instant()
                    repeat(101) { decidedChange(author, start.plusSeconds(it + 1L)) }

                    changes.changes(null).run {
                        size shouldBe 101
                        last().id shouldBe pending
                    }
                    changes.changes("PENDING").map { it.id } shouldContainExactly listOf(pending)
                    changes.changes("CANCELLED") shouldHaveSize 100
                }
            }

            test("refuses an unknown status") {
                Board().run {
                    shouldThrow<InvalidOperatorChange> { changes.changes("pending") }.message shouldBe "No change status 'pending'"
                }
            }
        }

        context("break-glass add") {
            test("invites the operator, names the CLI run and records it") {
                Board().run {
                    val id = changes.breakGlassAdd(" Ada ", "Ada@Ops.test", CLI, requiredApprovals = 1, IP)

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

                    changes.breakGlassAdd("carol", "carol@ops.test", CLI, requiredApprovals = 2)

                    shouldThrow<BreakGlassNotNeeded> {
                        changes.breakGlassAdd(
                            "dave",
                            "dave@ops.test",
                            CLI,
                            requiredApprovals = 2,
                        )
                    }.message shouldBe
                        "3 operators can already log in or enrol, enough for 2 approvals: submit an operator change in ops instead"
                    changes.breakGlassAdd("dave", "dave@ops.test", CLI, requiredApprovals = 3).shouldNotBeNull()
                }
            }

            test("expired invitations do not block it") {
                Board().run {
                    changes.breakGlassAdd("ada", "ada@ops.test", CLI, requiredApprovals = 1)
                    changes.breakGlassAdd("bob", "bob@ops.test", CLI, requiredApprovals = 1)
                    shouldThrow<BreakGlassNotNeeded> { changes.breakGlassAdd("carol", "carol@ops.test", CLI, requiredApprovals = 1) }
                    clock.offset = INVITATION

                    changes.breakGlassAdd("carol", "carol@ops.test", CLI, requiredApprovals = 1).shouldNotBeNull()
                }
            }

            test("is refused for a name an operator holds, and a removed one frees it") {
                Board().run {
                    removeDirectly(invited("bob"))
                    invited("ada")

                    shouldThrow<OperatorNameTaken> { changes.breakGlassAdd("Other", "ADA@ops.test", CLI, requiredApprovals = 5) }
                    changes.breakGlassAdd("bob", "bob@ops.test", CLI, requiredApprovals = 5).shouldNotBeNull()
                }
            }

            test("is refused for an address outside the corporate domains, and writes nothing") {
                Board().run {
                    val corporate = changesAllowing("corp.example")

                    listOf("ada@ops.test", "ada@sub.corp.example").forEach { email ->
                        shouldThrow<OperatorEmailDomainRefused> { corporate.breakGlassAdd("ada", email, CLI, requiredApprovals = 1) }
                    }

                    count("operators") shouldBe 0
                    events().shouldBeEmpty()
                    audit.changes.shouldBeEmpty()
                    corporate.breakGlassAdd("ada", "Ada@CORP.example", CLI, requiredApprovals = 1).shouldNotBeNull()
                }
            }

            test("checks the name") {
                Board().run {
                    shouldThrow<InvalidOperator> { changes.breakGlassAdd("ada", "no address", CLI, requiredApprovals = 1) }
                }
            }

            test("an approved addition waits for a run in progress, so of the two the later one counts the other") {
                Board().run {
                    val (author, approver) = approvers("ada", "bob")
                    val id = changes.submitAdd("Grace", "grace@ops.test", author.actor)

                    database.owner().connection.use { run ->
                        run.autoCommit = false
                        run.prepareStatement("SELECT pg_advisory_xact_lock(?)").use {
                            it.setLong(1, BREAK_GLASS_LOCK)
                            it.execute()
                        }
                        val approval = CompletableFuture.supplyAsync { changes.approveChange(id, approver.actor, requiredApprovals = 1) }
                        val waited = sql.awaitLockWaits { approval.isDone }
                        run.commit()
                        approval.get(WAIT_SECONDS, TimeUnit.SECONDS)

                        waited shouldBe true
                    }
                    operatorByEmail("grace@ops.test")["status"] shouldBe "INVITED"
                }
            }

            test("two concurrent runs at the boundary: one passes") {
                Board().run {
                    active("ada")
                    holdUntilBothRecorded()

                    val outcomes =
                        race(
                            { changes.breakGlassAdd("bob", "bob@ops.test", CLI, requiredApprovals = 1) },
                            { changes.breakGlassAdd("carol", "carol@ops.test", CLI, requiredApprovals = 1) },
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

                    changes.breakGlassReenrol(id, CLI, requiredApprovals = 2, IP)

                    status(id) shouldBe "INVITED"
                    passkeys(id) shouldBe 0
                    ops.sessionValid(id, before) shouldBe false
                    events().single()["aggregate_id"] shouldBe id
                    records("operator.break_glass_reenrolled") shouldContainExactly
                        listOf(AuditRecord(CLI, "operator.break_glass_reenrolled", AuditTarget.operator(id), IP))
                }
            }

            test("is allowed while fewer than N+1 operators other than the target are active, live invitations aside") {
                Board().run {
                    val ada = active("ada")
                    invited("bob")
                    invited("carol")

                    changes.breakGlassReenrol(ada, CLI, requiredApprovals = 1)
                    val (dave, erin) = approvers("dave", "erin", "frank")

                    shouldThrow<BreakGlassNotNeeded> { changes.breakGlassReenrol(dave, CLI, requiredApprovals = 1) }.message shouldBe
                        "2 operators can already log in or enrol, enough for 1 approvals: submit an operator change in ops instead"
                    changes.breakGlassReenrol(erin, CLI, requiredApprovals = 2)
                }
            }

            test("rebuilds a quorum of N+1 when one of them lost every passkey, where no operator change could") {
                Board().run {
                    val (ada, bob) = approvers("ada", "bob")
                    val before = clock.instant()
                    clock.offset = Duration.ofMinutes(1)
                    shouldThrow<ForbiddenOperatorChange> { changes.approveChange(changes.submitReenrol(bob, ada.actor), bob.actor, 1) }
                    clock.offset = Duration.ofMinutes(2)

                    changes.breakGlassReenrol(bob, CLI, requiredApprovals = 1)

                    status(bob) shouldBe "INVITED"
                    passkeys(bob) shouldBe 0
                    activate(bob)
                    ops.sessionValid(bob, before) shouldBe false
                    ops.sessionValid(bob, timestamp("sessions_valid_after", bob)!!.plusNanos(1_000)) shouldBe true
                }
            }

            test("waits for a login that holds a passkey, and the session of that login ends too") {
                Board().run {
                    val target = active("ada")

                    val loggedInAt = loginDuring(target) { changes.breakGlassReenrol(target, CLI, requiredApprovals = 1) }

                    passkeys(target) shouldBe 0
                    activate(target)
                    ops.sessionValid(target, loggedInAt) shouldBe false
                }
            }

            test("waits for the apply of an addition approved by its target instead of deadlocking with it") {
                Board().run {
                    val (author, approver) = approvers("ada", "bob")
                    val id = changes.submitAdd("Grace", "grace@ops.test", author.actor)
                    changes.approveChange(id, approver.actor, 1, OPEN)
                    val paused = ClockPausedUntilLockWait(clock, sql)
                    val applying = service(workerTransaction, clock = paused)
                    val version = scheduledVersion(id).shouldNotBeNull()

                    val apply = CompletableFuture.supplyAsync { applying.applyScheduled(id, version) }
                    paused.reached.await(WAIT_SECONDS, TimeUnit.SECONDS) shouldBe true
                    changes.breakGlassReenrol(approver, CLI, requiredApprovals = 1)

                    apply.get(WAIT_SECONDS, TimeUnit.SECONDS) shouldBe ScheduledChangeOutcome.APPLIED
                    paused.waited shouldBe true
                    operatorByEmail("grace@ops.test")["status"] shouldBe "INVITED"
                    status(approver) shouldBe "INVITED"
                }
            }

            test("renews an expired invitation only where a new one would fit") {
                Board().run {
                    val expired = invited("ada", invitedFor = Duration.ofMinutes(1))
                    val expiredToo = invited("bob", invitedFor = Duration.ofMinutes(1))
                    clock.offset = Duration.ofMinutes(2)

                    changes.breakGlassReenrol(expired, CLI, requiredApprovals = 1)
                    status(expired) shouldBe "INVITED"
                    timestamp("invited_until", expired).shouldNotBeNull() shouldBe
                        timestamp("sessions_valid_after", expired)!!.plus(INVITATION)
                    worker.issueEnrolment(expired).shouldNotBeNull()
                    invited("carol")

                    shouldThrow<BreakGlassNotNeeded> { changes.breakGlassReenrol(expiredToo, CLI, requiredApprovals = 1) }
                }
            }

            test("renews a live invitation while fewer than N+1 are active, spending the links already mailed") {
                Board().run {
                    val live = invited("ada")
                    invited("bob")
                    val mailed = worker.issueEnrolment(live).shouldNotBeNull()

                    changes.breakGlassReenrol(live, CLI, requiredApprovals = 1)

                    enrolments(live) shouldBe 0
                    shouldThrow<EnrolmentNotValid> { ops.enrolmentOptions(mailed.token) }
                }
            }

            test("is refused for a removed or unknown operator") {
                Board().run {
                    val removed = invited("ada").also(::removeDirectly)

                    shouldThrow<ForbiddenOperatorChange> { changes.breakGlassReenrol(removed, CLI, requiredApprovals = 1) }
                    shouldThrow<OperatorNotFound> { changes.breakGlassReenrol(UUID.randomUUID(), CLI, requiredApprovals = 1) }
                    records("operator.break_glass_reenrolled").shouldBeEmpty()
                }
            }
        }

        context("break-glass approver") {
            test("makes an active or invited operator an approver from now on and records it") {
                Board().run {
                    val active = active("ada", approver = false)
                    val invited = invited("bob")
                    clock.offset = Duration.ofMinutes(1)

                    changes.breakGlassGrantApprover(active, CLI, requiredApprovals = 1, maxApprovers = 5, IP)
                    changes.breakGlassGrantApprover(invited, CLI, requiredApprovals = 1, maxApprovers = 5)

                    approverSince(active).shouldNotBeNull().isAfter(timestamp("sessions_valid_after", active)) shouldBe true
                    ops.operators().filter { it.approver }.map { it.id } shouldContainExactly listOf(active, invited)
                    ops.countsApproval("$active", clock.instant().plusSeconds(1)) shouldBe true
                    ops.countsApproval("$active", clock.instant().minusSeconds(30)) shouldBe false
                    status(invited) shouldBe "INVITED"
                    records("operator.break_glass_approver_granted") shouldContainExactly
                        listOf(
                            AuditRecord(CLI, "operator.break_glass_approver_granted", AuditTarget.operator(active), IP),
                            AuditRecord(CLI, "operator.break_glass_approver_granted", AuditTarget.operator(invited), null),
                        )
                    events().shouldBeEmpty()
                }
            }

            test("is allowed while fewer than N+1 approvers are active or invited, then points to an operator change") {
                Board().run {
                    approvers("ada", "bob")
                    val carol = active("carol", approver = false)
                    val dave = active("dave", approver = false)

                    changes.breakGlassGrantApprover(carol, CLI, requiredApprovals = 2, maxApprovers = 5)

                    shouldThrow<BreakGlassNotNeeded> {
                        changes.breakGlassGrantApprover(dave, CLI, requiredApprovals = 2, maxApprovers = 5)
                    }.message shouldBe
                        "3 approvers can already log in or enrol, enough for 2 approvals: submit an operator change in ops instead"
                    changes.breakGlassGrantApprover(dave, CLI, requiredApprovals = 3, maxApprovers = 5)
                    records("operator.break_glass_approver_granted") shouldHaveSize 2
                }
            }

            test("counts neither an approver whose invitation expired nor an operator who is no approver") {
                Board().run {
                    val expired = invited("ada", invitedFor = Duration.ofMinutes(1)).also(::makeApprover)
                    active("bob", approver = false)
                    active("carol", approver = false)
                    val target = active("dave", approver = false)
                    clock.offset = Duration.ofMinutes(2)

                    changes.breakGlassGrantApprover(target, CLI, requiredApprovals = 1, maxApprovers = 5)

                    approverSince(target).shouldNotBeNull()
                    approverSince(expired).shouldNotBeNull()
                }
            }

            test("never goes past the cap, which counts an approver whose invitation expired") {
                Board().run {
                    val expired = invited("ada", invitedFor = Duration.ofMinutes(1)).also(::makeApprover)
                    invited("dave", invitedFor = Duration.ofMinutes(1)).also(::makeApprover)
                    val bob = active("bob")
                    val target = active("carol", approver = false)
                    clock.offset = Duration.ofMinutes(2)

                    shouldThrow<ApproverCapReached> {
                        changes.breakGlassGrantApprover(target, CLI, requiredApprovals = 2, maxApprovers = 3)
                    }.message shouldBe "3 operators are approvers already, as many as idp.ops.max-approvers allows"

                    approverSince(target).shouldBeNull()
                    records("operator.break_glass_approver_granted").shouldBeEmpty()
                    removeDirectly(expired)
                    changes.breakGlassGrantApprover(target, CLI, requiredApprovals = 2, maxApprovers = 3)
                    approverSince(target).shouldNotBeNull()
                    approverSince(bob).shouldNotBeNull()
                }
            }

            test("is refused for an approver, a removed or an unknown operator") {
                Board().run {
                    val approver = active("ada")
                    val removed = invited("bob").also(::removeDirectly)
                    val target = active("carol", approver = false)

                    shouldThrow<ForbiddenOperatorChange> {
                        changes.breakGlassGrantApprover(approver, CLI, requiredApprovals = 5, maxApprovers = 10)
                    }.message shouldBe "Operator $approver is an approver already"
                    shouldThrow<ForbiddenOperatorChange> {
                        changes.breakGlassGrantApprover(removed, CLI, requiredApprovals = 5, maxApprovers = 10)
                    }
                    shouldThrow<OperatorNotFound> {
                        changes.breakGlassGrantApprover(UUID.randomUUID(), CLI, requiredApprovals = 5, maxApprovers = 10)
                    }
                    approverSince(target).shouldBeNull()
                    records("operator.break_glass_approver_granted").shouldBeEmpty()
                }
            }

            test("holds the target's row before the advisory lock, so it waits for an approval the target's row is shared by") {
                Board().run {
                    val target = active("ada", approver = false)

                    database.owner().connection.use { held ->
                        held.autoCommit = false
                        held.prepareStatement("SELECT id FROM platform.operators WHERE id = ? FOR SHARE").use {
                            it.setObject(1, target)
                            it.executeQuery().close()
                        }
                        val grant =
                            CompletableFuture.runAsync {
                                changes.breakGlassGrantApprover(target, CLI, requiredApprovals = 1, maxApprovers = 5)
                            }
                        val waited = sql.awaitLockWaits { grant.isDone }
                        val lockFree =
                            sql.queryForObject("SELECT pg_try_advisory_xact_lock(?)", Boolean::class.java, BREAK_GLASS_LOCK)!!
                        held.commit()
                        grant.get(WAIT_SECONDS, TimeUnit.SECONDS)

                        waited shouldBe true
                        lockFree shouldBe true
                    }
                    approverSince(target).shouldNotBeNull()
                }
            }

            test("two concurrent runs at the boundary: one passes") {
                Board().run {
                    active("ada")
                    val bob = active("bob", approver = false)
                    val carol = active("carol", approver = false)
                    holdUntilBothRecorded()

                    val outcomes =
                        race(
                            { changes.breakGlassGrantApprover(bob, CLI, requiredApprovals = 1, maxApprovers = 5) },
                            { changes.breakGlassGrantApprover(carol, CLI, requiredApprovals = 1, maxApprovers = 5) },
                        )

                    outcomes.count { it.isSuccess } shouldBe 1
                    outcomes.mapNotNull { it.exceptionOrNull() }.single().shouldBeInstanceOf<BreakGlassNotNeeded>()
                    records("operator.break_glass_approver_granted") shouldHaveSize 1
                }
            }
        }
    })
