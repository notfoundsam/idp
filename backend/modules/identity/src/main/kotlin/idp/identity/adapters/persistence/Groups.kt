package idp.identity.adapters.persistence

import idp.db.jooq.tenant.tables.GroupMembers.GROUP_MEMBERS
import idp.db.jooq.tenant.tables.Groups.GROUPS
import idp.db.jooq.tenant.tables.records.GroupsRecord
import idp.identity.domain.Group
import idp.sharedkernel.persistence.VersionedUpdate
import org.jooq.DSLContext
import org.jooq.impl.DSL
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID

internal class Groups {
    private val versioned = VersionedUpdate(GROUPS, GROUPS.ID, GROUPS.VERSION)

    /** False when another group has the name, whatever its case. */
    fun add(
        dsl: DSLContext,
        group: Group,
        now: Instant,
    ): Boolean =
        dsl
            .insertInto(GROUPS)
            .set(GROUPS.ID, group.id)
            .set(GROUPS.NAME, group.name)
            .set(GROUPS.DESCRIPTION, group.description)
            .set(GROUPS.EXTERNAL_ID, group.externalId)
            .set(GROUPS.DIRECTORY_MANAGED, group.managed)
            .set(GROUPS.CREATED_AT, now.atOffset(ZoneOffset.UTC))
            .onConflictDoNothing()
            .execute() == 1

    fun find(
        dsl: DSLContext,
        id: UUID,
    ): Group? = dsl.selectFrom(GROUPS).where(GROUPS.ID.eq(id)).fetchOne(::toGroup)

    fun names(
        dsl: DSLContext,
        ids: Collection<UUID>,
    ): Map<UUID, String> =
        dsl
            .select(GROUPS.ID, GROUPS.NAME)
            .from(GROUPS)
            .where(GROUPS.ID.`in`(ids))
            .fetch()
            .associate { it.value1()!! to it.value2()!! }

    fun findByName(
        dsl: DSLContext,
        name: String,
    ): Group? = dsl.selectFrom(GROUPS).where(DSL.lower(GROUPS.NAME).eq(DSL.lower(name))).fetchOne(::toGroup)

    fun findManagedByName(
        dsl: DSLContext,
        name: String,
    ): Group? =
        dsl.selectFrom(GROUPS).where(GROUPS.DIRECTORY_MANAGED.isTrue, DSL.lower(GROUPS.NAME).eq(DSL.lower(name))).fetchOne(::toGroup)

    fun findManagedByExternalId(
        dsl: DSLContext,
        externalId: String,
    ): List<Group> = dsl.selectFrom(GROUPS).where(GROUPS.DIRECTORY_MANAGED.isTrue, GROUPS.EXTERNAL_ID.eq(externalId)).fetch(::toGroup)

    fun managed(
        dsl: DSLContext,
        offset: Int,
        limit: Int,
    ): List<Group> =
        dsl
            .selectFrom(GROUPS)
            .where(GROUPS.DIRECTORY_MANAGED.isTrue)
            .orderBy(GROUPS.CREATED_AT, GROUPS.ID)
            .limit(limit)
            .offset(offset)
            .fetch(::toGroup)

    fun countManaged(dsl: DSLContext): Int = dsl.fetchCount(GROUPS, GROUPS.DIRECTORY_MANAGED.isTrue)

    /** Every group is free to change again. Answers how many a directory managed. */
    fun disconnectDirectory(dsl: DSLContext): Int =
        dsl
            .update(GROUPS)
            .set(GROUPS.DIRECTORY_MANAGED, false)
            .setNull(GROUPS.EXTERNAL_ID)
            .set(GROUPS.VERSION, GROUPS.VERSION.plus(1))
            .where(GROUPS.DIRECTORY_MANAGED.isTrue)
            .execute()

    private fun toGroup(row: GroupsRecord) =
        Group.of(row.id!!, row.name!!, row.description, row.version!!, row.externalId, row.directoryManaged!!)

    fun holdsName(
        dsl: DSLContext,
        name: String,
        except: UUID,
    ): Boolean = dsl.fetchExists(GROUPS, DSL.lower(GROUPS.NAME).eq(DSL.lower(name)), GROUPS.ID.ne(except))

    fun count(dsl: DSLContext): Int = dsl.fetchCount(GROUPS)

