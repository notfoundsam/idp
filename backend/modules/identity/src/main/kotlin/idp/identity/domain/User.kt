package idp.identity.domain

import idp.identity.application.AdminLoginFixed
import idp.identity.application.DirectoryState
import idp.identity.application.LoginKind
import idp.sharedkernel.domain.Conflict
import idp.sharedkernel.domain.DomainRuleViolation
import idp.sharedkernel.security.UserRole
import idp.sharedkernel.security.UserRole.TENANT_ADMIN
import idp.sharedkernel.security.UserStatus
import idp.sharedkernel.security.UserStatus.ACTIVE
import idp.sharedkernel.security.UserStatus.BLOCKED
import idp.sharedkernel.security.UserStatus.INVITED
import java.util.UUID

class ForbiddenUserChange(
    message: String,
) : DomainRuleViolation(message)

class LastAdminRequired(
    id: UUID,
) : DomainRuleViolation("User $id is the last admin of the tenant")

class EmailTaken : DomainRuleViolation("The tenant already has a user with this email")

class UsernameTaken : DomainRuleViolation("The tenant already has a user with this username")

class EmailRequired(
    id: UUID,
) : DomainRuleViolation("User $id has no email")

/** Its link for a new password would pass from the mailbox to an admin, which only an account that began without an email accepts. */
class EmailNotRemovable(
    id: UUID,
) : DomainRuleViolation("The account of user $id did not begin without an email")

/** The directory of the customer says otherwise, and it is the one who decides. */
class DirectoryDecides(
    message: String,
) : Conflict(message)

