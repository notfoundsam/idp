package idp.identity.adapters.persistence

import idp.db.jooq.tenant.tables.DeviceCodes.DEVICE_CODES
import org.jooq.Condition
import org.jooq.DSLContext
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID

/** What the new device shows: the token of a scanned link, or a code typed next to the login of its owner. */
internal sealed interface DeviceCodeKey {
    class Token(
        val hash: ByteArray,
    ) : DeviceCodeKey

    class Code(
        val userId: UUID,
        val hash: ByteArray,
    ) : DeviceCodeKey
}

internal class DeviceCodes {
    /** The old hashes go with the row, so a new code cancels the old one. */
    fun replace(
        dsl: DSLContext,
        userId: UUID,
        tokenHash: ByteArray,
        codeHash: ByteArray,
        expiresAt: Instant,
    ) {
        delete(dsl, userId)
        dsl
            .insertInto(DEVICE_CODES)
            .set(DEVICE_CODES.USER_ID, userId)
            .set(DEVICE_CODES.TOKEN_HASH, tokenHash)
            .set(DEVICE_CODES.CODE_HASH, codeHash)
            .set(DEVICE_CODES.EXPIRES_AT, expiresAt.atOffset(ZoneOffset.UTC))
            .execute()
    }

    fun ownerOf(
        dsl: DSLContext,
        key: DeviceCodeKey,
        now: Instant,
    ): UUID? =
        dsl
            .select(DEVICE_CODES.USER_ID)
            .from(DEVICE_CODES)
            .where(matches(key), DEVICE_CODES.EXPIRES_AT.gt(now.atOffset(ZoneOffset.UTC)))
            .fetchOne(DEVICE_CODES.USER_ID)

    /** One statement, so of two devices with one code only one gets the row. */
    fun consume(
        dsl: DSLContext,
        key: DeviceCodeKey,
        now: Instant,
    ): UUID? =
        dsl
            .deleteFrom(DEVICE_CODES)
            .where(matches(key), DEVICE_CODES.EXPIRES_AT.gt(now.atOffset(ZoneOffset.UTC)))
            .returningResult(DEVICE_CODES.USER_ID)
            .fetchOne(DEVICE_CODES.USER_ID)

    fun delete(
        dsl: DSLContext,
        userId: UUID,
    ) {
        dsl.deleteFrom(DEVICE_CODES).where(DEVICE_CODES.USER_ID.eq(userId)).execute()
    }

    private fun matches(key: DeviceCodeKey): Condition =
        when (key) {
            is DeviceCodeKey.Token -> DEVICE_CODES.TOKEN_HASH.eq(key.hash)
            is DeviceCodeKey.Code -> DEVICE_CODES.USER_ID.eq(key.userId).and(DEVICE_CODES.CODE_HASH.eq(key.hash))
        }
}
