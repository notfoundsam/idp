package idp.operators.domain

import idp.sharedkernel.domain.Conflict
import idp.sharedkernel.domain.DomainRuleViolation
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

enum class OperatorChangeStatus {
    PENDING,
    APPROVED,
    REJECTED,
    CANCELLED,
}

/** Whether an approval added or renewed its row, and whether the change now applies. */
internal enum class ApprovalOutcome(
    val added: Boolean,
    val applies: Boolean,
) {
    ADDED(added = true, applies = false),
    ADDED_AND_APPLIES(added = true, applies = true),

    /** Lowering the required number left a change with enough approvals, which nothing else would apply. */
    REPEAT_APPLIES(added = false, applies = true),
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
) {
    var status = status
        private set
    var decidedBy = decidedBy
        private set
    var decidedAt = decidedAt
        private set
    var reason = reason
        private set
    private val approved = approvals.toMutableList()
    val approvals: List<ChangeApproval> get() = approved.toList()

    /**
     * A change that holds [required] approvals with this one applies, and the caller applies it in the same transaction. Only an
     * approval for which [counts] holds is one of them, so the caller can void the approvals of an operator re-enrolled or removed
     * since. An approver whose earlier approval went void approves again, and the new approval takes the place of the old one, last.
     * A repeated approval is refused unless the change already holds enough.
     */
    fun approve(
        operatorId: UUID,
        required: Int,
        now: Instant,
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
        decide(OperatorChangeStatus.APPROVED, operatorId, now)
        return if (repeated) ApprovalOutcome.REPEAT_APPLIES else ApprovalOutcome.ADDED_AND_APPLIES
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
        val trimmed = reason.trim()
        if (trimmed.isEmpty() || trimmed.length > MAX_REASON_LENGTH) {
            throw InvalidOperatorChange("A reason needs 1 to $MAX_REASON_LENGTH characters")
        }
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

    private fun ensureDecidable(
        operatorId: UUID,
        action: String,
    ) {
        ensurePending()
        if (operatorId == author) throw ForbiddenOperatorChange("The author of change $id cannot $action it")
        if (operatorId == targetOperatorId) throw ForbiddenOperatorChange("The target of change $id cannot $action it")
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
