package idp.authentication.application

import idp.authentication.adapters.persistence.TenantPolicies
import idp.authentication.domain.AuthFactor
import idp.authentication.domain.FlowExpired
import idp.authentication.domain.FlowStep
import idp.authentication.domain.SessionTimeoutsNotValid
import idp.authentication.domain.StepInProgress
import idp.authentication.domain.StepNotAllowed
import idp.authentication.domain.TenantPolicy
import idp.identity.application.FactorRequirement
import idp.identity.application.IdentityService
import idp.identity.application.PasskeyService
import idp.identity.application.TotpService
import idp.sharedkernel.audit.Actor
import idp.sharedkernel.audit.AuditLog
import idp.sharedkernel.audit.AuditRecord
import idp.sharedkernel.audit.AuditTarget
import idp.sharedkernel.crypto.DerivedKey
import idp.sharedkernel.crypto.FieldContext
import idp.sharedkernel.crypto.FieldDecryptionException
import idp.sharedkernel.crypto.KeyHierarchy
import idp.sharedkernel.crypto.adapter.OpenBaoKeyManagementService
import idp.sharedkernel.migration.TenantSchema
import idp.sharedkernel.outbox.OutboxPublisher
import idp.sharedkernel.persistence.VersionConflictException
import idp.sharedkernel.security.Role
import idp.sharedkernel.security.UserRole
import idp.sharedkernel.tenant.PlatformTransaction
import idp.sharedkernel.tenant.TenantContext
import idp.sharedkernel.tenant.TenantTransaction
import idp.sharedkernel.testing.MovableClock
import idp.sharedkernel.testing.TestDatabase
import idp.sharedkernel.testing.TestOpenBao
import idp.sharedkernel.throttle.TooManyRequestsException
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import org.springframework.jdbc.core.JdbcTemplate
import java.security.MessageDigest
import java.sql.Timestamp
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList

private const val EMAIL = "ada.lovelace@acme.test"
private const val IP = "198.51.100.7"
private const val USER_AGENT = "Mozilla/5.0 (Macintosh)"
private const val RETURN_URL = "/saml/resume/7f3c"
private const val MAX_SESSIONS = 3
private val ADMIN = Actor.User(UUID.randomUUID())
private val KEY_CACHE_TTL: Duration = Duration.ofMinutes(1)
private val LAST_SEEN_INTERVAL: Duration = Duration.ofMinutes(1)
private val FLOW_TTL: Duration = Duration.ofMinutes(15)
private val STEP_LEASE: Duration = Duration.ofSeconds(30)
private val RELAXED = TenantPolicy(mfaForUsers = false)

private class SessionAudit : AuditLog {
    val changes = CopyOnWriteArrayList<AuditRecord>()

    override fun recordChange(record: AuditRecord) {
        changes += record
    }

    override fun recordDenial(record: AuditRecord) = throw UnsupportedOperationException()
}

private class SessionsFixture {
    val clock = MovableClock()
    val database = TestDatabase.migrated()
    val sql = JdbcTemplate(database.owner())
    val kms = OpenBaoKeyManagementService(TestOpenBao.address, TestOpenBao.TOKEN)
    val runtime = database.pooled("app_runtime")
    val transaction = TenantTransaction(runtime)
    val keys = KeyHierarchy(kms, transaction, PlatformTransaction(runtime), KEY_CACHE_TTL)
    val audit = SessionAudit()
    val identity = IdentityService(transaction, keys, audit, OutboxPublisher(), clock)
    val policies = TenantPolicies()
    val service = capped(Int.MAX_VALUE)

    fun capped(maxOpenFlows: Int) =
        AuthenticationService(
            transaction,
            keys,
            audit,
            identity,
            TotpService(transaction, keys, audit, clock),
            PasskeyService(transaction, audit, clock),
            clock,
            FLOW_TTL,
            LAST_SEEN_INTERVAL,
            MAX_SESSIONS,
            maxOpenFlows,
            STEP_LEASE,
        )

    /** Where a flow stands once a login is entered. */
    fun AuthenticationService.identifiedFlow(): FlowAccess = startFlow().also { identify(it, EMAIL) }

    fun newTenant(): TenantContext {
        val id = database.tenantSchema()
        sql.update("INSERT INTO platform.tenants (id, name, status) VALUES (?, 'tenant', 'ACTIVE')", id)
        val context = TenantContext(id, kms.createKey("tenant-${UUID.randomUUID()}"))
        TenantContext.with(context) { keys.createTenantKey() }
        return context
    }

    /** Relaxed, so that a password alone completes a flow and each test adds only the factors it is about. */
    fun tenant(policy: TenantPolicy = RELAXED): TenantContext = newTenant().also { it.setPolicy(policy) }

    fun TenantContext.setPolicy(policy: TenantPolicy) {
        TenantContext.with(this) {
            transaction.execute { dsl ->
                val version = policies.load(dsl).version
                policies.save(
                    dsl,
                    TenantPolicy(
                        policy.mfaForUsers,
                        policy.passkeyRequired,
                        policy.sessionIdleTimeout,
                        policy.sessionAbsoluteTimeout,
                        version,
                    ),
                )
            }
        }
    }

    fun <T> TenantContext.acting(block: AuthenticationService.() -> T): T = TenantContext.with(this) { service.block() }

    fun TenantContext.user(
        email: String = EMAIL,
        role: UserRole = UserRole.USER,
    ): UUID =
        TenantContext.with(this) {
            val id = identity.invite(email, role, ADMIN)
            identity.acceptInvitation(identity.issueInvitation(id, ADMIN).shouldNotBeNull(), Actor.User(id))
            audit.changes.clear()
            id
        }

    fun TenantContext.passwordFlow(
        email: String = EMAIL,
        continuation: FlowContinuation? = null,
        session: String? = null,
    ): FlowAccess =
        acting {
            startFlow(continuation, session).also { flow ->
                identify(flow, email)
                onFlow(flow) { current, now -> current.passwordPassed(now) }
            }
        }

    fun TenantContext.login(
        email: String = EMAIL,
        continuation: FlowContinuation? = null,
        session: String? = null,
    ): String = completed(passwordFlow(email, continuation, session))

    fun TenantContext.completed(flow: FlowAccess): String = acting { completeFlow(flow, IP, USER_AGENT) }.session.shouldNotBeNull().token

    /** Takes over the session and passes the TOTP it lacks, so the user needs a confirmed one first. */
    fun TenantContext.steppedUp(token: String): FlowAccess =
        acting { startFlow(sessionToken = token).also { flow -> onFlow(flow) { current, now -> current.totpPassed(now) } } }

    fun TenantContext.table(name: String) = "\"${TenantSchema(tenantId).name}\".$name"

    fun TenantContext.confirmTotp(user: UUID) {
        val credential = "INSERT INTO ${table("totp_credentials")} (user_id, secret_ciphertext, confirmed_at) VALUES (?, ?, now())"
        sql.update(credential, user, ByteArray(1))
    }

    fun TenantContext.sessionRow(token: String): Map<String, Any?> =
        sql.queryForMap("SELECT * FROM ${table("sso_sessions")} WHERE token_hash = ?", sha256(token))

    fun TenantContext.sessionRows(user: UUID): List<Map<String, Any?>> =
        sql.queryForList("SELECT * FROM ${table("sso_sessions")} WHERE user_id = ?", user)

    fun TenantContext.flowRow(flow: FlowAccess): Map<String, Any?> =
        sql.queryForMap("SELECT * FROM ${table("flows")} WHERE id = ?", flow.id)

    fun TenantContext.flowCount(): Int = sql.queryForObject("SELECT count(*) FROM ${table("flows")}", Int::class.java)!!

