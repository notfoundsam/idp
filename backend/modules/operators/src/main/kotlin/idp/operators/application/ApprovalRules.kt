package idp.operators.application

import idp.sharedkernel.domain.Conflict
import java.time.Duration
import java.time.Instant

/** A new approver joins at most once per cooldown, so a colluding quorum cannot fill the set at once. */
class ApproverCooldown(
    val earliest: Instant,
) : Conflict("The last approver joined less than idp.ops.approver-grant-cooldown ago: the next one may join from $earliest")

class PendingApproverGrantExists : Conflict("Another operator waits to become an approver")

/**
 * The settings of `ops` that `worker` shares: a change needs [requiredApprovals], at most [maxApprovers] operators are approvers at
 * once, one more than the approvals so a change finds them while its target is an approver, and a new one joins at most once per
 * [grantCooldown], counted from the last grant an operator change applied. The break-glass grant does not count, since it only rebuilds
 * a quorum. Below one approval a change would apply on its author's word, so `ops` and `worker` do not start with such settings.
 */
class ApprovalRules(
    val requiredApprovals: Int,
    val maxApprovers: Int,
    val grantCooldown: Duration,
) {
    init {
        require(requiredApprovals >= 1) { "idp.ops.required-approvals must be at least 1, not $requiredApprovals" }
        require(maxApprovers >= requiredApprovals + 1) {
            "idp.ops.max-approvers must be at least idp.ops.required-approvals + 1, ${requiredApprovals + 1}, not $maxApprovers"
        }
        require(!grantCooldown.isNegative) { "idp.ops.approver-grant-cooldown must not be negative, not $grantCooldown" }
    }
}
