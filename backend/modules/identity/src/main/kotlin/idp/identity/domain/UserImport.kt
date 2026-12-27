package idp.identity.domain

import idp.identity.application.UserImportReason
import idp.identity.application.UserImportStatus
import idp.identity.application.UserImportStatus.APPLYING
import idp.identity.application.UserImportStatus.CANCELLED
import idp.identity.application.UserImportStatus.CHECKING
import idp.identity.application.UserImportStatus.DONE
import idp.identity.application.UserImportStatus.READY
import idp.identity.application.UserImportStatus.REFUSED
import idp.sharedkernel.domain.Conflict
import java.time.Instant
import java.util.UUID

class ForbiddenImportChange(
    message: String,
) : Conflict(message)

/** One file of users. Nobody is touched until an admin has seen what it would do and started it. */
internal class UserImport(
    val id: UUID,
    val createdAt: Instant,
    val version: Long = 0,
    status: UserImportStatus = CHECKING,
    reason: UserImportReason? = null,
    startedBy: UUID? = null,
) {
    var status = status
        private set
    var reason = reason
        private set
    var startedBy = startedBy
        private set

    val open: Boolean get() = status in OPEN

    fun checked() = move(CHECKING, to = READY)

    fun refuse(reason: UserImportReason) {
        move(CHECKING, to = REFUSED)
        this.reason = reason
    }

    fun start(admin: UUID) {
        move(READY, to = APPLYING)
        startedBy = admin
    }

    fun finish() = move(APPLYING, to = DONE)

    /** What was applied before stays. [reason] is null when an admin asked for it. */
    fun cancel(reason: UserImportReason? = null) {
        if (!open) throw ForbiddenImportChange("Import $id is $status already")
        status = CANCELLED
        this.reason = reason
    }

    private fun move(
        from: UserImportStatus,
        to: UserImportStatus,
    ) {
        if (status != from) throw ForbiddenImportChange("Import $id cannot go from $status to $to")
        status = to
    }

    companion object {
        val OPEN = setOf(CHECKING, READY, APPLYING)
    }
}
