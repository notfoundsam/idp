package idp.identity.domain

import idp.identity.application.DirectoryState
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

/** The directory of the customer says otherwise, and it is the one who decides. */
class DirectoryDecides(
    message: String,
) : Conflict(message)

/** Answers for login and status. The profile and each credential are aggregates of their own, linked by ID. */
internal class User(
    val id: UUID,
    emailIndex: ByteArray,
    emailCiphertext: ByteArray,
    role: UserRole,
    status: UserStatus,
    val version: Long,
    accepted: Boolean = false,
    directoryState: DirectoryState? = null,
    blockedByDirectory: Boolean = false,
) {
    /** Whether the user has taken an invitation once, and so has a way to log in. */
    var accepted = accepted
        private set
    var directoryState = directoryState
        private set
    var blockedByDirectory = blockedByDirectory
        private set

    val managed: Boolean get() = directoryState == DirectoryState.ACTIVE || directoryState == DirectoryState.INACTIVE
    var emailIndex = emailIndex
        private set
    var emailCiphertext = emailCiphertext
        private set
    var role = role
        private set
    var status = status
        private set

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
        blockedByDirectory = false
    }

    fun changeEmail(
        index: ByteArray,
        ciphertext: ByteArray,
    ) {
        emailIndex = index
        emailCiphertext = ciphertext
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
        deactivateByDirectory(otherActiveAdmins).also { directoryState = DirectoryState.RELEASED }

    private fun returnFromBlock() {
        move(BLOCKED, to = if (accepted) ACTIVE else INVITED)
        blockedByDirectory = false
    }

    fun changeRole(
        role: UserRole,
        otherActiveAdmins: Int,
    ) {
        if (role != TENANT_ADMIN) ensureNotLastAdmin(otherActiveAdmins)
        this.role = role
    }

    fun ensureErasable(otherActiveAdmins: Int) = ensureNotLastAdmin(otherActiveAdmins)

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
            emailIndex: ByteArray,
            emailCiphertext: ByteArray,
            role: UserRole,
        ) = User(id, emailIndex, emailCiphertext, role, INVITED, version = 0)
    }
}
