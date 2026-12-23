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
import idp.operators.domain.TooFewApprovals
import idp.sharedkernel.audit.Actor
import idp.sharedkernel.audit.AuditLog
import idp.sharedkernel.audit.AuditRecord
import idp.sharedkernel.audit.AuditTarget
import idp.sharedkernel.domain.Conflict
import idp.sharedkernel.domain.DomainRuleViolation
import idp.sharedkernel.domain.NotFound
import idp.sharedkernel.domain.isRefusal
import idp.sharedkernel.outbox.NewEvent
import idp.sharedkernel.outbox.OutboxPublisher
import idp.sharedkernel.persistence.stored
import idp.sharedkernel.tenant.PlatformTransaction
import org.jooq.DSLContext
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.UUID

private const val ADDED = "operator.added"
private const val REENROLLED = "operator.reenrolled"
private const val REMOVED = "operator.removed"
private const val APPROVER_GRANTED = "operator.approver_granted"
private const val APPROVER_REVOKED = "operator.approver_revoked"
private const val BREAK_GLASS_ADDED = "operator.break_glass_added"
private const val BREAK_GLASS_REENROLLED = "operator.break_glass_reenrolled"
private const val BREAK_GLASS_APPROVER_GRANTED = "operator.break_glass_approver_granted"
private const val CHANGE_SUBMITTED = "operator_change.submitted"
private const val CHANGE_APPROVED = "operator_change.approved"
private const val CHANGE_REJECTED = "operator_change.rejected"
private const val CHANGE_CANCELLED = "operator_change.cancelled"
private const val CHANGE_APPLIED = "operator_change.applied"
private const val CHANGE_SCHEDULED = "operator_change.scheduled"
private const val CHANGE_FAILED = "operator_change.failed"
private const val CHANGE_VETOED = "operator_change.vetoed"
private const val KIND = "kind"
private const val NAME_HELD = "an operator holds the email or display name"
private val APPLIED_BY_WORKER = mapOf("applied_by" to "worker")
private val INVITATION: Duration = Duration.ofHours(72)

class OperatorChangeNotFound(
    id: UUID,
) : NotFound("No operator change $id")

/** The break-glass only rebuilds a quorum. Past it, operators approve whoever comes next. */
class BreakGlassNotNeeded(
    message: String,
) : DomainRuleViolation(message)

/** Every approver who is not removed counts, an invited one too, since it approves once it enrols. */
class ApproverCapReached(
    max: Int,
) : Conflict("$max operators are approvers already, as many as idp.ops.max-approvers allows")

data class OperatorChangeApprovalView(
    val operatorId: UUID,
    val approvedAt: Instant,
)

/** What a run of `worker` did with a scheduled change. */
enum class ScheduledChangeOutcome {
    APPLIED,
    FAILED,

    /** The change was vetoed, already applied or failed, or moved on to another version since the event was published. */
    SKIPPED,
}

/**
 * The address is shown in full, so approvers see where the enrolment link of an added operator goes. [requiredApprovals] is how many
 * approvals the change needs now, as [OperatorChangesService.approveChange] counts them. A scheduled change takes effect at
 * [effectiveAt], a failed one says why in [failure], and a vetoed one who stopped it and why.
 */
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
    val requiredApprovals: Int,
    val effectiveAt: Instant? = null,
    val failure: String? = null,
    val vetoedBy: UUID? = null,
    val vetoedAt: Instant? = null,
    val vetoReason: String? = null,
)

/**
 * Who is an operator changes by an operator change, approved by active approvers other than its author and its target under [rules] and
 * applied by `worker` [changeDelay] after its last approval, or by the break-glass of the CLI while too few operators or approvers can
 * log in to approve anything. Adding or re-enrolling an operator opens an invitation and asks `worker` to mail the link. The caller
 * checks that an approving operator is an approver, as [OperatorsService.ensureApprover] does, in the same transaction.
 */
