package idp.identity.application

import idp.identity.adapters.persistence.DeviceCodes
import idp.identity.adapters.persistence.EmailChangeNotices
import idp.identity.adapters.persistence.EmailChanges
import idp.identity.adapters.persistence.InvitationCleanup
import idp.identity.adapters.persistence.Invitations
import idp.identity.adapters.persistence.PasskeyChallengeCleanup
import idp.identity.adapters.persistence.Passkeys
import idp.identity.adapters.persistence.PasswordResets
import idp.identity.adapters.persistence.RecoveryCleanup
import idp.identity.adapters.persistence.RecoveryCodes
import idp.identity.adapters.persistence.Totps
import idp.identity.adapters.persistence.UserImports
import idp.identity.adapters.persistence.UserProfiles
import idp.identity.adapters.persistence.Users
import idp.identity.domain.DirectoryDecides
import idp.identity.domain.Email
import idp.identity.domain.EmailTaken
import idp.identity.domain.Invitation
import idp.identity.domain.OneTimeToken
import idp.identity.domain.User
import idp.identity.domain.UserProfile
import idp.sharedkernel.audit.Actor
import idp.sharedkernel.audit.AuditLog
import idp.sharedkernel.audit.AuditRecord
import idp.sharedkernel.audit.AuditTarget
import idp.sharedkernel.crypto.FieldCipher
import idp.sharedkernel.crypto.FieldContext
import idp.sharedkernel.crypto.KeyHierarchy
import idp.sharedkernel.domain.DomainRuleViolation
import idp.sharedkernel.domain.NotFound
import idp.sharedkernel.outbox.NewEvent
import idp.sharedkernel.outbox.OutboxPublisher
import idp.sharedkernel.scheduling.TenantCleanup
import idp.sharedkernel.security.UserRole
import idp.sharedkernel.security.UserStatus
import idp.sharedkernel.tenant.Limit
import idp.sharedkernel.tenant.TenantContext
import idp.sharedkernel.tenant.TenantTransaction
import idp.sharedkernel.tenant.UserLimitReached
import org.jooq.DSLContext
import org.jooq.impl.DSL
import java.security.SecureRandom
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID

private const val CREATED = "user.created"
internal const val BLOCKED = "user.blocked"
internal const val UNBLOCKED = "user.unblocked"
private const val ROLE_CHANGED = "user.role_changed"
internal const val PROFILE_UPDATED = "user.profile_updated"
private const val INVITATION_ISSUED = "user.invitation_issued"
private const val INVITATION_ACCEPTED = "user.invitation_accepted"
private const val INVITATION_RESENT = "user.invitation_resent"
private const val REINVITED = "user.reinvited"
private const val PASSWORD_RESET_ACTION = "user.password_reset"
private const val PASSWORD_RESET_ISSUED = "user.password_reset_issued"
private const val MFA_RESET = "user.mfa_reset"
internal const val EXTERNAL_ID_FIELD = "users.external_id_ciphertext"
private const val EMAIL_CHANGE_ISSUED = "user.email_change_issued"

internal const val EMAIL_FIELD = "users.email_ciphertext"
internal const val NEW_EMAIL_FIELD = "email_changes.new_email_ciphertext"
internal const val NAME_FIELD = "user_profiles.name_ciphertext"
internal const val PHONE_FIELD = "user_profiles.phone_ciphertext"

private const val MAX_NAME_LENGTH = 200

/** Long enough for an outage of the mail server, and no longer: the row holds an address the user has given up. */
internal val EMAIL_NOTICE_TTL: Duration = Duration.ofDays(7)

class UserNotFound(
    id: UUID,
) : NotFound("No user $id")

/** The same answer for an unknown, spent and expired token, so a guess learns nothing. */
class InvitationNotValid : DomainRuleViolation("The invitation is not valid")

class NotInvited(
    id: UUID,
) : DomainRuleViolation("User $id does not wait for an invitation")

/** The same answer for an unknown, spent and expired token, so a guess learns nothing. */
class PasswordResetNotValid : DomainRuleViolation("The password reset is not valid")

