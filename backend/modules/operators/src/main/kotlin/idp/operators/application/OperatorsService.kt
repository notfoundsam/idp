package idp.operators.application

import idp.operators.adapters.persistence.OperatorEnrolments
import idp.operators.adapters.persistence.OperatorPasskeys
import idp.operators.adapters.persistence.Operators
import idp.operators.domain.Operator
import idp.operators.domain.OperatorPasskey
import idp.operators.domain.OperatorStatus
import idp.sharedkernel.audit.Actor
import idp.sharedkernel.audit.AuditLog
import idp.sharedkernel.audit.AuditRecord
import idp.sharedkernel.audit.AuditTarget
import idp.sharedkernel.domain.DomainRuleViolation
import idp.sharedkernel.domain.NotFound
import idp.sharedkernel.tenant.PlatformTransaction
import idp.sharedkernel.webauthn.AssertionCheck
import idp.sharedkernel.webauthn.PasskeyVerifier
import idp.sharedkernel.webauthn.VerifiedRegistration
import org.jooq.DSLContext
import java.security.MessageDigest
import java.security.SecureRandom
import java.time.Clock
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.Base64
import java.util.UUID

private const val ENROLLED = "operator.enrolled"
private const val PASSKEY_ADDED = "operator.passkey_added"
private const val PASSKEY_REMOVED = "operator.passkey_removed"
private const val LOGGED_IN = "operator.logged_in"
private const val LOGIN_REFUSED = "operator.login_refused"
private const val PASSKEY = "passkey"
private const val REASON = "reason"
private const val RANDOM_BYTES = 32

/** The same answer for an expired, spent or unknown link and for an operator who may no longer enrol: each tells an attacker something. */
class EnrolmentNotValid : DomainRuleViolation("The enrolment link is not valid")

/** The same answer for every refusal: what exactly failed helps only someone forging a response. */
class OperatorPasskeyNotValid : DomainRuleViolation("The passkey is not valid")

class LastOperatorPasskey : DomainRuleViolation("An operator keeps at least one passkey")

class OperatorNotFound(
    id: UUID,
) : NotFound("No operator $id")

class OperatorPasskeyNotFound(
    id: UUID,
) : NotFound("No passkey $id")

/** What `worker` mails. Not a data class: `toString` must not print the token. */
class IssuedEnrolment(
    val token: String,
    val email: String,
) {
    override fun toString(): String = "IssuedEnrolment(***)"
}

/** [name] is the address and [displayName] the name, as the authenticator shows them when it offers the passkey. */
class OperatorRegistrationOptions(
    val challenge: ByteArray,
    val userHandle: ByteArray,
    val name: String,
    val displayName: String,
    val algorithms: List<Long>,
    val excludeCredentials: List<ByteArray>,
)

class OperatorLoginOptions(
    val challenge: ByteArray,
)

class OperatorAttestation(
    val attestationObject: ByteArray,
    val clientDataJson: ByteArray,
)

class OperatorAssertion(
    val credentialId: ByteArray,
    val userHandle: ByteArray?,
    val authenticatorData: ByteArray,
    val clientDataJson: ByteArray,
    val signature: ByteArray,
)

/** [authenticatedAt] is what the session keeps for [OperatorsService.sessionValid], taken from the same clock as every invalidation. */
class LoggedInOperator(
    val id: UUID,
    val displayName: String,
    val authenticatedAt: Instant,
)

class OperatorPasskeyView(
    val id: UUID,
    val label: String?,
    val createdAt: Instant,
    val lastUsedAt: Instant?,
    val backedUp: Boolean,
)

private enum class LoginRefusal {
    UNKNOWN_CREDENTIAL,
    NOT_ACTIVE,
    INVALID_ASSERTION,
    COUNTER_REGRESSED,
}

private sealed interface LoginOutcome {
    class Passed(
        val operator: LoggedInOperator,
    ) : LoginOutcome

    class Refused(
        val operatorId: UUID?,
        val reason: LoginRefusal,
    ) : LoginOutcome
}

/**
 * The accounts of `ops`. An operator is named by its id, which is also the name of [Actor.Operator] in every record. Passkeys are
 * discoverable and the only way in. A ceremony's challenge lives in the caller's HTTP session: this service hands one out with the
 * options and takes it back with the response. The caller passes the host the request came to, which is the relying party.
 */
