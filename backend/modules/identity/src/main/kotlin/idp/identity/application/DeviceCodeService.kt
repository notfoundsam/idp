package idp.identity.application

import idp.identity.adapters.persistence.DeviceCodeKey
import idp.identity.adapters.persistence.DeviceCodes
import idp.identity.adapters.persistence.Users
import idp.identity.domain.OneTimeToken
import idp.identity.domain.credential.DeviceCode
import idp.sharedkernel.audit.Actor
import idp.sharedkernel.audit.AuditLog
import idp.sharedkernel.audit.AuditRecord
import idp.sharedkernel.audit.AuditTarget
import idp.sharedkernel.domain.DomainRuleViolation
import idp.sharedkernel.security.UserStatus
import idp.sharedkernel.tenant.TenantTransaction
import org.jooq.DSLContext
import java.security.SecureRandom
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.UUID

private const val DEVICE_CODE_ISSUED = "user.device_code_issued"
private const val WITH = "with"
private const val DEVICE_CODE = "device_code"

/** The same answer for an unknown, spent and expired code, for a login nobody has and for a passkey that did not verify. */
class DeviceCodeNotValid : DomainRuleViolation("The device code is not valid")

/** Not a data class: `toString` must not print the token or the code. */
class IssuedDeviceCode(
    val token: String,
    val code: String,
    val expiresAt: Instant,
)

/** What a new device proves itself with. Not data classes: `toString` must not print the token, the login or the code. */
sealed interface DeviceProof {
    class Link(
        val token: String,
    ) : DeviceProof

    class Typed(
        val login: String,
        val code: String,
    ) : DeviceProof
}

/**
 * Lets a device that holds no factor of its user register a passkey, once the user asked for a code on a device where they are signed
 * in. The code opens nothing else and no session: the new device then signs in with the passkey.
 */
class DeviceCodeService(
    private val transaction: TenantTransaction,
    private val identity: IdentityService,
    private val passkeys: PasskeyService,
    private val audit: AuditLog,
    private val clock: Clock = Clock.systemUTC(),
    private val ttl: Duration = Duration.ofMinutes(10),
) {
    private val users = Users()
    private val codes = DeviceCodes()
    private val random = SecureRandom()

    fun issue(
        userId: UUID,
        actor: Actor,
        ip: String? = null,
    ): IssuedDeviceCode {
        val token = OneTimeToken.generate(random)
        val code = DeviceCode.generate(random)
        val expiresAt = clock.instant().plus(ttl)
        transaction.execute { dsl ->
            users.find(dsl, userId) ?: throw UserNotFound(userId)
            codes.replace(dsl, userId, token.hash(), code.hash(), expiresAt)
            audit.recordChange(AuditRecord(actor, DEVICE_CODE_ISSUED, AuditTarget.user(userId), ip))
        }
        return IssuedDeviceCode(token.value, code.value, expiresAt)
    }

    /** Spends nothing, so a passkey the user cancelled can be tried again. Null for a user who may not log in. */
    fun ownerOf(proof: DeviceProof): UUID? =
        transaction.execute { dsl ->
            keyOf(dsl, proof)?.let { codes.ownerOf(dsl, it, clock.instant()) }?.takeIf { isActive(dsl, it) }
        }

    /** Spends the code together with the new passkey, so a refused passkey keeps it. */
    fun register(
        proof: DeviceProof,
        attestation: PasskeyAttestation,
        host: String,
        ip: String? = null,
    ): UUID {
        val userId = ownerOf(proof) ?: throw DeviceCodeNotValid()
        val details = mapOf(WITH to DEVICE_CODE)
        val record = AuditRecord(Actor.User(userId), IdentityEvents.PASSKEY_REGISTERED, AuditTarget.user(userId), ip, details)
        try {
            passkeys.register(userId, attestation, host, record) { dsl ->
                val spent = keyOf(dsl, proof)?.let { codes.consume(dsl, it, clock.instant()) }
                if (spent != userId || !isActive(dsl, userId)) throw DeviceCodeNotValid()
            }
        } catch (_: PasskeyNotValid) {
            throw DeviceCodeNotValid()
        }
        return userId
    }

    private fun keyOf(
        dsl: DSLContext,
        proof: DeviceProof,
    ): DeviceCodeKey? =
        when (proof) {
            is DeviceProof.Link -> DeviceCodeKey.Token(OneTimeToken(proof.token).hash())
            is DeviceProof.Typed ->
                users.findByEmailIndex(dsl, identity.emailIndex(proof.login))?.let {
                    DeviceCodeKey.Code(it.id, DeviceCode(proof.code).hash())
                }
        }

    private fun isActive(
        dsl: DSLContext,
        userId: UUID,
    ): Boolean = users.find(dsl, userId)?.status == UserStatus.ACTIVE
}