/** The same answer for an unknown, spent and expired token and for a taken address, so an address cannot be probed. */
class EmailChangeNotValid : DomainRuleViolation("The email change is not valid")

class InvalidUserName : DomainRuleViolation("A name has 1 to $MAX_NAME_LENGTH characters and no control characters")

/** [created] is false for a user the tenant already had. */
class EnsuredUser(
    val id: UUID,
    val status: UserStatus,
    val created: Boolean,
)

/** What the directory of the customer said last about a user it manages. [RELEASED] when it deleted them, and manages them no more. */
enum class DirectoryState {
    ACTIVE,
    INACTIVE,
    RELEASED,
}

/** [revision] grows with every change of the user or the profile, so whoever kept an older one missed something. */
data class UserStanding(
    val blocked: Boolean,
    val revision: Long,
)

data class UserView(
    val id: UUID,
    val role: UserRole,
    val status: UserStatus,
    val version: Long,
    val directory: DirectoryState? = null,
)

/** Not a data class: `toString` must not print the name or the phone. */
class UserProfileView(
    val userId: UUID,
    val name: String?,
    val phone: String?,
    val version: Long,
)

/** As lists show a user. Not a data class: `toString` must not print the email or the name. */
class PersonView(
    val user: UserView,
    val email: String,
    val name: String?,
    val createdAt: Instant,
)

/** Null leaves a field open. [among] keeps those alone, so a caller narrows by what another context knows. */
class PeopleFilter(
    val role: UserRole? = null,
    val status: UserStatus? = null,
    val among: Set<UUID>? = null,
)

/** The last user of the page before. */
data class PeopleCursor(
    val createdAt: Instant,
    val id: UUID,
)

/** What a user lets other systems know of them. Each one is a field of its own, decrypted only when asked for. */
enum class UserClaim {
    EMAIL,
    NAME,
    PHONE,
}

/** Not a data class, for the same reason as [UserProfileView]. */
class ProfileChange(
    val name: String?,
    val phone: String?,
)

