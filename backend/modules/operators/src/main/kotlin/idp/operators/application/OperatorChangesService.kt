package idp.operators.application

import idp.operators.adapters.persistence.OperatorChanges
import idp.operators.adapters.persistence.OperatorEnrolments
import idp.operators.adapters.persistence.OperatorPasskeys
import idp.operators.adapters.persistence.Operators
import idp.operators.domain.AddedVia
import idp.operators.domain.ChangeApproval
import idp.operators.domain.ForbiddenOperatorChange
import idp.operators.domain.InvalidOperatorChange
import idp.operators.domain.Operator
import idp.operators.domain.OperatorChange
import idp.operators.domain.OperatorChangeKind
import idp.operators.domain.OperatorChangeStatus
import idp.operators.domain.OperatorNameTaken
import idp.operators.domain.OperatorStatus
import idp.operators.domain.PendingOperatorChangeExists
import idp.operators.domain.StaleOperatorChange
import idp.sharedkernel.audit.Actor
import idp.sharedkernel.audit.AuditLog
import idp.sharedkernel.audit.AuditRecord
import idp.sharedkernel.audit.AuditTarget
import idp.sharedkernel.domain.Conflict
import idp.sharedkernel.domain.DomainRuleViolation
import idp.sharedkernel.domain.NotFound
import idp.sharedkernel.outbox.NewEvent
import idp.sharedkernel.outbox.OutboxPublisher
import idp.sharedkernel.tenant.PlatformTransaction
import org.jooq.DSLContext
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.UUID

private const val ADDED = "operator.added"
private const val REENROLLED = "operator.reenrolled"
private const val REMOVED = "operator.removed"
private const val BREAK_GLASS_ADDED = "operator.break_glass_added"
private const val BREAK_GLASS_REENROLLED = "operator.break_glass_reenrolled"
private const val BREAK_GLASS_APPROVER_GRANTED = "operator.break_glass_approver_granted"
private const val CHANGE_SUBMITTED = "operator_change.submitted"
private const val CHANGE_APPROVED = "operator_change.approved"
private const val CHANGE_REJECTED = "operator_change.rejected"
private const val CHANGE_CANCELLED = "operator_change.cancelled"
private const val CHANGE_APPLIED = "operator_change.applied"
private const val KIND = "kind"
private val INVITATION: Duration = Duration.ofHours(72)

class OperatorChangeNotFound(
    id: UUID,
) : NotFound("No operator change $id")

/** The break-glass only rebuilds a quorum. Past it, operators approve whoever comes next. */
class BreakGlassNotNeeded(
    count: Int,
    required: Int,
    holders: String = "operators",
) : DomainRuleViolation(
        "$count $holders can already log in or enrol, enough for $required approvals: submit an operator change in ops instead",
    )

/** Every approver who is not removed counts, an invited one too, since it approves once it enrols. */
class ApproverCapReached(
    max: Int,
) : Conflict("$max operators are approvers already, as many as idp.ops.max-approvers allows")

data class OperatorChangeApprovalView(
    val operatorId: UUID,
    val approvedAt: Instant,
)

/** The address is shown in full, so approvers see where the enrolment link of an added operator goes. */
class OperatorChangeView(
    val id: UUID,
    val kind: String,
    val status: String,
    val author: UUID,
    val targetOperatorId: UUID?,
    val displayName: String?,
    val email: String?,
    val approvals: List<OperatorChangeApprovalView>,
    val decidedBy: UUID?,
    val decidedAt: Instant?,
    val reason: String?,
    val createdAt: Instant,
)

/**
 * Who is an operator changes by an operator change, approved by active approvers other than its author and its target, or by the
 * break-glass of the CLI while too few operators or approvers can log in to approve anything. Adding or re-enrolling an operator opens an
 * invitation and asks `worker` to mail the link.
 */
