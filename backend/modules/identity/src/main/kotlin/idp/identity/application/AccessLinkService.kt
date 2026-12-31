package idp.identity.application

import idp.identity.adapters.persistence.Invitations
import idp.identity.adapters.persistence.PasswordResets
import idp.identity.adapters.persistence.Users
import idp.identity.domain.Invitation
import idp.identity.domain.OneTimeToken
import idp.sharedkernel.audit.Actor
import idp.sharedkernel.audit.AuditLog
import idp.sharedkernel.audit.AuditRecord
import idp.sharedkernel.audit.AuditTarget
import idp.sharedkernel.domain.DomainRuleViolation
import idp.sharedkernel.security.UserStatus
import idp.sharedkernel.tenant.TenantTransaction
import org.jooq.DSLContext
import java.security.SecureRandom
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.UUID

/** Whoever has an email gets a mail, and an admin must not open their link for them. */
class NoLinkForUser(
    id: UUID,
) : DomainRuleViolation("User $id has an email or is in no state for this link")

/** Not a data class: `toString` must not print the token, the username or the name. */
class AccessLink(
    val userId: UUID,
    val username: String,
    val name: String?,
    val token: String,
    val expiresAt: Instant,
)

/**
 * What an admin hands to a user without an email in place of the two mails that let a user in, see ADR-026. The tokens are those of an
 * invitation and of a password reset, so the same pages take them, and a new one voids the one before.
 */
class AccessLinkService(
    private val transaction: TenantTransaction,
    private val identity: IdentityService,
    private val audit: AuditLog,
    private val clock: Clock = Clock.systemUTC(),
    private val activationTtl: Duration = Duration.ofHours(72),
    private val resetTtl: Duration = Duration.ofHours(24),
) {
    private val users = Users()
    private val invitations = Invitations()
    private val passwordResets = PasswordResets()
    private val random = SecureRandom()

    /** For users who wait for an invitation. One who may not have a link refuses all of them, so nobody is left out unnoticed. */
    fun issueActivations(
        userIds: Set<UUID>,
        actor: Actor,
        ip: String? = null,
    ): List<AccessLink> =
        transaction.execute { dsl ->
            val people = identity.people(userIds)
            val links =
                userIds.sorted().map { id ->
                    val person = people.eligible(id, UserStatus.INVITED)
                    val issued = Invitation.issue(id, clock.instant(), activationTtl, random)
                    invitations.replace(dsl, issued.invitation)
                    audit.recordChange(AuditRecord(actor, INVITATION_ISSUED, AuditTarget.user(id), ip))
                    person.link(issued.token, issued.invitation.expiresAt)
                }
            ensureStillInvited(dsl, userIds)
            links
        }

    /**
     * The factors stay, so the link alone opens no account that has a second one. The lock holds off a block and a confirmed email,
     * which end the link they find.
     */
    fun issueReset(
        userId: UUID,
        actor: Actor,
        ip: String? = null,
    ): AccessLink =
        transaction.execute { dsl ->
            users.lock(dsl, userId)
            val person = identity.people(setOf(userId)).eligible(userId, UserStatus.ACTIVE)
            val token = OneTimeToken.generate(random)
            val expiresAt = clock.instant().plus(resetTtl)
            passwordResets.replace(dsl, userId, token.hash(), expiresAt)
            audit.recordChange(AuditRecord(actor, PASSWORD_RESET_ISSUED, AuditTarget.user(userId), ip))
            person.link(token, expiresAt)
        }

    /** Until when a link that was handed out works. Null without one, and for a user with an email. */
    fun liveUntil(userId: UUID): Instant? =
        transaction.execute { dsl ->
            val user = users.find(dsl, userId)?.takeIf { it.email == null } ?: return@execute null
            when (user.status) {
                UserStatus.INVITED -> invitations.liveUntil(dsl, userId, clock.instant())
                UserStatus.ACTIVE -> passwordResets.liveUntil(dsl, userId, clock.instant())
                UserStatus.BLOCKED -> null
            }
        }

    private fun Map<UUID, PersonView>.eligible(
        userId: UUID,
        status: UserStatus,
    ): PersonView {
        val person = this[userId] ?: throw UserNotFound(userId)
        if (person.logins.email != null || person.user.status != status) throw NoLinkForUser(userId)
        return person
    }

    /**
     * An acceptance spends the invitation before it changes the user, so a lock on the user first could deadlock with it. The new
     * invitation has waited for the old one instead, and what became of the user is seen here.
     */
    private fun ensureStillInvited(
        dsl: DSLContext,
        userIds: Set<UUID>,
    ) {
        val invited = PeopleFilter(status = UserStatus.INVITED, among = userIds)
        val waiting = users.page(dsl, invited, clock.instant(), userIds.size).map { (user, _) -> user.id }
        (userIds - waiting.toSet()).firstOrNull()?.let { throw NoLinkForUser(it) }
    }

    private fun PersonView.link(
        token: OneTimeToken,
        expiresAt: Instant,
    ) = AccessLink(user.id, checkNotNull(logins.username), name, token.value, expiresAt)
}
