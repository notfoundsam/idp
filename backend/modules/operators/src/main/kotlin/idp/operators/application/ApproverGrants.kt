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
 * The settings of `ops` that bound the set of approvers: at most [maxApprovers] at once, and a new one at most once per [cooldown],
 * counted from the last grant an operator change applied. The break-glass grant does not count, since it only rebuilds a quorum.
 */
class ApproverGrants(
    val maxApprovers: Int,
    val cooldown: Duration,
) {
    init {
        require(maxApprovers >= 1) { "idp.ops.max-approvers must be at least 1, not $maxApprovers" }
        require(!cooldown.isNegative) { "idp.ops.approver-grant-cooldown must not be negative, not $cooldown" }
    }
}
