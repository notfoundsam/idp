package idp.identity.application

import idp.identity.adapters.persistence.DirectoryTokens
import idp.identity.adapters.persistence.EmailChangeNotices
import idp.identity.adapters.persistence.EmailChanges
import idp.identity.adapters.persistence.Groups
import idp.identity.adapters.persistence.Invitations
import idp.identity.adapters.persistence.PasswordResets
import idp.identity.adapters.persistence.UserNotices
import idp.identity.adapters.persistence.UserProfiles
import idp.identity.adapters.persistence.Users
import idp.identity.domain.Email
import idp.identity.domain.Logins
import idp.identity.domain.SealedLogin
import idp.identity.domain.User
import idp.identity.domain.Username
import idp.sharedkernel.audit.Actor
import idp.sharedkernel.audit.AuditLog
import idp.sharedkernel.audit.AuditRecord
import idp.sharedkernel.audit.AuditTarget
import idp.sharedkernel.crypto.FieldCipher
import idp.sharedkernel.crypto.FieldContext
import idp.sharedkernel.crypto.KeyHierarchy
import idp.sharedkernel.domain.Conflict
import idp.sharedkernel.domain.DomainRuleViolation
import idp.sharedkernel.outbox.NewEvent
import idp.sharedkernel.outbox.OutboxPublisher
import idp.sharedkernel.security.UserRole
import idp.sharedkernel.security.UserStatus
import idp.sharedkernel.tenant.TenantTransaction
import org.jooq.DSLContext
import java.time.Clock
import java.util.UUID

private const val MANAGED = "user.directory_managed"
private const val CHANGED = "user.directory_changed"
private const val RELEASED = "user.directory_released"
private const val DISCONNECTED = "directory.disconnected"
private const val MAX_EXTERNAL_ID_LENGTH = 256

class DirectoryUserExists : Conflict("The tenant already has a user with this login or external ID")

/** A directory token is weaker than an admin: with the address of one it could take the account over by a password reset. */
class AdminLoginFixed(
    id: UUID,
) : DomainRuleViolation("User $id is an admin, whose logins a directory does not change")

class InvalidExternalId : DomainRuleViolation("An external ID has 1 to $MAX_EXTERNAL_ID_LENGTH characters and no control characters")

/** A field left null stays as it is. [login] is an email or a username. Not a data class: `toString` must not print it or the name. */
class DirectoryChange(
    val login: String? = null,
    val name: String? = null,
    val externalId: String? = null,
    val active: Boolean? = null,
)

/**
 * [login] is what the directory calls the user by. For one it has not named yet, it is the login it looked for, else the email, else the
 * username. [active] is false for a user an admin blocked too. Not a data class, for the same reason as [DirectoryChange].
 */
class DirectoryUser(
    val id: UUID,
    val login: String,
    val email: String?,
    val name: String?,
    val externalId: String?,
    val active: Boolean,
    val version: Long,
)

/** [stopped] when the change ended the user's access, so the caller ends the sessions in the same transaction. */
class DirectoryOutcome(
    val user: DirectoryUser,
    val stopped: Boolean,
)

/** What a directory calls a user by. Not a data class, for the same reason as [DirectoryChange]. */
private class NamedLogin(
    val logins: Logins,
    val index: ByteArray,
) {
    val kind = if (logins.email != null) LoginKind.EMAIL else LoginKind.USERNAME
    val value = checkNotNull(logins.email?.value ?: logins.username?.value)
}

/**
 * What the directory of the customer may do to users. It gives them their login and name and says who is still there. It decides no
 * role, and it undoes no block by an admin.
 */