class OperatorsService(
    private val transaction: PlatformTransaction,
    private val audit: AuditLog,
    private val clock: Clock = Clock.systemUTC(),
    private val random: SecureRandom = SecureRandom(),
) {
    private val operators = Operators()
    private val passkeys = OperatorPasskeys()
    private val enrolments = OperatorEnrolments()
    private val verifier = PasskeyVerifier()

    /**
     * For `worker`, inside the transaction that mails the link, so a failed send leaves no token behind. Null unless the operator is
     * invited and the invitation runs. Each call issues another token until the invitation ends: enrolling spends them all.
     */
    fun issueEnrolment(operatorId: UUID): IssuedEnrolment? =
        transaction.execute { dsl ->
            val now = now()
            val operator = operators.find(dsl, operatorId)?.takeIf { it.hasLiveInvitation(now) } ?: return@execute null
            val token = Base64.getUrlEncoder().withoutPadding().encodeToString(randomBytes())
            enrolments.add(dsl, hash(token), operator.id, operator.invitedUntil!!, now)
            IssuedEnrolment(token, operator.email)
        }

    fun enrolmentOptions(token: String): OperatorRegistrationOptions =
        transaction.execute { dsl ->
            val now = now()
            val operator =
                enrolments
                    .ownerOf(dsl, hash(token), now)
                    ?.let { operators.find(dsl, it) }
                    ?.takeIf { it.hasLiveInvitation(now) }
                    ?: throw EnrolmentNotValid()
            registrationOptions(operator, excludeCredentials = emptyList())
        }

    /** Spends every token of the operator, so a second mail of the same invitation opens nothing once a passkey is enrolled. */
    fun enrol(
        token: String,
        attestation: OperatorAttestation,
        challenge: ByteArray,
        host: String,
        label: String? = null,
        ip: String? = null,
    ): UUID {
        val verified = verify(attestation, challenge, host)
        val checkedLabel = label?.let(Operator::label)
        return transaction.execute { dsl ->
            val now = now()
            val operatorId = enrolments.consume(dsl, hash(token), now) ?: throw EnrolmentNotValid()
            if (!operators.activate(dsl, operatorId, now)) throw EnrolmentNotValid()
            enrolments.deleteOf(dsl, operatorId)
            val passkey = store(dsl, operatorId, verified, checkedLabel, now)
            audit.recordChange(AuditRecord(actor(operatorId), ENROLLED, AuditTarget.operator(operatorId), ip, passkeyDetails(passkey)))
            operatorId
        }
    }

    fun loginOptions(): OperatorLoginOptions = OperatorLoginOptions(randomBytes())

    /** Only an active operator logs in. A refusal is recorded with its reason, and the caller learns only that it was refused. */
    fun login(
        assertion: OperatorAssertion,
        challenge: ByteArray,
        host: String,
        ip: String? = null,
    ): LoggedInOperator =
        when (val outcome = transaction.execute { dsl -> checkLogin(dsl, assertion, challenge, host, ip) }) {
            is LoginOutcome.Passed -> outcome.operator
            is LoginOutcome.Refused -> {
                val details = mapOf(REASON to outcome.reason.name.lowercase())
                audit.recordDenial(AuditRecord(Actor.Anonymous, LOGIN_REFUSED, outcome.operatorId?.let(AuditTarget::operator), ip, details))
                throw OperatorPasskeyNotValid()
            }
        }

    /** Asked on every request: a session ends once its operator is no longer active or its passkeys changed after it started. */
    fun sessionValid(
        operatorId: UUID,
        authenticatedAt: Instant,
    ): Boolean = transaction.execute { dsl -> operators.find(dsl, operatorId)?.acceptsSessionFrom(authenticatedAt) ?: false }

    fun passkeyOptions(operatorId: UUID): OperatorRegistrationOptions =
        transaction.execute { dsl ->
            val operator = active(dsl, operatorId)
            registrationOptions(operator, passkeys.ofOperator(dsl, operatorId).map { it.credentialId })
        }

    fun addPasskey(
        operatorId: UUID,
        attestation: OperatorAttestation,
        challenge: ByteArray,
        host: String,
        label: String? = null,
        ip: String? = null,
    ): UUID {
        val verified = verify(attestation, challenge, host)
        val checkedLabel = label?.let(Operator::label)
        return transaction.execute { dsl ->
            active(dsl, operatorId, lock = true)
            val passkey = store(dsl, operatorId, verified, checkedLabel, now())
            audit.recordChange(AuditRecord(actor(operatorId), PASSKEY_ADDED, AuditTarget.operator(operatorId), ip, passkeyDetails(passkey)))
            passkey.id
        }
    }

    /** The oldest first. */
    fun passkeysOf(operatorId: UUID): List<OperatorPasskeyView> =
        transaction.execute { dsl ->
            passkeys.ofOperator(dsl, operatorId).map { OperatorPasskeyView(it.id, it.label, it.createdAt, it.lastUsedAt, it.backedUp) }
        }

    /**
     * Never the last passkey. Every session of the operator ends, since one of them may run on the passkey that goes. Returns the
     * moment they end: a session the caller keeps must count from after it.
     */
    fun removePasskey(
        operatorId: UUID,
        passkeyId: UUID,
        ip: String? = null,
    ): Instant =
        transaction.execute { dsl ->
            active(dsl, operatorId, lock = true)
            val held = passkeys.ofOperator(dsl, operatorId)
            if (held.none { it.id == passkeyId }) throw OperatorPasskeyNotFound(passkeyId)
            if (held.size == 1) throw LastOperatorPasskey()
            passkeys.delete(dsl, operatorId, passkeyId)
            val now = now()
            operators.endSessions(dsl, operatorId, now)
            val details = mapOf(PASSKEY to passkeyId.toString())
            audit.recordChange(AuditRecord(actor(operatorId), PASSKEY_REMOVED, AuditTarget.operator(operatorId), ip, details))
            now
        }

    private fun checkLogin(
        dsl: DSLContext,
        assertion: OperatorAssertion,
        challenge: ByteArray,
        host: String,
        ip: String?,
    ): LoginOutcome {
        val passkey =
            passkeys.find(dsl, assertion.credentialId)?.takeIf { it.isOwnedBy(assertion.userHandle) }
                ?: return LoginOutcome.Refused(null, LoginRefusal.UNKNOWN_CREDENTIAL)
        val operator = checkNotNull(operators.find(dsl, passkey.operatorId))
        if (operator.status != OperatorStatus.ACTIVE) return LoginOutcome.Refused(operator.id, LoginRefusal.NOT_ACTIVE)
        val check =
            verifier.verifyAssertion(
                passkey.credentialId,
                passkey.attestedCredentialData,
                passkey.signCount,
                passkey.backupEligible,
                passkey.backedUp,
                assertion.authenticatorData,
                assertion.clientDataJson,
                assertion.signature,
                challenge,
                host,
            )
        val now = now()
        val recorded =
            when (check) {
                is AssertionCheck.Passed -> passkeys.recordUse(dsl, passkey, check.signCount, check.backedUp, now)
                AssertionCheck.CounterRegressed -> false
                AssertionCheck.Failed -> return LoginOutcome.Refused(operator.id, LoginRefusal.INVALID_ASSERTION)
            }
        if (!recorded) return LoginOutcome.Refused(operator.id, LoginRefusal.COUNTER_REGRESSED)
        audit.recordChange(AuditRecord(actor(operator.id), LOGGED_IN, AuditTarget.operator(operator.id), ip, passkeyDetails(passkey)))
        return LoginOutcome.Passed(LoggedInOperator(operator.id, operator.displayName, now))
    }

    private fun active(
        dsl: DSLContext,
        operatorId: UUID,
        lock: Boolean = false,
    ): Operator {
        val operator = if (lock) operators.lock(dsl, operatorId) else operators.find(dsl, operatorId)
        return operator?.takeIf { it.status == OperatorStatus.ACTIVE } ?: throw OperatorNotFound(operatorId)
    }

    private fun verify(
        attestation: OperatorAttestation,
        challenge: ByteArray,
        host: String,
    ): VerifiedRegistration =
        verifier.verifyRegistration(attestation.attestationObject, attestation.clientDataJson, challenge, host)
            ?: throw OperatorPasskeyNotValid()

    /** A credential already registered to anyone is refused. */
    private fun store(
        dsl: DSLContext,
        operatorId: UUID,
        verified: VerifiedRegistration,
        label: String?,
        now: Instant,
    ): OperatorPasskey {
        val passkey =
            OperatorPasskey(
                UUID.randomUUID(),
                operatorId,
                verified.credentialId,
                verified.attestedCredentialData,
                verified.signCount,
                verified.backupEligible,
                verified.backedUp,
                label,
                now,
                lastUsedAt = null,
            )
        if (!passkeys.add(dsl, passkey)) throw OperatorPasskeyNotValid()
        return passkey
    }

    private fun registrationOptions(
        operator: Operator,
        excludeCredentials: List<ByteArray>,
    ) = OperatorRegistrationOptions(
        randomBytes(),
        Operator.userHandle(operator.id),
        operator.email,
        operator.displayName,
        verifier.algorithms,
        excludeCredentials,
    )

    /** Postgres keeps microseconds, so a moment handed back equals the one it stored. */
    private fun now(): Instant = clock.instant().truncatedTo(ChronoUnit.MICROS)

    private fun randomBytes() = ByteArray(RANDOM_BYTES).also(random::nextBytes)

    private fun hash(token: String): ByteArray = MessageDigest.getInstance("SHA-256").digest(token.toByteArray())

    private fun actor(operatorId: UUID) = Actor.Operator(operatorId.toString())

    private fun passkeyDetails(passkey: OperatorPasskey) = mapOf(PASSKEY to passkey.id.toString())
}
