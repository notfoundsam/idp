package idp.operators.application

import idp.operators.adapters.persistence.OperatorChanges
import idp.operators.adapters.persistence.OperatorEnrolments
import idp.operators.adapters.persistence.OperatorPasskeys
import idp.operators.adapters.persistence.Operators
import idp.operators.domain.AddedVia
import idp.operators.domain.ForbiddenOperatorChange
import idp.operators.domain.InvalidOperatorChange
import idp.operators.domain.Operator
import idp.operators.domain.OperatorChange
import idp.operators.domain.OperatorChangeKind
import idp.operators.domain.OperatorChangeStatus
import idp.operators.domain.OperatorNameTaken
import idp.operators.domain.OperatorPasskey
import idp.operators.domain.OperatorStatus
import idp.operators.domain.PendingOperatorChangeExists
import idp.operators.domain.StaleOperatorChange
import idp.sharedkernel.audit.Actor
import idp.sharedkernel.audit.AuditLog
import idp.sharedkernel.audit.AuditRecord
import idp.sharedkernel.audit.AuditTarget
import idp.sharedkernel.domain.DomainRuleViolation
import idp.sharedkernel.domain.NotFound
import idp.sharedkernel.outbox.NewEvent
import idp.sharedkernel.outbox.OutboxPublisher
import idp.sharedkernel.tenant.PlatformTransaction
import idp.sharedkernel.webauthn.AssertionCheck
import idp.sharedkernel.webauthn.PasskeyVerifier
import idp.sharedkernel.webauthn.VerifiedRegistration
import org.jooq.DSLContext
import java.security.MessageDigest
import java.security.SecureRandom
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.Base64
import java.util.UUID

private const val ENROLLED = "operator.enrolled"
private const val PASSKEY_ADDED = "operator.passkey_added"
private const val PASSKEY_REMOVED = "operator.passkey_removed"
private const val LOGGED_IN = "operator.logged_in"
private const val LOGIN_REFUSED = "operator.login_refused"
private const val ADDED = "operator.added"
private const val REENROLLED = "operator.reenrolled"
private const val REMOVED = "operator.removed"
private const val BREAK_GLASS_ADDED = "operator.break_glass_added"
private const val BREAK_GLASS_REENROLLED = "operator.break_glass_reenrolled"
private const val CHANGE_SUBMITTED = "operator_change.submitted"
private const val CHANGE_APPROVED = "operator_change.approved"
private const val CHANGE_REJECTED = "operator_change.rejected"
private const val CHANGE_CANCELLED = "operator_change.cancelled"
private const val CHANGE_APPLIED = "operator_change.applied"
private const val KIND = "kind"
private const val PASSKEY = "passkey"
private const val REASON = "reason"
private const val RANDOM_BYTES = 32
private val INVITATION: Duration = Duration.ofHours(72)

/** The same answer for an expired, spent or unknown link and for an operator who may no longer enrol: each tells an attacker something. */
class EnrolmentNotValid : DomainRuleViolation("The enrolment link is not valid")

/** The same answer for every refusal: what exactly failed helps only someone forging a response. */
class OperatorPasskeyNotValid : DomainRuleViolation("The passkey is not valid")

class LastOperatorPasskey : DomainRuleViolation("An operator keeps at least one passkey")

class OperatorNotFound(
    id: UUID,
) : NotFound("No operator $id")

class OperatorChangeNotFound(
    id: UUID,
) : NotFound("No operator change $id")

/** The break-glass only rebuilds a quorum. Past it, operators approve whoever comes next. */
class BreakGlassNotNeeded(
    count: Int,
    required: Int,
) : DomainRuleViolation(
        "$count operators can already log in or enrol, enough for $required approvals: submit an operator change in ops instead",
    )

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

/** The address is shown in full, as in [OperatorChangeView]. */
class OperatorView(
    val id: UUID,
    val displayName: String,
    val email: String,
    val status: String,
    val invitedUntil: Instant?,
    val addedVia: String,
    val createdAt: Instant,
)

class OperatorPasskeyView(
    val id: UUID,
    val label: String?,
    val createdAt: Instant,
    val lastUsedAt: Instant?,
    val backedUp: Boolean,
)

data class OperatorChangeApprovalView(
    val operatorId: UUID,
    val approvedAt: Instant,
)