    fun TenantContext.liveFor(token: String): Boolean = acting { resolveSession(token) } != null

    fun advance(duration: Duration) {
        clock.offset = clock.offset.plus(duration)
    }
}

private fun sha256(token: String): ByteArray = MessageDigest.getInstance("SHA-256").digest(token.toByteArray())

private fun Any?.asInstant(): Instant =
    when (this) {
        is Timestamp -> toInstant()
        is java.time.OffsetDateTime -> toInstant()
        else -> error("Not a timestamp: $this")
    }

@Suppress("UNCHECKED_CAST")
private fun Any?.asStrings(): List<String> = ((this as java.sql.Array).array as Array<String>).toList()

class SessionsTest :
    FunSpec({
        val fixture = SessionsFixture()

        afterTest { fixture.clock.offset = Duration.ZERO }

        with(fixture) {
            context("a new tenant") {
                test("gets the default policy") {
                    val tenant = newTenant()

                    val policy = TenantContext.with(tenant) { transaction.execute { policies.load(it) } }

                    policy.mfaForUsers shouldBe true
                    policy.passkeyRequired shouldBe false
                    policy.sessionIdleTimeout shouldBe TenantPolicy().sessionIdleTimeout
                    policy.sessionAbsoluteTimeout shouldBe TenantPolicy().sessionAbsoluteTimeout
                    policy.version shouldBe 0
                }

                test("logs in under MFA before anyone sets a policy") {
                    val tenant = newTenant()
                    tenant.user()

                    tenant.acting { onFlow(tenant.passwordFlow()) { current, now -> current.step(now) } } shouldBe
                        FlowStep.EnrollMfa(setOf(AuthFactor.TOTP, AuthFactor.PASSKEY))
                }
            }

            context("a stored policy") {
                test("comes back as saved, with a new version") {
                    val tenant = tenant()
                    val stored =
                        TenantPolicy(
                            mfaForUsers = false,
                            passkeyRequired = true,
                            sessionIdleTimeout = Duration.ofMinutes(5),
                            sessionAbsoluteTimeout = Duration.ofHours(1),
                        )

                    tenant.setPolicy(stored)

                    val policy = TenantContext.with(tenant) { transaction.execute { policies.load(it) } }
                    policy.mfaForUsers shouldBe false
                    policy.passkeyRequired shouldBe true
                    policy.sessionIdleTimeout shouldBe Duration.ofMinutes(5)
                    policy.sessionAbsoluteTimeout shouldBe Duration.ofHours(1)
                    policy.version shouldBe 2
                }

                test("loses to a newer one") {
                    val tenant = tenant()

                    shouldThrow<VersionConflictException> {
                        TenantContext.with(tenant) { transaction.execute { policies.save(it, TenantPolicy(version = 0)) } }
                    }
                }
            }

            context("saving the policy") {
                val change =
                    PolicyChange(
                        mfaForUsers = false,
                        passkeyRequired = false,
                        sessionIdleTimeout = Duration.ofMinutes(15),
                        sessionAbsoluteTimeout = Duration.ofHours(24),
                    )

                test("replaces it at the version read, records what changed and returns the new version") {
                    val tenant = newTenant()
                    val read = tenant.acting { policy() }
                    audit.changes.clear()

                    val saved = tenant.acting { savePolicy(change, read.version, ADMIN, IP) }

                    saved shouldBe read.version + 1
                    tenant.acting { policy() } shouldBe
                        PolicyView(false, false, Duration.ofMinutes(15), Duration.ofHours(24), saved)
                    audit.changes.single().run {
                        actor shouldBe ADMIN
                        action shouldBe "policy.changed"
                        ip shouldBe IP
                        details shouldBe
                            mapOf("mfa_for_users" to "false", "session_idle_seconds" to "900", "session_absolute_seconds" to "86400")
                    }
                    audit.changes.clear()
                }

                test("names what each role must keep of its factors") {
                    val tenant = newTenant()
                    val read = tenant.acting { policy() }

                    tenant.acting { factorRequirementFor(UserRole.USER) } shouldBe FactorRequirement.SECOND_FACTOR
                    val relaxed = tenant.acting { savePolicy(change, read.version, ADMIN) }
                    tenant.acting { factorRequirementFor(UserRole.USER) } shouldBe FactorRequirement.NONE
                    tenant.acting { factorRequirementFor(UserRole.TENANT_ADMIN) } shouldBe FactorRequirement.SECOND_FACTOR
                    tenant.acting { savePolicy(change.copy(passkeyRequired = true), relaxed, ADMIN) }
                    UserRole.entries.forEach { tenant.acting { factorRequirementFor(it) } shouldBe FactorRequirement.PASSKEY }
                    audit.changes.clear()
                }

                test("the same values keep the version and record nothing") {
                    val tenant = newTenant()
                    val read = tenant.acting { policy() }
                    val same = PolicyChange(read.mfaForUsers, read.passkeyRequired, read.sessionIdleTimeout, read.sessionAbsoluteTimeout)
                    audit.changes.clear()

                    tenant.acting { savePolicy(same, read.version, ADMIN) } shouldBe read.version

                    tenant.acting { policy() } shouldBe read
                    audit.changes.shouldBeEmpty()
                }

                test("a stale version loses, also with the same values, and nothing is stored or recorded") {
                    val tenant = newTenant()
                    val stale = tenant.acting { policy() }
                    tenant.acting { savePolicy(change, stale.version, ADMIN) }
                    val current = tenant.acting { policy() }
                    audit.changes.clear()

                    shouldThrow<VersionConflictException> {
                        tenant.acting { savePolicy(change.copy(mfaForUsers = true), stale.version, ADMIN) }
                    }
                    shouldThrow<VersionConflictException> { tenant.acting { savePolicy(change, stale.version, ADMIN) } }

                    tenant.acting { policy() } shouldBe current
                    audit.changes.shouldBeEmpty()
                }

                test("timeouts beyond the limits are refused and nothing is stored or recorded") {
                    val tenant = newTenant()
                    val read = tenant.acting { policy() }
                    audit.changes.clear()

                    listOf(
                        change.copy(sessionIdleTimeout = Duration.ofMinutes(61)),
                        change.copy(sessionIdleTimeout = Duration.ofMinutes(4)),
                        change.copy(sessionAbsoluteTimeout = Duration.ofHours(25)),
                        change.copy(sessionIdleTimeout = Duration.ofMinutes(45), sessionAbsoluteTimeout = Duration.ofMinutes(30)),
                    ).forEach { shouldThrow<SessionTimeoutsNotValid> { tenant.acting { savePolicy(it, read.version, ADMIN) } } }

                    tenant.acting { policy() } shouldBe read
                    audit.changes.shouldBeEmpty()
                }

                test("a relaxed MFA lets a user in with a password, while an admin still enrolls a second factor") {
                    val tenant = newTenant()
                    val admin = "grace.hopper@acme.test"
                    tenant.user()
                    tenant.user(admin, UserRole.TENANT_ADMIN)

                    tenant.acting { savePolicy(change, policy().version, ADMIN) }

                    tenant.acting { onFlow(tenant.passwordFlow()) { current, now -> current.step(now) } } shouldBe FlowStep.Complete
                    tenant.acting { onFlow(tenant.passwordFlow(admin)) { current, now -> current.step(now) } } shouldBe
                        FlowStep.EnrollMfa(setOf(AuthFactor.TOTP, AuthFactor.PASSKEY))
                    audit.changes.clear()
                }
            }

            context("requiring passkeys") {
                test("keeps the rest of the policy, records the change and puts a passkey before a password-only admin") {
                    val tenant = tenant(TenantPolicy(mfaForUsers = false, sessionIdleTimeout = Duration.ofMinutes(5)))
                    tenant.user(role = UserRole.TENANT_ADMIN)
                    audit.changes.clear()

                    tenant.acting { requirePasskeys(Actor.System) }

                    val policy = TenantContext.with(tenant) { transaction.execute { policies.load(it) } }
                    policy.passkeyRequired shouldBe true
                    policy.mfaForUsers shouldBe false
                    policy.sessionIdleTimeout shouldBe Duration.ofMinutes(5)
                    audit.changes.single().run {
                        actor shouldBe Actor.System
                        action shouldBe "policy.changed"
                        details shouldBe mapOf("passkey_required" to "true")
                    }
                    tenant.acting { onFlow(tenant.passwordFlow()) { current, now -> current.step(now) } } shouldBe
                        FlowStep.EnrollMfa(setOf(AuthFactor.PASSKEY))
                }

                test("a repeat changes nothing and records nothing") {
                    val tenant = tenant()
                    tenant.acting { requirePasskeys(Actor.System) }
                    val version = TenantContext.with(tenant) { transaction.execute { policies.load(it) } }.version
                    audit.changes.clear()

                    tenant.acting { requirePasskeys(Actor.System) }

                    TenantContext.with(tenant) { transaction.execute { policies.load(it) } }.version shouldBe version
                    audit.changes.shouldBeEmpty()
                }

                test("locks them in: a saved policy may change the rest but not drop the passkey") {
                    val tenant = tenant()
                    tenant.acting { requirePasskeys(Actor.System) }
                    val read = tenant.acting { policy() }
                    audit.changes.clear()
                    val change = PolicyChange(true, false, Duration.ofMinutes(15), Duration.ofHours(8))

                    shouldThrow<PasskeysLocked> { tenant.acting { savePolicy(change, read.version, ADMIN) } }
                    tenant.acting { policy() } shouldBe read
                    audit.changes.shouldBeEmpty()

                    tenant.acting { savePolicy(change.copy(passkeyRequired = true), read.version, ADMIN) }
                    tenant.acting { policy() }.run {
                        passkeyRequired shouldBe true
                        sessionIdleTimeout shouldBe Duration.ofMinutes(15)
                    }
                    audit.changes.clear()
                }

                test("another tenant may still drop a passkey it chose itself") {
                    val tenant = tenant()
                    val read = tenant.acting { policy() }
                    val passkeys = PolicyChange(true, true, read.sessionIdleTimeout, read.sessionAbsoluteTimeout)
                    val required = tenant.acting { savePolicy(passkeys, read.version, ADMIN) }

                    tenant.acting { savePolicy(passkeys.copy(passkeyRequired = false), required, ADMIN) }

                    tenant.acting { policy() }.passkeyRequired shouldBe false
                    audit.changes.clear()
                }
            }

            context("resetting the policy") {
                val defaults = TenantPolicy()
                val custom = PolicyChange(false, true, Duration.ofMinutes(5), Duration.ofHours(24))

                test("falls back to the defaults of a new tenant, records what changed and returns the new version") {
                    val tenant = newTenant()
                    val saved = tenant.acting { savePolicy(custom, policy().version, ADMIN) }
                    audit.changes.clear()

                    val reset = tenant.acting { resetPolicy(saved, ADMIN, IP) }

                    reset shouldBe saved + 1
                    tenant.acting { policy() } shouldBe
                        PolicyView(true, false, defaults.sessionIdleTimeout, defaults.sessionAbsoluteTimeout, reset)
                    audit.changes.single().run {
                        actor shouldBe ADMIN
                        action shouldBe "policy.changed"
                        ip shouldBe IP
                        details shouldBe
                            mapOf(
                                "mfa_for_users" to "true",
                                "passkey_required" to "false",
                                "session_idle_seconds" to "${defaults.sessionIdleTimeout.seconds}",
                                "session_absolute_seconds" to "${defaults.sessionAbsoluteTimeout.seconds}",
                            )
                    }
                    audit.changes.clear()
                }

                test("a policy at the defaults keeps its version and records nothing") {
                    val tenant = newTenant()
                    val read = tenant.acting { policy() }
                    audit.changes.clear()

                    tenant.acting { resetPolicy(read.version, ADMIN) } shouldBe read.version

                    tenant.acting { policy() } shouldBe read
                    audit.changes.shouldBeEmpty()
                }

                test("keeps the passkeys of a tenant whose passkeys the platform locked, as of the service tenant") {
                    val tenant = tenant(TenantPolicy(mfaForUsers = false, sessionIdleTimeout = Duration.ofMinutes(5)))
                    tenant.acting { requirePasskeys(Actor.System) }
                    val read = tenant.acting { policy() }
                    audit.changes.clear()

                    tenant.acting { resetPolicy(read.version, ADMIN) }

                    tenant.acting { policy() }.run {
                        passkeyRequired shouldBe true
                        mfaForUsers shouldBe true
                        sessionIdleTimeout shouldBe defaults.sessionIdleTimeout
                    }
                    audit.changes.single().details shouldBe
                        mapOf("mfa_for_users" to "true", "session_idle_seconds" to "${defaults.sessionIdleTimeout.seconds}")
                    audit.changes.clear()
                }

                test("a stale version loses, and nothing is stored or recorded") {
                    val tenant = newTenant()
                    val stale = tenant.acting { policy() }
                    tenant.acting { savePolicy(custom, stale.version, ADMIN) }
                    val current = tenant.acting { policy() }
                    audit.changes.clear()

                    shouldThrow<VersionConflictException> { tenant.acting { resetPolicy(stale.version, ADMIN) } }

                    tenant.acting { policy() } shouldBe current
                    audit.changes.shouldBeEmpty()
                }
            }

            context("a flow") {
                test("is stored with what the caller demands") {
                    val tenant = tenant()
                    val continuation = FlowContinuation(RETURN_URL, requiresPasskey = true, requiresFreshLogin = true)

                    val flow = tenant.acting { startFlow(continuation) }

                    val row = tenant.flowRow(flow)
                    row["user_id"].shouldBeNull()
                    row["login_ciphertext"].shouldBeNull()
                    row["proved"].asStrings().shouldBeEmpty()
                    row["required_assurance"] shouldBe "PASSKEY"
                    row["fresh_login"] shouldBe true
                    row["return_url"] shouldBe RETURN_URL
                    row["version"] shouldBe 0L
                }

                test("expires after the TTL of the service") {
                    val tenant = tenant()
                    val before = clock.instant().truncatedTo(ChronoUnit.MILLIS)

                    val flow = tenant.acting { startFlow() }

                    val after = clock.instant()
                    val expiresAt = tenant.flowRow(flow)["expires_at"].asInstant()
                    (expiresAt >= before.plus(FLOW_TTL) && expiresAt <= after.plus(FLOW_TTL)) shouldBe true
                }

                test("keeps the user and the proved factors between steps") {
                    val tenant = tenant()
                    val user = tenant.user()

                    val flow = tenant.passwordFlow()

                    val row = tenant.flowRow(flow)
                    row["user_id"] shouldBe user
                    row["proved"].asStrings().shouldContainExactly(AuthFactor.PASSWORD.name)
                    row["version"] shouldBe 2L
                }

                test("keeps a login that matched nobody, and such a login never gets past the password") {
                    val tenant = tenant()
                    val flow = tenant.acting { startFlow().also { identify(it, "nobody@acme.test") } }

                    tenant.flowRow(flow)["user_id"].shouldBeNull()
                    tenant.flowRow(flow)["login_ciphertext"].shouldNotBeNull()
                    tenant.acting { onFlow(flow) { current, now -> current.step(now) } } shouldBe FlowStep.Password
                    shouldThrow<StepNotAllowed> { tenant.acting { onFlow(flow) { current, now -> current.passwordPassed(now) } } }
                }

                test("stores the login so that only this flow reads it") {
                    val tenant = tenant()
                    val flow = tenant.acting { startFlow().also { identify(it, EMAIL) } }
                    val sealed = tenant.flowRow(flow)["login_ciphertext"] as ByteArray

                    String(sealed, Charsets.ISO_8859_1).contains(EMAIL) shouldBe false

                    val cipher = TenantContext.with(tenant) { keys.derivedCipher(DerivedKey.FLOW) }
                    cipher.decrypt(sealed, FieldContext("flows.login_ciphertext", flow.id)).decodeToString() shouldBe EMAIL
                    val elsewhere = FieldContext("flows.login_ciphertext", UUID.randomUUID())
                    shouldThrow<FieldDecryptionException> { cipher.decrypt(sealed, elsewhere) }
                }

                test("loses to a parallel step") {
                    val tenant = tenant()
                    tenant.user()
                    val flow = tenant.acting { startFlow().also { identify(it, EMAIL) } }

                    shouldThrow<VersionConflictException> {
                        tenant.acting {
                            onFlow(flow) { current, now ->
                                sql.update("UPDATE ${tenant.table("flows")} SET version = version + 1 WHERE id = ?", flow.id)
                                current.passwordPassed(now)
                            }
                        }
                    }
                }

                test("reads a stricter policy on every load") {
                    val tenant = tenant()
                    tenant.user()
                    val flow = tenant.passwordFlow()
                    tenant.acting { onFlow(flow) { current, now -> current.step(now) } } shouldBe FlowStep.Complete

                    tenant.setPolicy(TenantPolicy())

                    tenant.acting { onFlow(flow) { current, now -> current.step(now) } } shouldBe
                        FlowStep.EnrollMfa(setOf(AuthFactor.TOTP, AuthFactor.PASSKEY))
                    shouldThrow<StepNotAllowed> { tenant.acting { completeFlow(flow, IP, USER_AGENT) } }
                }

                test("reads a new factor on every load") {
                    val tenant = tenant()
                    val user = tenant.user()
                    val flow = tenant.passwordFlow()

                    tenant.confirmTotp(user)

                    tenant.acting { onFlow(flow) { current, now -> current.step(now) } } shouldBe
                        FlowStep.SecondFactor(setOf(AuthFactor.TOTP, AuthFactor.RECOVERY_CODE))
                }

                test("reads a new role on every load") {
                    val tenant = tenant()
                    val user = tenant.user()
                    val flow = tenant.passwordFlow()

                    TenantContext.with(tenant) { identity.changeRole(user, UserRole.TENANT_ADMIN, ADMIN) }

                    tenant.acting { onFlow(flow) { current, now -> current.step(now) } } shouldBe
                        FlowStep.EnrollMfa(setOf(AuthFactor.TOTP, AuthFactor.PASSKEY))
                }

                test("gives a late caller the same answer as an unknown one") {
                    val tenant = tenant()
                    tenant.user()
                    val flow = tenant.passwordFlow()

                    advance(FLOW_TTL)

                    shouldThrow<FlowExpired> { tenant.acting { completeFlow(flow, IP, USER_AGENT) } }
                    shouldThrow<FlowExpired> { tenant.acting { completeFlow(FlowAccess(UUID.randomUUID(), "unknown"), IP, USER_AGENT) } }
                }

                test("opens only for the browser that began it") {
                    val tenant = tenant()
                    tenant.user()
                    val flow = tenant.acting { startFlow() }
                    val elsewhere = FlowAccess(flow.id, "another browser")

                    shouldThrow<FlowExpired> { tenant.acting { step(elsewhere) } }
                    shouldThrow<FlowExpired> { tenant.acting { identify(elsewhere, EMAIL) } }
                    shouldThrow<FlowExpired> { tenant.acting { claimStep(elsewhere, LoginFactor.PASSKEY) } }
                    tenant.acting { step(flow) }.step shouldBe LoginStep.IDENTIFY
                }

                test("stores only the hash of the browser secret") {
                    val tenant = tenant()
                    val flow = tenant.acting { startFlow() }

                    tenant.flowRow(flow)["browser_hash"] shouldBe sha256(flow.browserSecret)
                }

                test("keeps the secret a browser already holds, so its tabs do not cut each other off") {
                    val tenant = tenant()
                    val first = tenant.acting { startFlow() }
                    val second = tenant.acting { startFlow(browserSecret = first.browserSecret) }

                    second.browserSecret shouldBe first.browserSecret
                    tenant.acting { step(first) }.step shouldBe LoginStep.IDENTIFY
                    tenant.acting { step(second) }.step shouldBe LoginStep.IDENTIFY
                }

                test("reads the same step for a login that matched nobody as for a user") {
                    val tenant = tenant()
                    tenant.user()

                    val known = tenant.acting { identify(startFlow(), EMAIL) }
                    val unknown = tenant.acting { identify(startFlow(), "nobody@acme.test") }

                    known.step shouldBe LoginStep.PASSWORD
                    unknown.step shouldBe known.step
                    unknown.factors shouldBe known.factors
                }

                test("names the second factors a user can choose from") {
                    val tenant = tenant()
                    val user = tenant.user()
                    tenant.confirmTotp(user)

                    val flow = tenant.acting { identifiedFlow() }

                    tenant.acting { passwordPassed(flow) } shouldBe
                        FlowView(flow.id, LoginStep.SECOND_FACTOR, setOf(LoginFactor.TOTP, LoginFactor.RECOVERY_CODE))
                }

                test("one check at a time: a second claim loses until the first is released") {
                    val tenant = tenant()
                    tenant.user()
                    val flow = tenant.acting { identifiedFlow() }

                    tenant.acting { claimStep(flow, LoginFactor.PASSWORD) }
                    shouldThrow<StepInProgress> { tenant.acting { claimStep(flow, LoginFactor.PASSWORD) } }

                    tenant.acting { releaseStep(flow) }
                    tenant.acting { claimStep(flow, LoginFactor.PASSWORD) }
                }

                test("a claim of a check that died ends with its lease") {
                    val tenant = tenant()
                    tenant.user()
                    val flow = tenant.acting { identifiedFlow() }
                    tenant.acting { claimStep(flow, LoginFactor.PASSWORD) }

                    advance(STEP_LEASE)

                    tenant.acting { claimStep(flow, LoginFactor.PASSWORD) }
                }

                test("a claim of the wrong step costs nothing") {
                    val tenant = tenant()
                    tenant.user()
                    val flow = tenant.acting { startFlow() }

                    shouldThrow<StepNotAllowed> { tenant.acting { claimStep(flow, LoginFactor.PASSWORD) } }

                    tenant.flowRow(flow)["step_lease_until"].shouldBeNull()
                }

                test("a claim names the user and whether that user may log in") {
                    val tenant = tenant()
                    val user = tenant.user()
                    val flow = tenant.acting { identifiedFlow() }
                    tenant.acting { claimStep(flow, LoginFactor.PASSWORD) }.run {
                        userId shouldBe user
                        active shouldBe true
                    }
                    tenant.acting { releaseStep(flow) }

                    TenantContext.with(tenant) { identity.block(user, ADMIN) }

                    tenant.acting { claimStep(flow, LoginFactor.PASSWORD) }.active shouldBe false
                }

                test("a claim for a login that matched nobody names no one") {
                    val tenant = tenant()
                    val flow = tenant.acting { startFlow().also { identify(it, "nobody@acme.test") } }

                    tenant.acting { claimStep(flow, LoginFactor.PASSWORD) }.run {
                        userId.shouldBeNull()
                        active shouldBe false
                    }
                }

                test("an enrollment is claimed only where the policy asks for one") {
                    val tenant = tenant(TenantPolicy())
                    val user = tenant.user()
                    val flow = tenant.passwordFlow()

                    tenant.acting { claimEnrollment(flow, LoginFactor.TOTP) } shouldBe user
                    tenant.acting { enrollingUser(flow, LoginFactor.PASSKEY) } shouldBe user

                    val other = tenant(TenantPolicy())
                    val own = other.user()
                    other.confirmTotp(own)
                    val stepping = other.passwordFlow()
                    shouldThrow<StepNotAllowed> { other.acting { enrollingUser(stepping, LoginFactor.PASSKEY) } }
                    shouldThrow<StepNotAllowed> { other.acting { claimEnrollment(stepping, LoginFactor.PASSKEY) } }
                }

                test("a passkey of a blocked user opens nothing") {
                    val tenant = tenant()
                    val user = tenant.user()
                    val flow = tenant.acting { startFlow() }
                    TenantContext.with(tenant) { identity.block(user, ADMIN) }

                    tenant.acting { passkeyPassed(flow, user) }.shouldBeNull()
                }

                test("a passkey of someone else opens nothing, the same as no user at all") {
                    val tenant = tenant()
                    tenant.user()
                    val other = tenant.user("grace.hopper@acme.test")
                    val flow = tenant.acting { identifiedFlow() }

                    tenant.acting { passkeyPassed(flow, other) }.shouldBeNull()
                    tenant.acting { passkeyPassed(flow, UUID.randomUUID()) }.shouldBeNull()
                }

                test("refuses beyond the limit of open flows, per tenant, and expired ones do not count") {
                    val limited = capped(2)
                    val tenant = tenant()
                    val other = tenant()
                    repeat(2) { TenantContext.with(tenant) { limited.startFlow() } }

                    shouldThrow<TooManyRequestsException> { TenantContext.with(tenant) { limited.startFlow() } }
                    TenantContext.with(other) { limited.startFlow() }

                    advance(FLOW_TTL)
                    TenantContext.with(tenant) { limited.startFlow() }
                }

                test("opens a session only when complete") {
                    val tenant = tenant()
                    tenant.user()
                    val flow = tenant.acting { startFlow().also { identify(it, EMAIL) } }

                    shouldThrow<StepNotAllowed> { tenant.acting { completeFlow(flow, IP, USER_AGENT) } }
                }

                test("opens one session and is gone") {
                    val tenant = tenant()
                    val user = tenant.user()
                    val flow = tenant.passwordFlow()

                    tenant.acting { completeFlow(flow, IP, USER_AGENT) }

                    shouldThrow<FlowExpired> { tenant.acting { completeFlow(flow, IP, USER_AGENT) } }
                    tenant.sessionRows(user) shouldHaveSize 1
                    tenant.flowCount() shouldBe 0
                }

                test("returns the opaque URL of the caller") {
                    val tenant = tenant()
                    tenant.user()
                    val flow = tenant.passwordFlow(continuation = FlowContinuation(RETURN_URL))

                    tenant.acting { completeFlow(flow, IP, USER_AGENT) }.returnUrl shouldBe RETURN_URL
                }

                test("opens no session for a user blocked meanwhile") {
                    val tenant = tenant()
                    val user = tenant.user()
                    val flow = tenant.passwordFlow()

                    TenantContext.with(tenant) { identity.block(user, ADMIN) }

                    shouldThrow<StepNotAllowed> { tenant.acting { completeFlow(flow, IP, USER_AGENT) } }
                    tenant.sessionRows(user).shouldBeEmpty()
                }
            }

            context("an invitation") {
                test("reserves the flow, so a double click spends no token") {
                    val tenant = tenant()
                    val flow = tenant.acting { startFlow() }

                    tenant.acting { claimInvitation(flow) }

                    shouldThrow<StepInProgress> { tenant.acting { claimInvitation(flow) } }
                    tenant.acting { releaseStep(flow) }
                    tenant.acting { claimInvitation(flow) }
                }

                test("is refused on a flow that already knows someone") {
                    val tenant = tenant()
                    tenant.user()
                    val flow = tenant.acting { identifiedFlow() }

                    shouldThrow<StepNotAllowed> { tenant.acting { claimInvitation(flow) } }
                }

                test("takes a flow to the step of the policy") {
                    val tenant = tenant(TenantPolicy())
                    val user = tenant.user()
                    val flow = tenant.acting { startFlow() }

                    val view = TenantContext.with(tenant) { transaction.execute { service.invitationAccepted(flow, user) } }

                    view.step shouldBe LoginStep.ENROLL_MFA
                    view.factors shouldBe setOf(LoginFactor.TOTP, LoginFactor.PASSKEY)
                }

                test("completes a flow under a relaxed policy") {
                    val tenant = tenant()
                    val user = tenant.user()
                    val flow = tenant.acting { startFlow() }

                    val view = TenantContext.with(tenant) { transaction.execute { service.invitationAccepted(flow, user) } }

                    view.step shouldBe LoginStep.COMPLETE
                }
            }

            context("a session") {
                test("is stored only as the SHA-256 of its token") {
                    val tenant = tenant()
                    tenant.user()

                    val token = tenant.login()

                    val row = tenant.sessionRow(token)
                    row["token_hash"] shouldBe sha256(token)
                    row.values.forEach { value ->
                        val text = if (value is ByteArray) String(value, Charsets.ISO_8859_1) else value.toString()
                        text.contains(token) shouldBe false
                    }
                }

                test("keeps the IP and the User-Agent under the key of its user") {
                    val tenant = tenant()
                    val user = tenant.user()

                    val row = tenant.sessionRow(tenant.login())

                    val ip = row["ip_ciphertext"] as ByteArray
                    val userAgent = row["user_agent_ciphertext"] as ByteArray
                    String(ip, Charsets.ISO_8859_1).contains(IP) shouldBe false
                    String(userAgent, Charsets.ISO_8859_1).contains(USER_AGENT) shouldBe false
                    val id = row["id"] as UUID
                    val cipher = TenantContext.with(tenant) { keys.userCipher(user) }
                    cipher.decrypt(ip, FieldContext("sso_sessions.ip_ciphertext", id)).decodeToString() shouldBe IP
                    cipher.decrypt(userAgent, FieldContext("sso_sessions.user_agent_ciphertext", id)).decodeToString() shouldBe USER_AGENT
                }

                test("remembers the proved factors") {
                    val tenant = tenant()
                    tenant.user()

                    tenant.sessionRow(tenant.login())["factors"].asStrings().shouldContainExactly(AuthFactor.PASSWORD.name)
                }

                test("resolves to the user, the role and the session") {
                    val tenant = tenant()
                    val user = tenant.user()
                    val token = tenant.login()

                    tenant.acting { resolveSession(token) }.shouldNotBeNull().run {
                        actor shouldBe Actor.User(user)
                        role shouldBe Role(UserRole.USER.name)
                        sessionId shouldBe tenant.sessionRow(token)["id"]
                    }
                }

                test("carries the time of the login, which sensitive actions compare with the clock") {
                    val tenant = tenant()
                    tenant.user()
                    val token = tenant.login()

                    tenant.acting { resolveSession(token) }.shouldNotBeNull().authenticatedAt shouldBe
                        (tenant.sessionRow(token)["authenticated_at"] as Timestamp).toInstant()
                }

                test("does not resolve from a made-up token") {
                    val tenant = tenant()

                    tenant.liveFor("made-up") shouldBe false
                }

                test("does not resolve in another tenant") {
                    val tenant = tenant()
                    val other = tenant()
                    tenant.user()

                    val token = tenant.login()

                    tenant.liveFor(token) shouldBe true
                    other.liveFor(token) shouldBe false
                }

                test("takes the role from the user on every request") {
                    val tenant = tenant()
                    val user = tenant.user()
                    val token = tenant.login()

                    TenantContext.with(tenant) { identity.changeRole(user, UserRole.TENANT_ADMIN, ADMIN) }

                    tenant.acting { resolveSession(token) }.shouldNotBeNull().role shouldBe Role(UserRole.TENANT_ADMIN.name)
                }

                test("does not resolve for a blocked user") {
                    val tenant = tenant()
                    val user = tenant.user()
                    val token = tenant.login()

                    TenantContext.with(tenant) { identity.block(user, ADMIN) }

                    tenant.liveFor(token) shouldBe false
                }

                test("ends with the erasure of its user, together with the user's open flows (V7.4.2)") {
                    val tenant = tenant()
                    val user = tenant.user()
                    val token = tenant.login()
                    tenant.passwordFlow()

                    TenantContext.with(tenant) { identity.eraseUser(user, ADMIN) }

                    val schema = TenantSchema(tenant.tenantId).name
                    tenant.liveFor(token) shouldBe false
                    sql.queryForObject("""SELECT count(*) FROM "$schema".sso_sessions""", Int::class.java) shouldBe 0
                    sql.queryForObject("""SELECT count(*) FROM "$schema".flows""", Int::class.java) shouldBe 0
                }

                test("is audited when it opens") {
                    val tenant = tenant()
                    val user = tenant.user()

                    tenant.login()

                    val record = audit.changes.single { it.action == "session.opened" }
                    record.actor shouldBe Actor.User(user)
                    record.target shouldBe AuditTarget.user(user)
                    record.ip shouldBe IP
                }
            }

            context("the view of a session for an SP") {
                test("names the user, the factors, the login time and the absolute end under the policy") {
                    val tenant = tenant(TenantPolicy(false, false, Duration.ofMinutes(10), Duration.ofHours(8)))
                    val user = tenant.user()
                    val token = tenant.login()
                    val row = tenant.sessionRow(token)

                    val view = tenant.acting { session(token) }.shouldNotBeNull()

                    view.id shouldBe row["id"]
                    view.userId shouldBe user
                    view.factors shouldBe setOf(LoginFactor.PASSWORD)
                    view.authenticatedAt shouldBe row["authenticated_at"].asInstant()
                    view.expiresAt shouldBe row["authenticated_at"].asInstant().plus(Duration.ofHours(8))
                }

                test("is gone for a session that timed out, was revoked, or whose user is blocked") {
                    val tenant = tenant(TenantPolicy(false, false, Duration.ofMinutes(10), Duration.ofHours(12)))
                    val user = tenant.user()
                    val idle = tenant.login()
                    advance(Duration.ofMinutes(11))
                    tenant.acting { session(idle) }.shouldBeNull()

                    val revoked = tenant.login()
                    TenantContext.with(tenant) { transaction.execute { service.revokeUserSessions(user, ADMIN) } }
                    tenant.acting { session(revoked) }.shouldBeNull()

                    val blocked = tenant.login()
                    sql.update("UPDATE ${tenant.table("users")} SET status = 'BLOCKED' WHERE id = ?", user)
                    tenant.acting { session(blocked) }.shouldBeNull()
                    tenant.acting { session("made-up") }.shouldBeNull()
                }
            }

            context("the sessions of a user in the account") {
                test("are the live ones of that user only, seen last first, with the IP and the User-Agent of the login") {
                    val tenant = tenant()
                    val user = tenant.user()
                    tenant.user("grace.hopper@acme.test")
                    tenant.login()
                    advance(Duration.ofMinutes(31))
                    val older = tenant.login()
                    advance(Duration.ofMinutes(2))
                    val newer = tenant.login()
                    tenant.login("grace.hopper@acme.test")

                    val listed = tenant.acting { sessionsOf(user) }

                    listed.map { it.id } shouldContainExactly listOf(newer, older).map { tenant.sessionRow(it)["id"] }
                    listed.forEach {
                        it.ip shouldBe IP
                        it.userAgent shouldBe USER_AGENT
                    }
                    listed.first().lastSeenAt shouldBe tenant.sessionRow(newer)["last_seen_at"].asInstant()
                    listed.first().authenticatedAt shouldBe tenant.sessionRow(newer)["authenticated_at"].asInstant()
                }

                test("one ends alone, and the end is audited") {
                    val tenant = tenant()
                    val user = tenant.user()
                    val ended = tenant.login()
                    val kept = tenant.login()
                    val id = tenant.sessionRow(ended)["id"] as UUID
                    audit.changes.clear()

                    tenant.acting { revokeSession(user, id, Actor.User(user), IP) }

                    tenant.liveFor(ended) shouldBe false
                    tenant.liveFor(kept) shouldBe true
                    tenant.acting { sessionsOf(user) }.map { it.id } shouldContainExactly listOf(tenant.sessionRow(kept)["id"])
                    val record = audit.changes.single()
                    record.action shouldBe "session.revoked"
                    record.actor shouldBe Actor.User(user)
                    record.target shouldBe AuditTarget.user(user)
                    record.ip shouldBe IP
                    record.details shouldBe mapOf("session" to "$id")
                }

                test("a session of someone else, an ended one and an unknown one read as missing") {
                    val tenant = tenant()
                    val user = tenant.user()
                    tenant.user("grace.hopper@acme.test")
                    val theirs = tenant.login("grace.hopper@acme.test")
                    val mine = tenant.sessionRow(tenant.login())["id"] as UUID
                    tenant.acting { revokeSession(user, mine, Actor.User(user)) }
                    audit.changes.clear()

                    listOf(tenant.sessionRow(theirs)["id"] as UUID, mine, UUID.randomUUID()).forEach { id ->
                        shouldThrow<SessionNotFound> { tenant.acting { revokeSession(user, id, Actor.User(user)) } }
                    }

                    tenant.liveFor(theirs) shouldBe true
                    audit.changes.shouldBeEmpty()
                }

                test("a session past its timeout reads as missing too") {
                    val tenant = tenant()
                    val user = tenant.user()
                    val id = tenant.sessionRow(tenant.login())["id"] as UUID
                    advance(Duration.ofMinutes(31))

                    shouldThrow<SessionNotFound> { tenant.acting { revokeSession(user, id, Actor.User(user)) } }
                }

                test("logging out ends the session, is audited as the user's own act, and a repeat records nothing") {
                    val tenant = tenant()
                    val user = tenant.user()
                    val token = tenant.login()
                    val kept = tenant.login()
                    val id = tenant.sessionRow(token)["id"] as UUID
                    audit.changes.clear()

                    tenant.acting { logout(user, id, IP) }
                    tenant.acting { logout(user, id, IP) }

                    tenant.liveFor(token) shouldBe false
                    tenant.liveFor(kept) shouldBe true
                    tenant.sessionRow(token)["revoked_at"].shouldNotBeNull()
                    val record = audit.changes.single()
                    record.action shouldBe "session.logged_out"
                    record.actor shouldBe Actor.User(user)
                    record.target shouldBe AuditTarget.user(user)
                    record.details shouldBe mapOf("session" to "$id")
                }

                test("logging out of a session of someone else ends nothing") {
                    val tenant = tenant()
                    val user = tenant.user()
                    tenant.user("grace.hopper@acme.test")
                    val theirs = tenant.login("grace.hopper@acme.test")
                    audit.changes.clear()

                    tenant.acting { logout(user, tenant.sessionRow(theirs)["id"] as UUID) }

                    tenant.liveFor(theirs) shouldBe true
                    audit.changes.shouldBeEmpty()
                }
            }

            context("the timeouts of the tenant") {
                test("end a session without activity") {
                    val tenant = tenant(TenantPolicy(false, false, Duration.ofMinutes(10), Duration.ofHours(12)))
                    tenant.user()
                    val token = tenant.login()

                    advance(Duration.ofMinutes(9))
                    tenant.liveFor(token) shouldBe true
                    advance(Duration.ofMinutes(9))
                    tenant.liveFor(token) shouldBe true
                    advance(Duration.ofMinutes(10))
                    tenant.liveFor(token) shouldBe false
                }

                test("end a session whatever its activity") {
                    val tenant = tenant(TenantPolicy(false, false, Duration.ofMinutes(10), Duration.ofMinutes(25)))
                    tenant.user()
                    val token = tenant.login()

                    repeat(2) {
                        advance(Duration.ofMinutes(9))
                        tenant.liveFor(token) shouldBe true
                    }
                    advance(Duration.ofMinutes(7))
                    tenant.liveFor(token) shouldBe false
                }

                test("apply to a session that is already open when they tighten") {
                    val tenant = tenant()
                    tenant.user()
                    val token = tenant.login()
                    advance(Duration.ofMinutes(20))
                    tenant.liveFor(token) shouldBe true
                    advance(Duration.ofMinutes(9))

                    tenant.setPolicy(TenantPolicy(false, false, Duration.ofMinutes(5), Duration.ofHours(1)))

                    tenant.liveFor(token) shouldBe false
                }
            }

            context("last seen") {
                test("moves at most once per interval and leaves the version alone") {
                    val tenant = tenant()
                    tenant.user()
                    val token = tenant.login()
                    val opened = tenant.sessionRow(token)["last_seen_at"].asInstant()

                    advance(LAST_SEEN_INTERVAL.minusSeconds(10))
                    tenant.liveFor(token) shouldBe true
                    tenant.sessionRow(token)["last_seen_at"].asInstant() shouldBe opened

                    advance(Duration.ofSeconds(20))
                    tenant.liveFor(token) shouldBe true
                    val moved = tenant.sessionRow(token)["last_seen_at"].asInstant()
                    moved shouldNotBe opened
                    tenant.sessionRow(token)["version"] shouldBe 0L

                    tenant.liveFor(token) shouldBe true
                    tenant.sessionRow(token)["last_seen_at"].asInstant() shouldBe moved
                }
            }

            context("a repeated authentication") {
                test("issues a new token and session ID, and the old token stops working") {
                    val tenant = tenant()
                    val user = tenant.user()
                    val first = tenant.login()
                    val firstId = tenant.sessionRow(first)["id"]

                    val second = tenant.login(continuation = FlowContinuation(RETURN_URL, requiresFreshLogin = true), session = first)

                    second shouldNotBe first
                    tenant.sessionRow(second)["id"] shouldNotBe firstId
                    tenant.liveFor(first) shouldBe false
                    tenant.liveFor(second) shouldBe true
                    tenant.sessionRows(user) shouldHaveSize 2
                }

                test("starts the absolute timeout again only for a fresh login") {
                    val tenant = tenant()
                    tenant.user()
                    val first = tenant.login()
                    val started = tenant.sessionRow(first)["authenticated_at"].asInstant()
                    advance(Duration.ofMinutes(5))

                    val second = tenant.login(continuation = FlowContinuation(RETURN_URL, requiresFreshLogin = true), session = first)

                    tenant.sessionRow(second)["authenticated_at"].asInstant() shouldNotBe started
                }
            }

            context("a flow that continues a session") {
                test("issues a new token when it proves a new factor") {
                    val tenant = tenant()
                    val user = tenant.user()
                    val first = tenant.login()
                    tenant.confirmTotp(user)
                    val flow = tenant.steppedUp(first)

                    val second = tenant.completed(flow)

                    second shouldNotBe first
                    tenant.liveFor(first) shouldBe false
                    tenant.liveFor(second) shouldBe true
                    tenant.sessionRow(second)["factors"].asStrings().toSet() shouldBe setOf(AuthFactor.PASSWORD.name, AuthFactor.TOTP.name)
                }

                test("does not start the absolute timeout again") {
                    val tenant = tenant()
                    val user = tenant.user()
                    val first = tenant.login()
                    val started = tenant.sessionRow(first)["authenticated_at"].asInstant()
                    tenant.confirmTotp(user)
                    advance(Duration.ofMinutes(5))
                    val flow = tenant.steppedUp(first)

                    val second = tenant.completed(flow)

                    tenant.sessionRow(second)["authenticated_at"].asInstant() shouldBe started
                }

                test("leaves the session alone when it proves nothing new") {
                    val tenant = tenant()
                    tenant.user()
                    val token = tenant.login()
                    val first = tenant.acting { startFlow(FlowContinuation(RETURN_URL), token) }
                    val second = tenant.acting { startFlow(FlowContinuation(RETURN_URL), token) }

                    val completed = listOf(first, second).map { flow -> tenant.acting { completeFlow(flow, IP, USER_AGENT) } }

                    completed.forEach { it.session.shouldBeNull() }
                    completed.map { it.returnUrl } shouldBe listOf(RETURN_URL, RETURN_URL)
                    tenant.liveFor(token) shouldBe true
                }

                test("fails when the session was revoked meanwhile") {
                    val tenant = tenant()
                    val user = tenant.user()
                    val token = tenant.login()
                    tenant.confirmTotp(user)
                    val flow = tenant.steppedUp(token)

                    TenantContext.with(tenant) { transaction.execute { service.revokeUserSessions(user, ADMIN) } }

                    shouldThrow<FlowExpired> { tenant.acting { completeFlow(flow, IP, USER_AGENT) } }
                    tenant.sessionRows(user).filter { it["revoked_at"] == null }.shouldBeEmpty()
                }

                test("fails when the session timed out meanwhile") {
                    val tenant = tenant()
                    val user = tenant.user()
                    val token = tenant.login()
                    tenant.confirmTotp(user)
                    advance(Duration.ofMinutes(29))
                    val flow = tenant.steppedUp(token)

                    advance(Duration.ofMinutes(2))

                    shouldThrow<FlowExpired> { tenant.acting { completeFlow(flow, IP, USER_AGENT) } }
                }

                test("fails when the session row is gone") {
                    val tenant = tenant()
                    val user = tenant.user()
                    val token = tenant.login()
                    tenant.confirmTotp(user)
                    val flow = tenant.steppedUp(token)

                    sql.update("DELETE FROM ${tenant.table("sso_sessions")} WHERE user_id = ?", user)

                    shouldThrow<FlowExpired> { tenant.acting { completeFlow(flow, IP, USER_AGENT) } }
                }

                test("of a dead session starts from nothing") {
                    val tenant = tenant()
                    tenant.user()
                    val token = tenant.login()
                    advance(Duration.ofHours(1))

                    val flow = tenant.acting { startFlow(sessionToken = token) }

                    tenant.acting { onFlow(flow) { current, now -> current.step(now) } } shouldBe FlowStep.Identify
                    tenant.flowRow(flow)["session_id"].shouldBeNull()
                }

                test("of a blocked user starts from nothing") {
                    val tenant = tenant()
                    val user = tenant.user()
                    val token = tenant.login()
                    TenantContext.with(tenant) { identity.block(user, ADMIN) }

                    val flow = tenant.acting { startFlow(sessionToken = token) }

                    tenant.acting { onFlow(flow) { current, now -> current.step(now) } } shouldBe FlowStep.Identify
                }
            }

            context("the limit of sessions") {
                test("revokes the longest idle session and audits it") {
                    val tenant = tenant()
                    val user = tenant.user()
                    val tokens =
                        List(MAX_SESSIONS) {
                            advance(Duration.ofSeconds(1))
                            tenant.login()
                        }
                    audit.changes.clear()
                    advance(Duration.ofSeconds(1))

                    val newest = tenant.login()

                    tenant.liveFor(tokens.first()) shouldBe false
                    (tokens.drop(1) + newest).forEach { tenant.liveFor(it) shouldBe true }
                    tenant.sessionRows(user).count { it["revoked_at"] == null } shouldBe MAX_SESSIONS
                    audit.changes.single { it.action == "session.opened" }.details shouldBe mapOf("evicted" to "1")
                }

                test("counts only the sessions of that user") {
                    val tenant = tenant()
                    tenant.user()
                    tenant.user("grace.hopper@acme.test")
                    val other = tenant.login("grace.hopper@acme.test")

                    repeat(MAX_SESSIONS) { tenant.login() }

                    tenant.liveFor(other) shouldBe true
                }
            }

            context("revoking") {
                test("the sessions of a user joins the open transaction") {
                    val tenant = tenant()
                    val user = tenant.user()
                    val token = tenant.login()

                    TenantContext.with(tenant) {
                        transaction.execute {
                            service.revokeUserSessions(user, ADMIN, IP)
                            sql.queryForObject(
                                "SELECT count(*) FROM ${tenant.table("sso_sessions")} WHERE revoked_at IS NOT NULL",
                                Int::class.java,
                            ) shouldBe 0
                        }
                    }

                    tenant.liveFor(token) shouldBe false
                }

                test("the sessions of a user rolls back with the caller") {
                    val tenant = tenant()
                    val user = tenant.user()
                    val token = tenant.login()

                    shouldThrow<IllegalArgumentException> {
                        TenantContext.with(tenant) {
                            transaction.execute {
                                service.revokeUserSessions(user, ADMIN, IP)
                                throw IllegalArgumentException("the caller failed")
                            }
                        }
                    }

                    tenant.liveFor(token) shouldBe true
                }

                test("the sessions of a user refuses to run on its own") {
                    val tenant = tenant()
                    val user = tenant.user()

                    shouldThrow<IllegalStateException> { tenant.acting { revokeUserSessions(user, ADMIN, IP) } }
                }

                test("the sessions of a user leaves other users alone and is audited") {
                    val tenant = tenant()
                    val user = tenant.user()
                    tenant.user("grace.hopper@acme.test")
                    tenant.login()
                    tenant.login()
                    val other = tenant.login("grace.hopper@acme.test")
                    audit.changes.clear()

                    TenantContext.with(tenant) { transaction.execute { service.revokeUserSessions(user, ADMIN, IP) } }

                    tenant.liveFor(other) shouldBe true
                    val record = audit.changes.single()
                    record.action shouldBe "session.revoked_for_user"
                    record.actor shouldBe ADMIN
                    record.target shouldBe AuditTarget.user(user)
                    record.ip shouldBe IP
                    record.details shouldBe mapOf("sessions" to "2")
                }

                test("the sessions of a user ends the logins in progress, so a password proved before cannot open a session after") {
                    val tenant = tenant()
                    val user = tenant.user()
                    tenant.user("grace.hopper@acme.test")
                    val flow = tenant.passwordFlow()
                    val other = tenant.passwordFlow("grace.hopper@acme.test")

                    TenantContext.with(tenant) { transaction.execute { service.revokeUserSessions(user, ADMIN) } }

                    shouldThrow<FlowExpired> { tenant.acting { completeFlow(flow, IP, USER_AGENT) } }
                    tenant.sessionRows(user).shouldBeEmpty()
                    tenant.completed(other).isNotEmpty() shouldBe true
                }

                test("the sessions of a user keeps the one named, so the user who asks stays logged in") {
                    val tenant = tenant()
                    val user = tenant.user()
                    val kept = tenant.login()
                    val ended = listOf(tenant.login(), tenant.login())
                    val flow = tenant.passwordFlow()
                    audit.changes.clear()

                    TenantContext.with(tenant) {
                        val id = tenant.sessionRow(kept)["id"] as UUID
                        transaction.execute { service.revokeUserSessions(user, Actor.User(user), IP, kept = id) }
                    }

                    tenant.liveFor(kept) shouldBe true
                    ended.forEach { tenant.liveFor(it) shouldBe false }
                    shouldThrow<FlowExpired> { tenant.acting { completeFlow(flow, IP, USER_AGENT) } }
                    audit.changes.single().details shouldBe mapOf("sessions" to "2")
                }

                test("bumps the version, because it is a decision") {
                    val tenant = tenant()
                    val user = tenant.user()
                    val token = tenant.login()

                    TenantContext.with(tenant) { transaction.execute { service.revokeUserSessions(user, ADMIN) } }

                    tenant.sessionRow(token)["version"] shouldBe 1L
                    tenant.sessionRow(token)["revoked_at"].shouldNotBeNull()
                }

                test("all sessions of a tenant reaches every user and no other tenant") {
                    val tenant = tenant()
                    val other = tenant()
                    tenant.user()
                    tenant.user("grace.hopper@acme.test")
                    other.user()
                    val tokens = listOf(tenant.login(), tenant.login("grace.hopper@acme.test"))
                    val outside = other.login()
                    audit.changes.clear()

                    TenantContext.with(tenant) { transaction.execute { service.revokeAllSessions(Actor.System) } }

                    tokens.forEach { tenant.liveFor(it) shouldBe false }
                    other.liveFor(outside) shouldBe true
                    val record = audit.changes.single()
                    record.action shouldBe "session.revoked_for_tenant"
                    record.actor shouldBe Actor.System
                    record.target shouldBe AuditTarget.tenant(tenant.tenantId)
                    record.details shouldBe mapOf("sessions" to "2")
                }
            }

            context("the cleanup") {
                test("removes flows past their expiry") {
                    val tenant = tenant()
                    val kept = tenant.acting { startFlow() }
                    val expired = tenant.acting { startFlow() }
                    sql.update("UPDATE ${tenant.table("flows")} SET expires_at = now() - interval '1 second' WHERE id = ?", expired.id)

                    TenantContext.with(tenant) {
                        transaction.execute { service.flowCleanup.delete(it, clock.instant().atOffset(ZoneOffset.UTC)) }
                    }

                    sql.queryForList("SELECT id FROM ${tenant.table("flows")}", UUID::class.java).shouldContainExactly(kept.id)
                }

                test("removes revoked and timed out sessions and keeps live ones") {
                    val tenant = tenant()
                    val user = tenant.user()
                    tenant.user("grace.hopper@acme.test")
                    tenant.user("alan.turing@acme.test")
                    tenant.login()
                    TenantContext.with(tenant) { transaction.execute { service.revokeUserSessions(user, ADMIN) } }
                    val idle = tenant.login("grace.hopper@acme.test")
                    sql.update(
                        "UPDATE ${tenant.table("sso_sessions")} SET last_seen_at = now() - interval '31 minutes' WHERE token_hash = ?",
                        sha256(idle),
                    )
                    val old = tenant.login("alan.turing@acme.test")
                    sql.update(
                        "UPDATE ${tenant.table("sso_sessions")} SET authenticated_at = now() - interval '13 hours' WHERE token_hash = ?",
                        sha256(old),
                    )
                    tenant.user("edsger.dijkstra@acme.test")
                    val live = tenant.login("edsger.dijkstra@acme.test")

                    TenantContext.with(tenant) {
                        transaction.execute { service.sessionCleanup.delete(it, clock.instant().atOffset(ZoneOffset.UTC)) }
                    }

                    sql
                        .queryForList("SELECT token_hash FROM ${tenant.table("sso_sessions")}", ByteArray::class.java)
                        .map { it!!.toList() }
                        .shouldContainExactly(listOf(sha256(live).toList()))
                }
            }
        }
    })