class DirectoryService(
    private val transaction: TenantTransaction,
    private val keys: KeyHierarchy,
    private val audit: AuditLog,
    private val outbox: OutboxPublisher,
    private val identity: IdentityService,
    private val clock: Clock = Clock.systemUTC(),
) {
    private val users = Users()
    private val profiles = UserProfiles()
    private val invitations = Invitations()
    private val passwordResets = PasswordResets()
    private val emailChanges = EmailChanges()
    private val emailNotices = EmailChangeNotices()
    private val notices = UserNotices()
    private val groups = Groups()
    private val tokens = DirectoryTokens()

    /** Refused for a login that is there, unless the directory deleted that user before: then they come back. */
    fun create(
        login: String,
        change: DirectoryChange,
        actor: Actor,
        ip: String? = null,
    ): DirectoryOutcome =
        transaction.execute { dsl ->
            val named = named(login)
            users.lockLogin(dsl, named.index)
            val existing = users.holderOf(dsl, named)
            if (existing != null && existing.directoryState != DirectoryState.RELEASED) throw DirectoryUserExists()
            val id =
                existing?.id ?: run {
                    identity.ensureRoomForUser(dsl)
                    identity.create(dsl, named.logins, UserRole.USER, change.name?.let(identity::checkedName), actor, ip)
                }
            apply(dsl, id, DirectoryChange(login, change.name, change.externalId, change.active ?: true), actor, ip)
        }

    /** The directory manages the user from here on, also one it did not create. */
    fun change(
        id: UUID,
        change: DirectoryChange,
        actor: Actor,
        ip: String? = null,
    ): DirectoryOutcome = transaction.execute { dsl -> apply(dsl, visible(dsl, id).id, change, actor, ip) }

    /** The user is blocked and no longer managed, and never erased: that is for an admin alone. */
    fun release(
        id: UUID,
        actor: Actor,
        ip: String? = null,
    ) {
        transaction.execute { dsl ->
            val others = identity.otherActiveAdmins(dsl, id)
            val user = visible(dsl, id)
            if (!user.managed) throw UserNotFound(id)
            val stopped = user.releaseByDirectory(others)
            if (stopped) recordStop(dsl, user, actor, ip)
            val version = users.save(dsl, user)
            if (stopped) identity.announceChange(dsl, id, version)
            audit.recordChange(AuditRecord(actor, RELEASED, AuditTarget.user(id), ip))
        }
    }

    /**
     * For a tenant that leaves its directory. Every token ends, and users and groups are free to change again. Whoever the directory
     * blocked stays blocked, and an admin may bring them back.
     */
    fun disconnect(
        actor: Actor,
        ip: String? = null,
    ) {
        transaction.execute { dsl ->
            tokens.notRevoked(dsl).forEach { tokens.revoke(dsl, it.id, clock.instant()) }
            val counts = mapOf("users" to users.disconnectDirectory(dsl).toString(), "groups" to groups.disconnectDirectory(dsl).toString())
            audit.recordChange(AuditRecord(actor, DISCONNECTED, ip = ip, details = counts))
        }
    }

    fun managedCounts(): Pair<Int, Int> = transaction.execute { dsl -> users.countManaged(dsl) to groups.countManaged(dsl) }

    fun find(id: UUID): DirectoryUser? = transaction.execute { dsl -> users.find(dsl, id)?.takeIf(::isVisible)?.let { view(dsl, it) } }

    fun findByEmail(email: String): DirectoryUser? =
        transaction.execute { dsl ->
            users.findByEmailIndex(dsl, identity.emailIndex(email))?.takeIf(::isVisible)?.let { view(dsl, it, LoginKind.EMAIL) }
        }

    /**
     * Whoever the directory calls by [login], or a user it has not named yet by either login. One it named is not found by the other: a
     * second person in the directory could be joined to the account.
     */
    fun findByLogin(login: String): DirectoryUser? =
        transaction.execute { dsl ->
            val kind = kindOf(login)
            identity
                .findByLogin(dsl, login)
                ?.takeIf { isVisible(it) && (it.directoryLogin == null || it.directoryLogin == kind) }
                ?.let { view(dsl, it, kind) }
        }

    fun findByExternalId(externalId: String): DirectoryUser? =
        transaction.execute { dsl -> users.findByExternalId(dsl, keys.blindIndex().externalId(externalId))?.let { find(it.id) } }

    /** The users a directory manages, from [offset], and how many there are. */
    fun managed(
        offset: Int,
        limit: Int,
    ): Pair<List<DirectoryUser>, Int> =
        transaction.execute { dsl -> views(dsl, users.managed(dsl, offset, limit)) to users.countManaged(dsl) }

    private fun apply(
        dsl: DSLContext,
        id: UUID,
        change: DirectoryChange,
        actor: Actor,
        ip: String?,
    ): DirectoryOutcome {
        val others = if (change.active == false) identity.otherActiveAdmins(dsl, id) else 0
        val user = users.find(dsl, id) ?: throw UserNotFound(id)
        val before = user.directoryState
        val renamed = change.name?.let { identity.rename(dsl, id, identity.checkedName(it)) } ?: false
        val linked = change.externalId?.let { link(dsl, id, it) } ?: false
        val loginBefore = user.directoryLogin
        val moves = change.login?.let { move(dsl, user, named(it)) }.orEmpty()
        val moved = moves.isNotEmpty()
        if (before == null) emailChanges.delete(dsl, id)

        val stopped = change.active == false && user.deactivateByDirectory(others)
        val resumed = change.active == true && resume(dsl, user)
        if (change.active == null && !user.managed) user.activateByDirectory()

        val changed = moved || user.directoryLogin != loginBefore || user.directoryState != before || stopped || resumed
        val version = if (changed) users.save(dsl, user) else user.version
        if (before == null) audit.recordChange(AuditRecord(actor, MANAGED, AuditTarget.user(id), ip))
        if (renamed || linked) audit.recordChange(AuditRecord(actor, CHANGED, AuditTarget.user(id), ip))
        if (renamed || moved || stopped || resumed) identity.announceChange(dsl, id, version)
        if (moved) tellMoved(dsl, user, version, moves, actor, ip)
        if (stopped) recordStop(dsl, user, actor, ip)
        if (resumed) audit.recordChange(AuditRecord(actor, UNBLOCKED, AuditTarget.user(id), ip))
        if (resumed && !moved) invite(user, actor, ip)
        return DirectoryOutcome(find(id) ?: throw UserNotFound(id), stopped)
    }

    /** Whoever returns takes a place under the user limit, as one an admin unblocks does. */
    private fun resume(
        dsl: DSLContext,
        user: User,
    ): Boolean = user.activateByDirectory().also { back -> if (back) identity.ensureRoomForUser(dsl) }

    private fun recordStop(
        dsl: DSLContext,
        user: User,
        actor: Actor,
        ip: String?,
    ) {
        invitations.delete(dsl, user.id)
        passwordResets.delete(dsl, user.id)
        audit.recordChange(AuditRecord(actor, BLOCKED, AuditTarget.user(user.id), ip))
    }

    private fun link(
        dsl: DSLContext,
        id: UUID,
        externalId: String,
    ): Boolean {
        if (externalId.isEmpty() ||
            externalId.length > MAX_EXTERNAL_ID_LENGTH ||
            externalId.any(Char::isISOControl)
        ) {
            throw InvalidExternalId()
        }
        val index = keys.blindIndex().externalId(externalId)
        val holder = users.findByExternalId(dsl, index)
        if (holder?.id == id) return false
        if (holder != null) throw DirectoryUserExists()
        users.saveExternalId(dsl, id, index, keys.userCipher(id).encrypt(externalId.toByteArray(), FieldContext(EXTERNAL_ID_FIELD, id)))
        return true
    }

    /**
     * What the journal says of the new login, or nothing when the user had it. Notes an old address before it goes, so its owner is told,
     * and leaves a notice where there was none. An invited user has not used their login yet. The lock on the user waits for an admin who
     * is issuing a reset, so it is there to be deleted.
     */
    private fun move(
        dsl: DSLContext,
        user: User,
        login: NamedLogin,
    ): List<String> {
        val email = user.email
        val username = user.username
        val field = if (login.kind == LoginKind.EMAIL) EMAIL_FIELD else USERNAME_FIELD
        val ciphertext = keys.userCipher(user.id).encrypt(login.value.toByteArray(), FieldContext(field, user.id))
        if (!user.nameByDirectory(login.kind, SealedLogin(login.index, ciphertext))) return emptyList()
        emailChanges.delete(dsl, user.id)
        users.lockLogin(dsl, login.index)
        users.lock(dsl, user.id)
        if (users.holderOf(dsl, login).let { it != null && it.id != user.id }) throw DirectoryUserExists()
        passwordResets.delete(dsl, user.id)
        if (user.email == null) notices.deleteOfKind(dsl, user.id, UserNoticeKind.EMAIL_ADDED)
        if (user.accepted && user.email !== email) {
            val now = clock.instant()
            if (email == null) {
                notices.add(dsl, user.id, UserNoticeKind.EMAIL_ADDED, now)
            } else {
                emailNotices.add(dsl, user.id, email.ciphertext, now.plus(EMAIL_NOTICE_TTL))
            }
        }
        return listOfNotNull(
            USERNAME_CHANGED.takeIf { user.username !== username },
            EMAIL_REMOVED.takeIf { email != null && user.email == null },
            IdentityEvents.EMAIL_CHANGED.takeIf { user.email != null && user.email !== email },
        )
    }

    /** The link of an invitation went to the old address or names the old username, so it goes and a new address gets its own. */
    private fun tellMoved(
        dsl: DSLContext,
        user: User,
        version: Long,
        moves: List<String>,
        actor: Actor,
        ip: String?,
    ) {
        moves.forEach { audit.recordChange(AuditRecord(actor, it, AuditTarget.user(user.id), ip)) }
        if (!user.accepted) {
            invitations.delete(dsl, user.id)
            invite(user, actor, ip)
        } else if (moves.any { it != USERNAME_CHANGED }) {
            outbox.publish(dsl, NewEvent(IdentityEvents.AGGREGATE, user.id, version, IdentityEvents.EMAIL_CHANGED))
        }
    }

    /** One without an email waits for an admin to hand a link over. */
    private fun invite(
        user: User,
        actor: Actor,
        ip: String?,
    ) {
        if (user.status == UserStatus.INVITED && user.email != null) identity.resendInvitation(user.id, actor, ip)
    }

    private fun visible(
        dsl: DSLContext,
        id: UUID,
    ): User = users.find(dsl, id)?.takeIf(::isVisible) ?: throw UserNotFound(id)

    private fun isVisible(user: User): Boolean = user.directoryState != DirectoryState.RELEASED

    private fun kindOf(login: String): LoginKind = if (Email.isMeant(login)) LoginKind.EMAIL else LoginKind.USERNAME

    private fun named(login: String): NamedLogin =
        when (kindOf(login)) {
            LoginKind.EMAIL -> Email.of(login).let { NamedLogin(Logins(it), identity.emailIndex(it.value)) }
            LoginKind.USERNAME -> Username.of(login).let { NamedLogin(Logins(email = null, it), identity.usernameIndex(it.value)) }
        }

    private fun Users.holderOf(
        dsl: DSLContext,
        login: NamedLogin,
    ): User? = if (login.kind == LoginKind.EMAIL) findByEmailIndex(dsl, login.index) else findByUsernameIndex(dsl, login.index)

    private fun view(
        dsl: DSLContext,
        user: User,
        asked: LoginKind? = null,
    ): DirectoryUser = views(dsl, listOf(user), asked).single()

    private fun views(
        dsl: DSLContext,
        found: List<User>,
        asked: LoginKind? = null,
    ): List<DirectoryUser> {
        val ids = found.map { it.id }
        val ciphers = keys.userCiphers(ids)
        val externalIds = users.externalIdsOf(dsl, ids)
        return found.map { user ->
            val cipher = ciphers.getValue(user.id)
            val email = cipher.read(user.email?.ciphertext, EMAIL_FIELD, user.id)
            val username = cipher.read(user.username?.ciphertext, USERNAME_FIELD, user.id)
            val shown = user.directoryLogin ?: asked ?: if (email != null) LoginKind.EMAIL else LoginKind.USERNAME
            DirectoryUser(
                user.id,
                checkNotNull(if (shown == LoginKind.EMAIL) email else username),
                email,
                cipher.read(profiles.find(dsl, user.id)?.nameCiphertext, NAME_FIELD, user.id),
                cipher.read(externalIds[user.id], EXTERNAL_ID_FIELD, user.id),
                user.status != UserStatus.BLOCKED,
                user.version,
            )
        }
    }

    private fun FieldCipher.read(
        ciphertext: ByteArray?,
        field: String,
        userId: UUID,
    ): String? = ciphertext?.let { decrypt(it, FieldContext(field, userId)).decodeToString() }
}