/** The address is shown in full, so approvers see where the enrolment link of an added operator goes. */
class OperatorChangeView(
    val id: UUID,
    val kind: OperatorChangeKind,
    val status: OperatorChangeStatus,
    val author: UUID,
    val targetOperatorId: UUID?,
    val displayName: String?,
    val email: String?,
    val approvals: List<OperatorChangeApprovalView>,
    val decidedBy: UUID?,
    val decidedAt: Instant?,
    val reason: String?,
    val createdAt: Instant,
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
 *
 * Who is an operator changes by an operator change, approved by operators other than its author and its target, or by the break-glass
 * of the CLI while too few operators can log in to approve anything.
 */
class OperatorsService(
    private val transaction: PlatformTransaction,
    private val audit: AuditLog,
    private val outbox: OutboxPublisher,
    private val clock: Clock = Clock.systemUTC(),
    private val random: SecureRandom = SecureRandom(),
) {
    private val operators = Operators()
    private val passkeys = OperatorPasskeys()
    private val enrolments = OperatorEnrolments()
    private val changes = OperatorChanges()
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

    /** Every operator, removed ones included, the oldest first. */
    fun operators(): List<OperatorView> =
        transaction.execute { dsl ->
            operators
                .list(
                    dsl,
                ).map { OperatorView(it.id, it.displayName, it.email, it.status.name, it.invitedUntil, it.addedVia.name, it.createdAt) }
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

    fun submitAdd(
        displayName: String,
        email: String,
        actor: Actor.Operator,
        ip: String? = null,
    ): UUID =
        transaction.execute { dsl ->
            val change = OperatorChange.add(actingOperator(dsl, actor), displayName, email, now())
            if (nameHeld(dsl, change)) throw OperatorNameTaken()
            submit(dsl, change, ip)
        }

    fun submitReenrol(
        operatorId: UUID,
        actor: Actor.Operator,
        ip: String? = null,
    ): UUID =
        transaction.execute { dsl ->
            val author = actingOperator(dsl, actor)
            ensureTargetable(dsl, operatorId)
            submit(dsl, OperatorChange.reenrol(author, operatorId, now()), ip)
        }

    fun submitRemove(
        operatorId: UUID,
        actor: Actor.Operator,
        ip: String? = null,
    ): UUID =
        transaction.execute { dsl ->
            val author = actingOperator(dsl, actor)
            ensureTargetable(dsl, operatorId)
            submit(dsl, OperatorChange.remove(author, operatorId, now()), ip)
        }

    /**
     * The [requiredApprovals]-th approval applies the change in the same transaction, so a change never holds enough approvals without
     * its effect. Each approval moves the version, so of two operators approving at once one fails and tries again.
     */
    fun approveChange(
        id: UUID,
        actor: Actor.Operator,
        requiredApprovals: Int,
        ip: String? = null,
    ) {
        transaction.execute { dsl ->
            val approver = actingOperator(dsl, actor)
            val change = findChange(dsl, id)
            val outcome = change.approve(approver, requiredApprovals, now())
            if (outcome.added) changes.addApproval(dsl, change) else changes.saveDecision(dsl, change)
            val details =
                mapOf(
                    KIND to change.kind.name,
                    "approvals" to change.approvals.size.toString(),
                    "required" to requiredApprovals.toString(),
                )
            audit.recordChange(AuditRecord(actor(approver), CHANGE_APPROVED, AuditTarget.operatorChange(change.id), ip, details))
            if (outcome.applies) apply(dsl, change, approver, ip)
        }
    }

    /** The reason stays in the change: the journal must not carry what an operator wrote about a colleague. */
    fun rejectChange(
        id: UUID,
        reason: String,
        actor: Actor.Operator,
        ip: String? = null,
    ) = decide(id, actor, ip, CHANGE_REJECTED) { operatorId, now -> reject(operatorId, reason, now) }

    fun cancelChange(
        id: UUID,
        actor: Actor.Operator,
        ip: String? = null,
    ) = decide(id, actor, ip, CHANGE_CANCELLED) { operatorId, now -> cancel(operatorId, now) }

    fun change(id: UUID): OperatorChangeView? = transaction.execute { dsl -> changes.find(dsl, id) }?.view()

    /** The newest first, up to the cap of the list. */
    fun changes(status: String?): List<OperatorChangeView> {
        val wanted =
            status?.let { name ->
                OperatorChangeStatus.entries.find { it.name == name } ?: throw InvalidOperatorChange("No change status '$name'")
            }
        return transaction.execute { dsl -> changes.list(dsl, wanted) }.map { it.view() }
    }

    /**
     * The CLI's way to the first operators, and back in when too few can log in: allowed while fewer than [requiredApprovals] + 1
     * operators are active or hold a live invitation, so an expired invitation does not stand in the way. [actor] is the CLI run.
     */
    fun breakGlassAdd(
        displayName: String,
        email: String,
        actor: Actor.Operator,
        requiredApprovals: Int,
        ip: String? = null,
    ): UUID =
        transaction.execute { dsl ->
            operators.lockBreakGlass(dsl)
            val now = now()
            val operator = Operator.invited(displayName, email, actor.name, AddedVia.BREAK_GLASS, now, now.plus(INVITATION))
            ensureBreakGlassNeeded(operators.countActive(dsl) + operators.countLiveInvitations(dsl, now), requiredApprovals)
            if (operators.holdsName(dsl, operator.email, operator.displayName) || !operators.add(dsl, operator)) throw OperatorNameTaken()
            publishEnrolment(dsl, operator.id, operator.version)
            audit.recordChange(AuditRecord(actor, BREAK_GLASS_ADDED, AuditTarget.operator(operator.id), ip))
            operator.id
        }

    /**
     * For an operator who lost every passkey, or whose invitation expired: allowed while fewer than [requiredApprovals] + 1 operators
     * are active. It adds no name, so an expired invitation it renews must also fit where [breakGlassAdd] would fit a new one.
     */
    fun breakGlassReenrol(
        operatorId: UUID,
        actor: Actor.Operator,
        requiredApprovals: Int,
        ip: String? = null,
    ) {
        transaction.execute { dsl ->
            operators.lockBreakGlass(dsl)
            val now = now()
            val target = targetable(dsl, operatorId)
            val active = operators.countActive(dsl)
            ensureBreakGlassNeeded(active, requiredApprovals)
            if (target.status == OperatorStatus.INVITED && !target.hasLiveInvitation(now)) {
                ensureBreakGlassNeeded(active + operators.countLiveInvitations(dsl, now), requiredApprovals)
            }
            reenrol(dsl, target.id, now)
            audit.recordChange(AuditRecord(actor, BREAK_GLASS_REENROLLED, AuditTarget.operator(target.id), ip))
        }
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

    /** Only an operator who can log in submits, approves, rejects or cancels, so a name of the CLI never counts as one. */
    private fun actingOperator(
        dsl: DSLContext,
        actor: Actor.Operator,
    ): UUID {
        val id = runCatching { UUID.fromString(actor.name) }.getOrNull()
        val operator = id?.let { operators.find(dsl, it) }
        if (operator?.status != OperatorStatus.ACTIVE) throw ForbiddenOperatorChange("Only an active operator acts on operator changes")
        return operator.id
    }

    private fun findChange(
        dsl: DSLContext,
        id: UUID,
    ): OperatorChange = changes.find(dsl, id) ?: throw OperatorChangeNotFound(id)

    private fun nameHeld(
        dsl: DSLContext,
        change: OperatorChange,
    ): Boolean {
        val email = checkNotNull(change.email)
        val displayName = checkNotNull(change.displayName)
        return operators.holdsName(dsl, email, displayName) || changes.pendingAddExists(dsl, email, displayName)
    }

    private fun ensureTargetable(
        dsl: DSLContext,
        operatorId: UUID,
    ) {
        targetable(dsl, operatorId, lock = false)
        if (changes.pendingFor(dsl, operatorId)) throw PendingOperatorChangeExists(operatorId)
    }

    /** A removed operator comes back only as a new one, by an added name. */
    private fun targetable(
        dsl: DSLContext,
        operatorId: UUID,
        lock: Boolean = true,
    ): Operator {
        val found = if (lock) operators.lock(dsl, operatorId) else operators.find(dsl, operatorId)
        val operator = found ?: throw OperatorNotFound(operatorId)
        if (operator.status == OperatorStatus.REMOVED) throw ForbiddenOperatorChange("Operator $operatorId is removed")
        return operator
    }

    /** The partial unique indexes catch what a concurrent submission slipped past the checks. */
    private fun submit(
        dsl: DSLContext,
        change: OperatorChange,
        ip: String?,
    ): UUID {
        if (!changes.add(dsl, change)) {
            throw change.targetOperatorId?.let(::PendingOperatorChangeExists) ?: OperatorNameTaken()
        }
        val details = mapOf(KIND to change.kind.name) + targetDetails(change)
        audit.recordChange(AuditRecord(actor(change.author), CHANGE_SUBMITTED, AuditTarget.operatorChange(change.id), ip, details))
        return change.id
    }

    private fun decide(
        id: UUID,
        actor: Actor.Operator,
        ip: String?,
        action: String,
        decision: OperatorChange.(UUID, Instant) -> Unit,
    ) {
        transaction.execute { dsl ->
            val operatorId = actingOperator(dsl, actor)
            val change = findChange(dsl, id).apply { decision(operatorId, now()) }
            changes.saveDecision(dsl, change)
            val details = mapOf(KIND to change.kind.name)
            audit.recordChange(AuditRecord(actor(operatorId), action, AuditTarget.operatorChange(change.id), ip, details))
        }
    }

    /** What the approvers saw is checked again, since anything may have moved while the change waited. */
    private fun apply(
        dsl: DSLContext,
        change: OperatorChange,
        approver: UUID,
        ip: String?,
    ) {
        val now = now()
        val origin = mapOf("change_id" to change.id.toString(), "author" to change.author.toString())
        val (operatorId, action) =
            when (change.kind) {
                OperatorChangeKind.ADD -> {
                    val operator =
                        Operator.invited(
                            checkNotNull(change.displayName),
                            checkNotNull(change.email),
                            change.author.toString(),
                            AddedVia.REQUEST,
                            now,
                            now.plus(INVITATION),
                        )
                    if (operators.holdsName(dsl, operator.email, operator.displayName) || !operators.add(dsl, operator)) {
                        throw StaleOperatorChange(change.id, "an operator holds the email or display name")
                    }
                    publishEnrolment(dsl, operator.id, operator.version)
                    operator.id to ADDED
                }
                OperatorChangeKind.REENROL -> stillTargetable(dsl, change).also { reenrol(dsl, it, now) } to REENROLLED
                OperatorChangeKind.REMOVE -> {
                    val target = stillTargetable(dsl, change)
                    passkeys.deleteOf(dsl, target)
                    enrolments.deleteOf(dsl, target)
                    operators.remove(dsl, target, now)
                    target to REMOVED
                }
            }
        audit.recordChange(AuditRecord(actor(approver), action, AuditTarget.operator(operatorId), ip, origin))
        val details = mapOf(KIND to change.kind.name, "operator" to operatorId.toString())
        audit.recordChange(AuditRecord(actor(approver), CHANGE_APPLIED, AuditTarget.operatorChange(change.id), ip, details))
    }

    private fun stillTargetable(
        dsl: DSLContext,
        change: OperatorChange,
    ): UUID {
        val target = checkNotNull(change.targetOperatorId)
        val operator = operators.lock(dsl, target)
        if (operator == null || operator.status == OperatorStatus.REMOVED) throw StaleOperatorChange(change.id, "the operator is removed")
        return target
    }

    /** Back to invited with a new invitation: the passkeys, the links already mailed and every session go. */
    private fun reenrol(
        dsl: DSLContext,
        operatorId: UUID,
        now: Instant,
    ) {
        passkeys.deleteOf(dsl, operatorId)
        enrolments.deleteOf(dsl, operatorId)
        publishEnrolment(dsl, operatorId, operators.reinvite(dsl, operatorId, now.plus(INVITATION), now))
    }

    private fun ensureBreakGlassNeeded(
        count: Int,
        requiredApprovals: Int,
    ) {
        require(requiredApprovals >= 1) { "A change needs at least one approval" }
        if (count >= requiredApprovals + 1) throw BreakGlassNotNeeded(count, requiredApprovals)
    }

    /** A platform event: `ops` runs outside any tenant. */
    private fun publishEnrolment(
        dsl: DSLContext,
        operatorId: UUID,
        version: Long,
    ) {
        outbox.publish(dsl, NewEvent(OperatorEvents.AGGREGATE, operatorId, version, OperatorEvents.ENROLMENT_REQUESTED))
    }

    private fun targetDetails(change: OperatorChange) = change.targetOperatorId?.let { mapOf("operator" to it.toString()) }.orEmpty()

    private fun OperatorChange.view() =
        OperatorChangeView(
            id,
            kind,
            status,
            author,
            targetOperatorId,
            displayName,
            email,
            approvals.map { OperatorChangeApprovalView(it.operatorId, it.approvedAt) },
            decidedBy,
            decidedAt,
            reason,
            createdAt,
        )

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