class OperatorChangesService(
    private val transaction: PlatformTransaction,
    private val audit: AuditLog,
    private val outbox: OutboxPublisher,
    private val emailDomains: OperatorEmailDomains,
    private val rules: ApprovalRules,
    private val changeDelay: Duration,
    private val clock: Clock = Clock.systemUTC(),
) {
    init {
        require(!changeDelay.isNegative) { "idp.ops.change-delay must not be negative, not $changeDelay" }
    }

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
            emailDomains.ensureAllows(targetable(dsl, operatorId, lock = false).email)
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
     * Only an active operator becomes an approver, while the cap leaves room for it and the last grant applied is older than the
     * cooldown. One change waits per target and one grant at a time, so a second one is refused for that before the cap, which counts
     * the waiting one.
     */
    fun submitGrantApprover(
        operatorId: UUID,
        actor: Actor.Operator,
        ip: String? = null,
    ): UUID =
        transaction.execute { dsl ->
            val author = actingOperator(dsl, actor)
            val target = targetable(dsl, operatorId, lock = false)
            if (target.status != OperatorStatus.ACTIVE) throw ForbiddenOperatorChange("Only an active operator becomes an approver")
            if (target.approver) throw ForbiddenOperatorChange("Operator $operatorId is an approver already")
            if (changes.hasPending(dsl, operatorId)) throw PendingOperatorChangeExists(operatorId)
            if (changes.countPendingGrants(dsl, except = null) > 0) throw PendingApproverGrantExists()
            val now = clock.stored()
            ensureRoomForApprover(dsl, except = null)
            ensureCooledDown(dsl, now, except = null)
            submit(dsl, OperatorChange.grantApprover(author, operatorId, now), ip)
        }

    fun submitRevokeApprover(
        operatorId: UUID,
        actor: Actor.Operator,
        ip: String? = null,
    ): UUID =
        transaction.execute { dsl ->
            val author = actingOperator(dsl, actor)
            if (!targetable(dsl, operatorId, lock = false).approver) throw ForbiddenOperatorChange("Operator $operatorId is no approver")
            submit(dsl, OperatorChange.revokeApprover(author, operatorId, clock.stored()), ip)
        }

    /**
     * The approval that reaches the required number of [rules] schedules the change for [changeDelay] later and asks `worker` to apply
     * it then, see [applyScheduled]. It is refused while the change could not apply now, so approvers learn at once what would fail at
     * its time. Only an active approver approves, as the caller checks. An approval counts only while its operator is an active
     * approver and made it after `sessions_valid_after` and `approver_since`, so one made before a re-enrolment, a removal, a
     * removed passkey or a lost flag stays void, even once the operator enrols again, and that operator may approve anew. Each approval
     * moves the version, so of two operators approving at once one fails and tries again. The approver's row is held before the
     * approval reads the clock, and a re-enrolment or removal reads it only once it holds the target's row, so an approval is always
     * older than the end of sessions that voids it. A grant of the flag needs every other active approver as they are now, and the cap
     * and the cooldown still leaving room for it.
     */
    fun approveChange(
        id: UUID,
        actor: Actor.Operator,
        ip: String? = null,
    ) {
        transaction.execute { dsl ->
            val approver = actingOperator(dsl, actor)
            val change = findChange(dsl, id)
            val required = change.requiredApprovals(rules.requiredApprovals, operators.activeApprovers(dsl))
            val approvers = operators.findAll(dsl, change.approvals.map { it.operatorId })
            val counts = { approval: ChangeApproval -> approvers[approval.operatorId]?.countsApprovalAt(approval.approvedAt) == true }
            val outcome = change.approve(approver, required, clock.stored(), changeDelay, counts)
            if (outcome.schedules) ensureApplicable(dsl, change)
            if (outcome.added) changes.addApproval(dsl, change) else changes.saveDecision(dsl, change)
            val details =
                mapOf(
                    KIND to change.kind.name,
                    "approvals" to change.counted { it.operatorId == approver || counts(it) }.toString(),
                    "required" to required.toString(),
                )
            audit.recordChange(AuditRecord(actorOf(approver), CHANGE_APPROVED, AuditTarget.operatorChange(change.id), ip, details))
            if (outcome.schedules) schedule(dsl, change, approver, ip)
        }
    }

    /**
     * Applies the change `worker` was asked to apply at [version] once its time came, under the [rules] of now: the required approvals
     * that still count, or every other active approver for a grant, counted once the lock of the break-glass is held so that no grant of
     * the break-glass slips in between, and the cap and the cooldown still leaving room for a new approver. The change's row is held
     * first, then the rows of its approvers in the order of their ids, then the target's, then the lock of the break-glass, the order of
     * the approval path and of [breakGlassReenrol]. Too few approvals, a stale target, a domain left out of the setting, the cap or the
     * cooldown fail the change for good, written in a transaction of its own and only while it is still scheduled at [version], so a
     * veto committed meanwhile wins. A change not yet due, a lost lock or any other error goes back to the outbox to be retried. An
     * event that the outbox gave up on leaves the change scheduled, holding its target and its names, until an operator vetoes it, and
     * the alarm of dead events tells whoever runs `worker`.
     */
    fun applyScheduled(
        id: UUID,
        version: Long,
    ): ScheduledChangeOutcome {
        val failure =
            try {
                return transaction.execute { dsl -> applyDue(dsl, id, version) }
            } catch (refused: RuntimeException) {
                if (!failsChange(refused)) throw refused
                refused
            }
        return transaction.execute { dsl ->
            val change = scheduledAt(dsl, id, version) ?: return@execute ScheduledChangeOutcome.SKIPPED
            val why = failure.message ?: failure::class.java.simpleName
            change.fail(why)
            changes.saveOutcome(dsl, change)
            val details = mapOf(KIND to change.kind.name, "failure" to why) + APPLIED_BY_WORKER
            audit.recordChange(AuditRecord(deciderOf(change), CHANGE_FAILED, AuditTarget.operatorChange(id), null, details))
            alert(dsl, change, OperatorAlertFact.FAILED, by = null)
            ScheduledChangeOutcome.FAILED
        }
    }

    /** The reason stays in the change: the journal must not carry what an operator wrote about a colleague. */
    fun rejectChange(
        id: UUID,
        reason: String,
        actor: Actor.Operator,
        ip: String? = null,
    ) = decide(id, actor, ip, CHANGE_REJECTED) { operatorId, now -> reject(operatorId, reason, now) }

    /**
     * Any active operator but the target stops a scheduled change, at any hour, until `worker` applies it. The change's row is held, so
     * of a veto and an apply one waits for the other and only the first wins: an apply that comes second finds the change no longer
     * scheduled at its version and does nothing, and a veto that comes second is refused. The target is refused before the row is
     * held: its session holds its own row, which an apply that holds the change waits for. The reason stays in the change, never in the
     * journal.
     */
    fun vetoChange(
        id: UUID,
        reason: String,
        actor: Actor.Operator,
        ip: String? = null,
    ) {
        transaction.execute { dsl ->
            val operatorId = actingOperator(dsl, actor)
            if (findChange(dsl, id).targetOperatorId == operatorId) throw ForbiddenOperatorChange("The target of change $id cannot veto it")
            val change = changes.lock(dsl, id) ?: throw OperatorChangeNotFound(id)
            change.veto(operatorId, reason, clock.stored())
            changes.saveVeto(dsl, change)
            val details = mapOf(KIND to change.kind.name)
            audit.recordChange(AuditRecord(actorOf(operatorId), CHANGE_VETOED, AuditTarget.operatorChange(id), ip, details))
            alert(dsl, change, OperatorAlertFact.VETOED, by = operatorId)
        }
    }

    fun cancelChange(
        id: UUID,
        actor: Actor.Operator,
        ip: String? = null,
    ) = decide(id, actor, ip, CHANGE_CANCELLED) { operatorId, now -> cancel(operatorId, now) }

    fun change(id: UUID): OperatorChangeView? = transaction.execute { dsl -> changes.find(dsl, id)?.view(operators.activeApprovers(dsl)) }

    /** The newest first, up to the cap of the list, which never leaves out a pending change. */
    fun changes(status: String?): List<OperatorChangeView> {
        val wanted =
            status?.let { name ->
                OperatorChangeStatus.entries.find { it.name == name } ?: throw InvalidOperatorChange("No change status '$name'")
            }
        return transaction.execute { dsl ->
            val approvers = operators.activeApprovers(dsl)
            changes.list(dsl, wanted).map { it.view(approvers) }
        }
    }

    /**
     * The CLI's way to the first operators, and back in when too few can log in: allowed while fewer than N + 1 operators are active or
     * hold a live invitation, so an expired invitation does not stand in the way. [actor] is the CLI run. Every run alerts, a refused
     * one too, see [alertingRefusal].
     */
    fun breakGlassAdd(
        displayName: String,
        email: String,
        actor: Actor.Operator,
        ip: String? = null,
    ): UUID =
        alertingRefusal(OperatorChangeKind.ADD, target = null, actor) {
            transaction.execute { dsl ->
                emailDomains.ensureAllows(email)
                operators.lockBreakGlass(dsl)
                val now = clock.stored()
                val operator = Operator.invited(displayName, email, actor.name, AddedVia.BREAK_GLASS, now, now.plus(INVITATION))
                ensureBreakGlassNeeded(operators.countActive(dsl) + operators.countLiveInvitations(dsl, now))
                if (!operators.add(dsl, operator)) throw OperatorNameTaken()
                publishEnrolment(dsl, operator.id, operator.version)
                audit.recordChange(AuditRecord(actor, BREAK_GLASS_ADDED, AuditTarget.operator(operator.id), ip))
                breakGlassAlert(dsl, operator, OperatorChangeKind.ADD, actor, version = operator.version)
                operator.id
            }
        }

    /**
     * For an operator who lost every passkey, or whose invitation expired: allowed while fewer than N + 1 operators
     * other than the target are active, so exactly while no operator change could re-enrol it. The target is left out because losing
     * every passkey leaves an operator active. It adds no name, so an expired invitation it renews must also fit where [breakGlassAdd]
     * would fit a new one. It holds the target's row before the advisory lock, in the order of an approved `ADD`, which holds its
     * approver's row first: the other way round, re-enrolling that approver would deadlock with it.
     */
    fun breakGlassReenrol(
        operatorId: UUID,
        actor: Actor.Operator,
        ip: String? = null,
    ) {
        alertingRefusal(OperatorChangeKind.REENROL, operatorId, actor) {
            transaction.execute { dsl ->
                val target = targetable(dsl, operatorId)
                emailDomains.ensureAllows(target.email)
                operators.lockBreakGlass(dsl)
                val now = clock.stored()
                val others = operators.countActive(dsl) - if (target.status == OperatorStatus.ACTIVE) 1 else 0
                ensureBreakGlassNeeded(others)
                if (target.status == OperatorStatus.INVITED && !target.hasLiveInvitation(now)) {
                    ensureBreakGlassNeeded(others + operators.countLiveInvitations(dsl, now))
                }
                reenrol(dsl, target.id)
                audit.recordChange(AuditRecord(actor, BREAK_GLASS_REENROLLED, AuditTarget.operator(target.id), ip))
                breakGlassAlert(dsl, target, OperatorChangeKind.REENROL, actor, version = target.version + 1)
            }
        }
    }

    /**
     * The CLI's way back to approvers once too few remain to approve a new one: allowed while fewer than N + 1 approvers are active or
     * hold a live invitation, and never past the cap. The target is active or invited and not an approver yet. Its row is held before
     * the advisory lock, in the order of [breakGlassReenrol].
     */
    fun breakGlassGrantApprover(
        operatorId: UUID,
        actor: Actor.Operator,
        ip: String? = null,
    ) {
        alertingRefusal(OperatorChangeKind.GRANT_APPROVER, operatorId, actor) {
            transaction.execute { dsl ->
                val target = targetable(dsl, operatorId)
                if (target.approver) throw ForbiddenOperatorChange("Operator $operatorId is an approver already")
                operators.lockBreakGlass(dsl)
                val now = clock.stored()
                val live = operators.countLiveApprovers(dsl, now)
                if (live >= rules.requiredApprovals + 1) {
                    throw BreakGlassNotNeeded(
                        "$live approvers can already log in or enrol, enough for ${rules.requiredApprovals} approvals: " +
                            "submit an operator change in ops instead",
                    )
                }
                if (operators.countApprovers(dsl) >= rules.maxApprovers) throw ApproverCapReached(rules.maxApprovers)
                operators.grantApprover(dsl, target.id, now)
                audit.recordChange(AuditRecord(actor, BREAK_GLASS_APPROVER_GRANTED, AuditTarget.operator(target.id), ip))
                breakGlassAlert(dsl, target, OperatorChangeKind.GRANT_APPROVER, actor, version = target.version + 1)
            }
        }
    }

    /**
     * Only an operator who can log in submits, approves, rejects, cancels or vetoes, so a name of the CLI never counts as one. Its row
     * stays held, so it is still active when the transaction commits.
     */
    private fun actingOperator(
        dsl: DSLContext,
        actor: Actor.Operator,
    ): UUID {
        val id = runCatching { UUID.fromString(actor.name) }.getOrNull()
        val operator = id?.let { operators.share(dsl, it) }
        if (operator?.status != OperatorStatus.ACTIVE) throw ForbiddenOperatorChange("Only an active operator acts on operator changes")
        return operator.id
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

    /**
     * The partial unique indexes keep one pending change per target, one per address and display name of an added operator, and one
     * grant of the flag. The change that got in the way has committed once the insert gives way, so it is read here.
     */
    private fun submit(
        dsl: DSLContext,
        change: OperatorChange,
        ip: String?,
    ): UUID {
        if (!changes.add(dsl, change)) {
            val target = change.targetOperatorId
            throw when {
                target != null && changes.hasPending(dsl, target) -> PendingOperatorChangeExists(target)
                change.kind == OperatorChangeKind.GRANT_APPROVER -> PendingApproverGrantExists()
                target != null -> PendingOperatorChangeExists(target)
                else -> OperatorNameTaken()
            }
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

    /** The audited and published side of a last approval. Nothing about the operator changes before `worker` applies it. */
    private fun schedule(
        dsl: DSLContext,
        change: OperatorChange,
        approver: UUID,
        ip: String?,
    ) {
        val effectiveAt = checkNotNull(change.effectiveAt)
        val details = mapOf(KIND to change.kind.name, "effective_at" to effectiveAt.toString())
        audit.recordChange(AuditRecord(actorOf(approver), CHANGE_SCHEDULED, AuditTarget.operatorChange(change.id), ip, details))
        val due =
            NewEvent(OperatorEvents.CHANGE_AGGREGATE, change.id, change.version + 1, OperatorEvents.CHANGE_DUE, availableAt = effectiveAt)
        outbox.publish(dsl, due)
        alert(dsl, change, OperatorAlertFact.SCHEDULED, by = approver)
    }

    /** Published in the transaction of the fact at the version it left, so the alert goes out exactly when the fact commits. */
    private fun alert(
        dsl: DSLContext,
        change: OperatorChange,
        fact: OperatorAlertFact,
        by: UUID?,
    ) {
        val target = change.displayName ?: change.targetOperatorId?.let { operators.find(dsl, it)?.displayName }
        val alert =
            OperatorAlert(fact, change.id, change.kind.name, target, change.author.toString(), by?.toString(), change.effectiveAt)
        outbox.publish(dsl, NewEvent(OperatorEvents.CHANGE_AGGREGATE, change.id, change.version + 1, OperatorEvents.ALERT, alert))
    }

    private fun breakGlassAlert(
        dsl: DSLContext,
        target: Operator,
        kind: OperatorChangeKind,
        actor: Actor.Operator,
        version: Long,
    ) {
        val alert = OperatorAlert(OperatorAlertFact.BREAK_GLASS, target.id, kind.name, target.displayName, actor.name, actor.name, null)
        outbox.publish(dsl, NewEvent(OperatorEvents.AGGREGATE, target.id, version, OperatorEvents.ALERT, alert))
    }

    /**
     * A refused run of the break-glass rolls back with its transaction, so its alert goes out from a transaction of its own: whoever
     * holds the rights to the CLI cannot probe it unseen. The display name of a refused addition is left out, since nothing checked it.
     * A failure that is no refusal, such as a lost database, alerts nobody, as the alert could not be written either.
     */
    private fun <T> alertingRefusal(
        kind: OperatorChangeKind,
        target: UUID?,
        actor: Actor.Operator,
        run: () -> T,
    ): T =
        try {
            run()
        } catch (refused: RuntimeException) {
            if (refused.isRefusal()) {
                transaction.executeSeparately { dsl ->
                    val name = target?.let { operators.find(dsl, it)?.displayName }
                    val id = target ?: UUID.randomUUID()
                    val alert = OperatorAlert(OperatorAlertFact.BREAK_GLASS_REFUSED, id, kind.name, name, actor.name, actor.name, null)
                    outbox.publish(dsl, NewEvent(OperatorEvents.AGGREGATE, id, 0, OperatorEvents.ALERT, alert))
                }
            }
            throw refused
        }

    /** What [apply] would refuse now, checked without its locks: [applyScheduled] checks it all again at the change's time. */
    private fun ensureApplicable(
        dsl: DSLContext,
        change: OperatorChange,
    ) {
        when (change.kind) {
            OperatorChangeKind.ADD -> {
                emailDomains.ensureAllows(checkNotNull(change.email))
                if (operators.holdsName(dsl, checkNotNull(change.email), checkNotNull(change.displayName))) {
                    throw StaleOperatorChange(change.id, NAME_HELD)
                }
            }
            OperatorChangeKind.REENROL -> emailDomains.ensureAllows(stillTargetable(dsl, change, lock = false).email)
            OperatorChangeKind.REMOVE -> stillTargetable(dsl, change, lock = false)
            OperatorChangeKind.GRANT_APPROVER -> {
                grantable(dsl, change, lock = false)
                ensureRoomForApprover(dsl, except = change.id)
                ensureCooledDown(dsl, checkNotNull(change.effectiveAt), except = change.id)
            }
            OperatorChangeKind.REVOKE_APPROVER -> revocable(dsl, change, lock = false)
        }
    }

    private fun applyDue(
        dsl: DSLContext,
        id: UUID,
        version: Long,
    ): ScheduledChangeOutcome {
        val change = scheduledAt(dsl, id, version) ?: return ScheduledChangeOutcome.SKIPPED
        val approvers = operators.shareAll(dsl, change.approvals.map { it.operatorId })
        change.ensureDue(clock.stored())
        val counted = change.counted { approvers[it.operatorId]?.countsApprovalAt(it.approvedAt) == true }
        val ensureApproved = {
            val required = change.requiredApprovals(rules.requiredApprovals, operators.activeApprovers(dsl))
            if (counted < required) throw TooFewApprovals(change.id, counted, required)
        }
        if (change.kind != OperatorChangeKind.GRANT_APPROVER) ensureApproved()
        apply(dsl, change, ensureApproved)
        change.applied()
        changes.saveOutcome(dsl, change)
        alert(dsl, change, OperatorAlertFact.APPLIED, by = null)
        return ScheduledChangeOutcome.APPLIED
    }

    /** The change held, while it is still scheduled at [version]: anything else means a veto or another delivery got there first. */
    private fun scheduledAt(
        dsl: DSLContext,
        id: UUID,
        version: Long,
    ): OperatorChange? = changes.lock(dsl, id)?.takeIf { it.status == OperatorChangeStatus.SCHEDULED && it.version == version }

    private fun failsChange(refused: RuntimeException): Boolean =
        refused is TooFewApprovals ||
            refused is StaleOperatorChange ||
            refused is ApproverCapReached ||
            refused is ApproverCooldown ||
            refused is OperatorEmailDomainRefused

    /** The operator journal takes no system actor, so `worker` records under the approver whose approval scheduled the change. */
    private fun deciderOf(change: OperatorChange) = actorOf(checkNotNull(change.decidedBy))

    /**
     * What the approvers saw is checked again, since anything may have moved while the change waited. A grant checks its approvals with
     * [ensureApproved] under the lock of the break-glass, any other change has checked them already.
     */
    private fun apply(
        dsl: DSLContext,
        change: OperatorChange,
        ensureApproved: () -> Unit,
    ) {
        val origin = mapOf("change_id" to change.id.toString(), "author" to change.author.toString()) + APPLIED_BY_WORKER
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
                    if (!operators.add(dsl, operator)) throw StaleOperatorChange(change.id, NAME_HELD)
                    publishEnrolment(dsl, operator.id, operator.version)
                    operator.id to ADDED
                }
                OperatorChangeKind.REENROL -> {
                    val target = stillTargetable(dsl, change)
                    emailDomains.ensureAllows(target.email)
                    reenrol(dsl, target.id)
                    target.id to REENROLLED
                }
                OperatorChangeKind.REMOVE -> {
                    val target = stillTargetable(dsl, change).id
                    passkeys.deleteOf(dsl, target)
                    enrolments.deleteOf(dsl, target)
                    operators.remove(dsl, target, clock.stored())
                    target to REMOVED
                }
                OperatorChangeKind.GRANT_APPROVER -> grantApprover(dsl, change, ensureApproved) to APPROVER_GRANTED
                OperatorChangeKind.REVOKE_APPROVER -> {
                    val target = revocable(dsl, change)
                    operators.revokeApprover(dsl, target.id)
                    target.id to APPROVER_REVOKED
                }
            }
        val decider = deciderOf(change)
        audit.recordChange(AuditRecord(decider, action, AuditTarget.operator(operatorId), null, origin))
        val details = mapOf(KIND to change.kind.name, "operator" to operatorId.toString()) + APPLIED_BY_WORKER
        audit.recordChange(AuditRecord(decider, CHANGE_APPLIED, AuditTarget.operatorChange(change.id), null, details))
    }

    private fun stillTargetable(
        dsl: DSLContext,
        change: OperatorChange,
        lock: Boolean = true,
    ): Operator {
        val target = checkNotNull(change.targetOperatorId)
        val operator = if (lock) operators.lock(dsl, target) else operators.find(dsl, target)
        if (operator == null || operator.status == OperatorStatus.REMOVED) throw StaleOperatorChange(change.id, "the operator is removed")
        return operator
    }

    private fun grantable(
        dsl: DSLContext,
        change: OperatorChange,
        lock: Boolean = true,
    ): Operator {
        val target = stillTargetable(dsl, change, lock)
        if (target.status != OperatorStatus.ACTIVE) throw StaleOperatorChange(change.id, "the operator is not active")
        if (target.approver) throw StaleOperatorChange(change.id, "the operator is an approver already")
        return target
    }

    private fun revocable(
        dsl: DSLContext,
        change: OperatorChange,
        lock: Boolean = true,
    ): Operator {
        val target = stillTargetable(dsl, change, lock)
        if (!target.approver) throw StaleOperatorChange(change.id, "the operator is no approver")
        return target
    }

    /**
     * The target's row is held before the advisory lock, in the order of [breakGlassGrantApprover], so neither the approvers that
     * [ensureApproved] waits for nor the cap miss a grant of the break-glass that commits meanwhile. `approver_since` is the moment of
     * the grant, so only approvals made after it count.
     */
    private fun grantApprover(
        dsl: DSLContext,
        change: OperatorChange,
        ensureApproved: () -> Unit,
    ): UUID {
        val target = grantable(dsl, change)
        operators.lockBreakGlass(dsl)
        ensureApproved()
        val now = clock.stored()
        ensureRoomForApprover(dsl, except = change.id)
        ensureCooledDown(dsl, now, except = change.id)
        operators.grantApprover(dsl, target.id, now)
        return target.id
    }

    /** Every approver who is not removed counts, and every grant that waits besides [except], as each would become one. */
    private fun ensureRoomForApprover(
        dsl: DSLContext,
        except: UUID?,
    ) {
        if (operators.countApprovers(dsl) + changes.countPendingGrants(dsl, except) >= rules.maxApprovers) {
            throw ApproverCapReached(rules.maxApprovers)
        }
    }

    private fun ensureCooledDown(
        dsl: DSLContext,
        now: Instant,
        except: UUID?,
    ) {
        val earliest = changes.lastGrantApplied(dsl, except)?.plus(rules.grantCooldown) ?: return
        if (now < earliest) throw ApproverCooldown(earliest)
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

    private fun ensureBreakGlassNeeded(count: Int) {
        if (count >= rules.requiredApprovals + 1) {
            throw BreakGlassNotNeeded(
                "$count operators can already log in or enrol, enough for ${rules.requiredApprovals} approvals: " +
                    "submit an operator change in ops instead",
            )
        }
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

    private fun OperatorChange.view(activeApprovers: Set<UUID>) =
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
            requiredApprovals(rules.requiredApprovals, activeApprovers),
            effectiveAt,
            failure,
            vetoedBy,
            vetoedAt,
            vetoReason,
        )
}
