package idp.operators.domain

import idp.sharedkernel.domain.Conflict
import idp.sharedkernel.domain.DomainRuleViolation
import java.time.Duration
import java.time.Instant
import java.util.UUID

private const val MAX_REASON_LENGTH = 500

class InvalidOperatorChange(
    message: String,
) : DomainRuleViolation(message)

class ForbiddenOperatorChange(
    message: String,
) : DomainRuleViolation(message)

/** An operator, or a pending change that adds one, already holds the address or the display name. */
class OperatorNameTaken : Conflict("An operator or a pending change already holds this email or display name")

class PendingOperatorChangeExists(
    operatorId: UUID,
) : Conflict("Operator $operatorId already has a pending change")

/** What the approvers saw no longer holds, so the change cannot apply. */
class StaleOperatorChange(
    id: UUID,
    why: String,
) : Conflict("Change $id no longer applies: $why")

enum class OperatorChangeKind {
    ADD,
    REENROL,
    REMOVE,
    GRANT_APPROVER,
    REVOKE_APPROVER,
}

/** A change whose time came but whose `worker` cannot apply it yet, so the event comes back later. */
class OperatorChangeNotDue(
    id: UUID,
    effectiveAt: Instant,
) : Conflict("Change $id takes effect at $effectiveAt")

