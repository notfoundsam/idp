package idp.authentication.adapters.persistence

import idp.authentication.domain.TrustedDevice
import idp.db.jooq.tenant.tables.TrustedDevices.TRUSTED_DEVICES
import idp.db.jooq.tenant.tables.records.TrustedDevicesRecord
import idp.sharedkernel.scheduling.TenantCleanup
import org.jooq.DSLContext
import org.jooq.impl.DSL
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.UUID

internal class TrustedDevices {
    /** Two logins of one user that finish at once in one browser both find no row, so the second renews the first. */
    fun add(
        dsl: DSLContext,
        device: TrustedDevice,
    ) {
        dsl
            .insertInto(TRUSTED_DEVICES)
            .set(TRUSTED_DEVICES.ID, device.id)
            .set(TRUSTED_DEVICES.TOKEN_HASH, device.tokenHash)
            .set(TRUSTED_DEVICES.USER_ID, device.userId)
            .set(TRUSTED_DEVICES.CREATED_AT, device.createdAt.utc())
            .set(TRUSTED_DEVICES.LAST_LOGIN_AT, device.lastLoginAt.utc())
            .set(TRUSTED_DEVICES.EXPIRES_AT, device.expiresAt.utc())
            .onConflict(TRUSTED_DEVICES.TOKEN_HASH, TRUSTED_DEVICES.USER_ID)
            .doUpdate()
            .set(TRUSTED_DEVICES.LAST_LOGIN_AT, device.lastLoginAt.utc())
            .set(TRUSTED_DEVICES.EXPIRES_AT, device.expiresAt.utc())
            .execute()
    }

    fun renew(
        dsl: DSLContext,
        device: TrustedDevice,
    ) {
        dsl
            .update(TRUSTED_DEVICES)
            .set(TRUSTED_DEVICES.LAST_LOGIN_AT, device.lastLoginAt.utc())
            .set(TRUSTED_DEVICES.EXPIRES_AT, device.expiresAt.utc())
            .where(TRUSTED_DEVICES.ID.eq(device.id))
            .execute()
    }

    fun liveOfToken(
        dsl: DSLContext,
        tokenHash: ByteArray,
        now: Instant,
    ): List<TrustedDevice> =
        dsl
            .selectFrom(TRUSTED_DEVICES)
            .where(TRUSTED_DEVICES.TOKEN_HASH.eq(tokenHash), TRUSTED_DEVICES.EXPIRES_AT.gt(now.utc()))
            .orderBy(TRUSTED_DEVICES.LAST_LOGIN_AT.desc(), TRUSTED_DEVICES.ID)
            .fetch(::toDevice)

    /** An expired row of the user under [tokenHash] would otherwise come back to life with the counters it had. */
    fun deleteOfTokenAndUser(
        dsl: DSLContext,
        tokenHash: ByteArray,
        userId: UUID,
    ) {
        dsl.deleteFrom(TRUSTED_DEVICES).where(TRUSTED_DEVICES.TOKEN_HASH.eq(tokenHash), TRUSTED_DEVICES.USER_ID.eq(userId)).execute()
    }

    /** Keeps the [limit] devices of [userId] that logged in last. Call it after adding the new one. */
    fun deleteBeyond(
        dsl: DSLContext,
        userId: UUID,
        limit: Int,
    ): Int {
        val overflow =
            dsl
                .select(TRUSTED_DEVICES.ID)
                .from(TRUSTED_DEVICES)
                .where(TRUSTED_DEVICES.USER_ID.eq(userId))
                .orderBy(TRUSTED_DEVICES.LAST_LOGIN_AT.desc(), TRUSTED_DEVICES.ID)
                .offset(limit)
        return dsl.deleteFrom(TRUSTED_DEVICES).where(TRUSTED_DEVICES.ID.`in`(overflow)).execute()
    }

    /** The device whose token hashes to [keptHash] keeps its row. */
    fun deleteOfUser(
        dsl: DSLContext,
        userId: UUID,
        keptHash: ByteArray? = null,
    ): Int =
        dsl
            .deleteFrom(TRUSTED_DEVICES)
            .where(TRUSTED_DEVICES.USER_ID.eq(userId), keptHash?.let { TRUSTED_DEVICES.TOKEN_HASH.ne(it) } ?: DSL.noCondition())
            .execute()

    fun deleteAll(dsl: DSLContext): Int = dsl.deleteFrom(TRUSTED_DEVICES).execute()

    private fun toDevice(row: TrustedDevicesRecord) =
        TrustedDevice(
            row.id!!,
            row.tokenHash!!,
            row.userId!!,
            row.createdAt!!.toInstant(),
            row.lastLoginAt!!.toInstant(),
            row.expiresAt!!.toInstant(),
        )
}

internal class DeviceCleanup : TenantCleanup {
    override val name: String = "trusted-devices"

    override fun delete(
        dsl: DSLContext,
        now: OffsetDateTime,
    ) {
        dsl.deleteFrom(TRUSTED_DEVICES).where(TRUSTED_DEVICES.EXPIRES_AT.le(now)).execute()
    }
}

private fun Instant.utc(): OffsetDateTime = atOffset(ZoneOffset.UTC)
