package idp.authentication.application

import idp.authentication.adapters.persistence.DeviceCleanup
import idp.authentication.adapters.persistence.FlowCleanup
import idp.authentication.adapters.persistence.Flows
import idp.authentication.adapters.persistence.SessionCleanup
import idp.authentication.adapters.persistence.Sessions
import idp.authentication.adapters.persistence.TenantPolicies
import idp.authentication.adapters.persistence.TrustedDevices
import idp.authentication.domain.Assurance
import idp.authentication.domain.AuthFactor
import idp.authentication.domain.AuthFlow
import idp.authentication.domain.DeviceToken
import idp.authentication.domain.FlowExpired
import idp.authentication.domain.FlowStep
import idp.authentication.domain.FlowUser
import idp.authentication.domain.PasskeyNotAccepted
import idp.authentication.domain.PriorAuthentication
import idp.authentication.domain.SessionToken
import idp.authentication.domain.SpRequirements
import idp.authentication.domain.SsoSession
import idp.authentication.domain.StepInProgress
import idp.authentication.domain.StepNotAllowed
import idp.authentication.domain.TenantPolicy
import idp.authentication.domain.TrustedDevice
import idp.identity.application.AttemptCounter
import idp.identity.application.Attempts
import idp.identity.application.FactorRequirement
import idp.identity.application.IdentityService
import idp.identity.application.PasskeyService
import idp.identity.application.TotpService
import idp.identity.application.UserView
import idp.sharedkernel.audit.Actor
import idp.sharedkernel.audit.AuditLog
import idp.sharedkernel.audit.AuditRecord
import idp.sharedkernel.audit.AuditTarget
import idp.sharedkernel.crypto.DerivedKey
import idp.sharedkernel.crypto.FieldContext
import idp.sharedkernel.crypto.KeyHierarchy
import idp.sharedkernel.domain.NotFound
import idp.sharedkernel.outbox.NewEvent
import idp.sharedkernel.outbox.OutboxPublisher
import idp.sharedkernel.scheduling.TenantCleanup
import idp.sharedkernel.security.Principal
import idp.sharedkernel.security.UserRole
import idp.sharedkernel.security.UserStatus
import idp.sharedkernel.tenant.TenantContext
import idp.sharedkernel.tenant.TenantTransaction
import idp.sharedkernel.throttle.ThrottleBudget
import idp.sharedkernel.throttle.ThrottleSteps
import idp.sharedkernel.throttle.TooManyRequestsException
import org.jooq.DSLContext
import java.security.SecureRandom
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.UUID

private const val SESSION_OPENED = "session.opened"
private const val SESSION_REVOKED = "session.revoked"
private const val SESSION_LOGGED_OUT = "session.logged_out"
private const val SESSION = "session"
private const val SESSIONS_REVOKED_FOR_USER = "session.revoked_for_user"
private const val SESSIONS_REVOKED_FOR_TENANT = "session.revoked_for_tenant"
private const val POLICY_CHANGED = "policy.changed"
private const val DEVICE_REVOKED = "device.revoked"
private const val DEVICES = "devices"

internal const val LOGIN_FIELD = "flows.login_ciphertext"
internal const val IP_FIELD = "sso_sessions.ip_ciphertext"
internal const val USER_AGENT_FIELD = "sso_sessions.user_agent_ciphertext"

private val FLOWS_FULL_RETRY: Duration = Duration.ofMinutes(1)

/** Not a data class: `toString` must not print the token. */
class IssuedSession(
    val token: String,
) {
    override fun toString(): String = "IssuedSession(***)"
}

/**
 * A live session as an SP sees it: who, by which factors and since when. [expiresAt] is its absolute end under the policy of the
 * moment. The idle end moves with every request, so it is not stated.
 */
class SessionView(
    val id: UUID,
    val userId: UUID,
    val factors: Set<LoginFactor>,
    val authenticatedAt: Instant,
    val expiresAt: Instant,
)

/** A live session as its own user sees it, with the IP and the User-Agent of its login. Not a data class: `toString` must not print them. */
class UserSessionView(
    val id: UUID,
    val authenticatedAt: Instant,
    val lastSeenAt: Instant,
    val ip: String?,
    val userAgent: String?,
)

class SessionNotFound(
    id: UUID,
) : NotFound("No live session $id")

