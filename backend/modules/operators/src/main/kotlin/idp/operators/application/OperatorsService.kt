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
import idp.sharedkernel.persistence.stored
import idp.sharedkernel.tenant.PlatformTransaction
import idp.sharedkernel.webauthn.AssertionCheck
import idp.sharedkernel.webauthn.PasskeyVerifier
import idp.sharedkernel.webauthn.VerifiedRegistration
import org.jooq.DSLContext
import java.security.MessageDigest
import java.security.SecureRandom
import java.time.Clock
import java.time.Instant
import java.util.Base64
import java.util.UUID

private const val ENROLLED = "operator.enrolled"
private const val PASSKEY_ADDED = "operator.passkey_added"
private const val PASSKEY_REMOVED = "operator.passkey_removed"
private const val LOGGED_IN = "operator.logged_in"
private const val LOGIN_REFUSED = "operator.login_refused"
private const val PASSKEY = "passkey"
private const val REASON = "reason"
private const val ENROLMENT_REFUSED = "operator.enrolment_refused"
private const val RANDOM_BYTES = 32

/** A refused approval by an operator who is no approver, recorded as Security records a missing permission. */
private const val APPROVER_REQUIRED = "access.approver_required"

/** The same answer for an expired, spent or unknown link and for an operator who may no longer enrol: each tells an attacker something. */
class EnrolmentNotValid : DomainRuleViolation("The enrolment link is not valid")

/** The same answer for every refusal: what exactly failed helps only someone forging a response. */
class OperatorPasskeyNotValid : DomainRuleViolation("The passkey is not valid")

class LastOperatorPasskey : DomainRuleViolation("An operator keeps at least one passkey")

/** Any active operator submits a change, but only an approver approves one: the flag is data, so a role cannot say it. */
class ApproverRequired : DomainRuleViolation("Only an active approver approves")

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

/** The address is shown in full, as in [OperatorChangeView]. */
class OperatorView internal constructor(
    private val operator: Operator,
) {
    val id: UUID = operator.id
    val displayName: String = operator.displayName
    val email: String = operator.email
    val status: String = operator.status.name
    val invitedUntil: Instant? = operator.invitedUntil
    val addedVia: String = operator.addedVia.name
    val createdAt: Instant = operator.createdAt
    val removed: Boolean = operator.status == OperatorStatus.REMOVED
    val approver: Boolean = operator.approver
    val approverSince: Instant? = operator.approverSince

    /** Whether this operator's approval made at [approvedAt] still counts, by the rule of [OperatorsService.countsApproval]. */
    fun countsApprovalAt(approvedAt: Instant): Boolean = operator.countsApprovalAt(approvedAt)
}

class OperatorPasskeyView(
    val id: UUID,
    val label: String?,
    val createdAt: Instant,
    val lastUsedAt: Instant?,
    val backedUp: Boolean,
)

/** Why a login or an enrolment was refused, as the journal records it. */
private enum class Refusal {
    UNKNOWN_CREDENTIAL,
    NOT_ACTIVE,
    INVALID_ASSERTION,
    COUNTER_REGRESSED,
    INVALID_LINK,
    INVALID_PASSKEY,
}

