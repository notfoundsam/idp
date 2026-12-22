package idp.operators.adapters.persistence

import idp.db.jooq.platform.tables.OperatorEnrolments.OPERATOR_ENROLMENTS
import org.jooq.DSLContext
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID

/** `worker` only inserts: it may neither read nor spend what it mailed. */
internal class OperatorEnrolments {
    fun add(
        dsl: DSLContext,
        tokenHash: ByteArray,
        operatorId: UUID,
        expiresAt: Instant,
        now: Instant,
    ) {
        dsl
            .insertInto(OPERATOR_ENROLMENTS)
            .set(OPERATOR_ENROLMENTS.TOKEN_HASH, tokenHash)
            .set(OPERATOR_ENROLMENTS.OPERATOR_ID, operatorId)
            .set(OPERATOR_ENROLMENTS.EXPIRES_AT, expiresAt.atOffset(ZoneOffset.UTC))
            .set(OPERATOR_ENROLMENTS.CREATED_AT, now.atOffset(ZoneOffset.UTC))
            .execute()
    }

    fun ownerOf(
        dsl: DSLContext,
        tokenHash: ByteArray,
        now: Instant,
    ): UUID? =
        dsl
            .select(OPERATOR_ENROLMENTS.OPERATOR_ID)
            .from(OPERATOR_ENROLMENTS)
            .where(OPERATOR_ENROLMENTS.TOKEN_HASH.eq(tokenHash), OPERATOR_ENROLMENTS.EXPIRES_AT.gt(now.atOffset(ZoneOffset.UTC)))
            .fetchOne(OPERATOR_ENROLMENTS.OPERATOR_ID)

    /** One statement, so of two concurrent attempts only one gets the row. Null when there is nothing live to spend. */
    fun consume(
        dsl: DSLContext,
        tokenHash: ByteArray,
        now: Instant,
    ): UUID? =
        dsl
            .deleteFrom(OPERATOR_ENROLMENTS)
            .where(OPERATOR_ENROLMENTS.TOKEN_HASH.eq(tokenHash), OPERATOR_ENROLMENTS.EXPIRES_AT.gt(now.atOffset(ZoneOffset.UTC)))
            .returningResult(OPERATOR_ENROLMENTS.OPERATOR_ID)
            .fetchOne(OPERATOR_ENROLMENTS.OPERATOR_ID)

    fun deleteOf(
        dsl: DSLContext,
        operatorId: UUID,
    ) {
        dsl.deleteFrom(OPERATOR_ENROLMENTS).where(OPERATOR_ENROLMENTS.OPERATOR_ID.eq(operatorId)).execute()
    }
}
