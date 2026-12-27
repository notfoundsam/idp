package idp.operators.adapters.persistence

import idp.db.jooq.platform.tables.OperatorChangeApprovals.OPERATOR_CHANGE_APPROVALS
import idp.db.jooq.platform.tables.OperatorChanges.OPERATOR_CHANGES
import idp.operators.domain.OperatorChange
import idp.operators.domain.OperatorChangeKind
import idp.sharedkernel.approval.ChangeApproval
import idp.sharedkernel.approval.ChangeProgress
import idp.sharedkernel.approval.ChangeStatus
import idp.sharedkernel.persistence.VersionedUpdate
import org.jooq.Condition
import org.jooq.DSLContext
import org.jooq.Record
import org.jooq.impl.DSL
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.UUID

private const val MAX_LISTED = 100
private val WAITING = listOf(ChangeStatus.PENDING.name, ChangeStatus.SCHEDULED.name)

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

    /**
     * False when a partial unique index refuses it: a pending or scheduled change of the same target, address or display name exists,
     * or another grant of the approver flag waits.
     */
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

    /** Holds the row to the end of the transaction, so a veto, a second delivery and an apply of one change run one after the other. */
    fun lock(
        dsl: DSLContext,
        id: UUID,
    ): OperatorChange? =
        dsl
            .select(*OPERATOR_CHANGES.fields(), APPROVALS)
            .from(OPERATOR_CHANGES)
            .where(OPERATOR_CHANGES.ID.eq(id))
            .forUpdate()
            .of(OPERATOR_CHANGES)
            .fetchOne(::toChange)

    /**
     * Newest first. A pending or scheduled change is never cut off by the cap: it holds its target and its names until somebody
     * decides it or it takes effect.
     */
    fun list(
        dsl: DSLContext,
        status: ChangeStatus?,
    ): List<OperatorChange> {
        val waiting = OPERATOR_CHANGES.STATUS.`in`(WAITING)
        val decided =
            DSL
                .select(OPERATOR_CHANGES.ID)
                .from(OPERATOR_CHANGES)
                .where(status?.let { OPERATOR_CHANGES.STATUS.eq(it.name) } ?: waiting.not())
                .orderBy(OPERATOR_CHANGES.CREATED_AT.desc(), OPERATOR_CHANGES.ID.desc())
                .limit(MAX_LISTED)
        return when (status) {
            ChangeStatus.PENDING, ChangeStatus.SCHEDULED -> select(dsl, OPERATOR_CHANGES.STATUS.eq(status.name))
            null -> select(dsl, waiting.or(OPERATOR_CHANGES.ID.`in`(decided)))
            else -> select(dsl, OPERATOR_CHANGES.ID.`in`(decided))
        }
    }

    /** Whether a pending or scheduled change holds the operator. */
    fun hasWaiting(
        dsl: DSLContext,
        operatorId: UUID,
    ): Boolean =
        dsl.fetchExists(
            OPERATOR_CHANGES,
            OPERATOR_CHANGES.TARGET_OPERATOR_ID.eq(operatorId),
            OPERATOR_CHANGES.STATUS.`in`(WAITING),
        )

    /** Pending or scheduled grants other than [except], which the cap of approvers counts as approvers already. */
    fun countWaitingGrants(
        dsl: DSLContext,
        except: UUID?,
    ): Int =
        dsl.fetchCount(
            OPERATOR_CHANGES,
            OPERATOR_CHANGES.KIND.eq(OperatorChangeKind.GRANT_APPROVER.name),
            OPERATOR_CHANGES.STATUS.`in`(WAITING),
            except?.let { OPERATOR_CHANGES.ID.ne(it) } ?: DSL.noCondition(),
        )

    /** When the newest grant other than [except] took effect, from which the cooldown of approvers counts. */
    fun lastGrantApplied(
        dsl: DSLContext,
        except: UUID?,
    ): Instant? =
        dsl
            .select(DSL.max(OPERATOR_CHANGES.EFFECTIVE_AT))
            .from(OPERATOR_CHANGES)
            .where(
                OPERATOR_CHANGES.KIND.eq(OperatorChangeKind.GRANT_APPROVER.name),
                OPERATOR_CHANGES.STATUS.eq(ChangeStatus.APPROVED.name),
                except?.let { OPERATOR_CHANGES.ID.ne(it) } ?: DSL.noCondition(),
            ).fetchOne(0, OffsetDateTime::class.java)
            ?.toInstant()

    /**
     * Stores the change's newest approval, in place of a void earlier one by the same operator. The version moves first, so of two
     * operators approving at once the second fails before its approval is stored.
     */
    fun addApproval(
        dsl: DSLContext,
        change: OperatorChange,
    ) {
        val approval = change.approvals.last()
        saveDecision(dsl, change)
        dsl
            .insertInto(OPERATOR_CHANGE_APPROVALS)
            .set(OPERATOR_CHANGE_APPROVALS.CHANGE_ID, change.id)
            .set(OPERATOR_CHANGE_APPROVALS.APPROVED_BY, approval.operatorId.toString())
            .set(OPERATOR_CHANGE_APPROVALS.APPROVED_AT, approval.approvedAt.atOffset(ZoneOffset.UTC))
            .onConflict(OPERATOR_CHANGE_APPROVALS.CHANGE_ID, OPERATOR_CHANGE_APPROVALS.APPROVED_BY)
            .doUpdate()
            .set(OPERATOR_CHANGE_APPROVALS.APPROVED_AT, approval.approvedAt.atOffset(ZoneOffset.UTC))
            .execute()
    }

    fun saveDecision(
        dsl: DSLContext,
        change: OperatorChange,
    ) {
        versioned.execute(
            dsl,
            change.id,
            change.version,
            mapOf(
                OPERATOR_CHANGES.STATUS to change.status.name,
                OPERATOR_CHANGES.DECIDED_BY to change.decidedBy?.toString(),
                OPERATOR_CHANGES.DECIDED_AT to change.decidedAt?.atOffset(ZoneOffset.UTC),
                OPERATOR_CHANGES.REASON to change.reason,
                OPERATOR_CHANGES.EFFECTIVE_AT to change.effectiveAt?.atOffset(ZoneOffset.UTC),
            ),
        )
    }

    /** What `worker` writes once a scheduled change applied or failed: its status and why it failed, nothing of the decision. */
    fun saveOutcome(
        dsl: DSLContext,
        change: OperatorChange,
    ) {
        versioned.execute(
            dsl,
            change.id,
            change.version,
            mapOf(OPERATOR_CHANGES.STATUS to change.status.name, OPERATOR_CHANGES.FAILURE to change.failure),
        )
    }

    /** A veto leaves the decision as the last approval wrote it. The reason stays here alone. */
    fun saveVeto(
        dsl: DSLContext,
        change: OperatorChange,
    ) {
        versioned.execute(
            dsl,
            change.id,
            change.version,
            mapOf(
                OPERATOR_CHANGES.STATUS to change.status.name,
                OPERATOR_CHANGES.VETOED_BY to change.vetoedBy?.toString(),
                OPERATOR_CHANGES.VETOED_AT to change.vetoedAt?.atOffset(ZoneOffset.UTC),
                OPERATOR_CHANGES.VETO_REASON to change.vetoReason,
            ),
        )
    }

    private fun select(
        dsl: DSLContext,
        condition: Condition,
    ): List<OperatorChange> =
        dsl
            .select(*OPERATOR_CHANGES.fields(), APPROVALS)
            .from(OPERATOR_CHANGES)
            .where(condition)
            .orderBy(OPERATOR_CHANGES.CREATED_AT.desc(), OPERATOR_CHANGES.ID.desc())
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
            row.createdAt!!.toInstant(),
            row.version!!,
            ChangeProgress(
                ChangeStatus.valueOf(row.status!!),
                record.get(APPROVALS).map { ChangeApproval(UUID.fromString(it.value1()!!), it.value2()!!.toInstant()) },
                row.decidedBy?.let(UUID::fromString),
                row.decidedAt?.toInstant(),
                row.reason,
                row.effectiveAt?.toInstant(),
                row.failure,
                row.vetoedBy?.let(UUID::fromString),
                row.vetoedAt?.toInstant(),
                row.vetoReason,
            ),
        )
    }
}
