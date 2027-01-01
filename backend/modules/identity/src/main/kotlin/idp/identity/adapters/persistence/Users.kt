package idp.identity.adapters.persistence

import idp.db.jooq.tenant.tables.Invitations.INVITATIONS
import idp.db.jooq.tenant.tables.UserProfiles.USER_PROFILES
import idp.db.jooq.tenant.tables.Users.USERS
import idp.db.jooq.tenant.tables.records.UsersRecord
import idp.identity.application.ActivationLinkState
import idp.identity.application.DirectoryState
import idp.identity.application.LoginKind
import idp.identity.application.PeopleFilter
import idp.identity.application.UserStanding
import idp.identity.domain.SealedLogin
import idp.identity.domain.User
import idp.sharedkernel.persistence.VersionedUpdate
import idp.sharedkernel.security.UserRole
import idp.sharedkernel.security.UserStatus
import org.jooq.Condition
import org.jooq.DSLContext
import org.jooq.impl.DSL
import java.nio.ByteBuffer
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID

/** Advisory locks are shared by every schema of the database: this class keeps the key apart from those of other uses. */
private const val USER_LIMIT_LOCK = 1_746_220_115
private const val LOGIN_LOCK = 1_746_220_116

private val MANAGED = USERS.DIRECTORY_STATE.`in`(DirectoryState.ACTIVE.name, DirectoryState.INACTIVE.name)
private val INVITED_WITHOUT_EMAIL = USERS.EMAIL_INDEX.isNull.and(USERS.STATUS.eq(UserStatus.INVITED.name))

internal class Users {
    private val versioned = VersionedUpdate(USERS, USERS.ID, USERS.VERSION)

    /** False when the tenant already has this email or this username. */
    fun add(
        dsl: DSLContext,
        user: User,
        now: Instant,
    ): Boolean =
        dsl
            .insertInto(USERS)
            .set(USERS.ID, user.id)
            .set(USERS.EMAIL_INDEX, user.email?.index)
            .set(USERS.EMAIL_CIPHERTEXT, user.email?.ciphertext)
            .set(USERS.USERNAME_INDEX, user.username?.index)
            .set(USERS.USERNAME_CIPHERTEXT, user.username?.ciphertext)
            .set(USERS.ROLE, user.role.name)
            .set(USERS.STATUS, user.status.name)
            .set(USERS.INVITED_AT, now.atOffset(ZoneOffset.UTC))
            .onConflictDoNothing()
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

    /** Whoever holds one of these logins, once. */
    fun findByIndexes(
        dsl: DSLContext,
        emails: Collection<ByteArray>,
        usernames: Collection<ByteArray>,
    ): List<User> =
        dsl
            .selectFrom(USERS)
            .where(USERS.EMAIL_INDEX.`in`(emails).or(USERS.USERNAME_INDEX.`in`(usernames)))
            .fetch(::toUser)

    fun findByEmailIndex(
        dsl: DSLContext,
        index: ByteArray,
    ): User? = dsl.selectFrom(USERS).where(USERS.EMAIL_INDEX.eq(index)).fetchOne(::toUser)

    fun findByUsernameIndex(
        dsl: DSLContext,
        index: ByteArray,
    ): User? = dsl.selectFrom(USERS).where(USERS.USERNAME_INDEX.eq(index)).fetchOne(::toUser)

    /**
     * Held until the transaction ends, so of two callers that miss the same login the second finds the user of the first. Logins
     * whose keys collide only wait for each other.
     */
    fun lockLogin(
        dsl: DSLContext,
        index: ByteArray,
    ) {
        dsl.fetch("SELECT pg_advisory_xact_lock(?, ?)", LOGIN_LOCK, ByteBuffer.wrap(index).int)
    }

    /** As [lockLogin] for each, in one order, so two callers with many logins cannot wait for each other. */
    fun lockLogins(
        dsl: DSLContext,
        indexes: Collection<ByteArray>,
    ) = indexes.sortedBy { ByteBuffer.wrap(it).int }.forEach { lockLogin(dsl, it) }

