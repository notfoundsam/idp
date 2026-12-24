package idp.authentication.adapters.persistence

import idp.authentication.domain.CountedFactor
import idp.authentication.domain.TrustedDevice
import idp.db.jooq.tenant.tables.TrustedDevices.TRUSTED_DEVICES
import idp.db.jooq.tenant.tables.records.TrustedDevicesRecord
import idp.identity.application.Attempts
import idp.sharedkernel.scheduling.TenantCleanup
import org.jooq.Condition
import org.jooq.DSLContext
import org.jooq.Field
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

    /** Null when [userId] has no live row under [tokenHash]. */
    fun attempts(
        dsl: DSLContext,
        tokenHash: ByteArray,
        userId: UUID,
        factor: CountedFactor,
        now: Instant,
    ): Attempts? {
        val (failed, next) = factor.columns()
        return dsl
            .select(failed, next)
            .from(TRUSTED_DEVICES)
            .where(row(tokenHash, userId), TRUSTED_DEVICES.EXPIRES_AT.gt(now.utc()))
            .fetchOne { Attempts(it.value1()!!, it.value2()?.toInstant()) }
    }

    /** One statement, so of two attempts on one device only one goes on, and parallel flows of a stolen cookie wait their turn. */
    fun claimAttempt(
        dsl: DSLContext,
        tokenHash: ByteArray,
        userId: UUID,
        factor: CountedFactor,
        seen: Attempts,
        nextAttemptAt: Instant?,
        now: Instant,
    ): Boolean {
        val (failed, next) = factor.columns()
        return dsl
            .update(TRUSTED_DEVICES)
            .set(failed, failed.plus(1))
            .set(next, nextAttemptAt?.utc())
            .where(row(tokenHash, userId), TRUSTED_DEVICES.EXPIRES_AT.gt(now.utc()), failed.eq(seen.failed))
            .execute() == 1
    }

    fun clearAttempts(
        dsl: DSLContext,
        tokenHash: ByteArray,
        userId: UUID,
        factor: CountedFactor,
    ) {
        val (failed, next) = factor.columns()
        dsl
            .update(TRUSTED_DEVICES)
            .set(failed, 0)
            .setNull(next)
            .where(row(tokenHash, userId))
            .execute()
    }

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

private fun row(
    tokenHash: ByteArray,
    userId: UUID,
): Condition = TRUSTED_DEVICES.TOKEN_HASH.eq(tokenHash).and(TRUSTED_DEVICES.USER_ID.eq(userId))

private fun CountedFactor.columns(): Pair<Field<Int?>, Field<OffsetDateTime?>> =
    when (this) {
        CountedFactor.PASSWORD -> TRUSTED_DEVICES.PASSWORD_FAILED_ATTEMPTS to TRUSTED_DEVICES.PASSWORD_NEXT_ATTEMPT_AT
        CountedFactor.TOTP -> TRUSTED_DEVICES.TOTP_FAILED_ATTEMPTS to TRUSTED_DEVICES.TOTP_NEXT_ATTEMPT_AT
    }
