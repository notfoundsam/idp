package idp.operators.adapters.persistence

import idp.db.jooq.platform.tables.Operators.OPERATORS
import idp.db.jooq.platform.tables.records.OperatorsRecord
import idp.operators.domain.AddedVia
import idp.operators.domain.Operator
import idp.operators.domain.OperatorStatus
import org.jooq.DSLContext
import org.jooq.impl.DSL
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID

/** Any constant does, as long as no other advisory lock of the platform database uses it. */
private const val BREAK_GLASS_LOCK = 1_832_405_117L

internal class Operators {
    /** False when a non-removed operator already holds the address or the display name. */
    fun add(
        dsl: DSLContext,
        operator: Operator,
    ): Boolean =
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
            .onConflictDoNothing()
            .execute() == 1

    fun find(
        dsl: DSLContext,
        id: UUID,
    ): Operator? = dsl.selectFrom(OPERATORS).where(OPERATORS.ID.eq(id)).fetchOne(::toOperator)

    /** The oldest first. Removed operators too, since records still name them. */
    fun list(dsl: DSLContext): List<Operator> =
        dsl
            .selectFrom(OPERATORS)
            .orderBy(OPERATORS.CREATED_AT, OPERATORS.ID)
            .fetch(::toOperator)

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

    /**
     * Holds the row against a change to the end of the transaction, without keeping out others who hold it the same way: a
     * re-enrolment, a removal or a removed passkey of the operator commits before the caller reads it or after the caller commits.
     */
    fun share(
        dsl: DSLContext,
        id: UUID,
    ): Operator? =
        dsl
            .selectFrom(OPERATORS)
            .where(OPERATORS.ID.eq(id))
            .forShare()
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

    /** Whether a non-removed operator holds the address or the display name, each compared without case. */
    fun holdsName(
        dsl: DSLContext,
        email: String,
        displayName: String,
    ): Boolean =
        dsl.fetchExists(
            OPERATORS,
            OPERATORS.STATUS.ne(OperatorStatus.REMOVED.name),
            DSL.lower(OPERATORS.EMAIL).eq(email.lowercase()).or(DSL.lower(OPERATORS.DISPLAY_NAME).eq(displayName.lowercase())),
        )

    fun countActive(dsl: DSLContext): Int = dsl.fetchCount(OPERATORS, OPERATORS.STATUS.eq(OperatorStatus.ACTIVE.name))

    /** The `sessions_valid_after` of each of [ids] that names an active operator. */
    fun sessionsValidAfterOfActive(
        dsl: DSLContext,
        ids: Collection<UUID>,
    ): Map<UUID, Instant> =
        dsl
            .select(OPERATORS.ID, OPERATORS.SESSIONS_VALID_AFTER)
            .from(OPERATORS)
            .where(OPERATORS.ID.`in`(ids), OPERATORS.STATUS.eq(OperatorStatus.ACTIVE.name))
            .fetch()
            .associate { (id, validAfter) -> checkNotNull(id) to checkNotNull(validAfter).toInstant() }

    fun countLiveInvitations(
        dsl: DSLContext,
        now: Instant,
    ): Int =
        dsl.fetchCount(
            OPERATORS,
            OPERATORS.STATUS.eq(OperatorStatus.INVITED.name),
            OPERATORS.INVITED_UNTIL.gt(now.atOffset(ZoneOffset.UTC)),
        )

    /**
     * Held until the transaction ends, so two runs of the break-glass cannot both count the last free place. Transaction-scoped, so it
     * stays safe with PgBouncer in transaction mode.
     */
    fun lockBreakGlass(dsl: DSLContext) {
        dsl.fetch("SELECT pg_advisory_xact_lock(?)", BREAK_GLASS_LOCK)
    }

    /** Back to [OperatorStatus.INVITED] with a new invitation. Every session ends. Returns the new version. */
    fun reinvite(
        dsl: DSLContext,
        id: UUID,
        invitedUntil: Instant,
        now: Instant,
    ): Long = changeStatus(dsl, id, OperatorStatus.INVITED, invitedUntil, now)

    /** Frees the address and the display name. Every session ends. */
    fun remove(
        dsl: DSLContext,
        id: UUID,
        now: Instant,
    ) {
        changeStatus(dsl, id, OperatorStatus.REMOVED, invitedUntil = null, now)
    }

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

    private fun changeStatus(
        dsl: DSLContext,
        id: UUID,
        status: OperatorStatus,
        invitedUntil: Instant?,
        now: Instant,
    ): Long =
        checkNotNull(
            dsl
                .update(OPERATORS)
                .set(OPERATORS.STATUS, status.name)
                .set(OPERATORS.INVITED_UNTIL, invitedUntil?.atOffset(ZoneOffset.UTC))
                .set(OPERATORS.SESSIONS_VALID_AFTER, now.atOffset(ZoneOffset.UTC))
                .set(OPERATORS.VERSION, OPERATORS.VERSION.plus(1))
                .where(OPERATORS.ID.eq(id))
                .returningResult(OPERATORS.VERSION)
                .fetchOne(OPERATORS.VERSION),
        ) { "No operator $id" }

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