/** Answers for login and status. The profile and each credential are aggregates of their own, linked by ID. */
internal class User(
    val id: UUID,
    email: SealedLogin?,
    username: SealedLogin?,
    role: UserRole,
    status: UserStatus,
    val version: Long,
    accepted: Boolean = false,
    directoryState: DirectoryState? = null,
    blockedByDirectory: Boolean = false,
    emailAdded: Boolean = false,
    directoryLogin: LoginKind? = null,
) {
    /** Whether the user has taken an invitation once, and so has a way to log in. */
    var accepted = accepted
        private set
    var directoryState = directoryState
        private set
    var blockedByDirectory = blockedByDirectory
        private set

    val managed: Boolean get() = directoryState == DirectoryState.ACTIVE || directoryState == DirectoryState.INACTIVE
    var email = email
        private set

    /** The login the directory calls the user by. Null until it names one, and for a user it does not manage. */
    var directoryLogin = directoryLogin
        private set

    /** Whether the account was without an email, and this one came later. */
    var emailAdded = emailAdded
        private set
    var username = username
        private set
    var role = role
        private set
    var status = status
        private set

    init {
        ensureFit(role)
    }

    fun activate() {
        move(INVITED, to = ACTIVE)
        accepted = true
    }

    /** Only for a customer proved outside the system: it is the one way back to [INVITED], and it skips the rule on the last admin. */
    fun reinvite() {
        role = TENANT_ADMIN
        status = INVITED
        accepted = false
        directoryState = null
        directoryLogin = null
        blockedByDirectory = false
    }

    fun changeEmail(email: SealedLogin) {
        if (this.email == null) emailAdded = true
        this.email = email
    }

    fun removeEmail() {
        if (managed) throw DirectoryDecides("The directory manages user $id")
        if (!emailAdded) throw EmailNotRemovable(id)
        if (username == null) throw LoginRequired()
        if (role == TENANT_ADMIN) throw EmailRequired(id)
        email = null
        emailAdded = false
    }

    /**
     * Takes [login] from the directory and answers whether the user signs in with something new. A username in place of the email it
     * named takes that email away: a mailbox somebody lost must not open the account. Otherwise the login of the other kind stays. An
     * admin keeps both as they are.
     */
    fun nameByDirectory(
        kind: LoginKind,
        login: SealedLogin,
    ): Boolean {
        val losesEmail = kind == LoginKind.USERNAME && directoryLogin == LoginKind.EMAIL
        val held = loginOf(kind)?.index.contentEquals(login.index)
        if (role == TENANT_ADMIN && (losesEmail || !held)) throw AdminLoginFixed(id)
        directoryLogin = kind
        when {
            held -> Unit
            kind == LoginKind.EMAIL -> changeEmail(login)
            else -> username = login
        }
        if (losesEmail) {
            email = null
            emailAdded = false
        }
        return losesEmail || !held
    }

    private fun loginOf(kind: LoginKind): SealedLogin? = if (kind == LoginKind.EMAIL) email else username

    /** Null takes it away. While a directory manages the user, it is the one who gives the logins. */
    fun changeUsername(username: SealedLogin?) {
        if (managed) throw DirectoryDecides("The directory manages user $id")
        if (username == null && email == null) throw LoginRequired()
        this.username = username
    }

    /** Over a block by the directory it makes the block one of the admin, which the directory cannot undo. */
    fun block(otherActiveAdmins: Int) {
        if (status == BLOCKED && blockedByDirectory) {
            blockedByDirectory = false
            return
        }
        ensureNotLastAdmin(otherActiveAdmins)
        move(ACTIVE, to = BLOCKED)
    }

    /** Refused while the directory says the user is gone: the admin would let a leaver back in. */
    fun unblock() {
        if (directoryState == DirectoryState.INACTIVE) throw DirectoryDecides("The directory deactivated user $id")
        if (directoryState == DirectoryState.RELEASED) directoryState = null
        returnFromBlock()
    }

    /** The directory manages the user from now on. True when this took back its own block. */
    fun activateByDirectory(): Boolean {
        directoryState = DirectoryState.ACTIVE
        if (!blockedByDirectory) return false
        returnFromBlock()
        return true
    }

    /** Stops an invited user too, unlike an admin. A block by an admin stays one. True when this blocked the user. */
    fun deactivateByDirectory(otherActiveAdmins: Int): Boolean {
        if (status == BLOCKED) {
            directoryState = DirectoryState.INACTIVE
            return false
        }
        ensureNotLastAdmin(otherActiveAdmins)
        directoryState = DirectoryState.INACTIVE
        status = BLOCKED
        blockedByDirectory = true
        return true
    }

    /** The directory deleted the user, who stays here blocked until an admin or the directory brings them back. */
    fun releaseByDirectory(otherActiveAdmins: Int): Boolean =
        deactivateByDirectory(otherActiveAdmins).also {
            directoryState = DirectoryState.RELEASED
            directoryLogin = null
        }

    private fun returnFromBlock() {
        move(BLOCKED, to = if (accepted) ACTIVE else INVITED)
        blockedByDirectory = false
    }

    fun changeRole(
        role: UserRole,
        otherActiveAdmins: Int,
    ) {
        if (role != TENANT_ADMIN) ensureNotLastAdmin(otherActiveAdmins)
        ensureFit(role)
        this.role = role
    }

    fun ensureErasable(otherActiveAdmins: Int) = ensureNotLastAdmin(otherActiveAdmins)

    /** What the tenant and the platform have to tell an admin goes by mail, and so does the way back of an only admin. */
    private fun ensureFit(role: UserRole) {
        if (role == TENANT_ADMIN && email == null) throw EmailRequired(id)
    }

    /** Only an active admin can replace this one: an invitation may expire, and a blocked admin cannot act. */
    private fun ensureNotLastAdmin(otherActiveAdmins: Int) {
        if (role == TENANT_ADMIN && status != BLOCKED && otherActiveAdmins == 0) throw LastAdminRequired(id)
    }

    private fun move(
        from: UserStatus,
        to: UserStatus,
    ) {
        if (status != from) throw ForbiddenUserChange("A user cannot go from $status to $to")
        status = to
    }

    companion object {
        fun invited(
            id: UUID,
            email: SealedLogin?,
            username: SealedLogin?,
            role: UserRole,
        ) = User(id, email, username, role, INVITED, version = 0)
    }
}
