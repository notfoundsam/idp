package idp.outbound.adapters.persistence

import idp.db.jooq.tenant.tables.ScimAccounts.SCIM_ACCOUNTS
import idp.db.jooq.tenant.tables.records.ScimAccountsRecord
import idp.outbound.application.ProvisioningProblem
import idp.outbound.domain.Account
import idp.outbound.domain.Step
import idp.sharedkernel.scheduling.TenantCleanup
import org.jooq.DSLContext
import org.jooq.impl.DSL
import java.time.Duration
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.UUID

private val ERASED_KEPT: Duration = Duration.ofDays(30)

internal class Accounts {
    fun of(
        dsl: DSLContext,
        spId: UUID,
    ): List<Account> = dsl.selectFrom(SCIM_ACCOUNTS).where(SCIM_ACCOUNTS.SP_ID.eq(spId)).fetch(::toAccount)

    fun find(
        dsl: DSLContext,
        spId: UUID,
        userId: UUID,
    ): Account? = dsl.selectFrom(SCIM_ACCOUNTS).where(SCIM_ACCOUNTS.SP_ID.eq(spId), SCIM_ACCOUNTS.USER_ID.eq(userId)).fetchOne(::toAccount)

    fun save(
        dsl: DSLContext,
        spId: UUID,
        account: Account,
    ) {
        val row =
            ScimAccountsRecord().apply {
                this.spId = spId
                userId = account.userId
                remoteIdCiphertext = account.remoteIdCiphertext
                active = account.active
                revision = account.revision
                problem = account.problem?.name
                problemStep = account.problemStep?.name
                erasedAt = account.erasedAt?.atOffset(ZoneOffset.UTC)
            }
        dsl
            .insertInto(SCIM_ACCOUNTS)
            .set(row)
            .onConflict(SCIM_ACCOUNTS.SP_ID, SCIM_ACCOUNTS.USER_ID)
            .doUpdate()
            .set(row)
            .execute()
    }

    fun delete(
        dsl: DSLContext,
        spId: UUID,
        userId: UUID,
    ) {
        dsl.deleteFrom(SCIM_ACCOUNTS).where(SCIM_ACCOUNTS.SP_ID.eq(spId), SCIM_ACCOUNTS.USER_ID.eq(userId)).execute()
    }

    fun deleteAll(
        dsl: DSLContext,
        spId: UUID,
    ) {
        dsl.deleteFrom(SCIM_ACCOUNTS).where(SCIM_ACCOUNTS.SP_ID.eq(spId)).execute()
    }

    /** When the user went, noted once, for those of [userIds] that have an account anywhere. */
    fun markErased(
        dsl: DSLContext,
        spId: UUID,
        userIds: Collection<UUID>,
        now: Instant,
    ) {
        if (userIds.isEmpty()) return
        dsl
            .update(SCIM_ACCOUNTS)
            .set(SCIM_ACCOUNTS.ERASED_AT, now.atOffset(ZoneOffset.UTC))
            .where(
                SCIM_ACCOUNTS.SP_ID.eq(spId),
                SCIM_ACCOUNTS.ERASED_AT.isNull,
                SCIM_ACCOUNTS.USER_ID.eq(DSL.any(*userIds.toTypedArray())),
            ).execute()
    }

    /** Whatever was refused is tried again. */
    fun forgetProblems(
        dsl: DSLContext,
        spId: UUID,
    ) {
        dsl
            .update(SCIM_ACCOUNTS)
            .setNull(SCIM_ACCOUNTS.PROBLEM)
            .setNull(SCIM_ACCOUNTS.PROBLEM_STEP)
            .set(SCIM_ACCOUNTS.REVISION, NEVER)
            .where(SCIM_ACCOUNTS.SP_ID.eq(spId), SCIM_ACCOUNTS.PROBLEM.isNotNull)
            .execute()
    }

    /** Every account is sent again, for a service that lost something or a database that came from a backup. */
    fun forgetRevisions(
        dsl: DSLContext,
        spId: UUID,
    ) {
        dsl
            .update(SCIM_ACCOUNTS)
            .set(SCIM_ACCOUNTS.REVISION, NEVER)
            .setNull(SCIM_ACCOUNTS.PROBLEM)
            .setNull(SCIM_ACCOUNTS.PROBLEM_STEP)
            .where(SCIM_ACCOUNTS.SP_ID.eq(spId))
            .execute()
    }

    fun countActive(
        dsl: DSLContext,
        spId: UUID,
    ): Int = dsl.fetchCount(SCIM_ACCOUNTS, SCIM_ACCOUNTS.SP_ID.eq(spId), SCIM_ACCOUNTS.ACTIVE.isTrue)

    fun countProblems(
        dsl: DSLContext,
        spId: UUID,
    ): Int = dsl.fetchCount(SCIM_ACCOUNTS, SCIM_ACCOUNTS.SP_ID.eq(spId), SCIM_ACCOUNTS.PROBLEM.isNotNull)

    /** Users without an email come last: they may be many, and the faults of the service must not drown among them. */
    fun withProblems(
        dsl: DSLContext,
        spId: UUID,
        limit: Int,
    ): List<Account> =
        dsl
            .selectFrom(SCIM_ACCOUNTS)
            .where(SCIM_ACCOUNTS.SP_ID.eq(spId), SCIM_ACCOUNTS.PROBLEM.isNotNull)
            .orderBy(DSL.field(SCIM_ACCOUNTS.PROBLEM.eq(ProvisioningProblem.NO_EMAIL.name)), SCIM_ACCOUNTS.USER_ID)
            .limit(limit)
            .fetch(::toAccount)

    private fun toAccount(row: ScimAccountsRecord) =
        Account(
            row.userId!!,
            row.remoteIdCiphertext,
            row.active!!,
            row.revision!!,
            row.problem?.let(ProvisioningProblem::valueOf),
            row.problemStep?.let(Step::valueOf),
            row.erasedAt?.toInstant(),
        )

    private companion object {
        /** Below every revision of a user. */
        const val NEVER = -1L
    }
}

/** A service that was not reached for 30 days keeps the account of an erased user, and the IdP forgets its ID. */
internal class ErasedAccountsCleanup : TenantCleanup {
    override val name: String = "erased-accounts"

    override fun delete(
        dsl: DSLContext,
        now: OffsetDateTime,
    ) {
        dsl.deleteFrom(SCIM_ACCOUNTS).where(SCIM_ACCOUNTS.ERASED_AT.lt(now.minus(ERASED_KEPT))).execute()
    }
}
