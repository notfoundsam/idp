package idp.identity.application

import idp.identity.adapters.persistence.Passkeys
import idp.identity.adapters.persistence.RecoveryCodes
import idp.identity.adapters.persistence.Totps
import idp.identity.adapters.persistence.UserNotices
import idp.identity.adapters.persistence.Users
import idp.identity.domain.credential.RecoveryCode
import idp.identity.domain.credential.TotpCredential
import idp.identity.domain.credential.TotpSecret
import idp.sharedkernel.audit.Actor
import idp.sharedkernel.audit.AuditLog
import idp.sharedkernel.audit.AuditRecord
import idp.sharedkernel.audit.AuditTarget
import idp.sharedkernel.crypto.FieldContext
import idp.sharedkernel.crypto.KeyHierarchy
import idp.sharedkernel.domain.DomainRuleViolation
import idp.sharedkernel.domain.NotFound
import idp.sharedkernel.outbox.NewEvent
import idp.sharedkernel.outbox.OutboxPublisher
import idp.sharedkernel.tenant.TenantTransaction
import org.jooq.DSLContext
import java.security.SecureRandom
import java.time.Clock
import java.time.Instant
import java.util.UUID

private const val RECOVERY_CODES_ISSUED = "user.recovery_codes_issued"
private const val RECOVERY_CODE_USED = "user.recovery_code_used"
private const val TOTP_REMOVED = "user.totp_removed"

internal const val SECRET_FIELD = "totp_credentials.secret_ciphertext"

class TotpAlreadyEnrolled : DomainRuleViolation("TOTP is already enrolled")

class TotpNotEnrolled : NotFound("No TOTP is enrolled")

/** Not a data class: `toString` must not print the secret. */
class TotpEnrollment(
    val secret: String,
) {
    override fun toString(): String = "TotpEnrollment(***)"
}

