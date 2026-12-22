package idp.operators.adapters.persistence

import idp.db.jooq.platform.tables.OperatorChangeApprovals.OPERATOR_CHANGE_APPROVALS
import idp.db.jooq.platform.tables.OperatorChanges.OPERATOR_CHANGES
import idp.operators.domain.ChangeApproval
import idp.operators.domain.OperatorChange
import idp.operators.domain.OperatorChangeKind
import idp.operators.domain.OperatorChangeStatus
import idp.sharedkernel.persistence.VersionedUpdate
import org.jooq.Condition
import org.jooq.DSLContext
import org.jooq.Record
import org.jooq.impl.DSL
import java.time.ZoneOffset
import java.util.UUID

private const val MAX_LISTED = 100

private val APPROVALS =
    DSL
        .multiset(
            DSL
                .select(OPERATOR_CHANGE_APPROVALS.APPROVED_BY, OPERATOR_CHANGE_APPROVALS.APPROVED_AT)
                .from(OPERATOR_CHANGE_APPROVALS)
                .where(OPERATOR_CHANGE_APPROVALS.CHANGE_ID.eq(OPERATOR_CHANGES.ID))
                .orderBy(OPERATOR_CHANGE_APPROVALS.APPROVED_AT, OPERATOR_CHANGE_APPROVALS.APPROVED_BY),
        ).`as`("approvals")

internal class OperatorChanges {
    private val versioned = VersionedUpdate(OPERATOR_CHANGES, OPERATOR_CHANGES.ID, OPERATOR_CHANGES.VERSION)

    /** False when a partial unique index refuses it: a pending change of the same target, address or display name exists. */
    fun add(
        dsl: DSLContext,
        change: OperatorChange,
    ): Boolean =
        dsl
            .insertInto(OPERATOR_CHANGES)
            .set(OPERATOR_CHANGES.ID, change.id)
            .set(OPERATOR_CHANGES.KIND, change.kind.name)
            .set(OPERATOR_CHANGES.TARGET_OPERATOR_ID, change.targetOperatorId)
            .set(OPERATOR_CHANGES.DISPLAY_NAME, change.displayName)
            .set(OPERATOR_CHANGES.EMAIL, change.email)
            .set(OPERATOR_CHANGES.STATUS, change.status.name)
            .set(OPERATOR_CHANGES.SUBMITTED_BY, change.author.toString())
            .set(OPERATOR_CHANGES.CREATED_AT, change.createdAt.atOffset(ZoneOffset.UTC))
            .onConflictDoNothing()
            .execute() == 1

    fun find(
        dsl: DSLContext,
        id: UUID,
    ): OperatorChange? = select(dsl, OPERATOR_CHANGES.ID.eq(id)).singleOrNull()

    /** Newest first. */
    fun list(
        dsl: DSLContext,
        status: OperatorChangeStatus?,
    ): List<OperatorChange> = select(dsl, status?.let { OPERATOR_CHANGES.STATUS.eq(it.name) } ?: DSL.noCondition())

    fun pendingAddExists(
        dsl: DSLContext,
        email: String,
        displayName: String,
    ): Boolean =
        dsl.fetchExists(
            DSL
                .selectOne()
                .from(OPERATOR_CHANGES)
                .where(
                    OPERATOR_CHANGES.KIND.eq(OperatorChangeKind.ADD.name),
                    OPERATOR_CHANGES.STATUS.eq(OperatorChangeStatus.PENDING.name),
                    DSL.lower(OPERATOR_CHANGES.EMAIL).eq(email.lowercase()).or(
                        DSL.lower(OPERATOR_CHANGES.DISPLAY_NAME).eq(displayName.lowercase()),
                    ),
                ),
        )

    fun pendingFor(
        dsl: DSLContext,
        operatorId: UUID,
    ): Boolean =
        dsl.fetchExists(
            DSL
                .selectOne()
                .from(OPERATOR_CHANGES)
                .where(
                    OPERATOR_CHANGES.TARGET_OPERATOR_ID.eq(operatorId),
                    OPERATOR_CHANGES.STATUS.eq(OperatorChangeStatus.PENDING.name),
                ),
        )

    /**
     * Stores the change's newest approval. The version moves first, so of two operators approving at once the second fails before its
     * approval is stored.
     */
    fun addApproval(
        dsl: DSLContext,
        change: OperatorChange,
    ): Long {
        val approval = change.approvals.last()
        val version = saveDecision(dsl, change)
        dsl
            .insertInto(OPERATOR_CHANGE_APPROVALS)
            .set(OPERATOR_CHANGE_APPROVALS.CHANGE_ID, change.id)
            .set(OPERATOR_CHANGE_APPROVALS.APPROVED_BY, approval.operatorId.toString())
            .set(OPERATOR_CHANGE_APPROVALS.APPROVED_AT, approval.approvedAt.atOffset(ZoneOffset.UTC))
            .execute()
        return version
    }

    fun saveDecision(
        dsl: DSLContext,
        change: OperatorChange,
    ): Long =
        versioned.execute(
            dsl,
            change.id,
            change.version,
            mapOf(
                OPERATOR_CHANGES.STATUS to change.status.name,
                OPERATOR_CHANGES.DECIDED_BY to change.decidedBy?.toString(),
                OPERATOR_CHANGES.DECIDED_AT to change.decidedAt?.atOffset(ZoneOffset.UTC),
                OPERATOR_CHANGES.REASON to change.reason,
            ),
        )

    private fun select(
        dsl: DSLContext,
        condition: Condition,
    ): List<OperatorChange> =
        dsl
            .select(*OPERATOR_CHANGES.fields(), APPROVALS)
            .from(OPERATOR_CHANGES)
            .where(condition)
            .orderBy(OPERATOR_CHANGES.CREATED_AT.desc(), OPERATOR_CHANGES.ID.desc())
            .limit(MAX_LISTED)
            .fetch(::toChange)

    private fun toChange(record: Record): OperatorChange {
        val row = record.into(OPERATOR_CHANGES)
        return OperatorChange(
            row.id!!,
            OperatorChangeKind.valueOf(row.kind!!),
            row.targetOperatorId,
            row.displayName,
            row.email,
            UUID.fromString(row.submittedBy!!),
            OperatorChangeStatus.valueOf(row.status!!),
            row.decidedBy?.let(UUID::fromString),
            row.decidedAt?.toInstant(),
            row.reason,
            record.get(APPROVALS).map { ChangeApproval(UUID.fromString(it.value1()!!), it.value2()!!.toInstant()) },
            row.createdAt!!.toInstant(),
            row.version!!,
        )
    }
}
