package idp.sharedkernel.approval

import idp.sharedkernel.domain.Conflict
import idp.sharedkernel.domain.DomainRuleViolation
import java.time.Duration
import java.time.Instant
import java.util.UUID

private const val MAX_REASON_LENGTH = 500

class InvalidChange(
    message: String,
) : DomainRuleViolation(message)

class ForbiddenChange(
    message: String,
) : DomainRuleViolation(message)

/** A change whose time came but whose `worker` cannot apply it yet, so the event comes back later. */
class ChangeNotDue(
    id: UUID,
    effectiveAt: Instant,
) : Conflict("Change $id takes effect at $effectiveAt")

/** Only a scheduled change is vetoed: a pending one is rejected or cancelled, and a decided one is over. */
class ChangeNotScheduled(
    id: UUID,
    status: ChangeStatus,
) : Conflict("Change $id is $status, not scheduled")

/** At the time of the apply, too few of the change's approvals still count. */
class TooFewApprovals(
    id: UUID,
    counted: Int,
    required: Int,
) : Conflict("Change $id holds $counted of the $required approvals it needs")

/**
 * `APPROVED` means the change took effect. `SCHEDULED` waits for its time, `VETOED` was stopped by an operator meanwhile, `FAILED` found
 * at that time that it no longer applies.
 */
enum class ChangeStatus {
    PENDING,
    SCHEDULED,
    APPROVED,
    REJECTED,
    CANCELLED,
    VETOED,
    FAILED,
}

/** Whether an approval added or renewed its row, and whether the change is now scheduled. */
enum class ApprovalOutcome(
    val added: Boolean,
    val schedules: Boolean,
) {
    ADDED(added = true, schedules = false),
    ADDED_AND_SCHEDULES(added = true, schedules = true),

    /** Lowering the required number left a change with enough approvals, which nothing else would schedule. */
    REPEAT_SCHEDULES(added = false, schedules = true),
}

data class ChangeApproval(
    val operatorId: UUID,
    val approvedAt: Instant,
)

/** Where a change stands. A new one is pending. */
data class ChangeProgress(
    val status: ChangeStatus = ChangeStatus.PENDING,
    val approvals: List<ChangeApproval> = emptyList(),
    val decidedBy: UUID? = null,
    val decidedAt: Instant? = null,
    val reason: String? = null,
    val effectiveAt: Instant? = null,
    val failure: String? = null,
    val vetoedBy: UUID? = null,
    val vetoedAt: Instant? = null,
    val vetoReason: String? = null,
)

/**
 * Something that takes effect only after approvals by operators other than its author, and a delay in which any operator may stop it.
 * [targetOperatorId] is the operator it is about, if any, who has no say in it. Every name is an operator id. Nobody edits a change, so
 * what it asks for never changes. The tenant requests of `tenancy` have rules of their own: two of their three kinds know no delay, and
 * the CLI, which is no operator, submits them too.
 */
