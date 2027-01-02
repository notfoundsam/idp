package idp.audit.adapters.persistence

import idp.audit.application.AuditCursor
import idp.audit.application.AuditFilter
import idp.audit.domain.AuditEntry
import idp.db.jooq.tenant.tables.AuditEntries.AUDIT_ENTRIES
import idp.db.jooq.tenant.tables.records.AuditEntriesRecord
import idp.sharedkernel.audit.Actor
import idp.sharedkernel.audit.AuditTarget
import org.jooq.Condition
import org.jooq.DSLContext
import org.jooq.impl.DSL
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID

private const val USER = "USER"
private const val PRODUCT = "PRODUCT"
private const val DIRECTORY = "DIRECTORY"
private const val SYSTEM = "SYSTEM"
private const val ANONYMOUS = "ANONYMOUS"

internal class AuditEntries {
    fun add(
        dsl: DSLContext,
        entry: AuditEntry,
    ) {
        dsl
            .insertInto(AUDIT_ENTRIES)
            .set(AUDIT_ENTRIES.ID, entry.id)
            .set(AUDIT_ENTRIES.OCCURRED_AT, entry.occurredAt.atOffset(ZoneOffset.UTC))
            .set(AUDIT_ENTRIES.ACTION, entry.action)
            .set(AUDIT_ENTRIES.ACTOR_TYPE, typeOf(entry.actor))
            .set(AUDIT_ENTRIES.ACTOR_ID, idOf(entry.actor))
            .set(AUDIT_ENTRIES.TARGET_TYPE, entry.target?.type)
            .set(AUDIT_ENTRIES.TARGET_ID, entry.target?.id)
            .set(AUDIT_ENTRIES.REFERENCE, entry.reference)
            .set(AUDIT_ENTRIES.IP_CIPHERTEXT, entry.ipCiphertext)
            .set(AUDIT_ENTRIES.DETAILS_CIPHERTEXT, entry.detailsCiphertext)
            .execute()
    }

    fun page(
        dsl: DSLContext,
        limit: Int,
        before: AuditCursor?,
        filter: AuditFilter,
    ): List<AuditEntry> {
        val position =
            before?.let {
                DSL.row(AUDIT_ENTRIES.OCCURRED_AT, AUDIT_ENTRIES.ID).lessThan(it.occurredAt.atOffset(ZoneOffset.UTC), it.id)
            }
        return dsl
            .selectFrom(AUDIT_ENTRIES)
            .where(position ?: DSL.noCondition())
            .and(DSL.and(conditionsOf(filter)))
            .orderBy(AUDIT_ENTRIES.OCCURRED_AT.desc(), AUDIT_ENTRIES.ID.desc())
            .limit(limit)
            .fetch(::toEntry)
    }

    private fun conditionsOf(filter: AuditFilter): List<Condition> =
        listOfNotNull(
            filter.target?.let(::about),
            filter.person?.let {
                AUDIT_ENTRIES.ACTOR_ID
                    .eq(it)
                    .and(AUDIT_ENTRIES.ACTOR_TYPE.eq(USER))
                    .or(about(AuditTarget.user(it)))
            },
            filter.reference?.let(AUDIT_ENTRIES.REFERENCE::eq),
            filter.actions?.let(AUDIT_ENTRIES.ACTION::`in`),
            filter.from?.let { AUDIT_ENTRIES.OCCURRED_AT.ge(it.atOffset(ZoneOffset.UTC)) },
            filter.until?.let { AUDIT_ENTRIES.OCCURRED_AT.lt(it.atOffset(ZoneOffset.UTC)) },
        )

    private fun about(target: AuditTarget): Condition = AUDIT_ENTRIES.TARGET_TYPE.eq(target.type).and(AUDIT_ENTRIES.TARGET_ID.eq(target.id))

    /** Whether the user did [action] after [since]. */
    fun didSince(
        dsl: DSLContext,
        userId: UUID,
        action: String,
        since: Instant,
    ): Boolean =
        dsl.fetchExists(
            AUDIT_ENTRIES,
            AUDIT_ENTRIES.OCCURRED_AT.gt(since.atOffset(ZoneOffset.UTC)),
            AUDIT_ENTRIES.ACTION.eq(action),
            AUDIT_ENTRIES.ACTOR_TYPE.eq(USER),
            AUDIT_ENTRIES.ACTOR_ID.eq(userId),
        )

    /** The number of [action] records from [from] to [until], both included, and of the distinct users they are about. */
    fun countWithTargetUsers(
        dsl: DSLContext,
        action: String,
        from: Instant,
        until: Instant,
    ): Pair<Long, Long> {
        val users = DSL.countDistinct(AUDIT_ENTRIES.TARGET_ID).filterWhere(AUDIT_ENTRIES.TARGET_TYPE.eq(AuditTarget.USER))
        val row =
            dsl
                .select(DSL.count(), users)
                .from(AUDIT_ENTRIES)
                .where(AUDIT_ENTRIES.ACTION.eq(action))
                .and(AUDIT_ENTRIES.OCCURRED_AT.between(from.atOffset(ZoneOffset.UTC), until.atOffset(ZoneOffset.UTC)))
                .fetchSingle()
        return row.value1().toLong() to row.value2().toLong()
    }

    private fun typeOf(actor: Actor): String =
        when (actor) {
            is Actor.User -> USER
            is Actor.Product -> PRODUCT
            is Actor.Directory -> DIRECTORY
            Actor.System -> SYSTEM
            Actor.Anonymous -> ANONYMOUS
            is Actor.Operator -> throw IllegalArgumentException("Operators are recorded in platform.operator_audit")
        }

    private fun idOf(actor: Actor): UUID? =
        when (actor) {
            is Actor.User -> actor.id
            is Actor.Product -> actor.id
            is Actor.Directory -> actor.tokenId
            else -> null
        }

    private fun toEntry(row: AuditEntriesRecord) =
        AuditEntry(
            id = row.id,
            occurredAt = row.occurredAt.toInstant(),
            action = row.action,
            actor = actorOf(row),
            target = row.targetType?.let { AuditTarget(it, row.targetId) },
            reference = row.reference,
            ipCiphertext = row.ipCiphertext,
            detailsCiphertext = row.detailsCiphertext,
        )

    private fun actorOf(row: AuditEntriesRecord): Actor =
        when (row.actorType) {
            USER -> Actor.User(row.actorId)
            PRODUCT -> Actor.Product(row.actorId)
            DIRECTORY -> Actor.Directory(row.actorId)
            SYSTEM -> Actor.System
            ANONYMOUS -> Actor.Anonymous
            else -> error("Unknown actor type ${row.actorType}")
        }
}
