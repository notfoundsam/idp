package idp.identity.adapters.persistence

import idp.db.jooq.tenant.tables.DirectoryTokens.DIRECTORY_TOKENS
import idp.db.jooq.tenant.tables.records.DirectoryTokensRecord
import idp.identity.application.DirectoryTokenView
import org.jooq.DSLContext
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID

private fun Instant.utc() = atOffset(ZoneOffset.UTC)

internal class DirectoryTokens {
    fun add(
        dsl: DSLContext,
        token: DirectoryTokenView,
        hash: ByteArray,
    ) {
        dsl
            .insertInto(DIRECTORY_TOKENS)
            .set(DIRECTORY_TOKENS.ID, token.id)
            .set(DIRECTORY_TOKENS.NAME, token.name)
            .set(DIRECTORY_TOKENS.TOKEN_HASH, hash)
            .set(DIRECTORY_TOKENS.CREATED_AT, token.createdAt.utc())
            .set(DIRECTORY_TOKENS.EXPIRES_AT, token.expiresAt.utc())
            .execute()
    }

    /** The newest first, those that ran out among them, until an admin revokes them. */
    fun notRevoked(dsl: DSLContext): List<DirectoryTokenView> =
        dsl
            .selectFrom(DIRECTORY_TOKENS)
            .where(DIRECTORY_TOKENS.REVOKED_AT.isNull)
            .orderBy(DIRECTORY_TOKENS.CREATED_AT.desc(), DIRECTORY_TOKENS.ID)
            .fetch(::view)

    fun find(
        dsl: DSLContext,
        id: UUID,
    ): DirectoryTokenView? = dsl.selectFrom(DIRECTORY_TOKENS).where(DIRECTORY_TOKENS.ID.eq(id)).fetchOne(::view)

    fun findLive(
        dsl: DSLContext,
        hash: ByteArray,
        now: Instant,
    ): DirectoryTokenView? =
        dsl
            .selectFrom(DIRECTORY_TOKENS)
            .where(DIRECTORY_TOKENS.TOKEN_HASH.eq(hash), DIRECTORY_TOKENS.REVOKED_AT.isNull, DIRECTORY_TOKENS.EXPIRES_AT.gt(now.utc()))
            .fetchOne(::view)

    fun used(
        dsl: DSLContext,
        id: UUID,
        now: Instant,
    ) {
        dsl
            .update(DIRECTORY_TOKENS)
            .set(DIRECTORY_TOKENS.LAST_USED_AT, now.utc())
            .where(DIRECTORY_TOKENS.ID.eq(id))
            .execute()
    }

    /** False for a token that is not there or was revoked before. */
    fun revoke(
        dsl: DSLContext,
        id: UUID,
        now: Instant,
    ): Boolean =
        dsl
            .update(DIRECTORY_TOKENS)
            .set(DIRECTORY_TOKENS.REVOKED_AT, now.utc())
            .where(DIRECTORY_TOKENS.ID.eq(id), DIRECTORY_TOKENS.REVOKED_AT.isNull)
            .execute() == 1

    /** Those that end before [until] and were not warned about, marked in the same statement, so nobody is told twice. */
    fun claimExpiring(
        dsl: DSLContext,
        now: Instant,
        until: Instant,
    ): List<UUID> =
        dsl
            .update(DIRECTORY_TOKENS)
            .set(DIRECTORY_TOKENS.WARNED_AT, now.utc())
            .where(DIRECTORY_TOKENS.WARNED_AT.isNull, DIRECTORY_TOKENS.REVOKED_AT.isNull)
            .and(DIRECTORY_TOKENS.EXPIRES_AT.gt(now.utc()))
            .and(DIRECTORY_TOKENS.EXPIRES_AT.le(until.utc()))
            .returningResult(DIRECTORY_TOKENS.ID)
            .fetch { it.value1()!! }

    fun names(dsl: DSLContext): Map<UUID, String> =
        dsl
            .select(DIRECTORY_TOKENS.ID, DIRECTORY_TOKENS.NAME)
            .from(DIRECTORY_TOKENS)
            .fetch()
            .associate { it.value1()!! to it.value2()!! }

    private fun view(row: DirectoryTokensRecord) =
        DirectoryTokenView(row.id!!, row.name!!, row.createdAt!!.toInstant(), row.expiresAt!!.toInstant(), row.lastUsedAt?.toInstant())
}