    /** Each with the number of its members, by name. */
    fun all(dsl: DSLContext): List<Pair<Group, Int>> {
        val members =
            DSL.field(DSL.selectCount().from(GROUP_MEMBERS).where(GROUP_MEMBERS.GROUP_ID.eq(GROUPS.ID)))
        return dsl
            .select(GROUPS.asterisk(), members)
            .from(GROUPS)
            .orderBy(DSL.lower(GROUPS.NAME))
            .fetch { toGroup(it.into(GROUPS)) to it.get(members)!! }
    }

    fun save(
        dsl: DSLContext,
        group: Group,
    ): Long =
        versioned.execute(
            dsl,
            group.id,
            group.version,
            mapOf(
                GROUPS.NAME to group.name,
                GROUPS.DESCRIPTION to group.description,
                GROUPS.EXTERNAL_ID to group.externalId,
            ),
        )

    fun delete(
        dsl: DSLContext,
        id: UUID,
    ) {
        dsl.deleteFrom(GROUPS).where(GROUPS.ID.eq(id)).execute()
    }
}

internal class GroupMembers {
    /** False when the user is a member already, so a repeat changes nothing. */
    fun add(
        dsl: DSLContext,
        groupId: UUID,
        userId: UUID,
        now: Instant,
    ): Boolean =
        dsl
            .insertInto(GROUP_MEMBERS)
            .set(GROUP_MEMBERS.GROUP_ID, groupId)
            .set(GROUP_MEMBERS.USER_ID, userId)
            .set(GROUP_MEMBERS.ADDED_AT, now.atOffset(ZoneOffset.UTC))
            .onConflictDoNothing()
            .execute() == 1

    /** False when the user was no member. */
    fun delete(
        dsl: DSLContext,
        groupId: UUID,
        userId: UUID,
    ): Boolean = dsl.deleteFrom(GROUP_MEMBERS).where(GROUP_MEMBERS.GROUP_ID.eq(groupId), GROUP_MEMBERS.USER_ID.eq(userId)).execute() == 1

    fun of(
        dsl: DSLContext,
        groupId: UUID,
    ): Set<UUID> =
        dsl
            .select(GROUP_MEMBERS.USER_ID)
            .from(GROUP_MEMBERS)
            .where(GROUP_MEMBERS.GROUP_ID.eq(groupId))
            .orderBy(GROUP_MEMBERS.USER_ID)
            .fetch { it.value1()!! }
            .toSet()

    fun of(
        dsl: DSLContext,
        groupIds: Collection<UUID>,
    ): Set<UUID> =
        dsl
            .selectDistinct(GROUP_MEMBERS.USER_ID)
            .from(GROUP_MEMBERS)
            .where(GROUP_MEMBERS.GROUP_ID.`in`(groupIds))
            .fetch { it.value1()!! }
            .toSet()

    fun count(
        dsl: DSLContext,
        groupId: UUID,
    ): Int = dsl.fetchCount(GROUP_MEMBERS, GROUP_MEMBERS.GROUP_ID.eq(groupId))

    /** By ID and from after [after], so a member added meanwhile neither repeats another nor hides one. */
    fun page(
        dsl: DSLContext,
        groupId: UUID,
        after: UUID?,
        limit: Int,
    ): List<UUID> =
        dsl
            .select(GROUP_MEMBERS.USER_ID)
            .from(GROUP_MEMBERS)
            .where(GROUP_MEMBERS.GROUP_ID.eq(groupId))
            .and(after?.let { GROUP_MEMBERS.USER_ID.gt(it) } ?: DSL.noCondition())
            .orderBy(GROUP_MEMBERS.USER_ID)
            .limit(limit)
            .fetch { it.value1()!! }

    fun groupsOf(
        dsl: DSLContext,
        userId: UUID,
    ): Map<UUID, String> =
        dsl
            .select(GROUPS.ID, GROUPS.NAME)
            .from(GROUP_MEMBERS)
            .join(GROUPS)
            .on(GROUPS.ID.eq(GROUP_MEMBERS.GROUP_ID))
            .where(GROUP_MEMBERS.USER_ID.eq(userId))
            .orderBy(DSL.lower(GROUPS.NAME))
            .fetch()
            .associate { it.value1()!! to it.value2()!! }
}
