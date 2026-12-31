package idp.identity.application

import idp.identity.adapters.persistence.DirectoryTokens
import idp.identity.adapters.persistence.EmailChangeNotices
import idp.identity.adapters.persistence.EmailChanges
import idp.identity.adapters.persistence.Groups
import idp.identity.adapters.persistence.Invitations
import idp.identity.adapters.persistence.PasswordResets
import idp.identity.adapters.persistence.UserProfiles
import idp.identity.adapters.persistence.Users
import idp.identity.domain.Email
import idp.identity.domain.Logins
import idp.identity.domain.SealedLogin
import idp.identity.domain.User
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

class DirectoryUserExists : Conflict("The tenant already has a user with this address or external ID")

/** A directory token is weaker than an admin: with the address of one it could take the account over by a password reset. */
class AdminAddressFixed(
    id: UUID,
) : DomainRuleViolation("User $id is an admin, whose address a directory does not change")

class InvalidExternalId : DomainRuleViolation("An external ID has 1 to $MAX_EXTERNAL_ID_LENGTH characters and no control characters")

/** A field left null stays as it is. Not a data class: `toString` must not print the address or the name. */
class DirectoryChange(
    val email: String? = null,
    val name: String? = null,
    val externalId: String? = null,
    val active: Boolean? = null,
)

/** [active] is false for a user an admin blocked too. Not a data class, for the same reason as [DirectoryChange]. */
class DirectoryUser(
    val id: UUID,
    val email: String,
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

/**
 * What the directory of the customer may do to users. It gives them their address and name and says who is still there. It decides no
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
    private val groups = Groups()
    private val tokens = DirectoryTokens()

    /** Refused for an address that is there, unless the directory deleted that user before: then they come back. */
    fun create(
        email: String,
        change: DirectoryChange,
        actor: Actor,
        ip: String? = null,
    ): DirectoryOutcome {
        val address = Email.of(email)
        return transaction.execute { dsl ->
            val index = identity.emailIndex(address.value)
            users.lockLogin(dsl, index)
            val existing = users.findByEmailIndex(dsl, index)
            if (existing != null && existing.directoryState != DirectoryState.RELEASED) throw DirectoryUserExists()
            val id =
                existing?.id ?: run {
                    identity.ensureRoomForUser(dsl)
                    identity.create(dsl, Logins(address), UserRole.USER, change.name?.let(identity::checkedName), actor, ip)
                }
            apply(dsl, id, DirectoryChange(null, change.name, change.externalId, change.active ?: true), actor, ip)
        }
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
        transaction.execute { dsl -> users.findByEmailIndex(dsl, identity.emailIndex(email))?.let { find(it.id) } }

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
        val moved = change.email?.let { move(dsl, user, Email.of(it)) } ?: false
        if (before == null) emailChanges.delete(dsl, id)

        val stopped = change.active == false && user.deactivateByDirectory(others)
        val resumed = change.active == true && resume(dsl, user)
        if (change.active == null && !user.managed) user.activateByDirectory()

        val version = if (moved || user.directoryState != before || stopped || resumed) users.save(dsl, user) else user.version
        if (before == null) audit.recordChange(AuditRecord(actor, MANAGED, AuditTarget.user(id), ip))
        if (renamed || linked) audit.recordChange(AuditRecord(actor, CHANGED, AuditTarget.user(id), ip))
        if (renamed || moved || stopped || resumed) identity.announceChange(dsl, id, version)
        if (moved) tellMoved(dsl, user, version, actor, ip)
        if (stopped) recordStop(dsl, user, actor, ip)
        if (resumed) audit.recordChange(AuditRecord(actor, UNBLOCKED, AuditTarget.user(id), ip))
        if (resumed && !moved && user.status == UserStatus.INVITED) identity.resendInvitation(id, actor, ip)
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

    /** Notes the old address before it goes, so its owner is told. An invited user has not used theirs yet. */
    private fun move(
        dsl: DSLContext,
        user: User,
        address: Email,
    ): Boolean {
        val index = identity.emailIndex(address.value)
        if (index.contentEquals(user.email?.index)) return false
        if (user.role == UserRole.TENANT_ADMIN) throw AdminAddressFixed(user.id)
        users.lockLogin(dsl, index)
        if (users.findByEmailIndex(dsl, index) != null) throw DirectoryUserExists()
        val before = user.email
        if (user.accepted && before != null) emailNotices.add(dsl, user.id, before.ciphertext, clock.instant().plus(EMAIL_NOTICE_TTL))
        val ciphertext = keys.userCipher(user.id).encrypt(address.value.toByteArray(), FieldContext(EMAIL_FIELD, user.id))
        user.changeEmail(SealedLogin(index, ciphertext))
        passwordResets.delete(dsl, user.id)
        emailChanges.delete(dsl, user.id)
        return true
    }

    /** The link of an invitation went to the old address, so the new one gets its own. */
    private fun tellMoved(
        dsl: DSLContext,
        user: User,
        version: Long,
        actor: Actor,
        ip: String?,
    ) {
        audit.recordChange(AuditRecord(actor, IdentityEvents.EMAIL_CHANGED, AuditTarget.user(user.id), ip))
        if (user.accepted) {
            outbox.publish(dsl, NewEvent(IdentityEvents.AGGREGATE, user.id, version, IdentityEvents.EMAIL_CHANGED))
        } else {
            invitations.delete(dsl, user.id)
            if (user.status == UserStatus.INVITED) identity.resendInvitation(user.id, actor, ip)
        }
    }

    private fun visible(
        dsl: DSLContext,
        id: UUID,
    ): User = users.find(dsl, id)?.takeIf(::isVisible) ?: throw UserNotFound(id)

    /** A directory knows people by their email, so one without is none of its business. */
    private fun isVisible(user: User): Boolean = user.directoryState != DirectoryState.RELEASED && user.email != null

    private fun view(
        dsl: DSLContext,
        user: User,
    ): DirectoryUser = views(dsl, listOf(user)).single()

    private fun views(
        dsl: DSLContext,
        found: List<User>,
    ): List<DirectoryUser> {
        val ids = found.map { it.id }
        val ciphers = keys.userCiphers(ids)
        val externalIds = users.externalIdsOf(dsl, ids)
        return found.map { user ->
            val cipher = ciphers.getValue(user.id)
            DirectoryUser(
                user.id,
                checkNotNull(cipher.read(user.email?.ciphertext, EMAIL_FIELD, user.id)),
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
