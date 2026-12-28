package idp.outbound.application

import idp.sharedkernel.domain.Conflict
import idp.sharedkernel.domain.DomainRuleViolation
import idp.sharedkernel.domain.NotFound
import java.time.Instant
import java.util.UUID

object OutboundEvents {
    const val AGGREGATE = "scim_connection"

    /** One turn of a sync. Carries the turn as its version. */
    const val SYNC_DUE = "outbound.sync_due"

    /** The address and the token are to be tried. Carries the version of the connection. */
    const val CHECK_DUE = "outbound.check_due"

    /** The service failed for a day, once for each time it does. `worker` mails the admins. */
    const val BROKEN = "outbound.broken"

    /** Handled apart from every other event, since a service answers when it likes. */
    val CALLING: Set<String> = setOf(SYNC_DUE, CHECK_DUE)
}

class ConnectionNotFound(
    spId: UUID,
) : NotFound("Service Provider $spId has no connection")

class InvalidServiceAddress : DomainRuleViolation("A service takes calls at an https address with a public name, on port 443")

class InvalidServiceToken : DomainRuleViolation("A token has 1 to $MAX_TOKEN_LENGTH printable characters and no spaces")

class ConnectionNotChecked(
    spId: UUID,
) : Conflict("Nobody saw the service of $spId answer to its token yet")

class ConnectionPaused(
    spId: UUID,
) : Conflict("The connection of Service Provider $spId is paused")

/** Its address and its token are the platform's, and every turn uses those of now. */
class ConnectedByProduct(
    spId: UUID,
) : Conflict("Service Provider $spId belongs to a product")

/** What a call for an account ended in. [userId] may be of a user who was erased since. */
class AccountProblem(
    val userId: UUID,
    val problem: ProvisioningProblem,
)

/** [checkedAt] and [problem] both null say that a check is under way. */
class ConnectionView(
    val spId: UUID,
    val url: String?,
    val enabled: Boolean,
    val checkedAt: Instant?,
    val problem: ProvisioningProblem?,
    val problemSince: Instant?,
    val syncedAt: Instant?,
    /** More is to be done than the last turn did. */
    val working: Boolean,
    val activeAccounts: Int,
    val problemCount: Int,
    val problems: List<AccountProblem>,
)

internal const val MAX_TOKEN_LENGTH = 4096