    /** False when the user waits for no invitation, or one was asked for after [unlessSince]. */
    fun markInvited(
        dsl: DSLContext,
        id: UUID,
        now: Instant,
        unlessSince: Instant = now,
    ): Boolean =
        dsl
            .update(USERS)
            .set(USERS.INVITED_AT, now.atOffset(ZoneOffset.UTC))
            .where(
                USERS.ID.eq(id),
                USERS.STATUS.eq(UserStatus.INVITED.name),
                USERS.INVITED_AT.le(unlessSince.atOffset(ZoneOffset.UTC)),
            ).execute() == 1

    fun findByExternalId(
        dsl: DSLContext,
        index: ByteArray,
    ): User? = dsl.selectFrom(USERS).where(USERS.EXTERNAL_ID_INDEX.eq(index)).fetchOne(::toUser)

    /** Those of [ids] the tenant has. */
    fun present(
        dsl: DSLContext,
        ids: Collection<UUID>,
    ): Set<UUID> =
        dsl
            .select(USERS.ID)
            .from(USERS)
            .where(USERS.ID.`in`(ids))
            .fetch { it.value1()!! }
            .toSet()

    /** One array and not a list of values, of which a statement holds only so many. */
    fun standings(
        dsl: DSLContext,
        ids: Collection<UUID>,
    ): Map<UUID, UserStanding> =
        dsl
            .select(USERS.ID, USERS.STATUS, USERS.VERSION, USER_PROFILES.VERSION)
            .from(USERS)
            .leftJoin(USER_PROFILES)
            .on(USER_PROFILES.USER_ID.eq(USERS.ID))
            .where(USERS.ID.eq(DSL.any(*ids.toTypedArray())))
            .fetch()
            .associate { (id, status, version, profile) ->
                id!! to UserStanding(status == UserStatus.BLOCKED.name, version!! + (profile ?: 0))
            }

    fun externalIdsOf(
        dsl: DSLContext,
        ids: Collection<UUID>,
    ): Map<UUID, ByteArray> =
        dsl
            .select(USERS.ID, USERS.EXTERNAL_ID_CIPHERTEXT)
            .from(USERS)
            .where(USERS.ID.`in`(ids), USERS.EXTERNAL_ID_CIPHERTEXT.isNotNull)
            .fetch()
            .associate { it.value1()!! to it.value2()!! }

    /** Outside version, as nobody but the directory knows it. */
    fun saveExternalId(
        dsl: DSLContext,
        id: UUID,
        index: ByteArray,
        ciphertext: ByteArray,
    ) {
        dsl
            .update(USERS)
            .set(USERS.EXTERNAL_ID_INDEX, index)
            .set(USERS.EXTERNAL_ID_CIPHERTEXT, ciphertext)
            .where(USERS.ID.eq(id))
            .execute()
    }

    /** Each user with the time they were created, the newest first. */
    fun page(
        dsl: DSLContext,
        filter: PeopleFilter,
        now: Instant,
        limit: Int,
        offset: Int = 0,
    ): List<Pair<User, Instant>> =
        dsl
            .selectFrom(USERS)
            .where(conditionsOf(filter, now))
            .orderBy(USERS.CREATED_AT.desc(), USERS.ID.desc())
            .limit(limit)
            .offset(offset)
            .fetch { toUser(it) to it.createdAt!!.toInstant() }

    fun count(
        dsl: DSLContext,
        filter: PeopleFilter,
        now: Instant,
    ): Int = dsl.fetchCount(USERS, conditionsOf(filter, now))