/** Only a scheduled change is vetoed: a pending one is rejected or cancelled, and a decided one is over. */
class OperatorChangeNotScheduled(
    id: UUID,
    status: OperatorChangeStatus,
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
enum class OperatorChangeStatus {
    PENDING,
    SCHEDULED,
    APPROVED,
    REJECTED,
    CANCELLED,
    VETOED,
    FAILED,
}

/** Whether an approval added or renewed its row, and whether the change is now scheduled. */
internal enum class ApprovalOutcome(
    val added: Boolean,
    val schedules: Boolean,
) {
    ADDED(added = true, schedules = false),
    ADDED_AND_SCHEDULES(added = true, schedules = true),

    /** Lowering the required number left a change with enough approvals, which nothing else would schedule. */
    REPEAT_SCHEDULES(added = false, schedules = true),
}

internal data class ChangeApproval(
    val operatorId: UUID,
    val approvedAt: Instant,
)

/**
 * Changes who is an operator only after approvals by operators other than its author and its target. Every name is an operator id.
 * Nobody edits a change, so what it asks for never changes. The rules mirror the tenant requests of `tenancy` on purpose, so the two
 * contexts stay unlinked.
 */
internal class OperatorChange(
    val id: UUID,
    val kind: OperatorChangeKind,
    val targetOperatorId: UUID?,
    val displayName: String?,
    val email: String?,
    val author: UUID,
    status: OperatorChangeStatus,
    decidedBy: UUID?,
    decidedAt: Instant?,
    reason: String?,
    approvals: List<ChangeApproval>,
    val createdAt: Instant,
    val version: Long,
    effectiveAt: Instant? = null,
    failure: String? = null,
    vetoedBy: UUID? = null,
    vetoedAt: Instant? = null,
    vetoReason: String? = null,
) {
    var status = status
        private set
    var decidedBy = decidedBy
        private set
    var decidedAt = decidedAt
        private set
    var reason = reason
        private set
    var effectiveAt = effectiveAt
        private set
    var failure = failure
        private set
    var vetoedBy = vetoedBy
        private set
    var vetoedAt = vetoedAt
        private set
    var vetoReason = vetoReason
        private set
    private val approved = approvals.toMutableList()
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
        if (repeated && counted < required) throw ForbiddenOperatorChange("$operatorId already approved change $id")
        if (counted < required) return ApprovalOutcome.ADDED
        decide(OperatorChangeStatus.SCHEDULED, operatorId, now)
        effectiveAt = now.plus(delay)
        return if (repeated) ApprovalOutcome.REPEAT_SCHEDULES else ApprovalOutcome.ADDED_AND_SCHEDULES
    }

    /** Refuses until [effectiveAt], so nothing applies a change before its time, whatever delivers it early. */
    fun ensureDue(now: Instant) {
        ensureScheduled()
        val at = checkNotNull(effectiveAt)
        if (now < at) throw OperatorChangeNotDue(id, at)
    }

    /** The change took effect. Who decided it and when stays as the last approval left it. */
    fun applied() {
        ensureScheduled()
        status = OperatorChangeStatus.APPROVED
    }

    /** The change no longer applies at its time, for the reason [why], which `ops` shows beside it. */
    fun fail(why: String) {
        ensureScheduled()
        status = OperatorChangeStatus.FAILED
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
        if (operatorId == targetOperatorId) throw ForbiddenOperatorChange("The target of change $id cannot veto it")
        if (status != OperatorChangeStatus.SCHEDULED) throw OperatorChangeNotScheduled(id, status)
        val trimmed = validReason(reason)
        status = OperatorChangeStatus.VETOED
        vetoedBy = operatorId
        vetoedAt = now
        vetoReason = trimmed
    }

    fun counted(counts: (ChangeApproval) -> Boolean): Int = approved.count(counts)

    /**
     * A change needs [required] approvals, or more if [approversToAgree] says so. Taking the flag, by revoking, re-enrolling or removing,
     * needs [required] alone, or one colluding approver could keep another in place forever.
     */
    fun requiredApprovals(
        required: Int,
        activeApprovers: Collection<UUID>,
    ): Int = maxOf(required, approversToAgree(activeApprovers))

    /**
     * Whose approval a change needs whatever the setting: for a new approver every active approver but the author and the target, so
     * one who stays away blocks it and a quorum cannot fill the set with its own. For any other change nobody in particular.
     */
    fun approversToAgree(activeApprovers: Collection<UUID>): Int =
        if (kind == OperatorChangeKind.GRANT_APPROVER) activeApprovers.count { it != author && it != targetOperatorId } else 0

    /** The target may not reject either: it could otherwise keep its own removal off forever. */
    fun reject(
        operatorId: UUID,
        reason: String,
        now: Instant,
    ) {
        ensureDecidable(operatorId, "reject")
        val trimmed = validReason(reason)
        decide(OperatorChangeStatus.REJECTED, operatorId, now)
        this.reason = trimmed
    }

    fun cancel(
        operatorId: UUID,
        now: Instant,
    ) {
        ensurePending()
        if (operatorId != author) throw ForbiddenOperatorChange("Only the author cancels change $id")
        decide(OperatorChangeStatus.CANCELLED, operatorId, now)
    }

    private fun validReason(reason: String): String {
        val trimmed = reason.trim()
        if (trimmed.isEmpty() || trimmed.length > MAX_REASON_LENGTH) {
            throw InvalidOperatorChange("A reason needs 1 to $MAX_REASON_LENGTH characters")
        }
        return trimmed
    }

    private fun ensureDecidable(
        operatorId: UUID,
        action: String,
    ) {
        ensurePending()
        if (operatorId == author) throw ForbiddenOperatorChange("The author of change $id cannot $action it")
        if (operatorId == targetOperatorId) throw ForbiddenOperatorChange("The target of change $id cannot $action it")
    }

    private fun ensureScheduled() {
        if (status != OperatorChangeStatus.SCHEDULED) throw ForbiddenOperatorChange("Change $id is $status, not scheduled")
    }

    private fun ensurePending() {
        if (status != OperatorChangeStatus.PENDING) throw ForbiddenOperatorChange("Change $id is already $status")
    }

    private fun decide(
        status: OperatorChangeStatus,
        operatorId: UUID,
        now: Instant,
    ) {
        this.status = status
        decidedBy = operatorId
        decidedAt = now
    }

    companion object {
        fun add(
            author: UUID,
            displayName: String,
            email: String,
            now: Instant,
        ) = pending(OperatorChangeKind.ADD, author, null, Operator.displayName(displayName), Operator.email(email), now)

        fun reenrol(
            author: UUID,
            operatorId: UUID,
            now: Instant,
        ) = pending(OperatorChangeKind.REENROL, author, operatorId, null, null, now)

        fun remove(
            author: UUID,
            operatorId: UUID,
            now: Instant,
        ) = pending(OperatorChangeKind.REMOVE, author, operatorId, null, null, now)

        fun grantApprover(
            author: UUID,
            operatorId: UUID,
            now: Instant,
        ) = pending(OperatorChangeKind.GRANT_APPROVER, author, operatorId, null, null, now)

        fun revokeApprover(
            author: UUID,
            operatorId: UUID,
            now: Instant,
        ) = pending(OperatorChangeKind.REVOKE_APPROVER, author, operatorId, null, null, now)

        private fun pending(
            kind: OperatorChangeKind,
            author: UUID,
            target: UUID?,
            displayName: String?,
            email: String?,
            now: Instant,
        ) = OperatorChange(
            UUID.randomUUID(),
            kind,
            target,
            displayName,
            email,
            author,
            OperatorChangeStatus.PENDING,
            null,
            null,
            null,
            emptyList(),
            now,
            version = 0,
        )
    }
}
