package idp.operators.adapters.persistence

import idp.db.jooq.platform.tables.Operators.OPERATORS
import idp.db.jooq.platform.tables.records.OperatorsRecord
import idp.operators.domain.AddedVia
import idp.operators.domain.Operator
import idp.operators.domain.OperatorStatus
import org.jooq.DSLContext
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID

internal class Operators {
    fun add(
        dsl: DSLContext,
        operator: Operator,
    ) {
        dsl
            .insertInto(OPERATORS)
            .set(OPERATORS.ID, operator.id)
            .set(OPERATORS.DISPLAY_NAME, operator.displayName)
            .set(OPERATORS.EMAIL, operator.email)
            .set(OPERATORS.STATUS, operator.status.name)
            .set(OPERATORS.INVITED_UNTIL, operator.invitedUntil?.atOffset(ZoneOffset.UTC))
            .set(OPERATORS.SESSIONS_VALID_AFTER, operator.sessionsValidAfter.atOffset(ZoneOffset.UTC))
            .set(OPERATORS.ADDED_BY, operator.addedBy)
            .set(OPERATORS.ADDED_VIA, operator.addedVia.name)
            .set(OPERATORS.CREATED_AT, operator.createdAt.atOffset(ZoneOffset.UTC))
            .execute()
    }

    fun find(
        dsl: DSLContext,
        id: UUID,
    ): Operator? = dsl.selectFrom(OPERATORS).where(OPERATORS.ID.eq(id)).fetchOne(::toOperator)

    /** Holds the row to the end of the transaction, so changes of one operator's passkeys run one after the other. */
    fun lock(
        dsl: DSLContext,
        id: UUID,
    ): Operator? =
        dsl
            .selectFrom(OPERATORS)
            .where(OPERATORS.ID.eq(id))
            .forUpdate()
            .fetchOne(::toOperator)

    /** False unless the operator was invited and the invitation still runs, so of two concurrent enrolments only one passes. */
    fun activate(
        dsl: DSLContext,
        id: UUID,
        now: Instant,
    ): Boolean =
        dsl
            .update(OPERATORS)
            .set(OPERATORS.STATUS, OperatorStatus.ACTIVE.name)
            .setNull(OPERATORS.INVITED_UNTIL)
            .set(OPERATORS.VERSION, OPERATORS.VERSION.plus(1))
            .where(
                OPERATORS.ID.eq(id),
                OPERATORS.STATUS.eq(OperatorStatus.INVITED.name),
                OPERATORS.INVITED_UNTIL.gt(now.atOffset(ZoneOffset.UTC)),
            ).execute() == 1

    /** Every session that started until [now] ends at its next request. */
    fun endSessions(
        dsl: DSLContext,
        id: UUID,
        now: Instant,
    ) {
        dsl
            .update(OPERATORS)
            .set(OPERATORS.SESSIONS_VALID_AFTER, now.atOffset(ZoneOffset.UTC))
            .set(OPERATORS.VERSION, OPERATORS.VERSION.plus(1))
            .where(OPERATORS.ID.eq(id))
            .execute()
    }

    private fun toOperator(row: OperatorsRecord) =
        Operator(
            row.id!!,
            row.displayName!!,
            row.email!!,
            OperatorStatus.valueOf(row.status!!),
            row.invitedUntil?.toInstant(),
            row.sessionsValidAfter!!.toInstant(),
            row.addedBy!!,
            AddedVia.valueOf(row.addedVia!!),
            row.createdAt!!.toInstant(),
            row.version!!,
        )
}
