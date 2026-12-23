package idp.operators.adapters.persistence

import idp.db.jooq.platform.tables.OperatorEnrolments.OPERATOR_ENROLMENTS
import org.jooq.DSLContext
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID

/**
 * The token of an invitation, which ends when the invitation does. A re-enrolment starts an invitation with another end, so a token
 * that `worker` inserted while the re-enrolment deleted the old ones opens nothing.
 */
internal class EnrolmentToken(
    val operatorId: UUID,
    val invitedUntil: Instant,
)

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

    fun find(
        dsl: DSLContext,
        tokenHash: ByteArray,
        now: Instant,
    ): EnrolmentToken? =
        dsl
            .select(OPERATOR_ENROLMENTS.OPERATOR_ID, OPERATOR_ENROLMENTS.EXPIRES_AT)
            .from(OPERATOR_ENROLMENTS)
            .where(OPERATOR_ENROLMENTS.TOKEN_HASH.eq(tokenHash), OPERATOR_ENROLMENTS.EXPIRES_AT.gt(now.atOffset(ZoneOffset.UTC)))
            .fetchOne { (operatorId, expiresAt) -> EnrolmentToken(checkNotNull(operatorId), checkNotNull(expiresAt).toInstant()) }

    /** One statement, so of two concurrent attempts only one gets the row. Null when there is nothing live to spend. */
    fun consume(
        dsl: DSLContext,
        tokenHash: ByteArray,
        now: Instant,
    ): EnrolmentToken? =
        dsl
            .deleteFrom(OPERATOR_ENROLMENTS)
            .where(OPERATOR_ENROLMENTS.TOKEN_HASH.eq(tokenHash), OPERATOR_ENROLMENTS.EXPIRES_AT.gt(now.atOffset(ZoneOffset.UTC)))
            .returningResult(OPERATOR_ENROLMENTS.OPERATOR_ID, OPERATOR_ENROLMENTS.EXPIRES_AT)
            .fetchOne { (operatorId, expiresAt) -> EnrolmentToken(checkNotNull(operatorId), checkNotNull(expiresAt).toInstant()) }

    fun deleteOf(
        dsl: DSLContext,
        operatorId: UUID,
    ) {
        dsl.deleteFrom(OPERATOR_ENROLMENTS).where(OPERATOR_ENROLMENTS.OPERATOR_ID.eq(operatorId)).execute()
    }
}
