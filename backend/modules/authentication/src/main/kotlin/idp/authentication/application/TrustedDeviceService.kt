package idp.authentication.application

import idp.authentication.adapters.persistence.DeviceCleanup
import idp.authentication.adapters.persistence.Sessions
import idp.authentication.adapters.persistence.TrustedDevices
import idp.authentication.domain.DeviceToken
import idp.authentication.domain.TrustedDevice
import idp.identity.application.AttemptCounter
import idp.identity.application.Attempts
import idp.sharedkernel.audit.Actor
import idp.sharedkernel.audit.AuditLog
import idp.sharedkernel.audit.AuditRecord
import idp.sharedkernel.audit.AuditTarget
import idp.sharedkernel.scheduling.TenantCleanup
import idp.sharedkernel.tenant.TenantTransaction
import org.jooq.DSLContext
import java.security.SecureRandom
import java.time.Clock
import java.time.Instant
import java.util.UUID

private const val DEVICE_REVOKED = "device.revoked"
internal const val DEVICES = "devices"

/**
 * The trust a full login gave its browser. [evicted] devices of the user went to make room. Not a data class: `toString` must not
 * print the token.
 */
class IssuedDevice(
    val token: String,
    val renewed: Boolean,
    val evicted: Int,
    internal val tokenHash: ByteArray,
) {
    override fun toString(): String = "IssuedDevice(renewed=$renewed, evicted=$evicted)"
}

/** The browsers a full login with MFA or a passkey made known to the tenant, and the delay counters each keeps for its users. */
class TrustedDeviceService(
    private val transaction: TenantTransaction,
    private val audit: AuditLog,
    private val clock: Clock = Clock.systemUTC(),
    private val maxDevices: Int = 20,
) {
    private val devices = TrustedDevices()
    private val sessions = Sessions()
    private val random = SecureRandom()

    val cleanup: TenantCleanup = DeviceCleanup()

    /** The users for whom the device whose token hashes to [tokenHash] has a live row in this tenant. None means an unknown device. */
    fun trustedUsers(tokenHash: ByteArray): Set<UUID> =
        transaction.execute { dsl -> devices.liveOfToken(dsl, tokenHash, clock.instant()).map { it.userId }.toSet() }

    /**
     * The delay counter of [factor] that the device whose token hashes to [tokenHash] keeps for [userId], so the guesses of others at
     * the user do not delay that device. Only [LoginFactor.PASSWORD] and [LoginFactor.TOTP] count attempts. Each call joins the
     * transaction of the caller, so a claim commits with the check it guards.
     */
    fun attempts(
        tokenHash: ByteArray,
        userId: UUID,
        factor: LoginFactor,
    ): AttemptCounter {
        require(factor == LoginFactor.PASSWORD || factor == LoginFactor.TOTP) { "$factor counts no attempts" }
        return DeviceAttempts(tokenHash.copyOf(), userId, factor)
    }

    private inner class DeviceAttempts(
        private val tokenHash: ByteArray,
        private val userId: UUID,
        private val factor: LoginFactor,
    ) : AttemptCounter {
        override fun current(): Attempts? = transaction.execute { dsl -> devices.attempts(dsl, tokenHash, userId, factor, clock.instant()) }

        override fun claim(
            seen: Attempts,
            nextAttemptAt: Instant?,
        ): Boolean =
            transaction.execute { dsl -> devices.claimAttempt(dsl, tokenHash, userId, factor, seen, nextAttemptAt, clock.instant()) }

        override fun clear() {
            transaction.execute { dsl -> devices.clearAttempts(dsl, tokenHash, userId, factor) }
        }

        override fun toString(): String = "DeviceAttempts($factor, user=$userId)"
    }

    /**
     * Ends the trust of the devices of [userId] and leaves the sessions alone. Joins the transaction of the caller, because a change
     * that rolled back must leave the trust alone, and so does the browser of the session [kept]. Returns how many devices [userId]
     * lost, and records only a loss.
     */
    fun revoke(
        userId: UUID,
        actor: Actor,
        ip: String? = null,
        kept: UUID? = null,
    ): Int =
        transaction.join { dsl ->
            val untrusted = untrustOfUser(dsl, userId, kept)
            if (untrusted > 0) {
                audit.recordChange(AuditRecord(actor, DEVICE_REVOKED, AuditTarget.user(userId), ip, mapOf(DEVICES to "$untrusted")))
            }
            untrusted
        }

    /**
     * Trusts the browser for [userId] inside the transaction that completes the login. A [presented] token is reused only while it is
     * known to the tenant, so a browser cannot choose its own token. Beyond [maxDevices] the device that logged in longest ago goes.
     */
    internal fun trust(
        dsl: DSLContext,
        userId: UUID,
        presented: DeviceToken?,
        now: Instant,
    ): IssuedDevice {
        val presentedHash = presented?.hash()
        val live = presentedHash?.let { devices.liveOfToken(dsl, it, now) }.orEmpty()
        val reused = presented?.takeIf { live.isNotEmpty() }
        val token = reused ?: DeviceToken.generate(random)
        val hash = if (reused != null) checkNotNull(presentedHash) else token.hash()
        val renewed = live.find { it.userId == userId }?.let { devices.renew(dsl, it.apply { renew(now) }) } ?: false
        if (!renewed) {
            // An expired row of the user under this token would otherwise come back to life with the counters it had.
            devices.deleteOfTokenAndUser(dsl, hash, userId)
            devices.add(dsl, TrustedDevice.trust(hash, userId, now))
        }
        return IssuedDevice(token.value, renewed, devices.deleteBeyond(dsl, userId, maxDevices), hash)
    }

    /** Ends the trust [userId] gave the browser whose token hashes to [tokenHash]. */
    internal fun untrust(
        dsl: DSLContext,
        userId: UUID,
        tokenHash: ByteArray?,
    ): Int = tokenHash?.let { devices.deleteOfTokenAndUser(dsl, it, userId) } ?: 0

    /** Ends the trust of every device of [userId] but the browser of the session [kept]. */
    internal fun untrustOfUser(
        dsl: DSLContext,
        userId: UUID,
        kept: UUID?,
    ): Int {
        val keptDevice = kept?.let { sessions.find(dsl, it) }?.takeIf { it.userId == userId }?.deviceHash
        return devices.deleteOfUser(dsl, userId, keptDevice)
    }

    internal fun untrustAll(dsl: DSLContext): Int = devices.deleteAll(dsl)
}
