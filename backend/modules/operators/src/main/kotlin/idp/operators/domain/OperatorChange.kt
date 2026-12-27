package idp.operators.domain

import idp.sharedkernel.approval.ChangeProgress
import idp.sharedkernel.approval.DelayedChange
import idp.sharedkernel.domain.Conflict
import java.time.Instant
import java.util.UUID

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

/**
 * Changes who is an operator only after approvals by operators other than its author and its target, see [DelayedChange] for the rest
 * of its life.
 */
internal class OperatorChange(
    id: UUID,
    val kind: OperatorChangeKind,
    targetOperatorId: UUID?,
    val displayName: String?,
    val email: String?,
    author: UUID,
    createdAt: Instant,
    version: Long,
    progress: ChangeProgress = ChangeProgress(),
) : DelayedChange(id, author, targetOperatorId, createdAt, version, progress) {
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
    private fun approversToAgree(activeApprovers: Collection<UUID>): Int =
        if (kind == OperatorChangeKind.GRANT_APPROVER) activeApprovers.count { it != author && it != targetOperatorId } else 0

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
        ) = OperatorChange(UUID.randomUUID(), kind, target, displayName, email, author, now, version = 0)
    }
}
