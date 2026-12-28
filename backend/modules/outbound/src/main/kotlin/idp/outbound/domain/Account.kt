package idp.outbound.domain

import idp.identity.application.UserStanding
import idp.outbound.application.ProvisioningProblem
import java.time.Instant
import java.util.UUID

/** In the order they are taken: whoever has to go goes before anybody comes. */
internal enum class Step {
    /** Nothing at the service, only our own note of an account it never created. */
    FORGET,
    DEACTIVATE,
    DELETE,
    UPDATE,
    CREATE,
}

/** What the IdP knows of the account of a user in one service. Without an ID the service has none that we know of. */
internal class Account(
    val userId: UUID,
    val remoteIdCiphertext: ByteArray?,
    val active: Boolean,
    val revision: Long,
    val problem: ProvisioningProblem? = null,
    val problemStep: Step? = null,
    val erasedAt: Instant? = null,
)

internal class Work(
    val userId: UUID,
    val step: Step,
    /** Failed before, so it waits behind the others and cannot keep them from their turn. */
    val again: Boolean,
)

/** What brings [account] to what the IdP wants of it, or null. A [standing] of null is a user who was erased. */
internal fun stepFor(
    account: Account?,
    standing: UserStanding?,
    access: Boolean,
): Step? {
    val there = account?.remoteIdCiphertext != null
    val step =
        when {
            standing == null && account == null -> null
            standing == null -> if (there) Step.DELETE else Step.FORGET
            access && !standing.blocked ->
                when {
                    !there -> Step.CREATE
                    !account.active || account.revision != standing.revision || account.problem != null -> Step.UPDATE
                    else -> null
                }
            there && account.active -> Step.DEACTIVATE
            else -> null
        }
    val hopeless =
        account?.problem?.passes == false && account.problemStep == step && (standing == null || standing.revision == account.revision)
    return step.takeUnless { hopeless }
}

/** Everything to do in one service. [access] are the people the Service Provider lets in, blocked ones among them. */
internal fun workOf(
    accounts: Collection<Account>,
    standings: Map<UUID, UserStanding>,
    access: Set<UUID>,
): List<Work> {
    val known = accounts.associateBy { it.userId }
    return (known.keys + access)
        .mapNotNull { userId ->
            val account = known[userId]
            stepFor(account, standings[userId], userId in access)?.let { Work(userId, it, again = account?.problem != null) }
        }.sortedWith(compareBy({ it.again }, { it.step }))
}