class OperatorChangesService(
    private val transaction: PlatformTransaction,
    private val audit: AuditLog,
    private val outbox: OutboxPublisher,
    private val emailDomains: OperatorEmailDomains,
    private val clock: Clock = Clock.systemUTC(),
) {
    private val operators = Operators()
    private val passkeys = OperatorPasskeys()
    private val enrolments = OperatorEnrolments()
    private val changes = OperatorChanges()

    fun submitAdd(
        displayName: String,
        email: String,
        actor: Actor.Operator,
        ip: String? = null,
    ): UUID =
        transaction.execute { dsl ->
            val change = OperatorChange.add(actingOperator(dsl, actor), displayName, email, clock.stored())
            emailDomains.ensureAllows(checkNotNull(change.email))
            if (operators.holdsName(dsl, checkNotNull(change.email), checkNotNull(change.displayName))) throw OperatorNameTaken()
            submit(dsl, change, ip)
        }

    fun submitReenrol(
        operatorId: UUID,
        actor: Actor.Operator,
        ip: String? = null,
    ): UUID =
        transaction.execute { dsl ->
            val author = actingOperator(dsl, actor)
            targetable(dsl, operatorId, lock = false)
            submit(dsl, OperatorChange.reenrol(author, operatorId, clock.stored()), ip)
        }

    fun submitRemove(
        operatorId: UUID,
        actor: Actor.Operator,
        ip: String? = null,
    ): UUID =
        transaction.execute { dsl ->
            val author = actingOperator(dsl, actor)
            targetable(dsl, operatorId, lock = false)
            submit(dsl, OperatorChange.remove(author, operatorId, clock.stored()), ip)
        }

    /**
     * The [requiredApprovals]-th approval applies the change in the same transaction, so a change never holds enough approvals without
     * its effect. Only an active approver approves. An approval counts only while its operator is an active approver and made it after
     * `sessions_valid_after` and `approver_since`, so one made before a re-enrolment, a removal, a removed passkey or a lost flag stays
     * void, even once the operator enrols again, and that operator may approve anew. Each approval moves the version, so of two
     * operators approving at once one fails and tries again. The approver's row is held before the approval reads the clock, and a
     * re-enrolment or removal reads it only once it holds the target's row, so an approval is always older than the end of sessions
     * that voids it.
     */
    fun approveChange(
        id: UUID,
        actor: Actor.Operator,
        requiredApprovals: Int,
        ip: String? = null,
    ) {
        transaction.execute { dsl ->
            val approver = approvingOperator(dsl, actor, id, ip)
            val change = findChange(dsl, id)
            val approvers = operators.findAll(dsl, change.approvals.map { it.operatorId })
            val counts = { approval: ChangeApproval -> approvers[approval.operatorId]?.countsApprovalAt(approval.approvedAt) == true }
            val outcome = change.approve(approver, requiredApprovals, clock.stored(), counts)
            if (outcome.added) changes.addApproval(dsl, change) else changes.saveDecision(dsl, change)
            val details =
                mapOf(
                    KIND to change.kind.name,
                    "approvals" to change.counted { it.operatorId == approver || counts(it) }.toString(),
                    "required" to requiredApprovals.toString(),
                )
            audit.recordChange(AuditRecord(actorOf(approver), CHANGE_APPROVED, AuditTarget.operatorChange(change.id), ip, details))
            if (outcome.applies) apply(dsl, change, approver, ip)
        }
    }

    /** The reason stays in the change: the journal must not carry what an operator wrote about a colleague. */
    fun rejectChange(
        id: UUID,
        reason: String,
        actor: Actor.Operator,
        ip: String? = null,
    ) = decide(id, actor, ip, CHANGE_REJECTED) { operatorId, now -> reject(operatorId, reason, now) }

    fun cancelChange(
        id: UUID,
        actor: Actor.Operator,
        ip: String? = null,
    ) = decide(id, actor, ip, CHANGE_CANCELLED) { operatorId, now -> cancel(operatorId, now) }

    fun change(id: UUID): OperatorChangeView? = transaction.execute { dsl -> changes.find(dsl, id) }?.view()

    /** The newest first, up to the cap of the list, which never leaves out a pending change. */
    fun changes(status: String?): List<OperatorChangeView> {
        val wanted =
            status?.let { name ->
                OperatorChangeStatus.entries.find { it.name == name } ?: throw InvalidOperatorChange("No change status '$name'")
            }
        return transaction.execute { dsl -> changes.list(dsl, wanted) }.map { it.view() }
    }

    /**
     * The CLI's way to the first operators, and back in when too few can log in: allowed while fewer than [requiredApprovals] + 1
     * operators are active or hold a live invitation, so an expired invitation does not stand in the way. [actor] is the CLI run.
     */
    fun breakGlassAdd(
        displayName: String,
        email: String,
        actor: Actor.Operator,
        requiredApprovals: Int,
        ip: String? = null,
    ): UUID =
        transaction.execute { dsl ->
            emailDomains.ensureAllows(email)
            operators.lockBreakGlass(dsl)
            val now = clock.stored()
            val operator = Operator.invited(displayName, email, actor.name, AddedVia.BREAK_GLASS, now, now.plus(INVITATION))
            ensureBreakGlassNeeded(operators.countActive(dsl) + operators.countLiveInvitations(dsl, now), requiredApprovals)
            if (!operators.add(dsl, operator)) throw OperatorNameTaken()
            publishEnrolment(dsl, operator.id, operator.version)
            audit.recordChange(AuditRecord(actor, BREAK_GLASS_ADDED, AuditTarget.operator(operator.id), ip))
            operator.id
        }

    /**
     * For an operator who lost every passkey, or whose invitation expired: allowed while fewer than [requiredApprovals] + 1 operators
     * other than the target are active, so exactly while no operator change could re-enrol it. The target is left out because losing
     * every passkey leaves an operator active. It adds no name, so an expired invitation it renews must also fit where [breakGlassAdd]
     * would fit a new one. It holds the target's row before the advisory lock, in the order of an approved `ADD`, which holds its
     * approver's row first: the other way round, re-enrolling that approver would deadlock with it.
     */
    fun breakGlassReenrol(
        operatorId: UUID,
        actor: Actor.Operator,
        requiredApprovals: Int,
        ip: String? = null,
    ) {
        transaction.execute { dsl ->
            val target = targetable(dsl, operatorId)
            operators.lockBreakGlass(dsl)
            val now = clock.stored()
            val others = operators.countActive(dsl) - if (target.status == OperatorStatus.ACTIVE) 1 else 0
            ensureBreakGlassNeeded(others, requiredApprovals)
            if (target.status == OperatorStatus.INVITED && !target.hasLiveInvitation(now)) {
                ensureBreakGlassNeeded(others + operators.countLiveInvitations(dsl, now), requiredApprovals)
            }
            reenrol(dsl, target.id)
            audit.recordChange(AuditRecord(actor, BREAK_GLASS_REENROLLED, AuditTarget.operator(target.id), ip))
        }
    }

    /**
     * The CLI's way back to approvers once too few remain to approve a new one: allowed while fewer than [requiredApprovals] + 1
     * approvers are active or hold a live invitation, and never past [maxApprovers]. The target is active or invited and not an
     * approver yet. Its row is held before the advisory lock, in the order of [breakGlassReenrol].
     */
    fun breakGlassGrantApprover(
        operatorId: UUID,
        actor: Actor.Operator,
        requiredApprovals: Int,
        maxApprovers: Int,
        ip: String? = null,
    ) {
        transaction.execute { dsl ->
            val target = targetable(dsl, operatorId)
            if (target.approver) throw ForbiddenOperatorChange("Operator $operatorId is an approver already")
            operators.lockBreakGlass(dsl)
            val now = clock.stored()
            ensureBreakGlassNeeded(operators.countLiveApprovers(dsl, now), requiredApprovals, holders = "approvers")
            if (operators.countApprovers(dsl) >= maxApprovers) throw ApproverCapReached(maxApprovers)
            operators.grantApprover(dsl, target.id, now)
            audit.recordChange(AuditRecord(actor, BREAK_GLASS_APPROVER_GRANTED, AuditTarget.operator(target.id), ip))
        }
    }

    /**
     * Only an operator who can log in submits, approves, rejects or cancels, so a name of the CLI never counts as one. Its row stays
     * held, so it is still active when the transaction commits.
     */
    private fun actingOperator(
        dsl: DSLContext,
        actor: Actor.Operator,
    ): UUID = acting(dsl, actor).id

    /**
     * As [actingOperator], for an approval of change [id]: the operator must be an approver too, and its held row keeps the flag until
     * the commit. A refusal is recorded in a transaction of its own.
     */
    private fun approvingOperator(
        dsl: DSLContext,
        actor: Actor.Operator,
        id: UUID,
        ip: String?,
    ): UUID {
        val operator = acting(dsl, actor)
        if (!operator.approver) {
            audit.recordDenial(AuditRecord(actorOf(operator.id), APPROVER_REQUIRED, AuditTarget.operatorChange(id), ip))
            throw ApproverRequired()
        }
        return operator.id
    }

    private fun acting(
        dsl: DSLContext,
        actor: Actor.Operator,
    ): Operator {
        val id = runCatching { UUID.fromString(actor.name) }.getOrNull()
        val operator = id?.let { operators.share(dsl, it) }
        if (operator?.status != OperatorStatus.ACTIVE) throw ForbiddenOperatorChange("Only an active operator acts on operator changes")
        return operator
    }

    private fun findChange(
        dsl: DSLContext,
        id: UUID,
    ): OperatorChange = changes.find(dsl, id) ?: throw OperatorChangeNotFound(id)

    /** A removed operator comes back only as a new one, by an added name. */
    private fun targetable(
        dsl: DSLContext,
        operatorId: UUID,
        lock: Boolean = true,
    ): Operator {
        val found = if (lock) operators.lock(dsl, operatorId) else operators.find(dsl, operatorId)
        val operator = found ?: throw OperatorNotFound(operatorId)
        if (operator.status == OperatorStatus.REMOVED) throw ForbiddenOperatorChange("Operator $operatorId is removed")
        return operator
    }

    /** The partial unique indexes keep one pending change per target, and one per address and display name of an added operator. */
    private fun submit(
        dsl: DSLContext,
        change: OperatorChange,
        ip: String?,
    ): UUID {
        if (!changes.add(dsl, change)) {
            throw change.targetOperatorId?.let(::PendingOperatorChangeExists) ?: OperatorNameTaken()
        }
        val details = mapOf(KIND to change.kind.name) + targetDetails(change)
        audit.recordChange(AuditRecord(actorOf(change.author), CHANGE_SUBMITTED, AuditTarget.operatorChange(change.id), ip, details))
        return change.id
    }

    private fun decide(
        id: UUID,
        actor: Actor.Operator,
        ip: String?,
        action: String,
        decision: OperatorChange.(UUID, Instant) -> Unit,
    ) {
        transaction.execute { dsl ->
            val operatorId = actingOperator(dsl, actor)
            val change = findChange(dsl, id).apply { decision(operatorId, clock.stored()) }
            changes.saveDecision(dsl, change)
            val details = mapOf(KIND to change.kind.name)
            audit.recordChange(AuditRecord(actorOf(operatorId), action, AuditTarget.operatorChange(change.id), ip, details))
        }
    }

    /** What the approvers saw is checked again, since anything may have moved while the change waited. */
    private fun apply(
        dsl: DSLContext,
        change: OperatorChange,
        approver: UUID,
        ip: String?,
    ) {
        val origin = mapOf("change_id" to change.id.toString(), "author" to change.author.toString())
        val (operatorId, action) =
            when (change.kind) {
                OperatorChangeKind.ADD -> {
                    emailDomains.ensureAllows(checkNotNull(change.email))
                    operators.lockBreakGlass(dsl)
                    val now = clock.stored()
                    val operator =
                        Operator.invited(
                            checkNotNull(change.displayName),
                            checkNotNull(change.email),
                            change.author.toString(),
                            AddedVia.REQUEST,
                            now,
                            now.plus(INVITATION),
                        )
                    if (!operators.add(dsl, operator)) throw StaleOperatorChange(change.id, "an operator holds the email or display name")
                    publishEnrolment(dsl, operator.id, operator.version)
                    operator.id to ADDED
                }
                OperatorChangeKind.REENROL -> stillTargetable(dsl, change).also { reenrol(dsl, it) } to REENROLLED
                OperatorChangeKind.REMOVE -> {
                    val target = stillTargetable(dsl, change)
                    passkeys.deleteOf(dsl, target)
                    enrolments.deleteOf(dsl, target)
                    operators.remove(dsl, target, clock.stored())
                    target to REMOVED
                }
            }
        audit.recordChange(AuditRecord(actorOf(approver), action, AuditTarget.operator(operatorId), ip, origin))
        val details = mapOf(KIND to change.kind.name, "operator" to operatorId.toString())
        audit.recordChange(AuditRecord(actorOf(approver), CHANGE_APPLIED, AuditTarget.operatorChange(change.id), ip, details))
    }

    private fun stillTargetable(
        dsl: DSLContext,
        change: OperatorChange,
    ): UUID {
        val target = checkNotNull(change.targetOperatorId)
        val operator = operators.lock(dsl, target)
        if (operator == null || operator.status == OperatorStatus.REMOVED) throw StaleOperatorChange(change.id, "the operator is removed")
        return target
    }

    /**
     * Back to invited with a new invitation: the passkeys, the links already mailed and every session go. The operator's row is
     * locked by then, after every approval that held it, and the clock is read only once the passkeys are gone, after any login
     * that held one of them, so the session of that login ends too.
     */
    private fun reenrol(
        dsl: DSLContext,
        operatorId: UUID,
    ) {
        passkeys.deleteOf(dsl, operatorId)
        enrolments.deleteOf(dsl, operatorId)
        val now = clock.stored()
        publishEnrolment(dsl, operatorId, operators.reinvite(dsl, operatorId, now.plus(INVITATION), now))
    }

    private fun ensureBreakGlassNeeded(
        count: Int,
        requiredApprovals: Int,
        holders: String = "operators",
    ) {
        require(requiredApprovals >= 1) { "A change needs at least one approval" }
        if (count >= requiredApprovals + 1) throw BreakGlassNotNeeded(count, requiredApprovals, holders)
    }

    /** A platform event: `ops` runs outside any tenant. */
    private fun publishEnrolment(
        dsl: DSLContext,
        operatorId: UUID,
        version: Long,
    ) {
        outbox.publish(dsl, NewEvent(OperatorEvents.AGGREGATE, operatorId, version, OperatorEvents.ENROLMENT_REQUESTED))
    }

    private fun targetDetails(change: OperatorChange) = change.targetOperatorId?.let { mapOf("operator" to it.toString()) }.orEmpty()

    private fun OperatorChange.view() =
        OperatorChangeView(
            id,
            kind.name,
            status.name,
            author,
            targetOperatorId,
            displayName,
            email,
            approvals.map { OperatorChangeApprovalView(it.operatorId, it.approvedAt) },
            decidedBy,
            decidedAt,
            reason,
            createdAt,
        )
}