/** MFA for `TENANT_ADMIN` has no field: no policy relaxes it. */
data class PolicyView(
    val mfaForUsers: Boolean,
    val passkeyRequired: Boolean,
    val sessionIdleTimeout: Duration,
    val sessionAbsoluteTimeout: Duration,
    val version: Long,
)

data class PolicyChange(
    val mfaForUsers: Boolean,
    val passkeyRequired: Boolean,
    val sessionIdleTimeout: Duration,
    val sessionAbsoluteTimeout: Duration,
)

/**
 * The trust one full login gave its browser. [evicted] devices of the user went to make room. Not a data class: `toString` must not
 * print the token.
 */
class IssuedDevice(
    val token: String,
    val renewed: Boolean,
    val evicted: Int,
) {
    override fun toString(): String = "IssuedDevice(renewed=$renewed, evicted=$evicted)"
}

/**
 * [session] is null when the browser keeps the session it has: nothing new was proved, so there is nothing to rotate. [device] is null
 * when the login gave its browser no trust.
 */
class CompletedFlow(
    val userId: UUID,
    val factors: Set<LoginFactor>,
    val returnUrl: String?,
    val session: IssuedSession?,
    val device: IssuedDevice? = null,
)

/** Rotation issues a new token after every authentication, and a session never outlives its first login by continuing in a flow. */
class AuthenticationService(
    private val transaction: TenantTransaction,
    private val keys: KeyHierarchy,
    private val audit: AuditLog,
    private val identity: IdentityService,
    private val totp: TotpService,
    private val passkeys: PasskeyService,
    private val clock: Clock = Clock.systemUTC(),
    private val flowTtl: Duration = Duration.ofMinutes(15),
    private val lastSeenInterval: Duration = Duration.ofMinutes(1),
    private val maxSessions: Int = 10,
    private val maxOpenFlows: Int = 100_000,
    private val stepLease: Duration = Duration.ofSeconds(30),
    private val maxDevices: Int = 20,
    private val outbox: OutboxPublisher = OutboxPublisher(clock),
) {
    private val policies = TenantPolicies()
    private val flows = Flows()
    private val sessions = Sessions()
    private val devices = TrustedDevices()
    private val random = SecureRandom()

    val flowCleanup: TenantCleanup = FlowCleanup()

    val sessionCleanup: TenantCleanup = SessionCleanup()

    val deviceCleanup: TenantCleanup = DeviceCleanup()

    /**
     * A session in [sessionToken] that is no longer good counts as none. A browser that already holds [browserSecret] keeps it, so its
     * tabs do not cut each other's flows off. Refuses beyond [maxOpenFlows], because an anonymous caller adds rows here.
     */
    fun startFlow(
        continuation: FlowContinuation? = null,
        sessionToken: String? = null,
        browserSecret: String? = null,
    ): FlowAccess =
        transaction.execute { dsl ->
            val now = clock.instant()
            if (flows.countOpen(dsl, now, maxOpenFlows) >= maxOpenFlows) throw TooManyRequestsException(FLOWS_FULL_RETRY)
            val policy = policies.load(dsl)
            val prior = sessionToken?.let { prior(dsl, it, policy, now) }
            val requirements = continuation?.requirements() ?: SpRequirements()
            val flow = AuthFlow.start(UUID.randomUUID(), policy, requirements, continuation?.returnUrl, prior, now, flowTtl)
            val secret = browserSecret ?: SessionToken.generate(random).value
            flows.add(dsl, flow, SessionToken(secret).hash())
            FlowAccess(flow.id, secret)
        }

    fun step(access: FlowAccess): FlowView =
        transaction.execute { dsl ->
            load(dsl, access).view(clock.instant())
        }

    /** Looks up the factors of nobody when the login matched nobody, so this answer takes as long for an unknown login. */
    fun identify(
        access: FlowAccess,
        login: String,
    ): FlowView =
        onFlow(access) { flow, now ->
            val known = identity.findByEmail(login)
            val enrolled = enrolled(known?.id ?: UUID.randomUUID())
            val user = known?.let { FlowUser(it.id, it.role, enrolled) }
            val sealed = keys.derivedCipher(DerivedKey.FLOW).encrypt(login.toByteArray(), FieldContext(LOGIN_FIELD, access.id))
            flow.identify(user, sealed, now)
            flow.view(now)
        }

    /**
     * Reserves the flow for one check of a credential and says whom to check it against. The credential services spend an attempt or
     * a code on every try, so without this a double click would burn one and report a wrong password while the other request succeeds.
     */
    fun claimStep(
        access: FlowAccess,
        factor: LoginFactor,
    ): FlowAttempt = claim(access) { flow, now -> flow.accepts(factor.domain(), now) }

    /** Reserves the flow like [claimStep], for a user who has to enroll [factor] here. */
    fun claimEnrollment(
        access: FlowAccess,
        factor: LoginFactor,
    ): UUID = checkNotNull(claim(access) { flow, now -> flow.enrolls(factor.domain(), now) && isActive(flow) }.userId)

    /** The user who may start to enroll [factor]. Starting spends nothing, so it reserves nothing. */
    fun enrollingUser(
        access: FlowAccess,
        factor: LoginFactor,
    ): UUID =
        transaction.execute { dsl ->
            val flow = load(dsl, access)
            if (!flow.enrolls(factor.domain(), clock.instant()) || !isActive(flow)) throw StepNotAllowed()
            checkNotNull(flow.userId)
        }

    /** Reserves the flow like [claimStep], before an invitation is checked and a password is hashed. */
    fun claimInvitation(access: FlowAccess) {
        claim(access) { flow, now -> flow.takesInvitation(now) }
    }

    fun releaseStep(access: FlowAccess) {
        transaction.execute { dsl -> flows.release(dsl, access.id) }
    }

    fun passwordPassed(access: FlowAccess): FlowView = pass(access) { flow, now -> flow.passwordPassed(now) }

    /** Joins the transaction that spent the invitation and stored the password, so a flow cannot move on from half of that. */
    fun invitationAccepted(
        access: FlowAccess,
        userId: UUID,
    ): FlowView = pass(access) { flow, now -> flow.invitationAccepted(flowUser(checkNotNull(identity.user(userId))), now) }

    fun totpPassed(access: FlowAccess): FlowView = pass(access) { flow, now -> flow.totpPassed(now) }

    fun recoveryCodeUsed(access: FlowAccess): FlowView = pass(access) { flow, now -> flow.recoveryCodeUsed(now) }

    /** Null when this passkey opens nothing here: its owner may not log in, or the flow expects someone else. */
    fun passkeyPassed(
        access: FlowAccess,
        ownerId: UUID,
    ): FlowView? {
        val owner = identity.user(ownerId)?.takeIf { it.status == UserStatus.ACTIVE }?.let(::flowUser) ?: return null
        return try {
            pass(access) { flow, now -> flow.passkeyPassed(owner, now) }
        } catch (_: PasskeyNotAccepted) {
            null
        }
    }

    /**
     * The credential is stored by now and a flow reads the factors anew, so it would ask for the very factor that was just enrolled.
     * Reading it without that factor brings back the step that asked for the enrollment, whose own rule then decides.
     */
    fun enrolled(
        access: FlowAccess,
        factor: LoginFactor,
    ): FlowView =
        transaction.execute { dsl ->
            val now = clock.instant()
            val flow = load(dsl, access, ignoring = factor.domain())
            flow.enrolled(factor.domain(), now)
            flows.save(dsl, flow)
            flow.view(now)
        }

    private fun pass(
        access: FlowAccess,
        change: (AuthFlow, Instant) -> Unit,
    ): FlowView =
        onFlow(access) { flow, now ->
            change(flow, now)
            flow.view(now)
        }

    private fun claim(
        access: FlowAccess,
        allowed: (AuthFlow, Instant) -> Boolean,
    ): FlowAttempt =
        transaction.execute { dsl ->
            val now = clock.instant()
            val flow = load(dsl, access)
            if (!allowed(flow, now)) throw StepNotAllowed()
            if (!flows.lease(dsl, flow.id, now, now.plus(stepLease))) throw StepInProgress()
            FlowAttempt(flow.userId, isActive(flow))
        }

    private fun isActive(flow: AuthFlow): Boolean = flow.userId?.let(identity::user)?.status == UserStatus.ACTIVE

    /** Loads the flow with what is true now, lets [change] walk it and stores the result. A parallel step loses by version. */
    internal fun <T> onFlow(
        access: FlowAccess,
        change: (AuthFlow, Instant) -> T,
    ): T =
        transaction.execute { dsl ->
            val flow = load(dsl, access)
            change(flow, clock.instant()).also { flows.save(dsl, flow) }
        }

    /**
     * Consumes the flow. A flow that took over a session fails once that session is gone, otherwise a revoked session would hand its
     * factors on. It also keeps the first authentication of the session, or repeating flows would escape the absolute timeout.
     *
     * Only a login that proved MFA or a passkey trusts the browser holding [deviceToken]: a sprayed password alone must not make a
     * device known.
     */
    fun completeFlow(
        access: FlowAccess,
        ip: String?,
        userAgent: String?,
        deviceToken: String? = null,
    ): CompletedFlow =
        transaction.execute { dsl ->
            val now = clock.instant()
            val flow = load(dsl, access)
            if (flow.step(now) != FlowStep.Complete) throw StepNotAllowed()
            val userId = checkNotNull(flow.userId)
            if (identity.user(userId)?.status != UserStatus.ACTIVE) throw StepNotAllowed()
            flows.delete(dsl, flow)
            val previous = flow.sessionId?.let { sessions.find(dsl, it) }?.takeIf { it.isLive(flow.policy, now) }
            if (flow.continuesSession && previous == null) throw FlowExpired()
            val factors = flow.proved.map(LoginFactor::of).toSet()
            if (flow.continuesSession && previous?.factors == flow.proved) {
                return@execute CompletedFlow(userId, factors, flow.returnUrl, null)
            }
            previous?.let { sessions.save(dsl, it.apply { revoke(now) }) }
            val authenticatedAt = previous?.authenticatedAt?.takeIf { flow.continuesSession } ?: now
            val trust = if (flow.reached() >= Assurance.MULTI_FACTOR) trustDevice(dsl, userId, deviceToken, now) else null
            val deviceHash = (trust?.token ?: deviceToken)?.let(::DeviceToken)?.hash()
            val session = open(dsl, userId, flow.proved, authenticatedAt, ip, userAgent, now, deviceHash)
            CompletedFlow(userId, factors, flow.returnUrl, session, trust)
        }

    /** The role and the status are read on every request, so a change reaches a live session on its next request. */
    fun resolveSession(token: String): Principal? =
        transaction.execute { dsl ->
            val now = clock.instant()
            val session = sessions.findByTokenHash(dsl, SessionToken(token).hash())?.takeIf { it.isLive(policies.load(dsl), now) }
            val user = session?.let { identity.user(it.userId) }?.takeIf { it.status == UserStatus.ACTIVE } ?: return@execute null
            if (session.isDueForLastSeen(now, lastSeenInterval)) sessions.markSeen(dsl, session.id, now)
            Principal(Actor.User(user.id), user.role.role, session.authenticatedAt, session.id)
        }

    /** The live sessions of [userId], the one seen last first. Their IP and User-Agent open with the key of the user. */
    fun sessionsOf(userId: UUID): List<UserSessionView> =
        transaction.execute { dsl ->
            val now = clock.instant()
            val policy = policies.load(dsl)
            val cipher = keys.userCipher(userId)

            fun SsoSession.open(
                sealed: ByteArray?,
                field: String,
            ) = sealed?.let { cipher.decrypt(it, FieldContext(field, id)).decodeToString() }

            sessions.notRevokedOfUser(dsl, userId).filter { it.isLive(policy, now) }.map {
                UserSessionView(
                    it.id,
                    it.authenticatedAt,
                    it.lastSeenAt,
                    it.open(it.ipCiphertext, IP_FIELD),
                    it.open(it.userAgentCiphertext, USER_AGENT_FIELD),
                )
            }
        }

    /**
     * Ends one live session of [userId], and the trust [userId] gave the browser of that session: a session the user does not
     * recognise must not leave its browser known. A session of someone else reads as missing, the same as one that is gone.
     */
    fun revokeSession(
        userId: UUID,
        sessionId: UUID,
        actor: Actor,
        ip: String? = null,
    ) {
        transaction.execute { dsl ->
            val session = end(dsl, userId, sessionId) ?: throw SessionNotFound(sessionId)
            val untrusted = session.deviceHash?.let { devices.deleteOfTokenAndUser(dsl, it, userId) } ?: 0
            val details = mapOf(SESSION to "$sessionId", DEVICES to "$untrusted")
            audit.recordChange(AuditRecord(actor, SESSION_REVOKED, AuditTarget.user(userId), ip, details))
        }
    }

    /** Ends the session the user logs out of. One that is already gone leaves nothing to do and nothing to record. */
    fun logout(
        userId: UUID,
        sessionId: UUID,
        ip: String? = null,
    ) {
        transaction.execute { dsl ->
            if (end(dsl, userId, sessionId) != null) {
                val user = Actor.User(userId)
                audit.recordChange(AuditRecord(user, SESSION_LOGGED_OUT, AuditTarget.user(userId), ip, mapOf(SESSION to "$sessionId")))
            }
        }
    }

    private fun end(
        dsl: DSLContext,
        userId: UUID,
        sessionId: UUID,
    ): SsoSession? {
        val now = clock.instant()
        val session = sessions.find(dsl, sessionId)?.takeIf { it.userId == userId && it.isLive(policies.load(dsl), now) } ?: return null
        sessions.save(dsl, session.apply { revoke(now) })
        return session
    }

    /** Null for a session that is gone, timed out or revoked, or whose user may no longer log in. */
    fun session(token: String): SessionView? =
        transaction.execute { dsl ->
            val now = clock.instant()
            val policy = policies.load(dsl)
            val session = sessions.findByTokenHash(dsl, SessionToken(token).hash())?.takeIf { it.isLive(policy, now) }
            session?.takeIf { identity.user(it.userId)?.status == UserStatus.ACTIVE }?.let {
                SessionView(
                    it.id,
                    it.userId,
                    it.factors.map(LoginFactor::of).toSet(),
                    it.authenticatedAt,
                    it.authenticatedAt.plus(policy.sessionAbsoluteTimeout),
                )
            }
        }

    fun policy(): PolicyView =
        transaction.execute { dsl ->
            policies.load(dsl).run { PolicyView(mfaForUsers, passkeyRequired, sessionIdleTimeout, sessionAbsoluteTimeout, version) }
        }

    /** What a user of [role] must keep of their factors, so removing one never leaves them below the policy. */
    fun factorRequirementFor(role: UserRole): FactorRequirement =
        transaction.execute { dsl ->
            when (policies.load(dsl).assuranceFor(role)) {
                Assurance.PASSKEY -> FactorRequirement.PASSKEY
                Assurance.MULTI_FACTOR -> FactorRequirement.SECOND_FACTOR
                Assurance.SINGLE_FACTOR -> FactorRequirement.NONE
            }
        }

    /**
     * Replaces the policy read at [version], so an admin cannot overwrite a change they have not seen. Records the fields that
     * changed, a relaxed MFA too. Returns the new version, or the same one when nothing changed.
     */
    fun savePolicy(
        change: PolicyChange,
        version: Long,
        actor: Actor,
        ip: String? = null,
    ): Long =
        transaction.execute { dsl ->
            val next =
                TenantPolicy(change.mfaForUsers, change.passkeyRequired, change.sessionIdleTimeout, change.sessionAbsoluteTimeout, version)
            replacePolicy(dsl, next, actor, ip)
        }

    /** Replaces the policy read at [version] with the defaults of a new tenant, the way [savePolicy] does. */
    fun resetPolicy(
        version: Long,
        actor: Actor,
        ip: String? = null,
    ): Long = transaction.execute { dsl -> replacePolicy(dsl, TenantPolicy(version = version), actor, ip) }

    private fun replacePolicy(
        dsl: DSLContext,
        next: TenantPolicy,
        actor: Actor,
        ip: String?,
    ): Long {
        val current = policies.load(dsl)
        val changed = changedFields(current, next)
        if (changed.isEmpty() && current.version == next.version) return next.version
        val saved = policies.save(dsl, next)
        audit.recordChange(AuditRecord(actor, POLICY_CHANGED, ip = ip, details = changed))
        return saved
    }

    private fun changedFields(
        current: TenantPolicy,
        next: TenantPolicy,
    ): Map<String, String> =
        buildMap {
            if (next.mfaForUsers != current.mfaForUsers) put("mfa_for_users", "${next.mfaForUsers}")
            if (next.passkeyRequired != current.passkeyRequired) put("passkey_required", "${next.passkeyRequired}")
            if (next.sessionIdleTimeout != current.sessionIdleTimeout) put("session_idle_seconds", "${next.sessionIdleTimeout.seconds}")
            if (next.sessionAbsoluteTimeout != current.sessionAbsoluteTimeout) {
                put("session_absolute_seconds", "${next.sessionAbsoluteTimeout.seconds}")
            }
        }

    /**
     * Joins the transaction of the caller, because a block or a reset that rolled back must leave the sessions alone. The logins in
     * progress end too: a password proved before a reset must not open a session after it. [kept] survives, so a user who ends their
     * other sessions stays logged in, and so does the trust of its browser. Every other device of the user loses its trust.
     */
    fun revokeUserSessions(
        userId: UUID,
        actor: Actor,
        ip: String? = null,
        kept: UUID? = null,
    ) {
        transaction.join { dsl ->
            flows.deleteOfUser(dsl, userId)
            val keptDevice = keptDevice(dsl, userId, kept)
            val revoked = sessions.revokeOfUser(dsl, userId, clock.instant(), kept)
            val untrusted = devices.deleteOfUser(dsl, userId, keptDevice)
            val details = mapOf("sessions" to "$revoked", DEVICES to "$untrusted")
            audit.recordChange(AuditRecord(actor, SESSIONS_REVOKED_FOR_USER, AuditTarget.user(userId), ip, details))
        }
    }

    /** Joins the transaction of the caller, like [revokeUserSessions]. */
    fun revokeAllSessions(
        actor: Actor,
        ip: String? = null,
    ) {
        transaction.join { dsl ->
            val revoked = sessions.revokeAll(dsl, clock.instant())
            val untrusted = devices.deleteAll(dsl)
            val target = AuditTarget.tenant(TenantContext.current().tenantId)
            val details = mapOf("sessions" to "$revoked", DEVICES to "$untrusted")
            audit.recordChange(AuditRecord(actor, SESSIONS_REVOKED_FOR_TENANT, target, ip, details))
        }
    }

    /** The users for whom the device whose token hashes to [tokenHash] has a live row in this tenant. None means an unknown device. */
    fun devices(tokenHash: ByteArray): Set<UUID> =
        transaction.execute { dsl -> devices.liveOfToken(dsl, tokenHash, clock.instant()).map { it.userId }.toSet() }

    /**
     * The delay counter of [factor] that the device whose token hashes to [tokenHash] keeps for [userId], so the guesses of others at
     * the user do not delay that device. Only [LoginFactor.PASSWORD] and [LoginFactor.TOTP] count attempts. Each call joins the
     * transaction of the caller, so a claim commits with the check it guards.
     */
    fun deviceAttempts(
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
     * Ends the trust of the devices of [userId] and leaves the sessions alone. Joins the transaction of the caller, like
     * [revokeUserSessions], and so does the browser of [kept]. Returns how many devices [userId] lost, and records only a loss.
     */
    fun revokeDevices(
        userId: UUID,
        actor: Actor,
        ip: String? = null,
        kept: UUID? = null,
    ): Int =
        transaction.join { dsl ->
            val untrusted = devices.deleteOfUser(dsl, userId, keptDevice(dsl, userId, kept))
            if (untrusted > 0) {
                audit.recordChange(AuditRecord(actor, DEVICE_REVOKED, AuditTarget.user(userId), ip, mapOf(DEVICES to "$untrusted")))
            }
            untrusted
        }

    /**
     * Records that a login budget of the tenant refused, and publishes it for the mail to its admins. Commits on its own, because the
     * refused request has no transaction, and the caller has already made sure this runs once an hour for the tenant.
     */
    fun reportLoginPressure(
        budget: ThrottleBudget,
        steps: ThrottleSteps,
    ) {
        val tenantId = TenantContext.current().tenantId
        val alert =
            LoginPressureAlert(
                when (budget) {
                    ThrottleBudget.KNOWN -> LoginPressureAlert.Budget.KNOWN
                    ThrottleBudget.UNKNOWN -> LoginPressureAlert.Budget.UNKNOWN
                },
                when (steps) {
                    ThrottleSteps.NAVIGATION -> LoginPressureAlert.Steps.NAVIGATION
                    ThrottleSteps.CREDENTIAL -> LoginPressureAlert.Steps.CREDENTIAL
                    ThrottleSteps.MAIL -> LoginPressureAlert.Steps.MAIL
                },
                clock.instant(),
            )
        val details = mapOf("budget" to budget.name.lowercase(), "steps" to steps.name.lowercase())
        val record = AuditRecord(Actor.System, AuthenticationEvents.LOGIN_PRESSURE, AuditTarget.tenant(tenantId), details = details)
        transaction.executeSeparately { dsl ->
            audit.recordChange(record)
            outbox.publish(dsl, NewEvent(AuthenticationEvents.LOGIN_AGGREGATE, tenantId, 0, AuthenticationEvents.LOGIN_PRESSURE, alert))
        }
    }

    private fun keptDevice(
        dsl: DSLContext,
        userId: UUID,
        kept: UUID?,
    ): ByteArray? = kept?.let { sessions.find(dsl, it) }?.takeIf { it.userId == userId }?.deviceHash

    /**
     * Trusts the browser for [userId] inside the transaction that completes the login. A [presented] token is reused only while it is
     * known to the tenant, so a browser cannot choose its own token. Beyond [maxDevices] the device that logged in longest ago goes.
     */
    internal fun trustDevice(
        dsl: DSLContext,
        userId: UUID,
        presented: String?,
        now: Instant,
    ): IssuedDevice {
        val offered = presented?.let(::DeviceToken)
        val live = offered?.let { devices.liveOfToken(dsl, it.hash(), now) }.orEmpty()
        val token = offered?.takeIf { live.isNotEmpty() } ?: DeviceToken.generate(random)
        val hash = token.hash()
        val renewed = live.find { it.userId == userId }?.let { devices.renew(dsl, it.apply { renew(now) }) } ?: false
        if (!renewed) {
            // An expired row of the user under this token would otherwise come back to life with the counters it had.
            devices.deleteOfTokenAndUser(dsl, hash, userId)
            devices.add(dsl, TrustedDevice.trust(hash, userId, now))
        }
        return IssuedDevice(token.value, renewed, devices.deleteBeyond(dsl, userId, maxDevices))
    }

    private fun open(
        dsl: DSLContext,
        userId: UUID,
        factors: Set<AuthFactor>,
        authenticatedAt: Instant,
        ip: String?,
        userAgent: String?,
        now: Instant,
        deviceHash: ByteArray?,
    ): IssuedSession {
        val id = UUID.randomUUID()
        val token = SessionToken.generate(random)
        val cipher = keys.userCipher(userId)
        val session =
            SsoSession(
                id,
                userId,
                token.hash(),
                factors,
                ip?.let { cipher.encrypt(it.toByteArray(), FieldContext(IP_FIELD, id)) },
                userAgent?.let { cipher.encrypt(it.toByteArray(), FieldContext(USER_AGENT_FIELD, id)) },
                authenticatedAt,
                now,
                deviceHash = deviceHash,
            )
        sessions.add(dsl, session)
        val evicted = sessions.revokeBeyond(dsl, userId, maxSessions, now)
        val details = if (evicted > 0) mapOf("evicted" to "$evicted") else emptyMap()
        audit.recordChange(AuditRecord(Actor.User(userId), SESSION_OPENED, AuditTarget.user(userId), ip, details))
        return IssuedSession(token.value)
    }

    /** A flow whose id is gone or that another browser began reads as expired, so a guess learns nothing. */
    private fun load(
        dsl: DSLContext,
        access: FlowAccess,
        ignoring: AuthFactor? = null,
    ): AuthFlow {
        val policy = policies.load(dsl)
        val browserHash = SessionToken(access.browserSecret).hash()
        val flow =
            flows.find(dsl, access.id, browserHash, policy) { userId ->
                identity.user(userId)?.let(::flowUser)?.let { FlowUser(it.id, it.role, it.enrolled - setOfNotNull(ignoring)) }
            }
        return flow ?: throw FlowExpired()
    }

    private fun prior(
        dsl: DSLContext,
        token: String,
        policy: TenantPolicy,
        now: Instant,
    ): PriorAuthentication? {
        val session = sessions.findByTokenHash(dsl, SessionToken(token).hash())?.takeIf { it.isLive(policy, now) } ?: return null
        val user = identity.user(session.userId)?.takeIf { it.status == UserStatus.ACTIVE } ?: return null
        return PriorAuthentication(session.id, flowUser(user), session.factors)
    }

    private fun flowUser(user: UserView) = FlowUser(user.id, user.role, enrolled(user.id))

    private fun enrolled(userId: UUID): Set<AuthFactor> =
        buildSet {
            if (totp.hasConfirmedTotp(userId)) add(AuthFactor.TOTP)
            if (passkeys.hasPasskey(userId)) add(AuthFactor.PASSKEY)
        }
}
