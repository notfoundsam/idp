package idp.authentication.domain

import java.security.MessageDigest
import java.security.SecureRandom
import java.time.Duration
import java.time.Instant
import java.util.Base64
import java.util.UUID

private const val DEVICE_TOKEN_BYTES = 32
private val TOKEN_FORMAT = Regex("[A-Za-z0-9_-]{43}")

/** Leaves only in the cookie of the browser. The table keeps its hash, so a stolen database marks no browser as known. */
internal class DeviceToken(
    val value: String,
) {
    fun hash(): ByteArray = MessageDigest.getInstance("SHA-256").digest(value.toByteArray())

    override fun toString(): String = "DeviceToken(***)"

    companion object {
        fun generate(random: SecureRandom): DeviceToken {
            val bytes = ByteArray(DEVICE_TOKEN_BYTES).also(random::nextBytes)
            return DeviceToken(Base64.getUrlEncoder().withoutPadding().encodeToString(bytes))
        }

        /** Only the shape [generate] gives: anything else a browser sends is no token of ours. */
        fun parse(value: String): DeviceToken? = value.takeIf(TOKEN_FORMAT::matches)?.let(::DeviceToken)
    }
}

/** A browser that completed a full login of [userId] with MFA or a passkey. Every such login renews it for [LIFETIME]. */
internal class TrustedDevice(
    val id: UUID,
    val tokenHash: ByteArray,
    val userId: UUID,
    val createdAt: Instant,
    lastLoginAt: Instant,
    expiresAt: Instant,
) {
    var lastLoginAt = lastLoginAt
        private set

    var expiresAt = expiresAt
        private set

    fun isLive(now: Instant): Boolean = now.isBefore(expiresAt)

    fun renew(now: Instant) {
        lastLoginAt = now
        expiresAt = now.plus(LIFETIME)
    }

    override fun toString(): String = "TrustedDevice($id, user=$userId, expiresAt=$expiresAt)"

    companion object {
        val LIFETIME: Duration = Duration.ofDays(90)

        fun trust(
            tokenHash: ByteArray,
            userId: UUID,
            now: Instant,
        ): TrustedDevice = TrustedDevice(UUID.randomUUID(), tokenHash, userId, now, now, now.plus(LIFETIME))
    }
}

internal enum class DeviceGrant { NEW, RENEWED }

/** The factors whose guesses a trusted device counts apart from the credential, as the credentials of those factors count them. */
internal enum class CountedFactor { PASSWORD, TOTP }

/** What one full login did to the trust of its browser. Not a data class: `toString` must not print the token. */
internal class DeviceTrust(
    val token: DeviceToken,
    val grant: DeviceGrant,
    val evicted: Int,
) {
    override fun toString(): String = "DeviceTrust($grant, evicted=$evicted)"
}
