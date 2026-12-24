package idp.authentication.adapters.persistence

import idp.authentication.application.LoginFactor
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

    /** False when a revocation deleted the row after it was read. */
    fun renew(
        dsl: DSLContext,
        device: TrustedDevice,
    ): Boolean =
        dsl
            .update(TRUSTED_DEVICES)
            .set(TRUSTED_DEVICES.LAST_LOGIN_AT, device.lastLoginAt.utc())
            .set(TRUSTED_DEVICES.EXPIRES_AT, device.expiresAt.utc())
            .where(TRUSTED_DEVICES.ID.eq(device.id))
            .execute() == 1

    fun liveOfToken(
        dsl: DSLContext,
        tokenHash: ByteArray,
        now: Instant,
    ): List<TrustedDevice> =
        dsl
            .selectFrom(TRUSTED_DEVICES)
            .where(TRUSTED_DEVICES.TOKEN_HASH.eq(tokenHash), TRUSTED_DEVICES.EXPIRES_AT.gt(now.utc()))
            .fetch(::toDevice)

    fun deleteOfTokenAndUser(
        dsl: DSLContext,
        tokenHash: ByteArray,
        userId: UUID,
    ): Int = dsl.deleteFrom(TRUSTED_DEVICES).where(row(tokenHash, userId)).execute()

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
        factor: LoginFactor,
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
        factor: LoginFactor,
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
        factor: LoginFactor,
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

/** Only the factors whose credentials count attempts have a counter on a device. */
private fun LoginFactor.columns(): Pair<Field<Int?>, Field<OffsetDateTime?>> =
    when (this) {
        LoginFactor.PASSWORD -> TRUSTED_DEVICES.PASSWORD_FAILED_ATTEMPTS to TRUSTED_DEVICES.PASSWORD_NEXT_ATTEMPT_AT
        LoginFactor.TOTP -> TRUSTED_DEVICES.TOTP_FAILED_ATTEMPTS to TRUSTED_DEVICES.TOTP_NEXT_ATTEMPT_AT
        LoginFactor.PASSKEY, LoginFactor.RECOVERY_CODE -> throw IllegalArgumentException("$this counts no attempts")
    }
