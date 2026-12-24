package idp.identity.adapters.persistence

import idp.db.jooq.tenant.tables.Users.USERS
import idp.db.jooq.tenant.tables.records.UsersRecord
import idp.identity.domain.User
import idp.sharedkernel.persistence.VersionedUpdate
import idp.sharedkernel.security.UserRole
import idp.sharedkernel.security.UserStatus
import org.jooq.DSLContext
import java.util.UUID

/** Advisory locks are shared by every schema of the database: this class keeps the key apart from those of other uses. */
private const val USER_LIMIT_LOCK = 1_746_220_115

internal class Users {
    private val versioned = VersionedUpdate(USERS, USERS.ID, USERS.VERSION)

    /** False when the tenant already has this email. */
    fun add(
        dsl: DSLContext,
        user: User,
    ): Boolean =
        dsl
            .insertInto(USERS)
            .set(USERS.ID, user.id)
            .set(USERS.EMAIL_INDEX, user.emailIndex)
            .set(USERS.EMAIL_CIPHERTEXT, user.emailCiphertext)
            .set(USERS.ROLE, user.role.name)
            .set(USERS.STATUS, user.status.name)
            .onConflict(USERS.EMAIL_INDEX)
            .doNothing()
            .execute() == 1

    fun find(
        dsl: DSLContext,
        id: UUID,
    ): User? = dsl.selectFrom(USERS).where(USERS.ID.eq(id)).fetchOne(::toUser)

    /** Without a key update, so a login that opens a session of the user does not wait for it. */
    fun lock(
        dsl: DSLContext,
        id: UUID,
    ): Boolean =
        dsl
            .select(USERS.ID)
            .from(USERS)
            .where(USERS.ID.eq(id))
            .forNoKeyUpdate()
            .fetchOne() != null

    fun findByEmailIndex(
        dsl: DSLContext,
        index: ByteArray,
    ): User? = dsl.selectFrom(USERS).where(USERS.EMAIL_INDEX.eq(index)).fetchOne(::toUser)

    fun firstAdmin(dsl: DSLContext): UUID? =
        dsl
            .select(USERS.ID)
            .from(USERS)
            .where(USERS.ROLE.eq(UserRole.TENANT_ADMIN.name))
            .orderBy(USERS.CREATED_AT, USERS.ID)
            .limit(1)
            .fetchOne(USERS.ID)

    /**
     * Held until the transaction ends, so two creations at the limit cannot both count the last free place. Transaction-scoped, so it
     * stays safe with PgBouncer in transaction mode. Tenants whose keys collide only wait for each other.
     */
    fun lockLimit(
        dsl: DSLContext,
        tenantId: UUID,
    ) {
        dsl.fetch("SELECT pg_advisory_xact_lock(?, ?)", USER_LIMIT_LOCK, tenantId.hashCode())
    }

    /** What the user limit counts: a blocked user is left out. */
    fun countInvitedOrActive(dsl: DSLContext): Long =
        dsl.fetchCount(USERS, USERS.STATUS.`in`(UserStatus.INVITED.name, UserStatus.ACTIVE.name)).toLong()

    fun activeAdmins(dsl: DSLContext): List<UUID> =
        dsl
            .select(USERS.ID)
            .from(USERS)
            .where(USERS.ROLE.eq(UserRole.TENANT_ADMIN.name), USERS.STATUS.eq(UserStatus.ACTIVE.name))
            .orderBy(USERS.ID)
            .fetch(USERS.ID)

    /** Sorted, so two callers cannot deadlock on each other's rows. */
    fun lockActiveAdmins(dsl: DSLContext): Set<UUID> =
        dsl
            .select(USERS.ID)
            .from(USERS)
            .where(USERS.ROLE.eq(UserRole.TENANT_ADMIN.name), USERS.STATUS.eq(UserStatus.ACTIVE.name))
            .orderBy(USERS.ID)
            .forUpdate()
            .fetchSet(USERS.ID)

    fun save(
        dsl: DSLContext,
        user: User,
    ): Long =
        versioned.execute(
            dsl,
            user.id,
            user.version,
            mapOf(
                USERS.EMAIL_INDEX to user.emailIndex,
                USERS.EMAIL_CIPHERTEXT to user.emailCiphertext,
                USERS.ROLE to user.role.name,
                USERS.STATUS to user.status.name,
            ),
        )

    fun delete(
        dsl: DSLContext,
        id: UUID,
    ) {
        dsl.deleteFrom(USERS).where(USERS.ID.eq(id)).execute()
    }

    private fun toUser(row: UsersRecord) =
        User(
            row.id!!,
            row.emailIndex!!,
            row.emailCiphertext!!,
            UserRole.valueOf(row.role!!),
            UserStatus.valueOf(row.status!!),
            row.version!!,
        )
}
