package idp.federation.adapters.persistence

import idp.db.jooq.tenant.tables.SpGroupAssignments.SP_GROUP_ASSIGNMENTS
import org.jooq.DSLContext
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID

internal class SpGroupAssignments {
    fun any(dsl: DSLContext): Boolean = dsl.fetchExists(SP_GROUP_ASSIGNMENTS)

    /** False when the pair is already there, so a repeat changes nothing. */
    fun add(
        dsl: DSLContext,
        spId: UUID,
        groupId: UUID,
        now: Instant,
    ): Boolean =
        dsl
            .insertInto(SP_GROUP_ASSIGNMENTS)
            .set(SP_GROUP_ASSIGNMENTS.SP_ID, spId)
            .set(SP_GROUP_ASSIGNMENTS.GROUP_ID, groupId)
            .set(SP_GROUP_ASSIGNMENTS.ASSIGNED_AT, now.atOffset(ZoneOffset.UTC))
            .onConflictDoNothing()
            .execute() == 1

    /** False when there was nothing to remove. */
    fun delete(
        dsl: DSLContext,
        spId: UUID,
        groupId: UUID,
    ): Boolean =
        dsl
            .deleteFrom(SP_GROUP_ASSIGNMENTS)
            .where(SP_GROUP_ASSIGNMENTS.SP_ID.eq(spId), SP_GROUP_ASSIGNMENTS.GROUP_ID.eq(groupId))
            .execute() == 1

    fun groupsOf(
        dsl: DSLContext,
        spId: UUID,
    ): Set<UUID> =
        dsl
            .select(SP_GROUP_ASSIGNMENTS.GROUP_ID)
            .from(SP_GROUP_ASSIGNMENTS)
            .where(SP_GROUP_ASSIGNMENTS.SP_ID.eq(spId))
            .fetch { it.value1()!! }
            .toSet()

    /** The Service Providers that any of [groupIds] opens, each with those groups. */
    fun spsOf(
        dsl: DSLContext,
        groupIds: Collection<UUID>,
    ): Map<UUID, Set<UUID>> {
        if (groupIds.isEmpty()) return emptyMap()
        return dsl
            .select(SP_GROUP_ASSIGNMENTS.SP_ID, SP_GROUP_ASSIGNMENTS.GROUP_ID)
            .from(SP_GROUP_ASSIGNMENTS)
            .where(SP_GROUP_ASSIGNMENTS.GROUP_ID.`in`(groupIds))
            .fetch()
            .groupBy({ it.value1()!! }, { it.value2()!! })
            .mapValues { (_, groups) -> groups.toSet() }
    }
}