/**
 * The accounts of `ops`. An operator is named by its id, which is also the name of [Actor.Operator] in every record. Passkeys are
 * discoverable and the only way in. A ceremony's challenge lives in the caller's HTTP session: this service hands one out with the
 * options and takes it back with the response. The caller passes the host the request came to, which is the relying party.
 * Who is an operator changes through [OperatorChangesService].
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
     * invited and the invitation runs. Each call issues another token until the invitation ends: enrolling spends them all. A token
     * holds the end of its invitation and opens no later one.
     */
    fun issueEnrolment(operatorId: UUID): IssuedEnrolment? =
        transaction.execute { dsl ->
            val now = clock.stored()
            val operator = operators.find(dsl, operatorId)?.takeIf { it.hasLiveInvitation(now) } ?: return@execute null
            val token = Base64.getUrlEncoder().withoutPadding().encodeToString(randomBytes())
            enrolments.add(dsl, hash(token), operator.id, operator.invitedUntil!!, now)
            IssuedEnrolment(token, operator.email)
        }

    /** A refusal is recorded with its reason, as for a login, and names the operator once the token does. */
    fun enrolmentOptions(
        token: String,
        ip: String? = null,
    ): OperatorRegistrationOptions =
        transaction.execute { dsl ->
            val now = clock.stored()
            val found = enrolments.find(dsl, hash(token), now) ?: refuseEnrolment(null, Refusal.INVALID_LINK, ip)
            val operator =
                operators.find(dsl, found.operatorId)?.takeIf { it.hasLiveInvitation(now) && it.invitedUntil == found.invitedUntil }
                    ?: refuseEnrolment(found.operatorId, Refusal.INVALID_LINK, ip)
            registrationOptions(operator, excludeCredentials = emptyList())
        }

    /**
     * Spends every token of the operator, so a second mail of the same invitation opens nothing once a passkey is enrolled. A refusal
     * rolls the token back and is recorded with its reason.
     */
    fun enrol(
        token: String,
        attestation: OperatorAttestation,
        challenge: ByteArray,
        host: String,
        label: String? = null,
        ip: String? = null,
    ): UUID {
        val verified = verifier.verifyRegistration(attestation.attestationObject, attestation.clientDataJson, challenge, host)
        val checkedLabel = label?.let(Operator::label)
        return transaction.execute { dsl ->
            val now = clock.stored()
            val spent = enrolments.consume(dsl, hash(token), now) ?: refuseEnrolment(null, Refusal.INVALID_LINK, ip)
            val operatorId = spent.operatorId
            if (!operators.activate(dsl, operatorId, spent.invitedUntil, now)) refuseEnrolment(operatorId, Refusal.INVALID_LINK, ip)
            if (verified == null) refuseEnrolment(operatorId, Refusal.INVALID_PASSKEY, ip)
            enrolments.deleteOf(dsl, operatorId)
            val passkey = store(dsl, operatorId, verified, checkedLabel, now) ?: refuseEnrolment(operatorId, Refusal.INVALID_PASSKEY, ip)
            audit.recordChange(AuditRecord(actorOf(operatorId), ENROLLED, AuditTarget.operator(operatorId), ip, passkeyDetails(passkey)))
            operatorId
        }
    }

    fun loginOptions(): ByteArray = randomBytes()

    /**
     * Only an active operator logs in. A refusal is recorded with its reason in a transaction of its own, and the caller learns only
     * that it was refused.
     */
    fun login(
        assertion: OperatorAssertion,
        challenge: ByteArray,
        host: String,
        ip: String? = null,
    ): LoggedInOperator = transaction.execute { dsl -> checkLogin(dsl, assertion, challenge, host, ip) }

    /** Asked on every request: a session ends once its operator is no longer active or its passkeys changed after it started. */
    fun sessionValid(
        operatorId: UUID,
        authenticatedAt: Instant,
    ): Boolean = transaction.execute { dsl -> operators.find(dsl, operatorId)?.acceptsSessionFrom(authenticatedAt) ?: false }

    /**
     * [sessionValid] again, inside the caller's transaction, holding the operator's row until it ends. A command asks it before it
     * reads the clock, so it never lands between a re-enrolment, a removal or a removed passkey of its operator and their commit. One
     * that goes on to change the row holds it [exclusive]ly: two that share it first would each wait for the other to let go.
     */
    fun holdSession(
        operatorId: UUID,
        validFrom: Instant,
        exclusive: Boolean = false,
    ): Boolean =
        transaction.execute { dsl ->
            val operator = if (exclusive) operators.lock(dsl, operatorId) else operators.share(dsl, operatorId)
            operator?.acceptsSessionFrom(validFrom) ?: false
        }

    /**
     * For a command that approves, after [holdSession]: the operator must be an active approver, and its row stays held, so the flag
     * still holds when the approval commits. A refusal is recorded against [target] in a transaction of its own.
     */
    fun ensureApprover(
        operatorId: UUID,
        target: AuditTarget? = null,
        ip: String? = null,
    ) {
        transaction.execute { dsl ->
            val operator = operators.share(dsl, operatorId)
            if (operator?.status != OperatorStatus.ACTIVE || !operator.approver) {
                audit.recordDenial(AuditRecord(actorOf(operatorId), APPROVER_REQUIRED, target, ip))
                throw ApproverRequired()
            }
        }
    }

    /**
     * Whether the approval of the operator named [name] made at [approvedAt] counts: while the operator is an active approver who
     * approved after its sessions last ended and after it became an approver. Contexts that keep approvals of their own, such as
     * `tenancy`, count them by this rule, since only `operators` knows who is an operator and since when.
     */
    fun countsApproval(
        name: String,
        approvedAt: Instant,
    ): Boolean = approvalCounts(name, approvedAt, hold = false)

    /**
     * As [countsApproval], for a caller that acts on the approval: inside its transaction, holding the operator's row until it ends, so
     * a removal, a re-enrolment, a removed passkey or a lost flag cannot void the approval before the caller commits. A caller asks for
     * the approvals of one decision in the order of the names, which for operators is the order of their ids, as the apply of an
     * operator change holds its approvers.
     */
    fun holdsApproval(
        name: String,
        approvedAt: Instant,
    ): Boolean = approvalCounts(name, approvedAt, hold = true)

    private fun approvalCounts(
        name: String,
        approvedAt: Instant,
        hold: Boolean,
    ): Boolean {
        val id = operatorIdOf(name) ?: return false
        return transaction.execute { dsl ->
            val operator = if (hold) operators.share(dsl, id) else operators.find(dsl, id)
            operator?.countsApprovalAt(approvedAt) ?: false
        }
    }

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
        val verified =
            verifier.verifyRegistration(attestation.attestationObject, attestation.clientDataJson, challenge, host)
                ?: throw OperatorPasskeyNotValid()
        val checkedLabel = label?.let(Operator::label)
        return transaction.execute { dsl ->
            active(dsl, operatorId, lock = true)
            val passkey = store(dsl, operatorId, verified, checkedLabel, clock.stored()) ?: throw OperatorPasskeyNotValid()
            val record = AuditRecord(actorOf(operatorId), PASSKEY_ADDED, AuditTarget.operator(operatorId), ip, passkeyDetails(passkey))
            audit.recordChange(record)
            passkey.id
        }
    }

    /** Every operator, removed ones included, the oldest first. */
    fun operators(): List<OperatorView> =
        transaction.execute { dsl ->
            operators.list(dsl).map(::OperatorView)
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
            val now = clock.stored()
            operators.endSessions(dsl, operatorId, now)
            val details = mapOf(PASSKEY to passkeyId.toString())
            audit.recordChange(AuditRecord(actorOf(operatorId), PASSKEY_REMOVED, AuditTarget.operator(operatorId), ip, details))
            now
        }

    private fun checkLogin(
        dsl: DSLContext,
        assertion: OperatorAssertion,
        challenge: ByteArray,
        host: String,
        ip: String?,
    ): LoggedInOperator {
        val passkey =
            passkeys.find(dsl, assertion.credentialId)?.takeIf { it.isOwnedBy(assertion.userHandle) }
                ?: refuseLogin(null, Refusal.UNKNOWN_CREDENTIAL, ip)
        val operator = checkNotNull(operators.find(dsl, passkey.operatorId))
        if (operator.status != OperatorStatus.ACTIVE) refuseLogin(operator.id, Refusal.NOT_ACTIVE, ip)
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
        val now = clock.stored()
        val recorded =
            when (check) {
                is AssertionCheck.Passed -> passkeys.recordUse(dsl, passkey, check.signCount, check.backedUp, now)
                AssertionCheck.CounterRegressed -> false
                AssertionCheck.Failed -> refuseLogin(operator.id, Refusal.INVALID_ASSERTION, ip)
            }
        if (!recorded) refuseLogin(operator.id, Refusal.COUNTER_REGRESSED, ip)
        audit.recordChange(AuditRecord(actorOf(operator.id), LOGGED_IN, AuditTarget.operator(operator.id), ip, passkeyDetails(passkey)))
        return LoggedInOperator(operator.id, operator.displayName, now)
    }

    private fun refuseLogin(
        operatorId: UUID?,
        refusal: Refusal,
        ip: String?,
    ): Nothing {
        recordRefusal(LOGIN_REFUSED, operatorId, refusal, ip)
        throw OperatorPasskeyNotValid()
    }

    private fun refuseEnrolment(
        operatorId: UUID?,
        refusal: Refusal,
        ip: String?,
    ): Nothing {
        recordRefusal(ENROLMENT_REFUSED, operatorId, refusal, ip)
        throw if (refusal == Refusal.INVALID_PASSKEY) OperatorPasskeyNotValid() else EnrolmentNotValid()
    }

    /** Commits on its own, so it outlives the transaction the refusal rolls back. */
    private fun recordRefusal(
        action: String,
        operatorId: UUID?,
        refusal: Refusal,
        ip: String?,
    ) {
        val details = mapOf(REASON to refusal.name.lowercase())
        audit.recordDenial(AuditRecord(Actor.Anonymous, action, operatorId?.let(AuditTarget::operator), ip, details))
    }

    private fun active(
        dsl: DSLContext,
        operatorId: UUID,
        lock: Boolean = false,
    ): Operator {
        val operator = if (lock) operators.lock(dsl, operatorId) else operators.find(dsl, operatorId)
        return operator?.takeIf { it.status == OperatorStatus.ACTIVE } ?: throw OperatorNotFound(operatorId)
    }

    /** Null when the credential is already registered to anyone. */
    private fun store(
        dsl: DSLContext,
        operatorId: UUID,
        verified: VerifiedRegistration,
        label: String?,
        now: Instant,
    ): OperatorPasskey? {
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
        return passkey.takeIf { passkeys.add(dsl, passkey) }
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

    private fun randomBytes() = ByteArray(RANDOM_BYTES).also(random::nextBytes)

    private fun hash(token: String): ByteArray = MessageDigest.getInstance("SHA-256").digest(token.toByteArray())

    private fun passkeyDetails(passkey: OperatorPasskey) = mapOf(PASSKEY to passkey.id.toString())
}