    private fun conditionsOf(
        filter: PeopleFilter,
        now: Instant,
    ): List<Condition> =
        listOfNotNull(
            filter.role?.let { USERS.ROLE.eq(it.name) },
            filter.status?.let { USERS.STATUS.eq(it.name) },
            filter.among?.let { USERS.ID.eq(DSL.any(*it.toTypedArray())) },
            when (filter.activationLink) {
                ActivationLinkState.MISSING -> INVITED_WITHOUT_EMAIL.andNotExists(liveInvitation(now))
                ActivationLinkState.LIVE -> INVITED_WITHOUT_EMAIL.andExists(liveInvitation(now))
                null -> null
            },
        )

    private fun liveInvitation(now: Instant) =
        DSL
            .selectOne()
            .from(INVITATIONS)
            .where(INVITATIONS.USER_ID.eq(USERS.ID), INVITATIONS.EXPIRES_AT.gt(now.atOffset(ZoneOffset.UTC)))

    /** The users a directory manages, the oldest first, so a page stays the same while others are added. */
    fun managed(
        dsl: DSLContext,
        offset: Int,
        limit: Int,
    ): List<User> =
        dsl
            .selectFrom(USERS)
            .where(MANAGED)
            .orderBy(USERS.CREATED_AT, USERS.ID)
            .limit(limit)
            .offset(offset)
            .fetch(::toUser)

    fun countManaged(dsl: DSLContext): Int = dsl.fetchCount(USERS, MANAGED)

    /** Nobody is managed any more, and whoever is blocked stays so until an admin says otherwise. Answers how many were managed. */
    fun disconnectDirectory(dsl: DSLContext): Int =
        dsl
            .update(USERS)
            .setNull(USERS.DIRECTORY_STATE)
            .setNull(USERS.DIRECTORY_LOGIN)
            .set(USERS.BLOCKED_BY_DIRECTORY, false)
            .set(USERS.VERSION, USERS.VERSION.plus(1))
            .where(USERS.DIRECTORY_STATE.isNotNull)
            .execute()

    fun firstAdmin(dsl: DSLContext): UUID? =
        dsl
            .select(USERS.ID)
            .from(USERS)
            .where(USERS.ROLE.eq(UserRole.TENANT_ADMIN.name))
            .orderBy(USERS.CREATED_AT, USERS.ID)
            .limit(1)
            .fetchOne(USERS.ID)

    /**
     * Held until the transaction ends, so two creations at the limit cannot both count the last free place, and never left behind on a
     * connection of the pool. Tenants whose keys collide only wait for each other.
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

    fun countByStatus(dsl: DSLContext): Map<UserStatus, Long> =
        dsl
            .select(USERS.STATUS, DSL.count())
            .from(USERS)
            .groupBy(USERS.STATUS)
            .fetch()
            .associate { UserStatus.valueOf(it.value1()!!) to it.value2().toLong() }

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
                USERS.EMAIL_INDEX to user.email?.index,
                USERS.EMAIL_CIPHERTEXT to user.email?.ciphertext,
                USERS.EMAIL_ADDED to user.emailAdded,
                USERS.USERNAME_INDEX to user.username?.index,
                USERS.USERNAME_CIPHERTEXT to user.username?.ciphertext,
                USERS.ROLE to user.role.name,
                USERS.STATUS to user.status.name,
                USERS.ACCEPTED to user.accepted,
                USERS.DIRECTORY_STATE to user.directoryState?.name,
                USERS.DIRECTORY_LOGIN to user.directoryLogin?.name,
                USERS.BLOCKED_BY_DIRECTORY to user.blockedByDirectory,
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
            row.emailIndex?.let { SealedLogin(it, row.emailCiphertext!!) },
            row.usernameIndex?.let { SealedLogin(it, row.usernameCiphertext!!) },
            UserRole.valueOf(row.role!!),
            UserStatus.valueOf(row.status!!),
            row.version!!,
            row.accepted!!,
            row.directoryState?.let(DirectoryState::valueOf),
            row.blockedByDirectory!!,
            row.emailAdded!!,
            row.directoryLogin?.let(LoginKind::valueOf),
        )
}