class IdentityService(
    private val transaction: TenantTransaction,
    private val keys: KeyHierarchy,
    private val audit: AuditLog,
    private val outbox: OutboxPublisher,
    private val clock: Clock = Clock.systemUTC(),
    private val invitationTtl: Duration = Duration.ofHours(72),
    private val recoveryTtl: Duration = Duration.ofHours(1),
) {
    private val users = Users()
    private val profiles = UserProfiles()
    private val invitations = Invitations()
    private val passwordResets = PasswordResets()
    private val emailChanges = EmailChanges()
    private val emailNotices = EmailChangeNotices()
    private val totps = Totps()
    private val recoveryCodes = RecoveryCodes()
    private val passkeys = Passkeys()
    private val deviceCodes = DeviceCodes()
    private val userImports = UserImports()
    private val random = SecureRandom()

    val invitationCleanup: TenantCleanup = InvitationCleanup()

    val recoveryCleanup: TenantCleanup = RecoveryCleanup()

    /** Lives here because `worker` has no use for `PasskeyService` of its own. */
    val passkeyChallengeCleanup: TenantCleanup = PasskeyChallengeCleanup()

    /**
     * The one way to create a user that the user limit counts. The event carries no token: its handler issues one and sends it in the
     * same transaction.
     */
    fun invite(
        email: String,
        role: UserRole,
        actor: Actor,
        ip: String? = null,
        name: String? = null,
    ): UUID {
        val address = Email.of(email)
        return transaction.execute { dsl ->
            if (users.findByEmailIndex(dsl, emailIndex(address.value)) != null) throw EmailTaken()
            ensureRoomForUser(dsl)
            create(dsl, address, role, name, actor, ip)
        }
    }

    /**
     * The user behind [email], invited with the role `USER` when there is none. One that is there keeps the name, the role and the
     * status, and gets another invitation only once the last one ran out, so a caller may repeat this as often as it likes.
     */
    fun ensureUser(
        email: String,
        name: String?,
        actor: Actor,
        ip: String? = null,
    ): EnsuredUser {
        val address = Email.of(email)
        val shown = name?.let(::checkedName)
        return transaction.execute { dsl ->
            val index = emailIndex(address.value)
            val user =
                users.findByEmailIndex(dsl, index) ?: run {
                    users.lockEmail(dsl, index)
                    users.findByEmailIndex(dsl, index)
                }
            if (user == null) {
                ensureRoomForUser(dsl)
                return@execute EnsuredUser(create(dsl, address, UserRole.USER, shown, actor, ip), UserStatus.INVITED, created = true)
            }
            inviteAgainIfExpired(dsl, user, actor, ip)
            EnsuredUser(user.id, user.status, created = false)
        }
    }

    /** Safe to repeat: a provisioning step can die after this commits and before the step is recorded. Exempt from the user limit. */
    fun inviteFirstAdmin(email: String): UUID {
        val address = Email.of(email)
        return transaction.execute { dsl ->
            users.findByEmailIndex(dsl, emailIndex(address.value))?.id
                ?: create(dsl, address, UserRole.TENANT_ADMIN, name = null, Actor.System, ip = null)
        }
    }

    /**
     * The way back for a tenant that lost its admin, after the customer was proved outside the system. Whoever holds [email] starts
     * over as an invited admin, so the factors go. The caller revokes the sessions in the same transaction. Exempt from the user limit,
     * so a full tenant can still be recovered.
     */
    fun reinviteAdmin(email: String): UUID {
        val address = Email.of(email)
        return transaction.execute { dsl ->
            val user =
                users.findByEmailIndex(dsl, emailIndex(address.value))
                    ?: return@execute create(dsl, address, UserRole.TENANT_ADMIN, name = null, Actor.System, ip = null)
            user.reinvite()
            removeFactors(dsl, user.id)
            passwordResets.delete(dsl, user.id)
            emailChanges.delete(dsl, user.id)
            outbox.publish(dsl, NewEvent(IdentityEvents.AGGREGATE, user.id, users.save(dsl, user), IdentityEvents.INVITED))
            users.markInvited(dsl, user.id, clock.instant())
            audit.recordChange(AuditRecord(Actor.System, REINVITED, AuditTarget.user(user.id)))
            user.id
        }
    }

    /** Null when nobody waits for a link: the user is gone or has already accepted. */
    fun issueInvitation(
        userId: UUID,
        actor: Actor,
        ip: String? = null,
    ): String? =
        transaction.execute { dsl ->
            if (users.find(dsl, userId)?.status != UserStatus.INVITED) return@execute null
            val issued = Invitation.issue(userId, clock.instant(), invitationTtl, random)
            invitations.replace(dsl, issued.invitation)
            audit.recordChange(AuditRecord(actor, INVITATION_ISSUED, AuditTarget.user(userId), ip))
            issued.token.value
        }

    /** For a link that expired or got lost. The event ends in [issueInvitation], so the new link voids the old one. */
    fun resendInvitation(
        userId: UUID,
        actor: Actor,
        ip: String? = null,
    ) {
        transaction.execute { dsl ->
            val user = load(dsl, userId)
            if (user.status != UserStatus.INVITED) throw NotInvited(userId)
            users.markInvited(dsl, userId, clock.instant())
            inviteAgain(dsl, user, actor, ip)
        }
    }

    /** Does nothing for a user who waits for no invitation, or whose last one still lives. */
    internal fun inviteAgainIfExpired(
        dsl: DSLContext,
        user: User,
        actor: Actor,
        ip: String?,
    ) {
        val now = clock.instant()
        if (users.markInvited(dsl, user.id, now, unlessSince = now.minus(invitationTtl))) inviteAgain(dsl, user, actor, ip)
    }

    private fun inviteAgain(
        dsl: DSLContext,
        user: User,
        actor: Actor,
        ip: String?,
    ) {
        outbox.publish(dsl, NewEvent(IdentityEvents.AGGREGATE, user.id, user.version, IdentityEvents.INVITED))
        audit.recordChange(AuditRecord(actor, INVITATION_RESENT, AuditTarget.user(user.id), ip))
    }

    /** Spends nothing, so a refused password can be typed again. */
    fun invitationOwner(token: String): UUID? =
        transaction.execute { dsl -> invitations.ownerOf(dsl, OneTimeToken(token).hash(), clock.instant()) }

    fun acceptInvitation(
        token: String,
        actor: Actor,
        ip: String? = null,
    ): UUID =
        transaction.execute { dsl ->
            val userId = invitations.consume(dsl, OneTimeToken(token).hash(), clock.instant()) ?: throw InvitationNotValid()
            users.save(dsl, load(dsl, userId).apply { activate() })
            audit.recordChange(AuditRecord(actor, INVITATION_ACCEPTED, AuditTarget.user(userId), ip))
            userId
        }

    /**
     * Takes one index lookup, one event and one audit row whether the login matched anyone or not, so neither the answer nor its time
     * tells. The event of a login that matched nobody names a random user and ends in [issuePasswordReset].
     */
    fun requestPasswordReset(
        login: String,
        ip: String? = null,
    ) {
        transaction.execute { dsl ->
            val user = users.findByEmailIndex(dsl, emailIndex(login))
            val id = user?.id ?: UUID.randomUUID()
            outbox.publish(
                dsl,
                NewEvent(IdentityEvents.AGGREGATE, id, user?.version ?: 0, IdentityEvents.PASSWORD_RESET_REQUESTED),
            )
            val target = user?.let { AuditTarget.user(it.id) }
            audit.recordChange(AuditRecord(Actor.Anonymous, IdentityEvents.PASSWORD_RESET_REQUESTED, target, ip))
        }
    }

    /** Null for anyone but an active user: an invited user holds an invitation, and a blocked one may not come back this way. */
    fun issuePasswordReset(
        userId: UUID,
        actor: Actor,
        ip: String? = null,
    ): String? =
        transaction.execute { dsl ->
            if (users.find(dsl, userId)?.status != UserStatus.ACTIVE) return@execute null
            val token = OneTimeToken.generate(random)
            passwordResets.replace(dsl, userId, token.hash(), clock.instant().plus(recoveryTtl))
            audit.recordChange(AuditRecord(actor, PASSWORD_RESET_ISSUED, AuditTarget.user(userId), ip))
            token.value
        }

    /** Spends nothing, so a refused password can be typed again. */
    fun passwordResetOwner(token: String): UUID? =
        transaction.execute { dsl ->
            passwordResets.ownerOf(dsl, OneTimeToken(token).hash(), clock.instant())?.takeIf { isActive(dsl, it) }
        }

    /**
     * Spends the token. The caller stores the password and revokes the sessions in the same transaction. A waiting email change goes
     * too: whoever needs this may have lost the session that asked for it.
     */
    fun completePasswordReset(
        token: String,
        ip: String? = null,
    ): UUID =
        transaction.execute { dsl ->
            val userId = passwordResets.consume(dsl, OneTimeToken(token).hash(), clock.instant()) ?: throw PasswordResetNotValid()
            if (!isActive(dsl, userId)) throw PasswordResetNotValid()
            emailChanges.delete(dsl, userId)
            audit.recordChange(AuditRecord(Actor.User(userId), PASSWORD_RESET_ACTION, AuditTarget.user(userId), ip))
            userId
        }

    /** The way back after losing every factor, so only an admin reaches it. The caller revokes the sessions in the same transaction. */
    fun resetMfa(
        userId: UUID,
        actor: Actor,
        ip: String? = null,
    ) {
        transaction.execute { dsl ->
            load(dsl, userId)
            removeFactors(dsl, userId)
            audit.recordChange(AuditRecord(actor, MFA_RESET, AuditTarget.user(userId), ip))
        }
    }

    /** Accepts an address that belongs to someone else, because refusing it here would tell who has an account. See [confirmEmailChange]. */
    fun requestEmailChange(
        userId: UUID,
        newEmail: String,
        actor: Actor,
        ip: String? = null,
    ) {
        val address = Email.of(newEmail)
        transaction.execute { dsl ->
            val user = load(dsl, userId)
            if (user.managed) throw DirectoryDecides("The directory gives user $userId their address")
            val ciphertext = keys.userCipher(userId).encrypt(address.value.toByteArray(), FieldContext(NEW_EMAIL_FIELD, userId))
            emailChanges.replace(dsl, userId, ciphertext, clock.instant().plus(recoveryTtl))
            outbox.publish(dsl, NewEvent(IdentityEvents.AGGREGATE, userId, user.version, IdentityEvents.EMAIL_CHANGE_REQUESTED))
            audit.recordChange(AuditRecord(actor, IdentityEvents.EMAIL_CHANGE_REQUESTED, AuditTarget.user(userId), ip))
        }
    }

    /** Null when no live request waits, so a late event mails nothing. */
    fun issueEmailChange(
        userId: UUID,
        actor: Actor,
        ip: String? = null,
    ): String? =
        transaction.execute { dsl ->
            val token = OneTimeToken.generate(random)
            if (!emailChanges.attachToken(dsl, userId, token.hash(), clock.instant())) return@execute null
            audit.recordChange(AuditRecord(actor, EMAIL_CHANGE_ISSUED, AuditTarget.user(userId), ip))
            token.value
        }

    /** The address that waits for its confirmation, or null when none does. */
    fun pendingEmailOf(userId: UUID): String? =
        transaction.execute { dsl ->
            emailChanges.newEmailOf(dsl, userId, clock.instant())?.let { ciphertext ->
                keys.userCipher(userId).decrypt(ciphertext, FieldContext(NEW_EMAIL_FIELD, userId)).decodeToString()
            }
        }

    /** Only a mailbox that received the token gets here, and a reset that was waiting for the old address goes. */
    fun confirmEmailChange(
        token: String,
        ip: String? = null,
    ): UUID =
        transaction.execute { dsl ->
            val now = clock.instant()
            val change = emailChanges.consume(dsl, OneTimeToken(token).hash(), now) ?: throw EmailChangeNotValid()
            val user = load(dsl, change.userId).takeIf { it.status == UserStatus.ACTIVE } ?: throw EmailChangeNotValid()
            val cipher = keys.userCipher(user.id)
            val address = cipher.decrypt(change.newEmailCiphertext, FieldContext(NEW_EMAIL_FIELD, user.id))
            val index = emailIndex(address.decodeToString())
            if (users.findByEmailIndex(dsl, index) != null) throw EmailChangeNotValid()
            emailNotices.add(dsl, user.id, user.emailCiphertext, now.plus(EMAIL_NOTICE_TTL))
            user.changeEmail(index, cipher.encrypt(address, FieldContext(EMAIL_FIELD, user.id)))
            passwordResets.delete(dsl, user.id)
            outbox.publish(dsl, NewEvent(IdentityEvents.AGGREGATE, user.id, users.save(dsl, user), IdentityEvents.EMAIL_CHANGED))
            audit.recordChange(AuditRecord(Actor.User(user.id), IdentityEvents.EMAIL_CHANGED, AuditTarget.user(user.id), ip))
            user.id
        }

    /** The address the last change left behind, kept until its owner is told. */
    fun previousEmailOf(userId: UUID): String? =
        transaction.execute { dsl ->
            emailNotices.oldEmailOf(dsl, userId)?.let { ciphertext ->
                keys.userCipher(userId).decrypt(ciphertext, FieldContext(EMAIL_FIELD, userId)).decodeToString()
            }
        }

    fun forgetPreviousEmail(userId: UUID) {
        transaction.execute { dsl -> emailNotices.delete(dsl, userId) }
    }

    fun block(
        userId: UUID,
        actor: Actor,
        ip: String? = null,
    ) {
        transaction.execute { dsl ->
            val others = otherActiveAdmins(dsl, userId)
            announceChange(dsl, userId, users.save(dsl, load(dsl, userId).apply { block(others) }))
            audit.recordChange(AuditRecord(actor, BLOCKED, AuditTarget.user(userId), ip))
        }
    }

    fun unblock(
        userId: UUID,
        actor: Actor,
        ip: String? = null,
    ) {
        transaction.execute { dsl ->
            val user = load(dsl, userId).apply { unblock() }
            ensureRoomForUser(dsl)
            announceChange(dsl, userId, users.save(dsl, user))
            audit.recordChange(AuditRecord(actor, UNBLOCKED, AuditTarget.user(userId), ip))
            if (user.status == UserStatus.INVITED) resendInvitation(userId, actor, ip)
        }
    }

    fun changeRole(
        userId: UUID,
        role: UserRole,
        actor: Actor,
        ip: String? = null,
    ) {
        transaction.execute { dsl ->
            val others = otherActiveAdmins(dsl, userId)
            val user = load(dsl, userId)
            val before = user.role
            if (before == role) return@execute
            user.changeRole(role, others)
            users.save(dsl, user)
            audit.recordChange(
                AuditRecord(actor, ROLE_CHANGED, AuditTarget.user(userId), ip, mapOf("from" to before.name, "to" to role.name)),
            )
        }
    }

    /**
     * The record goes first: its IP is sealed with the key of the actor, who may be this user. The rest leaves by FK, the key in
     * `user_keys` too, so a copy of the rows in a backup cannot be read. The ID is never given out again.
     */
    fun eraseUser(
        userId: UUID,
        actor: Actor,
        ip: String? = null,
    ) {
        transaction.execute { dsl ->
            val others = otherActiveAdmins(dsl, userId)
            val user = load(dsl, userId).apply { ensureErasable(others) }
            audit.recordChange(AuditRecord(actor, IdentityEvents.ERASED, AuditTarget.user(userId), ip))
            outbox.publish(dsl, NewEvent(IdentityEvents.AGGREGATE, userId, user.version, IdentityEvents.ERASED))
            users.delete(dsl, userId)
        }
    }

    /**
     * For a restored backup: the user asked to go before the backup was restored. The last-admin rule protected the tenant then,
     * and a restored row must not hold the erasure back. An import the backup left open ends, because its file may name the user and
     * would bring them back. False when the row is not there.
     */
    fun eraseAgain(userId: UUID): Boolean =
        transaction.execute { dsl ->
            userImports.giveUp(dsl, clock.instant().atOffset(ZoneOffset.UTC), DSL.noCondition())
            if (users.find(dsl, userId) == null) return@execute false
            audit.recordChange(AuditRecord(Actor.System, IdentityEvents.ERASED, AuditTarget.user(userId)))
            users.delete(dsl, userId)
            true
        }

    fun updateProfile(
        userId: UUID,
        change: ProfileChange,
        actor: Actor,
        ip: String? = null,
    ) {
        transaction.execute { dsl ->
            val profile = profiles.find(dsl, userId) ?: throw UserNotFound(userId)
            val cipher = keys.userCipher(userId)
            profile.update(
                change.name?.let { cipher.encrypt(it.toByteArray(), FieldContext(NAME_FIELD, userId)) },
                change.phone?.let { cipher.encrypt(it.toByteArray(), FieldContext(PHONE_FIELD, userId)) },
            )
            profiles.save(dsl, profile)
            announceChange(dsl, userId, load(dsl, userId).version)
            audit.recordChange(AuditRecord(actor, PROFILE_UPDATED, AuditTarget.user(userId), ip))
        }
    }

    /** Those of [userIds] the tenant has, without opening a field of theirs. */
    fun standings(userIds: Collection<UUID>): Map<UUID, UserStanding> = transaction.execute { dsl -> users.standings(dsl, userIds) }

    fun user(id: UUID): UserView? = transaction.execute { dsl -> users.find(dsl, id)?.view() }

    /** Up to [limit] users, the newest first. Their addresses and names are sealed, so nothing here sorts or searches by them. */
    fun people(
        filter: PeopleFilter,
        limit: Int,
        before: PeopleCursor? = null,
    ): List<PersonView> = transaction.execute { dsl -> opened(dsl, users.page(dsl, filter, limit, before)) }

    /** Those of [userIds] the tenant has. */
    fun people(userIds: Collection<UUID>): Map<UUID, PersonView> =
        transaction.execute { dsl ->
            opened(dsl, users.page(dsl, PeopleFilter(among = userIds.toSet()), userIds.size)).associateBy { it.user.id }
        }

    /** One query for the keys and one for the names of the whole page. A user erased meanwhile has no key and is left out. */
    private fun opened(
        dsl: DSLContext,
        page: List<Pair<User, Instant>>,
    ): List<PersonView> {
        val ids = page.map { (user, _) -> user.id }
        val ciphers = keys.userCiphers(ids)
        val names = profiles.namesOf(dsl, ids)
        return page.mapNotNull { (user, createdAt) ->
            ciphers[user.id]?.let { cipher ->
                val email = checkNotNull(cipher.read(user.emailCiphertext, EMAIL_FIELD, user.id))
                PersonView(user.view(), email, cipher.read(names[user.id], NAME_FIELD, user.id), createdAt)
            }
        }
    }

    /** Every status is there, also one nobody has. */
    fun countByStatus(): Map<UserStatus, Long> =
        transaction.execute { dsl -> users.countByStatus(dsl) }.let { found -> UserStatus.entries.associateWith { found[it] ?: 0 } }

    fun invitedOrActiveCount(): Long = transaction.execute { dsl -> users.countInvitedOrActive(dsl) }

    /** The admin invited at provisioning, until someone erases them. Null before that step. */
    fun firstAdmin(): UUID? = transaction.execute { dsl -> users.firstAdmin(dsl) }

    /** Sorted by id, so a retry of a mail to each of them goes in the same order. */
    fun activeAdmins(): List<UUID> = transaction.execute { dsl -> users.activeAdmins(dsl) }

    fun findByEmail(email: String): UserView? = transaction.execute { dsl -> users.findByEmailIndex(dsl, emailIndex(email))?.view() }

    /** Null for a deleted user, so a mail for one is dropped. */
    fun emailOf(userId: UUID): String? =
        transaction.execute { dsl ->
            users.find(dsl, userId)?.let { user ->
                keys.userCipher(userId).decrypt(user.emailCiphertext, FieldContext(EMAIL_FIELD, userId)).decodeToString()
            }
        }

    fun profile(userId: UUID): UserProfileView? =
        transaction.execute { dsl ->
            profiles.find(dsl, userId)?.let { profile ->
                val cipher = keys.userCipher(userId)
                UserProfileView(
                    userId,
                    cipher.read(profile.nameCiphertext, NAME_FIELD, userId),
                    cipher.read(profile.phoneCiphertext, PHONE_FIELD, userId),
                    profile.version,
                )
            }
        }

    /** Opens [wanted] only, so a Response that names no phone never decrypts one. A field without a value is left out. */
    fun claims(
        userId: UUID,
        wanted: Set<UserClaim>,
    ): Map<UserClaim, String> =
        transaction.execute { dsl ->
            val user = users.find(dsl, userId) ?: throw UserNotFound(userId)
            val profile = if (wanted.any { it != UserClaim.EMAIL }) profiles.find(dsl, userId) else null
            val cipher = keys.userCipher(userId)
            wanted
                .mapNotNull { claim ->
                    val value =
                        when (claim) {
                            UserClaim.EMAIL -> cipher.read(user.emailCiphertext, EMAIL_FIELD, userId)
                            UserClaim.NAME -> cipher.read(profile?.nameCiphertext, NAME_FIELD, userId)
                            UserClaim.PHONE -> cipher.read(profile?.phoneCiphertext, PHONE_FIELD, userId)
                        }
                    value?.let { claim to it }
                }.toMap()
        }

    private fun FieldCipher.read(
        ciphertext: ByteArray?,
        field: String,
        userId: UUID,
    ): String? = ciphertext?.let { decrypt(it, FieldContext(field, userId)).decodeToString() }

    internal fun create(
        dsl: DSLContext,
        address: Email,
        role: UserRole,
        name: String?,
        actor: Actor,
        ip: String?,
    ): UUID {
        val id = UUID.randomUUID()
        keys.createUserKey(id)
        val cipher = keys.userCipher(id)
        val ciphertext = cipher.encrypt(address.value.toByteArray(), FieldContext(EMAIL_FIELD, id))
        val user = User.invited(id, emailIndex(address.value), ciphertext, role)
        if (!users.add(dsl, user, clock.instant())) throw EmailTaken()
        val nameCiphertext = name?.let { cipher.encrypt(it.toByteArray(), FieldContext(NAME_FIELD, id)) }
        profiles.add(dsl, UserProfile.created(id, nameCiphertext))
        outbox.publish(dsl, NewEvent(IdentityEvents.AGGREGATE, id, user.version, IdentityEvents.INVITED))
        audit.recordChange(AuditRecord(actor, CREATED, AuditTarget.user(id), ip, mapOf("role" to role.name)))
        return id
    }

    /**
     * Takes the lock before counting and holds it to the commit, so parallel creations at the limit let only one through. Without
     * entitlements, as in `ops`, the migrator and most of `worker`, there is no limit to check: a handler that creates users for a customer
     * binds them from `TenancyService.standing` first, as an import does.
     */
    internal fun ensureRoomForUser(dsl: DSLContext) {
        if (roomForUsers(dsl) == 0L) throw UserLimitReached()
    }

    /** How many users may still join, null without a limit. Takes the same lock as [ensureRoomForUser]. */
    internal fun roomForUsers(dsl: DSLContext): Long? {
        val context = TenantContext.current()
        val limit = context.entitlements?.limit(Limit.MAX_USERS) ?: return null
        users.lockLimit(dsl, context.tenantId)
        return (limit - users.countInvitedOrActive(dsl)).coerceAtLeast(0)
    }

    internal fun announceChange(
        dsl: DSLContext,
        userId: UUID,
        version: Long,
    ) = outbox.publish(dsl, NewEvent(IdentityEvents.AGGREGATE, userId, version, IdentityEvents.CHANGED))

    /** False when the user has this name already. The caller announces the change, along with what else it changed. */
    internal fun rename(
        dsl: DSLContext,
        id: UUID,
        name: String,
    ): Boolean {
        val profile = profiles.find(dsl, id) ?: throw UserNotFound(id)
        val cipher = keys.userCipher(id)
        if (cipher.read(profile.nameCiphertext, NAME_FIELD, id) == name) return false
        profile.update(cipher.encrypt(name.toByteArray(), FieldContext(NAME_FIELD, id)), profile.phoneCiphertext)
        profiles.save(dsl, profile)
        return true
    }

    internal fun checkedName(raw: String): String {
        val name = raw.trim()
        if (name.isEmpty() || name.length > MAX_NAME_LENGTH || name.any(Char::isISOControl)) throw InvalidUserName()
        return name
    }

    internal fun emailIndex(email: String): ByteArray = keys.blindIndex().email(email)

    private fun isActive(
        dsl: DSLContext,
        userId: UUID,
    ): Boolean = users.find(dsl, userId)?.status == UserStatus.ACTIVE

    private fun removeFactors(
        dsl: DSLContext,
        userId: UUID,
    ) {
        totps.delete(dsl, userId)
        recoveryCodes.delete(dsl, userId)
        passkeys.deleteOfUser(dsl, userId)
        deviceCodes.delete(dsl, userId)
    }

    private fun load(
        dsl: DSLContext,
        id: UUID,
    ): User = users.find(dsl, id) ?: throw UserNotFound(id)

    /** Locks them, so two admins removing each other at once cannot both count on the other. Load the user after this. */
    internal fun otherActiveAdmins(
        dsl: DSLContext,
        userId: UUID,
    ): Int = (users.lockActiveAdmins(dsl) - userId).size

    private fun User.view() = UserView(id, role, status, version, directoryState)
}