abstract class DelayedChange(
    val id: UUID,
    val author: UUID,
    val targetOperatorId: UUID?,
    val createdAt: Instant,
    val version: Long,
    progress: ChangeProgress,
) {
    var status = progress.status
        private set
    var decidedBy = progress.decidedBy
        private set
    var decidedAt = progress.decidedAt
        private set
    var reason = progress.reason
        private set
    var effectiveAt = progress.effectiveAt
        private set
    var failure = progress.failure
        private set
    var vetoedBy = progress.vetoedBy
        private set
    var vetoedAt = progress.vetoedAt
        private set
    var vetoReason = progress.vetoReason
        private set
    private val approved = progress.approvals.toMutableList()
    val approvals: List<ChangeApproval> get() = approved.toList()

    /**
     * A change that holds [required] approvals with this one is scheduled to take effect after [delay], with this approver as the
     * one who decided it. Only an approval for which [counts] holds is one of them, so the caller can void the approvals of an
     * operator re-enrolled or removed since. An approver whose earlier approval went void approves again, and the new approval takes
     * the place of the old one, last. A repeated approval is refused unless the change already holds enough.
     */
    fun approve(
        operatorId: UUID,
        required: Int,
        now: Instant,
        delay: Duration,
        counts: (ChangeApproval) -> Boolean,
    ): ApprovalOutcome {
        require(required >= 1) { "A change needs at least one approval" }
        ensureDecidable(operatorId, "approve")
        val earlier = approved.find { it.operatorId == operatorId }
        val repeated = earlier != null && counts(earlier)
        if (!repeated) {
            approved.remove(earlier)
            approved += ChangeApproval(operatorId, now)
        }
        val counted = counted { it.operatorId == operatorId || counts(it) }
        if (repeated && counted < required) throw ForbiddenChange("$operatorId already approved change $id")
        if (counted < required) return ApprovalOutcome.ADDED
        decide(ChangeStatus.SCHEDULED, operatorId, now)
        effectiveAt = now.plus(delay)
        return if (repeated) ApprovalOutcome.REPEAT_SCHEDULES else ApprovalOutcome.ADDED_AND_SCHEDULES
    }

    /** Refuses until [effectiveAt], so nothing applies a change before its time, whatever delivers it early. */
    fun ensureDue(now: Instant) {
        ensureScheduled()
        val at = checkNotNull(effectiveAt)
        if (now < at) throw ChangeNotDue(id, at)
    }

    /** The change took effect. Who decided it and when stays as the last approval left it. */
    fun applied() {
        ensureScheduled()
        status = ChangeStatus.APPROVED
    }

    /** The change no longer applies at its time, for the reason [why], which `ops` shows beside it. */
    fun fail(why: String) {
        ensureScheduled()
        status = ChangeStatus.FAILED
        failure = why
    }

    /**
     * Any operator but the target stops a scheduled change before it applies, the author and its approvers included, and the change is
     * final: its author submits it again. The target may not, or it would keep its own removal off forever. Who decided it and when
     * stays as the last approval left it.
     */
    fun veto(
        operatorId: UUID,
        reason: String,
        now: Instant,
    ) {
        if (operatorId == targetOperatorId) throw ForbiddenChange("The target of change $id cannot veto it")
        ensureScheduled()
        val trimmed = validReason(reason)
        status = ChangeStatus.VETOED
        vetoedBy = operatorId
        vetoedAt = now
        vetoReason = trimmed
    }

    fun counted(counts: (ChangeApproval) -> Boolean): Int = approved.count(counts)

    /** The target may not reject either: it could otherwise keep its own removal off forever. */
    fun reject(
        operatorId: UUID,
        reason: String,
        now: Instant,
    ) {
        ensureDecidable(operatorId, "reject")
        val trimmed = validReason(reason)
        decide(ChangeStatus.REJECTED, operatorId, now)
        this.reason = trimmed
    }

    fun cancel(
        operatorId: UUID,
        now: Instant,
    ) {
        ensurePending()
        if (operatorId != author) throw ForbiddenChange("Only the author cancels change $id")
        decide(ChangeStatus.CANCELLED, operatorId, now)
    }

    private fun validReason(reason: String): String {
        val trimmed = reason.trim()
        if (trimmed.isEmpty() || trimmed.length > MAX_REASON_LENGTH) {
            throw InvalidChange("A reason needs 1 to $MAX_REASON_LENGTH characters")
        }
        return trimmed
    }

    private fun ensureDecidable(
        operatorId: UUID,
        action: String,
    ) {
        ensurePending()
        if (operatorId == author) throw ForbiddenChange("The author of change $id cannot $action it")
        if (operatorId == targetOperatorId) throw ForbiddenChange("The target of change $id cannot $action it")
    }

    private fun ensureScheduled() {
        if (status != ChangeStatus.SCHEDULED) throw ChangeNotScheduled(id, status)
    }

    private fun ensurePending() {
        if (status != ChangeStatus.PENDING) throw ForbiddenChange("Change $id is already $status")
    }

    private fun decide(
        status: ChangeStatus,
        operatorId: UUID,
        now: Instant,
    ) {
        this.status = status
        decidedBy = operatorId
        decidedAt = now
    }
}
