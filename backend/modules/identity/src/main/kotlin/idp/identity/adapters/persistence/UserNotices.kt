package idp.identity.adapters.persistence

import idp.db.jooq.tenant.tables.UserNotices.USER_NOTICES
import idp.identity.application.UserNoticeKind
import idp.identity.domain.User
import idp.sharedkernel.scheduling.TenantCleanup
import org.jooq.DSLContext
import java.time.Duration
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.UUID

/** Of each kind, so adding passkeys one after another never pushes out that the password was reset. */
internal const val NOTICES_PER_KIND = 5

private val NOTICE_LIFETIME = Duration.ofDays(90)

internal class StoredNotice(
    val id: UUID,
    val kind: UserNoticeKind,
    val occurredAt: Instant,
)

internal class UserNotices {
    /** Does nothing for a user with an email, whom mails reach. */
    fun addWithoutEmail(
        dsl: DSLContext,
        user: User,
        kind: UserNoticeKind,
        now: Instant,
    ) {
        if (user.email == null) add(dsl, user.id, kind, now)
    }

    /** The oldest of the same kind go beyond [NOTICES_PER_KIND]. */
    fun add(
        dsl: DSLContext,
        userId: UUID,
        kind: UserNoticeKind,
        now: Instant,
    ) {
        dsl
            .insertInto(USER_NOTICES)
            .set(USER_NOTICES.ID, UUID.randomUUID())
            .set(USER_NOTICES.USER_ID, userId)
            .set(USER_NOTICES.KIND, kind.name)
            .set(USER_NOTICES.OCCURRED_AT, now.atOffset(ZoneOffset.UTC))
            .execute()
        val kept =
            dsl
                .select(USER_NOTICES.ID)
                .from(USER_NOTICES)
                .where(USER_NOTICES.USER_ID.eq(userId), USER_NOTICES.KIND.eq(kind.name))
                .orderBy(USER_NOTICES.OCCURRED_AT.desc(), USER_NOTICES.ID)
                .limit(NOTICES_PER_KIND)
        dsl
            .deleteFrom(USER_NOTICES)
            .where(USER_NOTICES.USER_ID.eq(userId), USER_NOTICES.KIND.eq(kind.name), USER_NOTICES.ID.notIn(kept))
            .execute()
    }

    /** The newest first. */
    fun ofUser(
        dsl: DSLContext,
        userId: UUID,
        until: Instant,
    ): List<StoredNotice> =
        dsl
            .select(USER_NOTICES.ID, USER_NOTICES.KIND, USER_NOTICES.OCCURRED_AT)
            .from(USER_NOTICES)
            .where(USER_NOTICES.USER_ID.eq(userId), USER_NOTICES.OCCURRED_AT.le(until.atOffset(ZoneOffset.UTC)))
            .orderBy(USER_NOTICES.OCCURRED_AT.desc(), USER_NOTICES.ID)
            .fetch { StoredNotice(it.value1()!!, UserNoticeKind.valueOf(it.value2()!!), it.value3()!!.toInstant()) }

    fun deleteOfKind(
        dsl: DSLContext,
        userId: UUID,
        kind: UserNoticeKind,
    ) {
        dsl.deleteFrom(USER_NOTICES).where(USER_NOTICES.USER_ID.eq(userId), USER_NOTICES.KIND.eq(kind.name)).execute()
    }

    /** The kinds of those of [ids] that were there and belong to [userId]. */
    fun delete(
        dsl: DSLContext,
        userId: UUID,
        ids: Set<UUID>,
    ): List<UserNoticeKind> =
        dsl
            .deleteFrom(USER_NOTICES)
            .where(USER_NOTICES.USER_ID.eq(userId), USER_NOTICES.ID.`in`(ids))
            .returningResult(USER_NOTICES.KIND)
            .fetch { UserNoticeKind.valueOf(it.value1()!!) }
}

internal class UserNoticeCleanup : TenantCleanup {
    override val name: String = "user-notices"

    override fun delete(
        dsl: DSLContext,
        now: OffsetDateTime,
    ) {
        dsl.deleteFrom(USER_NOTICES).where(USER_NOTICES.OCCURRED_AT.le(now.minus(NOTICE_LIFETIME))).execute()
    }
}