class TotpService(
    private val transaction: TenantTransaction,
    private val keys: KeyHierarchy,
    private val audit: AuditLog,
    private val outbox: OutboxPublisher,
    private val clock: Clock = Clock.systemUTC(),
) {
    private val users = Users()
    private val totps = Totps()
    private val recoveryCodes = RecoveryCodes()
    private val notices = UserNotices()
    private val floor = FactorFloor(users, totps, Passkeys())
    private val random = SecureRandom()

    /**
     * Replaces a secret nobody confirmed, so an abandoned enrollment does not get in the way. [knownSecret] is for the fixtures of the
     * `local` profile, whose users log in with a secret written in the docs. It still needs a confirmation.
     */
    fun enroll(
        userId: UUID,
        knownSecret: String? = null,
    ): TotpEnrollment {
        val secret = knownSecret?.let(TotpSecret::decoded) ?: TotpSecret.generate(random)
        transaction.execute { dsl ->
            ensureExists(dsl, userId)
            val ciphertext = keys.userCipher(userId).encrypt(secret.bytes, FieldContext(SECRET_FIELD, userId))
            if (!totps.begin(dsl, userId, ciphertext)) throw TotpAlreadyEnrolled()
        }
        return TotpEnrollment(secret.encoded())
    }

    fun confirm(
        userId: UUID,
        code: String,
        actor: Actor,
        ip: String? = null,
    ): Boolean =
        transaction.execute { dsl ->
            val now = clock.instant()
            val credential = totps.find(dsl, userId)?.takeUnless { it.isConfirmed } ?: return@execute false
            val step = checkedStep(dsl, credential, code, now) ?: return@execute false
            if (!totps.confirm(dsl, credential, step, now)) return@execute false
            val user = users.find(dsl, userId) ?: throw UserNotFound(userId)
            outbox.publish(dsl, NewEvent(IdentityEvents.AGGREGATE, userId, user.version, IdentityEvents.TOTP_ENROLLED))
            notices.addWithoutEmail(dsl, user, UserNoticeKind.TOTP_ADDED, now)
            audit.recordChange(AuditRecord(actor, IdentityEvents.TOTP_ENROLLED, AuditTarget.user(userId), ip))
            true
        }

    fun hasConfirmedTotp(userId: UUID): Boolean = transaction.execute { dsl -> totps.find(dsl, userId)?.isConfirmed == true }

    /**
     * False for a wrong code, a repeated code, a running delay and a user without TOTP alike. With a [counter], the attempt counts
     * there and the credential's own counter is neither read nor claimed nor cleared, as in [PasswordService.verify].
     */
    fun verify(
        userId: UUID,
        code: String,
        counter: AttemptCounter? = null,
    ): Boolean =
        transaction.execute { dsl ->
            val now = clock.instant()
            val credential = totps.find(dsl, userId)?.takeIf { it.isConfirmed } ?: return@execute false
            if (counter == null) {
                val step = checkedStep(dsl, credential, code, now) ?: return@execute false
                return@execute totps.markUsed(dsl, credential, step)
            }
            if (!counter.claimAt(now)) return@execute false
            val step = matchedStep(credential, code, now) ?: return@execute false
            totps.markUsed(dsl, credential, step, clearAttempts = false).also { used -> if (used) counter.clear() }
        }

    /** New codes replace the old ones: asking for them means the old ones may be lost. */
    fun issueRecoveryCodes(
        userId: UUID,
        actor: Actor,
        ip: String? = null,
    ): List<String> {
        val issued = RecoveryCode.generate(random)
        transaction.execute { dsl ->
            ensureExists(dsl, userId)
            recoveryCodes.replace(dsl, userId, issued.map { it.hash() })
            audit.recordChange(AuditRecord(actor, RECOVERY_CODES_ISSUED, AuditTarget.user(userId), ip))
        }
        return issued.map { it.value }
    }

    /** Empty for a user who still has codes, so another factor does not void those saved for the first. */
    fun recoveryCodesForNewFactor(
        userId: UUID,
        actor: Actor,
        ip: String? = null,
    ): List<String> = if (recoveryCodesLeft(userId) == 0) issueRecoveryCodes(userId, actor, ip) else emptyList()

    fun recoveryCodesLeft(userId: UUID): Int = transaction.execute { dsl -> recoveryCodes.count(dsl, userId) }

    /**
     * The way to replace a confirmed secret, which [enroll] refuses. A secret nobody confirmed is no factor, so it counts as none.
     * Recovery codes go when this was the last second factor. [requirement] refuses a removal that would leave the user below it.
     */
    fun remove(
        userId: UUID,
        actor: Actor,
        ip: String?,
        requirement: FactorRequirement,
    ) {
        transaction.execute { dsl ->
            floor.removing(dsl, userId, requirement) {
                totps.find(dsl, userId)?.takeIf { it.isConfirmed } ?: throw TotpNotEnrolled()
                totps.delete(dsl, userId)
            }
            val codesRemoved = recoveryCodes.deleteWithoutSecondFactor(dsl, userId)
            audit.recordChange(AuditRecord(actor, TOTP_REMOVED, AuditTarget.user(userId), ip, removedCodes(codesRemoved)))
        }
    }

    /** Counts no attempts: 128 bits cannot be guessed online, and a TOTP delay must not lock the user out of the way back in. */
    fun useRecoveryCode(
        userId: UUID,
        code: String,
        actor: Actor,
        ip: String? = null,
    ): Boolean =
        transaction.execute { dsl ->
            recoveryCodes.consume(dsl, userId, RecoveryCode(code).hash()).also { used ->
                if (used) audit.recordChange(AuditRecord(actor, RECOVERY_CODE_USED, AuditTarget.user(userId), ip))
            }
        }

    /** The attempt counts before the code is checked, and it stays counted unless the caller spends the step in this transaction. */
    private fun checkedStep(
        dsl: DSLContext,
        credential: TotpCredential,
        code: String,
        now: Instant,
    ): Long? {
        if (!credential.canAttemptAt(now) || !totps.claimAttempt(dsl, credential, now)) return null
        return matchedStep(credential, code, now)
    }

    private fun matchedStep(
        credential: TotpCredential,
        code: String,
        now: Instant,
    ): Long? {
        val secret = keys.userCipher(credential.userId).decrypt(credential.secretCiphertext, FieldContext(SECRET_FIELD, credential.userId))
        return TotpSecret(secret).matchedStep(code, now)
    }

    private fun ensureExists(
        dsl: DSLContext,
        userId: UUID,
    ) {
        users.find(dsl, userId) ?: throw UserNotFound(userId)
    }
}
