package idp.identity.application

import idp.identity.adapters.persistence.NOTICES_PER_KIND
import idp.identity.adapters.persistence.UserNotices
import idp.sharedkernel.audit.Actor
import idp.sharedkernel.audit.AuditLog
import idp.sharedkernel.audit.AuditRecord
import idp.sharedkernel.audit.AuditTarget
import idp.sharedkernel.tenant.TenantTransaction
import java.time.Duration
import java.time.Instant
import java.util.UUID

private const val NOTICES_CONFIRMED = "user.notices_confirmed"
private const val NOTICES = "notices"

/** What changed in how a user signs in, told at a later login to a user whom no mail reaches. */
enum class UserNoticeKind {
    PASSKEY_ADDED,
    TOTP_ADDED,
    PASSWORD_RESET,
    MFA_RESET,
    EMAIL_ADDED,
}

data class UserNoticeView(
    val id: UUID,
    val kind: UserNoticeKind,
    val occurredAt: Instant,
)

/**
 * Shows what changed how a user signs in, until they confirm it. A change waits for [hold] first: whoever made it signs in right after
 * it, so the owner would learn nothing, and somebody who took the account over could confirm it away at once.
 */
class UserNoticeService(
    private val transaction: TenantTransaction,
    private val audit: AuditLog,
    private val hold: Duration = Duration.ofMinutes(15),
) {
    private val notices = UserNotices()

    init {
        require(!hold.isNegative) { "The hold of a notice must not be negative, not $hold" }
    }

    /** What the login that began at [loginStartedAt] shows, the newest first. At most [MOST] of them, because no more are kept. */
    fun dueAt(
        userId: UUID,
        loginStartedAt: Instant,
    ): List<UserNoticeView> =
        transaction.execute { dsl ->
            notices.ofUser(dsl, userId, until = loginStartedAt.minus(hold)).map { UserNoticeView(it.id, it.kind, it.occurredAt) }
        }

    /** Those of [ids] that are gone already or belong to somebody else are left out without a word. */
    fun confirm(
        userId: UUID,
        ids: Set<UUID>,
        actor: Actor,
        ip: String? = null,
    ) {
        transaction.execute { dsl ->
            val confirmed = notices.delete(dsl, userId, ids)
            if (confirmed.isEmpty()) return@execute
            val details = mapOf(NOTICES to confirmed.distinct().sorted().joinToString(",") { it.name })
            audit.recordChange(AuditRecord(actor, NOTICES_CONFIRMED, AuditTarget.user(userId), ip, details))
        }
    }

    companion object {
        val MOST: Int = NOTICES_PER_KIND * UserNoticeKind.entries.size
    }
}
